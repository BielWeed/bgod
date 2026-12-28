package com.barberflow.app

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.agenda.permitirEncaixe
import com.barberflow.app.agenda.salvarPermitirEncaixe
import com.barberflow.app.contatos.devolvidaEventKey
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DanoNoBanco
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.PAUSE_AUTO_RESUME_MS
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class BackupWalAndHardening0581Test {
    private lateinit var context: Context
    private val openDbs = mutableListOf<AppDatabase>()
    private lateinit var defaultRenomear: (File, File) -> Boolean
    private lateinit var defaultReabrir: (Context) -> Unit

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        defaultRenomear = BancoDanificado.renomear
        defaultReabrir = BancoDanificado.reabrirApp
        BancoDanificado.reabrirApp = {}
    }

    @After
    fun tearDown() {
        BancoDanificado.renomear = defaultRenomear
        BancoDanificado.reabrirApp = defaultReabrir
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun openMemoryDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .build()
            .also { openDbs.add(it) }

    private fun openWalDiskDb(name: String): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .openHelperFactory(BancoDanificado.fabrica)
            .build()
            .also { openDbs.add(it) }

    private suspend fun seedMinimal(db: AppDatabase) {
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 3500, active = true))
        db.dao().saveProfessional(ProfessionalEntity("barber", "Barbeiro", active = true))
        db.dao().saveWorkingHours(WorkingHoursEntity("mon", "barber", 1, 9 * 60, 18 * 60))
        db.dao().saveClient(ClientEntity("c1", "Carlos", "34999990001"))
    }

    private fun baseBackupJson(
        databaseVersion: Int = 16,
        exportedAt: String = "2026-12-28T12:00:00Z",
    ): JSONObject = JSONObject().apply {
        put("application", "Barber Flow")
        put("databaseVersion", databaseVersion)
        put("exportedAt", exportedAt)
        put(
            "tables",
            JSONObject().apply {
                put("services", JSONArray().put(JSONObject().put("id", "s1").put("name", "Corte").put("durationMinutes", 30).put("priceCents", 3500).put("active", 1)))
                put("professionals", JSONArray().put(JSONObject().put("id", "p1").put("name", "Barbeiro").put("active", 1)))
                put("clients", JSONArray().put(JSONObject().put("id", "c1").put("name", "Carlos").put("phone", "34999990001")))
                put("working_hours", JSONArray())
                put("time_blocks", JSONArray())
                put("appointments", JSONArray())
                put("bot_settings", JSONArray().put(JSONObject().put("singleton", 1).put("paused", 1).put("timezone", "America/Sao_Paulo")))
            },
        )
    }

    @Test(timeout = 30_000)
    fun `exportToStream reads WAL disk database via OPEN_READONLY snapshot without deleting db`() = runBlocking {
        val dbName = "wal-export-0581.db"
        val dbFile = context.getDatabasePath(dbName)
        val db = openWalDiskDb(dbName)
        seedMinimal(db)

        val out = ByteArrayOutputStream()
        val summary = LocalDataTransfer(db, now = { Instant.parse("2026-12-28T12:00:00Z").toEpochMilli() }, context = context)
            .exportToStream(out, context)

        assertTrue(dbFile.exists())
        assertTrue(summary.supportsRestore)
        assertTrue(summary.byteCount > 0L)
        val parsed = JSONObject(out.toString("UTF-8"))
        assertEquals("Barber Flow", parsed.getString("application"))
        assertEquals(16, parsed.getInt("databaseVersion"))
        assertEquals("Carlos", parsed.getJSONObject("tables").getJSONArray("clients").getJSONObject(0).getString("name"))
    }

    @Test(timeout = 30_000)
    fun `exportToStream does not flush output stream when write fails`() = runBlocking {
        val db = openWalDiskDb("wal-flush-fail-0581.db")
        seedMinimal(db)
        // Garante payload > STREAM_BUFFER_BYTES (16 KB) para forçar write() real durante a transação WAL.
        db.dao().saveClient(ClientEntity("c-big", "Cliente Grande", "1".repeat(20 * 1024)))
        var writes = 0
        var flushes = 0
        val failingOutput = object : OutputStream() {
            override fun write(b: Int) {
                writes += 1
                throw IOException("disk full")
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                writes += 1
                throw IOException("disk full")
            }

            override fun flush() {
                flushes += 1
            }
        }

        val error = runCatching {
            LocalDataTransfer(db, context = context).exportToStream(failingOutput, context)
        }.exceptionOrNull()

        assertTrue("esperava IOException, veio $error", error is IOException)
        assertTrue("write precisa ter sido chamado durante o streaming WAL", writes > 0)
        assertEquals("flush nao pode rodar quando a escrita falhou", 0, flushes)
    }

    @Test(timeout = 30_000)
    fun `restoreJson rejects pre-1970 exportedAt as CORRUPTED_DATA`() = runBlocking {
        val db = openMemoryDb()
        val payload = baseBackupJson(exportedAt = "1969-12-31T23:59:59Z").toString()

        val error = runCatching {
            LocalDataTransfer(db).restoreJson(payload)
        }.exceptionOrNull() as? BackupValidationException

        assertNotNull(error)
        assertEquals(BackupValidationError.CORRUPTED_DATA, error!!.error)
    }

    @Test(timeout = 30_000)
    fun `restoreJson enforces 2048 client name and 256 client phone limits on v16`() = runBlocking {
        val db = openMemoryDb()
        val transfer = LocalDataTransfer(db)

        val valid = baseBackupJson()
        valid.getJSONObject("tables").getJSONArray("clients").getJSONObject(0)
            .put("name", "a".repeat(2048))
            .put("phone", "1".repeat(256))
        transfer.restoreJson(valid.toString())
        val saved = db.dao().clients().first().single()
        assertEquals(2048, saved.name.length)
        assertEquals(256, saved.phone.length)

        val tooLongName = baseBackupJson()
        tooLongName.getJSONObject("tables").getJSONArray("clients").getJSONObject(0)
            .put("name", "a".repeat(2049))
        val nameErr = runCatching { transfer.restoreJson(tooLongName.toString()) }.exceptionOrNull() as? BackupValidationException
        assertEquals(BackupValidationError.CORRUPTED_DATA, nameErr?.error)

        val tooLongPhone = baseBackupJson()
        tooLongPhone.getJSONObject("tables").getJSONArray("clients").getJSONObject(0)
            .put("phone", "1".repeat(257))
        val phoneErr = runCatching { transfer.restoreJson(tooLongPhone.toString()) }.exceptionOrNull() as? BackupValidationException
        assertEquals(BackupValidationError.CORRUPTED_DATA, phoneErr?.error)
    }

    @Test(timeout = 30_000)
    fun `restoreJson rejects duplicate JSON field inside row`() = runBlocking {
        val db = openMemoryDb()
        val duplicateFieldJson =
            """{"application":"Barber Flow","databaseVersion":16,"exportedAt":"2026-12-28T12:00:00Z",""" +
                """"tables":{"services":[],"professionals":[],""" +
                """"clients":[{"id":"c1","name":"Carlos","name":"Outro","phone":"11999990000"}],""" +
                """"working_hours":[],"time_blocks":[],"appointments":[],""" +
                """"bot_settings":[{"singleton":1,"paused":1,"timezone":"America/Sao_Paulo"}]}}"""

        val error = runCatching {
            LocalDataTransfer(db).restoreJson(duplicateFieldJson)
        }.exceptionOrNull() as? BackupValidationException

        assertNotNull(error)
        assertEquals(BackupValidationError.CORRUPTED_DATA, error!!.error)
    }

    @Test(timeout = 30_000)
    fun `restoreJson keeps valid unpaused devolvida binding and drops blank or anomalous pausedAt`() = runBlocking {
        val db = openMemoryDb()
        val nowMs = Instant.parse("2026-12-28T12:00:00Z").toEpochMilli()
        val gen = nowMs - 60_000L
        val chatValid = "wa:" + "a".repeat(64)
        val chatBlank = "wa:" + "b".repeat(64)
        val chatAnomalous = "wa:" + "c".repeat(64)
        val payload = baseBackupJson(exportedAt = "2026-12-28T12:00:00Z").apply {
            getJSONObject("tables").put(
                "messaging_bindings",
                JSONArray()
                    .put(bindingJson(chatValid, "Clara", paused = false, automationSince = gen, pausedAt = 0L))
                    .put(bindingJson(chatBlank, "   ", paused = false, automationSince = gen, pausedAt = 0L))
                    .put(bindingJson(chatAnomalous, "Ana", paused = false, automationSince = gen, pausedAt = gen)),
            )
            put(
                "ownerMarks",
                JSONArray()
                    .put(JSONObject().put("key", devolvidaEventKey(chatValid, gen)).put("at", gen))
                    .put(JSONObject().put("key", devolvidaEventKey(chatBlank, gen)).put("at", gen))
                    .put(JSONObject().put("key", devolvidaEventKey(chatAnomalous, gen)).put("at", gen)),
            )
        }

        LocalDataTransfer(db, now = { nowMs }).restoreJson(payload.toString())

        assertNotNull(db.dao().messagingBinding(chatValid))
        assertNull("rotulo em branco nao pode ser preservado", db.dao().messagingBinding(chatBlank))
        assertNull("pausedAt > 0 com paused=false e anomalo", db.dao().messagingBinding(chatAnomalous))
        assertEquals(nowMs, db.dao().inboundEventAt(devolvidaEventKey(chatValid, nowMs)))
    }

    private fun bindingJson(
        conversationId: String,
        displayLabel: String,
        paused: Boolean,
        automationSince: Long,
        pausedAt: Long,
    ): JSONObject = JSONObject()
        .put("conversationId", conversationId)
        .put("displayLabel", displayLabel)
        .put("clientId", JSONObject.NULL)
        .put("paused", if (paused) 1 else 0)
        .put("blocked", 0)
        .put("lastSeenAt", automationSince)
        .put("automationSince", automationSince)
        .put("lastProcessedAt", 0L)
        .put("invalidStreak", 0)
        .put("pausedAt", pausedAt)

    @Test(timeout = 30_000)
    fun `restoreJson keeps pause active when exportedAtMs is before pausedAt`() = runBlocking {
        val db = openMemoryDb()
        val exportedMs = Instant.parse("2026-12-28T12:00:00Z").toEpochMilli()
        val futurePausedAt = exportedMs + PAUSE_AUTO_RESUME_MS
        val chat = "wa:" + "d".repeat(64)
        val payload = baseBackupJson(exportedAt = "2026-12-28T12:00:00Z").apply {
            getJSONObject("tables").put(
                "messaging_bindings",
                JSONArray().put(bindingJson(chat, "Lucas", paused = true, automationSince = exportedMs, pausedAt = futurePausedAt)),
            )
        }

        LocalDataTransfer(db, now = { exportedMs }).restoreJson(payload.toString())

        val binding = requireNotNull(db.dao().messagingBinding(chat))
        assertTrue("exportedAt < pausedAt nao pode expirar pausa", binding.paused)
    }

    @Test(timeout = 30_000)
    fun `restoreJson handles more than two batches of 500 clients cleanly`() = runBlocking {
        val db = openMemoryDb()
        val clients = JSONArray()
        for (i in 0 until 1_050) {
            clients.put(JSONObject().put("id", "c-$i").put("name", "Cliente $i").put("phone", "3499999%04d".format(i)))
        }
        val payload = baseBackupJson().apply {
            getJSONObject("tables").put("clients", clients)
        }

        LocalDataTransfer(db).restoreJson(payload.toString())

        assertEquals(1_050, db.dao().clients().first().size)
    }

    @Test(timeout = 30_000)
    fun `erase invokes beforeTransactionCommit inside active SQLite transaction`() = runBlocking {
        val db = openMemoryDb()
        seedMinimal(db)
        var insideTx = false
        var called = false

        LocalDataTransfer(db).erase(context = context, manterGuardados = true) {
            called = true
            insideTx = db.inTransaction()
        }

        assertTrue(called)
        assertTrue(insideTx)
    }

    @Test(timeout = 30_000)
    fun `BancoDanificado tirar keeps estado during reabrirApp and runs antesDeReabrir first`() {
        val db = openWalDiskDb("dano-reabrir-0581.db")
        val sqlDb = db.openHelper.writableDatabase
        BancoDanificado.guardar(context, sqlDb)
        val vista = requireNotNull(BancoDanificado.observar(context).value)
        val order = mutableListOf<String>()
        var stateDuringReopen: DanoNoBanco? = null

        BancoDanificado.reabrirApp = {
            order += "reabrir"
            stateDuringReopen = BancoDanificado.observar(context).value
        }

        val result = BancoDanificado.tirar(context, vista) {
            order += "antes"
        }

        assertEquals(BancoDanificado.ResultadoAoTirar.TIROU, result)
        assertEquals(listOf("antes", "reabrir"), order)
        assertEquals("estado deve seguir visivel ate exit(0)", vista, stateDuringReopen)
        assertNull("apos retorno sem morte do processo e disco limpo, zera estado", BancoDanificado.observar(context).value)
    }

    @Test(timeout = 30_000)
    fun `reconciliarRecuperacaoConcluida finishes restore sentinel and clears dano`() = runBlocking {
        val db = openWalDiskDb("dano-reconcilia-restore-0581.db")
        BancoDanificado.guardar(context, db.openHelper.writableDatabase)
        val vista = requireNotNull(BancoDanificado.observar(context).value)
        assertTrue(BancoDanificado.marcarRecuperacaoEmCurso(context, vista))
        assertTrue(BancoDanificado.temRecuperacaoEmCurso(context, vista))

        val reopenedDb = openWalDiskDb("dano-reconcilia-restore-0581.db")
        val chave = BancoDanificado.chaveSentinelaRecuperacao(vista)
        assertTrue(salvarPermitirEncaixe(context, false))
        assertFalse(permitirEncaixe(context))
        BancoDanificado.gravarSentinelaSeRecuperando(context, reopenedDb, vista, BancoDanificado.SENTINELA_RESTORE_ENCAIXE_TRUE)
        assertEquals(BancoDanificado.SENTINELA_RESTORE_ENCAIXE_TRUE, reopenedDb.dao().inboundEventAt(chave))

        val erro = reconciliarRecuperacaoConcluida(context, reopenedDb, vista)

        assertNull(erro)
        assertNull(BancoDanificado.observar(context).value)
        assertNull(reopenedDb.dao().inboundEventAt(chave))
        assertTrue(permitirEncaixe(context))
    }

    @Test(timeout = 30_000)
    fun `reconciliarRecuperacaoConcluida ignores sentinel belonging to older dano`() = runBlocking {
        val db = openWalDiskDb("dano-reconcilia-novo-0581.db")
        BancoDanificado.guardar(context, db.openHelper.writableDatabase)
        val atual = requireNotNull(BancoDanificado.observar(context).value)
        val antigo = DanoNoBanco(atual.hora - 10_000L, "dano-reconcilia-novo-0581.db.danificado-antigo")
        val reopenedDb = openWalDiskDb("dano-reconcilia-novo-0581.db")
        val chaveAntiga = BancoDanificado.chaveSentinelaRecuperacao(antigo)
        reopenedDb.dao().insertEvent(InboundEventEntity(chaveAntiga, BancoDanificado.SENTINELA_ERASE))

        val erro = reconciliarRecuperacaoConcluida(context, reopenedDb, antigo)

        assertNull(erro)
        assertEquals(atual, BancoDanificado.observar(context).value)
        assertEquals(BancoDanificado.SENTINELA_ERASE, reopenedDb.dao().inboundEventAt(chaveAntiga))
    }
}
