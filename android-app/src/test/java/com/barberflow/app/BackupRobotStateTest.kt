package com.barberflow.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import com.barberflow.app.messaging.AlertSignal
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.SendResult
import com.barberflow.app.messaging.setPausedByOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * Restaurar ou apagar pausa o robô antes de gravar. Se a troca falha ANTES de gravar (o banco volta atrás e a tela diz
 * "Nada foi alterado"), o robô tem de voltar ao estado de antes: ligado, na pausa da hora ou pausado pelo dono.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BackupRobotStateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val uri: Uri = Uri.parse("content://teste/copia")

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { block(db) } finally { db.close() }
    }

    private suspend fun seed(db: AppDatabase) {
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990, false))
        db.dao().saveProfessional(ProfessionalEntity("barber", "Barbeiro", false))
        db.dao().saveClient(ClientEntity("client", "Pessoa fictícia", "+5511999999999"))
        db.dao().saveSettings(BotSettingsEntity())
    }

    private suspend fun backupBytes(db: AppDatabase): ByteArray = LocalDataTransfer(db, context = context).exportJson().toByteArray(Charsets.UTF_8)

    /** Restauração real, com a pausa de produção (os valores padrão), que falha ANTES de gravar: o banco volta atrás. */
    private suspend fun restoreThatFailsBeforeCommit(db: AppDatabase, bytes: ByteArray, failure: () -> Throwable): Throwable? =
        runCatching {
            restoreBackupFromUri(
                context = context,
                db = db,
                uri = uri,
                openInputStream = { _, _ -> ByteArrayInputStream(bytes) },
                restoreValidated = { validated ->
                    LocalDataTransfer(db, context = context).restoreValidated(validated, beforeTransactionCommit = { throw failure() })
                },
            )
        }.exceptionOrNull()

    private fun freshMessaging(operational: Boolean = true, paused: Boolean = false): MessagingSettings {
        val messaging = MessagingSettings(context)
        messaging.clearLocalData()
        messaging.operationalEnabled = operational
        messaging.paused = paused
        return messaging
    }

    // --- Achado 1: a falha da troca não pode deixar o robô desligado sem ninguém saber ---------------------------

    @Test fun `restore that fails before commit gives the running robot back`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            val failure = restoreThatFailsBeforeCommit(db, bytes) { IllegalStateException("sem espaço no aparelho") }
            assertNotNull(failure)
            assertFalse("a cópia falhou e o banco voltou atrás: o robô tem de continuar ligado", messaging.paused)
            assertTrue(messaging.operationalEnabled)
            assertEquals("Pessoa fictícia", db.dao().client("client")?.name)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `restore that fails with out of memory before commit also gives the robot back`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            val failure = restoreThatFailsBeforeCommit(db, bytes) { OutOfMemoryError("oom") }
            assertTrue(failure is BackupValidationException)
            assertTrue((failure as BackupValidationException).userMessage.contains("Nada foi alterado"))
            assertFalse(messaging.paused)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `failed restore keeps the hourly limit pause that comes back by itself and its warning`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            messaging.pauseForGlobalHourlyLimit()
            assertTrue(messaging.pausedOnlyForHourlyLimit())
            restoreThatFailsBeforeCommit(db, bytes) { IllegalStateException("disco") }
            assertTrue("a pausa da hora tem de continuar sendo a pausa da hora", messaging.pausedOnlyForHourlyLimit())
            assertTrue(messaging.takeAlertSignal() is AlertSignal.HourlyPause)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `failed restore never turns an owner pause into a running robot`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging(paused = true)
        try {
            restoreThatFailsBeforeCommit(db, bytes) { IllegalStateException("disco") }
            assertTrue(messaging.paused)
            assertTrue(messaging.operationalEnabled)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `owner who pauses the robot while a restore runs keeps it paused when the restore fails`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            // A dona aperta "Pausar" (Barbearia > Instalacao > Conversas) com a restauracao ja em andamento.
            val failure = restoreThatFailsBeforeCommit(db, bytes) {
                messaging.setPausedByOwner(context, true)
                IllegalStateException("sem espaco no aparelho")
            }
            assertNotNull(failure)
            assertTrue("a ordem da dona vale mais que o desfazer da manutencao", messaging.paused)
            assertTrue(messaging.operationalEnabled)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `owner who pauses and resumes during a failed restore leaves the robot as the owner left it`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            val failure = restoreThatFailsBeforeCommit(db, bytes) {
                messaging.setPausedByOwner(context, true)
                messaging.setPausedByOwner(context, false)
                IllegalStateException("disco")
            }
            assertNotNull(failure)
            assertFalse("a dona religou: nada a desfazer, segue ligado", messaging.paused)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `owner who pauses during an erase that fails keeps the robot paused`() = withDatabase { db ->
        seed(db)
        val messaging = freshMessaging()
        try {
            val pause = MaintenancePause(messaging)
            val failure = runCatching {
                eraseAllLocalData(
                    pauseBeforeWrite = pause::pause,
                    undoPauseOnFailure = pause::undo,
                    erase = {
                        messaging.setPausedByOwner(context, true)
                        throw IllegalStateException("sqlite ocupado")
                    },
                    clearPreferences = { messaging.clearLocalData() },
                )
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(messaging.paused)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `undo of the maintenance pause runs only once`() = withDatabase { db ->
        seed(db)
        val messaging = freshMessaging()
        try {
            val undo = messaging.pauseForMaintenance()
            assertTrue(messaging.paused)
            undo()
            assertFalse(messaging.paused)
            // Segunda chamada (ou uma pausa da dona entre as duas) nao pode religar nada.
            messaging.setPausedByOwner(context, true)
            undo()
            assertTrue(messaging.paused)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `failure after the commit keeps the robot paused because the data really changed`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            val result = restoreBackupFromUri(
                context = context,
                db = db,
                uri = uri,
                openInputStream = { _, _ -> ByteArrayInputStream(bytes) },
                clearPreferences = { throw OutOfMemoryError("oom ao limpar") },
            )
            assertEquals(RestoreCompletion.PREFERENCES_CLEANUP_PENDING, result)
            assertTrue("o banco já foi trocado: o robô fica pausado", messaging.paused)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `cancelled restore keeps the robot paused because the point of the cancel is unknown`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        try {
            val failure = restoreThatFailsBeforeCommit(db, bytes) { CancellationException("tela fechada") }
            assertTrue(failure is CancellationException)
            assertTrue(messaging.paused)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `erase that fails before commit gives the running robot back`() = withDatabase { db ->
        seed(db)
        val messaging = freshMessaging()
        try {
            val pause = MaintenancePause(messaging)
            val failure = runCatching {
                eraseAllLocalData(
                    pauseBeforeWrite = pause::pause,
                    undoPauseOnFailure = pause::undo,
                    erase = { throw IllegalStateException("sqlite ocupado") },
                    clearPreferences = { messaging.clearLocalData() },
                )
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertFalse("nada foi apagado: o robô tem de continuar ligado", messaging.paused)
            assertTrue(messaging.operationalEnabled)
            assertNotNull(db.dao().client("client"))
        } finally { messaging.clearLocalData() }
    }

    // --- Caca H extra 4: a pausa falha NO MEIO (o robo ja ficou pausado e ninguem recebeu o "desfazer") -----------------

    private fun safetyPrefsContext(prefsFor: (SharedPreferences) -> SharedPreferences): Context =
        object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val real = super.getSharedPreferences(name, mode)
                return if (name == "messaging_safety") prefsFor(real) else real
            }
        }

    /** O `paused = true` da pausa de manutencao grava, e a gravacao da marca da manutencao (a 2a) falha. */
    private class MarkerCommitFailsPrefs(private val real: SharedPreferences) : SharedPreferences by real {
        override fun edit(): SharedPreferences.Editor = MarkerFailingEditor(real.edit())
    }

    private class MarkerFailingEditor(private val real: SharedPreferences.Editor) : SharedPreferences.Editor by real {
        private var putsMarker = false
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            if (key == "op_maintenance_pause" && value) putsMarker = true
            real.putBoolean(key, value)
            return this
        }
        override fun commit(): Boolean = if (putsMarker) false else real.commit()
    }

    private fun flakyMessaging(): MessagingSettings {
        val messaging = MessagingSettings(safetyPrefsContext { MarkerCommitFailsPrefs(it) })
        messaging.clearLocalData()
        messaging.operationalEnabled = true
        messaging.paused = false
        return messaging
    }

    private suspend fun <T> withMaintenanceResets(block: suspend (() -> Int) -> T): T {
        var resets = 0
        val hook: () -> Unit = { resets++ }
        DataMaintenanceLock.addMaintenanceHook(hook)
        try {
            return block { resets }
        } finally {
            DataMaintenanceLock.removeMaintenanceHook(hook)
        }
    }

    @Test fun `restore whose pause fails halfway gives the running robot back and keeps its memory`() = runBlocking {
        val messaging = flakyMessaging()
        try {
            val pause = MaintenancePause(messaging)
            withMaintenanceResets { resets ->
                val failure = runCatching {
                    validateAndRestoreWithCompletion(
                        prepare = { "validado" },
                        pauseBeforeWrite = pause::pause,
                        restore = { RestoreCompletion.COMPLETE },
                        clearPreferences = { messaging.clearLocalData() },
                        undoPauseOnFailure = pause::undo,
                    )
                }.exceptionOrNull()
                assertTrue("a falha da pausa sobe", failure is IllegalStateException)
                assertFalse("nada foi gravado: o robô tem de continuar ligado, não pausado para sempre", messaging.paused)
                assertTrue(messaging.operationalEnabled)
                assertEquals("nada foi gravado: a memória do robô não pode ser zerada", 0, resets())
            }
        } finally { messaging.clearLocalData() }
    }

    @Test fun `erase whose pause fails halfway gives the running robot back and keeps its memory`() = runBlocking {
        val messaging = flakyMessaging()
        try {
            val pause = MaintenancePause(messaging)
            withMaintenanceResets { resets ->
                var erased = false
                val failure = runCatching {
                    eraseAllLocalData(
                        pauseBeforeWrite = pause::pause,
                        undoPauseOnFailure = pause::undo,
                        erase = { erased = true; RestoreCompletion.COMPLETE },
                        clearPreferences = { messaging.clearLocalData() },
                    )
                }.exceptionOrNull()
                assertTrue("a falha da pausa sobe", failure is IllegalStateException)
                assertFalse("a pausa falhou antes de apagar: nada pode ser apagado", erased)
                assertFalse("o robô tem de continuar ligado, não pausado para sempre", messaging.paused)
                assertTrue(messaging.operationalEnabled)
                assertEquals("nada foi apagado: a memória do robô não pode ser zerada", 0, resets())
            }
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pause that fails halfway keeps the hourly limit pause that comes back by itself`() = runBlocking {
        val messaging = flakyMessaging()
        try {
            messaging.pauseForGlobalHourlyLimit()
            assertTrue(messaging.pausedOnlyForHourlyLimit())
            val failure = runCatching { messaging.pauseForMaintenance() }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue("a pausa da hora, que volta sozinha, segue como estava", messaging.pausedOnlyForHourlyLimit())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pause that fails halfway keeps a pause the owner had already asked for`() = runBlocking {
        val messaging = flakyMessaging()
        try {
            messaging.paused = true
            val failure = runCatching { messaging.pauseForMaintenance() }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue("a dona já tinha pausado: continua pausado", messaging.paused)
            assertFalse(messaging.pausedOnlyForHourlyLimit())
        } finally { messaging.clearLocalData() }
    }

    // --- Corrida entre parada de segurança / 3a falha e manutenção antes do commit ---

    @Test fun `pauseForSafety during maintenance of a running robot marks safety stop and prevents undo from resuming`() = runBlocking {
        val messaging = freshMessaging()
        try {
            val undo = messaging.pauseForMaintenance()
            assertTrue(messaging.pauseForSafety())
            assertTrue(messaging.stoppedForSafety())

            undo()

            assertTrue("undo não pode religar o robô após parada de segurança", messaging.paused)
            assertTrue(messaging.stoppedForSafety())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pauseForSafety during maintenance of an hourly pause marks safety stop and prevents undo from restoring silent pause`() = runBlocking {
        val messaging = freshMessaging()
        try {
            messaging.pauseForGlobalHourlyLimit()
            val undo = messaging.pauseForMaintenance()
            assertTrue(messaging.pauseForSafety())
            assertTrue(messaging.stoppedForSafety())

            undo()

            assertTrue(messaging.paused)
            assertFalse("undo não pode restaurar pausa da hora após parada de segurança", messaging.pausedOnlyForHourlyLimit())
            assertTrue(messaging.stoppedForSafety())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pauseForSafety during maintenance of a failure pause keeps safety stop and failure pause marked`() = runBlocking {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            repeat(3) { messaging.recordOperationalResult(SendResult.Failed("erro-$it")) }
            val undo = messaging.pauseForMaintenance()

            assertFalse(messaging.pauseForSafety())
            assertTrue(messaging.stoppedForSafety())
            assertTrue(prefs.getBoolean("op_failure_paused", false))
            assertEquals(3, prefs.getInt("op_failures", 0))

            undo()
            assertTrue(messaging.paused)
            assertTrue(messaging.stoppedForSafety())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `third failure arriving during maintenance of a running robot signals alert and blocks undo`() = runBlocking {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            repeat(2) { messaging.recordOperationalResult(SendResult.Failed("erro-$it")) }
            val undo = messaging.pauseForMaintenance()

            messaging.recordOperationalResult(SendResult.Failed("erro-3"))

            assertEquals(AlertSignal.Failures, messaging.takeAlertSignal())
            assertTrue(messaging.stoppedForSafety())
            assertTrue(prefs.getBoolean("op_failure_paused", false))
            assertEquals(3, prefs.getInt("op_failures", 0))

            undo()

            assertTrue("undo não pode religar o robô após a 3ª falha", messaging.paused)
            assertTrue(messaging.stoppedForSafety())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `second failure arriving during maintenance of a running robot survives undo`() = runBlocking {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            messaging.recordOperationalResult(SendResult.Failed("erro-1"))
            val undo = messaging.pauseForMaintenance()

            messaging.recordOperationalResult(SendResult.Failed("erro-2"))
            undo()

            assertFalse(messaging.paused)
            assertEquals(2, prefs.getInt("op_failures", 0))
            assertFalse(prefs.getBoolean("op_failure_paused", false))
        } finally { messaging.clearLocalData() }
    }

    @Test fun `failure arriving during maintenance of an owner-paused robot does not count failures or alert`() = runBlocking {
        val messaging = freshMessaging(paused = true)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            prefs.edit().putInt("op_failures", 2).commit()
            val undo = messaging.pauseForMaintenance()

            messaging.recordOperationalResult(SendResult.Failed("erro-tardio"))

            assertNull(messaging.takeAlertSignal())
            assertFalse(messaging.stoppedForSafety())
            assertFalse(prefs.getBoolean("op_failure_paused", false))

            undo()
            assertTrue(messaging.paused)
            assertFalse(messaging.stoppedForSafety())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `restore records after_commit phase before clearPreferences and leaves before_commit when failing before commit`() = withDatabase { db ->
        seed(db)
        val bytes = backupBytes(db)
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            var phaseAtFail: String? = null
            runCatching {
                restoreBackupFromUri(
                    context = context,
                    db = db,
                    uri = uri,
                    openInputStream = { _, _ -> ByteArrayInputStream(bytes) },
                    restoreValidated = { validated ->
                        LocalDataTransfer(db, context = context).restoreValidated(
                            validated,
                            beforeTransactionCommit = {
                                phaseAtFail = prefs.getString("op_maintenance_phase", null)
                                throw IllegalStateException("antes do commit")
                            },
                        )
                    },
                )
            }
            assertEquals("before_commit", phaseAtFail)

            var phaseAtClear: String? = null
            val completion = restoreBackupFromUri(
                context = context,
                db = db,
                uri = uri,
                openInputStream = { _, _ -> ByteArrayInputStream(bytes) },
                clearPreferences = {
                    phaseAtClear = prefs.getString("op_maintenance_phase", null)
                    messaging.clearLocalData()
                },
            )
            assertEquals(RestoreCompletion.COMPLETE, completion)
            assertEquals("after_commit", phaseAtClear)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `erase records after_commit phase before clearPreferences`() = withDatabase { db ->
        seed(db)
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            val pause = MaintenancePause(messaging)
            var phaseAtClear: String? = null
            val completion = eraseAllLocalData(
                pauseBeforeWrite = pause::pause,
                undoPauseOnFailure = pause::undo,
                erase = { LocalDataTransfer(db).erase(context) },
                clearPreferences = {
                    phaseAtClear = prefs.getString("op_maintenance_phase", null)
                    messaging.clearLocalData()
                },
            )
            assertEquals(RestoreCompletion.COMPLETE, completion)
            assertEquals("after_commit", phaseAtClear)
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pauseForSafety during maintenance after commit leaves maintenance keys intact and returns false`() {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            messaging.pauseForMaintenance()
            prefs.edit().putString("op_maintenance_phase", "after_commit").commit()

            assertFalse(messaging.pauseForSafety())
            assertTrue(prefs.getBoolean("op_maintenance_pause", false))
            assertEquals("after_commit", prefs.getString("op_maintenance_phase", null))
            assertTrue(prefs.contains("op_maintenance_snapshot"))
            assertFalse(messaging.stoppedForSafety())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `recordOperationalResult during maintenance after commit leaves maintenance keys intact`() {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            repeat(2) { messaging.recordOperationalResult(SendResult.Failed("erro-$it")) }
            messaging.pauseForMaintenance()
            prefs.edit().putString("op_maintenance_phase", "after_commit").commit()

            messaging.recordOperationalResult(SendResult.Failed("erro-3"))

            assertTrue(prefs.getBoolean("op_maintenance_pause", false))
            assertEquals("after_commit", prefs.getString("op_maintenance_phase", null))
            assertTrue(prefs.contains("op_maintenance_snapshot"))
            assertNull(messaging.takeAlertSignal())
            assertFalse(prefs.getBoolean("op_failure_paused", false))
            assertEquals(0, prefs.getInt("op_failures", 0))
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pauseForSafety during legacy maintenance pause without snapshot marks safety stop and returns operational`() {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            prefs.edit()
                .putBoolean("paused", true)
                .putBoolean("op_maintenance_pause", true)
                .remove("op_maintenance_snapshot")
                .remove("op_maintenance_phase")
                .commit()

            assertTrue(messaging.pauseForSafety())
            assertTrue(messaging.paused)
            assertTrue(messaging.stoppedForSafety())
            assertFalse(prefs.getBoolean("op_maintenance_pause", false))

            // Quando operationalEnabled é falso, não sinaliza parada nem retorna true.
            messaging.operationalEnabled = false
            prefs.edit()
                .putBoolean("paused", true)
                .putBoolean("op_maintenance_pause", true)
                .remove("op_maintenance_snapshot")
                .remove("op_maintenance_phase")
                .commit()

            assertFalse(messaging.pauseForSafety())
            assertFalse(messaging.stoppedForSafety())
            assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pauseForSafety during maintenance pause with corrupted snapshot marks safety stop and returns operational`() {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            prefs.edit()
                .putBoolean("paused", true)
                .putBoolean("op_maintenance_pause", true)
                .putString("op_maintenance_snapshot", "{invalido")
                .putString("op_maintenance_phase", "before_commit")
                .commit()

            assertTrue(messaging.pauseForSafety())
            assertTrue(messaging.paused)
            assertTrue(messaging.stoppedForSafety())
            assertFalse(prefs.getBoolean("op_maintenance_pause", false))
            assertFalse(prefs.contains("op_maintenance_snapshot"))
            assertFalse(prefs.contains("op_maintenance_phase"))
        } finally { messaging.clearLocalData() }
    }

    @Test fun `recordOperationalResult during maintenance pause without snapshot leaves maintenance keys untouched`() {
        val messaging = freshMessaging()
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        try {
            prefs.edit()
                .putBoolean("paused", true)
                .putBoolean("op_maintenance_pause", true)
                .putInt("op_failures", 2)
                .remove("op_maintenance_snapshot")
                .remove("op_maintenance_phase")
                .commit()

            messaging.recordOperationalResult(SendResult.Failed("erro-tardio"))

            assertTrue(prefs.getBoolean("op_maintenance_pause", false))
            assertEquals(2, prefs.getInt("op_failures", 0))
            assertFalse(prefs.getBoolean("op_failure_paused", false))
            assertNull(messaging.takeAlertSignal())
        } finally { messaging.clearLocalData() }
    }

    @Test fun `pauseForMaintenance commit failure is atomic and never clears failure pause or leaves robot paused`() {
        val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        var blockAllCommits = false
        val failingPrefs = object : SharedPreferences by realPrefs {
            override fun edit(): SharedPreferences.Editor {
                val realEditor = realPrefs.edit()
                return object : SharedPreferences.Editor {
                    override fun putString(key: String?, value: String?) = apply { realEditor.putString(key, value) }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { realEditor.putStringSet(key, values) }
                    override fun putInt(key: String?, value: Int) = apply { realEditor.putInt(key, value) }
                    override fun putLong(key: String?, value: Long) = apply { realEditor.putLong(key, value) }
                    override fun putFloat(key: String?, value: Float) = apply { realEditor.putFloat(key, value) }
                    override fun putBoolean(key: String?, value: Boolean) = apply { realEditor.putBoolean(key, value) }
                    override fun remove(key: String?) = apply { realEditor.remove(key) }
                    override fun clear() = apply { realEditor.clear() }
                    override fun commit(): Boolean = if (blockAllCommits) false else realEditor.commit()
                    override fun apply() { if (!blockAllCommits) realEditor.apply() }
                }
            }
        }
        val messaging = MessagingSettings(safetyPrefsContext { failingPrefs })
        messaging.clearLocalData()
        try {
            messaging.operationalEnabled = true
            messaging.paused = false
            repeat(3) { messaging.recordOperationalResult(SendResult.Failed("erro-$it")) }
            assertTrue(realPrefs.getBoolean("op_failure_paused", false))
            assertEquals(3, realPrefs.getInt("op_failures", 0))

            blockAllCommits = true
            val failureFromPaused = runCatching { messaging.pauseForMaintenance() }.exceptionOrNull()
            assertTrue(failureFromPaused is IllegalStateException)
            assertTrue("sem rollback, op_failure_paused nunca pode ter sido apagado", realPrefs.getBoolean("op_failure_paused", false))
            assertEquals("sem rollback, op_failures nunca pode ter sido zerado", 3, realPrefs.getInt("op_failures", 0))
            assertFalse(realPrefs.getBoolean("op_maintenance_pause", false))

            blockAllCommits = false
            messaging.paused = false
            assertFalse(messaging.paused)
            blockAllCommits = true
            val failureFromRunning = runCatching { messaging.pauseForMaintenance() }.exceptionOrNull()
            assertTrue(failureFromRunning is IllegalStateException)
            assertFalse("sem rollback, paused=true nunca pode ter sido gravado", realPrefs.getBoolean("paused", true))
            assertFalse(realPrefs.getBoolean("op_maintenance_pause", false))
        } finally {
            blockAllCommits = false
            messaging.clearLocalData()
        }
    }
}
