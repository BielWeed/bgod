package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.diagnostics.DiagnosticOutboxCounts
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Testes da migracao aditiva `16 -> 17`: 13 indices `unique = false`, preservacao integral de tabelas,
 * colunas, indices existentes e linhas, idempotencia, consultas novas do `BarberDao` e podas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class IndexMigration16To17Test {
    private data class IndexSpec(
        val name: String,
        val unique: Boolean,
        val columns: List<String>,
    )

    private val newIndicesByTable: Map<String, List<IndexSpec>> = mapOf(
        "appointments" to listOf(
            IndexSpec("index_appointments_startsAtEpochMs", false, listOf("startsAtEpochMs")),
            IndexSpec("index_appointments_status_startsAtEpochMs_endsAtEpochMs", false, listOf("status", "startsAtEpochMs", "endsAtEpochMs")),
            IndexSpec(
                "index_appointments_professionalId_status_startsAtEpochMs_endsAtEpochMs",
                false,
                listOf("professionalId", "status", "startsAtEpochMs", "endsAtEpochMs"),
            ),
        ),
        "reminders" to listOf(
            IndexSpec("index_reminders_dueAtEpochMs", false, listOf("dueAtEpochMs")),
            IndexSpec("index_reminders_appointmentId_status", false, listOf("appointmentId", "status")),
        ),
        "inbound_events" to listOf(
            IndexSpec("index_inbound_events_receivedAt", false, listOf("receivedAt")),
        ),
        "outbox" to listOf(
            IndexSpec("index_outbox_conversationId", false, listOf("conversationId")),
        ),
        "messaging_bindings" to listOf(
            IndexSpec("index_messaging_bindings_lastSeenAt", false, listOf("lastSeenAt")),
        ),
        "clients" to listOf(
            IndexSpec("index_clients_name", false, listOf("name")),
        ),
        "time_blocks" to listOf(
            IndexSpec("index_time_blocks_startsAtEpochMs_endsAtEpochMs", false, listOf("startsAtEpochMs", "endsAtEpochMs")),
            IndexSpec(
                "index_time_blocks_professionalId_startsAtEpochMs_endsAtEpochMs",
                false,
                listOf("professionalId", "startsAtEpochMs", "endsAtEpochMs"),
            ),
        ),
        "conversation_sessions" to listOf(
            IndexSpec("index_conversation_sessions_updatedAt", false, listOf("updatedAt")),
            IndexSpec("index_conversation_sessions_step", false, listOf("step")),
        ),
    )

    private val preservedIndicesByTable: Map<String, List<IndexSpec>> = mapOf(
        "appointments" to listOf(
            IndexSpec("index_appointments_professionalId", false, listOf("professionalId")),
            IndexSpec("index_appointments_clientId", false, listOf("clientId")),
            IndexSpec("index_appointments_professionalId_status_startsAtEpochMs", false, listOf("professionalId", "status", "startsAtEpochMs")),
            IndexSpec("index_appointments_professionalId_status_endsAtEpochMs", false, listOf("professionalId", "status", "endsAtEpochMs")),
            IndexSpec("index_appointments_clientId_status_startsAtEpochMs", false, listOf("clientId", "status", "startsAtEpochMs")),
            IndexSpec("index_appointments_status_endsAtEpochMs", false, listOf("status", "endsAtEpochMs")),
        ),
        "reminders" to listOf(
            IndexSpec("index_reminders_appointmentId", false, listOf("appointmentId")),
            IndexSpec("index_reminders_requestKey", true, listOf("requestKey")),
        ),
        "outbox" to listOf(
            IndexSpec("index_outbox_deduplicationKey", true, listOf("deduplicationKey")),
            IndexSpec("index_outbox_conversationId_state", false, listOf("conversationId", "state")),
            IndexSpec("index_outbox_state", false, listOf("state")),
        ),
        "messaging_bindings" to listOf(
            IndexSpec("index_messaging_bindings_clientId_blocked", false, listOf("clientId", "blocked")),
            IndexSpec("index_messaging_bindings_blocked_lastSeenAt", false, listOf("blocked", "lastSeenAt")),
        ),
        "clients" to listOf(
            IndexSpec("index_clients_source", false, listOf("source")),
        ),
        "time_blocks" to listOf(
            IndexSpec("index_time_blocks_professionalId", false, listOf("professionalId")),
            IndexSpec("index_time_blocks_professionalId_endsAtEpochMs", false, listOf("professionalId", "endsAtEpochMs")),
            IndexSpec("index_time_blocks_endsAtEpochMs", false, listOf("endsAtEpochMs")),
        ),
        "conversation_sessions" to listOf(
            IndexSpec("index_conversation_sessions_clientId", false, listOf("clientId")),
        ),
    )

    private fun loadSchema16(): JSONObject {
        val path = "schemas/com.barberflow.app.data.AppDatabase/16.json"
        return JSONObject(listOf(File(path), File("android-app/$path")).first { it.isFile }.readText())
            .getJSONObject("database")
    }

    private fun createV16Database(
        context: Context,
        name: String,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) {
        context.deleteDatabase(name)
        val schema = loadSchema16()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(16) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val entities = schema.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.getJSONArray("indices")
                            for (j in 0 until indices.length()) {
                                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                            }
                        }
                        seed(db)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build(),
        )
        helper.writableDatabase
        helper.close()
    }

    private fun readTableIndices(db: SupportSQLiteDatabase, table: String): Map<String, IndexSpec> {
        val result = linkedMapOf<String, IndexSpec>()
        val meta = mutableListOf<Pair<String, Boolean>>()
        db.query("PRAGMA index_list('$table')").use { cursor ->
            val nameCol = cursor.getColumnIndexOrThrow("name")
            val uniqueCol = cursor.getColumnIndexOrThrow("unique")
            val originCol = cursor.getColumnIndex("origin")
            while (cursor.moveToNext()) {
                val origin = if (originCol >= 0) cursor.getString(originCol) else "c"
                if (origin == "pk") continue
                meta += cursor.getString(nameCol) to (cursor.getInt(uniqueCol) == 1)
            }
        }
        for ((indexName, isUnique) in meta) {
            val cols = mutableListOf<Pair<Int, String>>()
            db.query("PRAGMA index_info('$indexName')").use { cursor ->
                val seqCol = cursor.getColumnIndexOrThrow("seqno")
                val colNameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    cols += cursor.getInt(seqCol) to cursor.getString(colNameCol)
                }
            }
            result[indexName] = IndexSpec(indexName, isUnique, cols.sortedBy { it.first }.map { it.second })
        }
        return result
    }

    private fun readTablesAndColumns(db: SupportSQLiteDatabase): Map<String, List<String>> {
        val tables = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' AND name != 'android_metadata' " +
                "ORDER BY name",
        ).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }
        val columnsByTable = linkedMapOf<String, List<String>>()
        for (table in tables) {
            val cols = mutableListOf<String>()
            db.query("PRAGMA table_info('$table')").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) cols += cursor.getString(nameCol)
            }
            columnsByTable[table] = cols
        }
        return columnsByTable
    }

    private fun assertAllExpectedIndices(db: SupportSQLiteDatabase) {
        assertEquals(13, newIndicesByTable.values.sumOf { it.size })
        for (table in newIndicesByTable.keys) {
            val actual = readTableIndices(db, table)
            val expected = newIndicesByTable[table].orEmpty() + preservedIndicesByTable[table].orEmpty()
            assertEquals("Conjunto de indices inesperado em $table", expected.map { it.name }.toSet(), actual.keys)
            for (spec in expected) {
                assertEquals("Especificacao divergente em $table.${spec.name}", spec, actual[spec.name])
            }
        }
    }

    @Test(timeout = 30_000)
    fun `v16 migration creates exact 13 additive indices without changing tables columns or rows`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "index-migration-16-to-17.db"
        val chatA = "wa:" + "a".repeat(64)
        val chatB = "wa:" + "b".repeat(64)
        val start = 1_800_000_000_000L
        val end = start + 1_800_000L

        var schemaBefore: Map<String, List<String>> = emptyMap()
        createV16Database(context, name) { db ->
            schemaBefore = readTablesAndColumns(db)
            db.execSQL("INSERT INTO clients VALUES ('c1', 'Carlos', '34999990001', 'contatos', 1)")
            db.execSQL("INSERT INTO clients VALUES ('c2', 'Carlos', '34999990002', NULL, 1)")
            db.execSQL("INSERT INTO professionals VALUES ('p1', 'Rafael', 1)")
            db.execSQL("INSERT INTO services VALUES ('s1', 'Corte', 30, 3500, 1)")
            db.execSQL(
                "INSERT INTO appointments VALUES ('a1', 'c1', 'p1', 's1', ?, ?, 'CONFIRMED', 3500)",
                arrayOf(start, end),
            )
            db.execSQL(
                "INSERT INTO reminders VALUES ('r1', 'a1', ?, 'PENDING', 'rk-1', ?)",
                arrayOf(start - 3_600_000L, start),
            )
            db.execSQL("INSERT INTO inbound_events VALUES ('evt-1', ?)", arrayOf(1_000L))
            db.execSQL(
                "INSERT INTO outbox VALUES ('o1', ?, 'Ola', 'dedup-1', 'SENT', 1, 0)",
                arrayOf(chatA),
            )
            db.execSQL(
                "INSERT INTO messaging_bindings VALUES (?, 'Carlos', 'c1', 0, 1234, 0, 0, 0, 0, 0)",
                arrayOf(chatA),
            )
            db.execSQL(
                "INSERT INTO time_blocks VALUES ('tb1', 'p1', ?, ?, 'Almoco')",
                arrayOf(start, end),
            )
            db.execSQL(
                "INSERT INTO conversation_sessions VALUES (?, 'c1', 'HUMAN', NULL, NULL, NULL, NULL, 0, 5000, 'bk-1', 'BOOK', NULL)",
                arrayOf(chatB),
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_16_17)
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            assertEquals(17, writable.version)
            assertAllExpectedIndices(writable)
            assertEquals("Migracao 16->17 nao pode adicionar nem remover tabelas/colunas", schemaBefore, readTablesAndColumns(writable))
            assertEquals(AppointmentEntity("a1", "c1", "p1", "s1", start, end, "CONFIRMED", 3500L), db.dao().appointment("a1"))
            assertEquals("rk-1", db.dao().reminder("r1")?.requestKey)
            assertEquals(1_000L, db.dao().inboundEventAt("evt-1"))
            assertEquals("SENT", db.dao().outboxMessage("o1")?.state)
            assertEquals("c1", db.dao().messagingBinding(chatA)?.clientId)
            assertEquals("HUMAN", db.dao().conversation(chatB)?.step)
            assertEquals(1, db.dao().allTimeBlocks().size)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test(timeout = 30_000)
    fun `v16 migration is idempotent on empty and already-migrated databases`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "index-migration-16-to-17-empty.db"
        createV16Database(context, name) { }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_16_17)
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            assertEquals(17, writable.version)
            AppDatabase.MIGRATION_16_17.migrate(writable)
            AppDatabase.MIGRATION_16_17.migrate(writable)
            assertEquals(17, writable.version)
            assertAllExpectedIndices(writable)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test(timeout = 30_000)
    fun `pruneOldInboundEvents preserves all 7 owner marks and dano_recuperado sentinel`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).build()
        try {
            val dao = db.dao()
            val oldAt = 100L
            val cutoff = 5_000L
            val preservedPrefixes = listOf(
                "devolvida:",
                "separada:",
                "solta:",
                "varios:",
                "marcado:",
                "junto:",
                "outra:",
                BancoDanificado.PREFIXO_SENTINELA_RECUPERACAO,
            )
            for (prefix in preservedPrefixes) {
                dao.insertEvent(InboundEventEntity("${prefix}abc", oldAt))
                // Fronteira ';' fica fora do intervalo [prefix:, prefix;) e deve ser podada.
                val boundaryOut = prefix.dropLast(1) + ";abc"
                dao.insertEvent(InboundEventEntity(boundaryOut, oldAt))
            }
            dao.insertEvent(InboundEventEntity("msg:old", oldAt))
            dao.insertEvent(InboundEventEntity("msg:at-cutoff", cutoff))
            dao.insertEvent(InboundEventEntity("msg:new", cutoff + 1L))

            val removed = dao.pruneOldInboundEvents(cutoff)
            assertEquals(preservedPrefixes.size + 1, removed)
            for (prefix in preservedPrefixes) {
                assertNotNull("$prefix deve permanecer", dao.inboundEventAt("${prefix}abc"))
                val boundaryOut = prefix.dropLast(1) + ";abc"
                assertNull("$boundaryOut deve ser removido", dao.inboundEventAt(boundaryOut))
            }
            assertNull(dao.inboundEventAt("msg:old"))
            assertNotNull(dao.inboundEventAt("msg:at-cutoff"))
            assertNotNull(dao.inboundEventAt("msg:new"))
        } finally {
            db.close()
        }
    }

    @Test(timeout = 30_000)
    fun `pruneOldTerminalOutbox pruneOldNonHumanSessions and pruneOldAuditEvents preserve protected rows`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).build()
        try {
            val dao = db.dao()
            val chatHuman = "wa:" + "1".repeat(64)
            val chatComplete = "wa:" + "2".repeat(64)
            val chatPaused = "wa:" + "3".repeat(64)
            val chatAskName = "wa:" + "4".repeat(64)
            val chatService = "wa:" + "5".repeat(64)
            val chatStart = "wa:" + "6".repeat(64)
            val cutoff = 10_000L

            dao.saveConversation(ConversationSessionEntity(chatHuman, "c1", "HUMAN", null, null, null, null, false, 1L, "k1"))
            dao.saveConversation(ConversationSessionEntity(chatComplete, "c2", "COMPLETE", null, null, null, null, false, 1L, "k2"))
            dao.saveConversation(ConversationSessionEntity(chatPaused, "c3", "COMPLETE", null, null, null, null, true, 1L, "k3"))
            dao.saveConversation(ConversationSessionEntity(chatAskName, "c4", "ASK_NAME", null, null, null, null, false, 1L, "k4"))
            dao.saveConversation(ConversationSessionEntity(chatService, "c5", "SERVICE", null, null, null, null, false, 1L, "k5"))
            dao.saveConversation(ConversationSessionEntity(chatStart, "c6", "START", null, null, null, null, false, 1L, "k6"))

            // Linhas antigas protegidas em outbox.
            dao.enqueue(OutboxEntity("o-pending", chatComplete, "p", "d-pending", state = "PENDING"))
            dao.enqueue(OutboxEntity("o-uncertain", chatComplete, "u", "d-uncertain", state = "UNCERTAIN"))
            dao.enqueue(OutboxEntity("o-ack-failed", chatComplete, "f", "d-ack", state = "FAILED", nextAttemptAt = -1L))
            dao.enqueue(OutboxEntity("o-human-sent", chatHuman, "h", "d-human", state = "SENT"))
            dao.enqueue(OutboxEntity("o-ask-name-sent", chatAskName, "a", "d-ask", state = "SENT"))
            dao.enqueue(OutboxEntity("o-service-sent", chatService, "sv", "d-sv", state = "SENT"))
            dao.enqueue(OutboxEntity("o-paused-sent", chatPaused, "ps", "d-ps", state = "SENT"))
            // Linhas terminais antigas removiveis (sessões encerradas: COMPLETE e START não pausadas).
            dao.enqueue(OutboxEntity("o-old-sent", chatComplete, "s", "d-s", state = "SENT"))
            dao.enqueue(OutboxEntity("o-old-cancel", chatStart, "c", "d-c", state = "CANCELLED"))
            dao.enqueue(OutboxEntity("o-old-fail", chatComplete, "x", "d-x", state = "FAILED", nextAttemptAt = 0L))
            // Linhas recentes mantidas pelo keepRecent = 2.
            dao.enqueue(OutboxEntity("o-recent-1", chatComplete, "r1", "d-r1", state = "SENT"))
            dao.enqueue(OutboxEntity("o-recent-2", chatComplete, "r2", "d-r2", state = "SENT"))

            // Falha fechado para keepRecent < 0.
            assertEquals(0, dao.pruneOldTerminalOutbox(-1))
            assertEquals(3, dao.pruneOldTerminalOutbox(2))
            assertNotNull(dao.outboxMessage("o-pending"))
            assertNotNull(dao.outboxMessage("o-uncertain"))
            assertNotNull(dao.outboxMessage("o-ack-failed"))
            assertNotNull(dao.outboxMessage("o-human-sent"))
            assertNotNull(dao.outboxMessage("o-ask-name-sent"))
            assertNotNull(dao.outboxMessage("o-service-sent"))
            assertNotNull(dao.outboxMessage("o-paused-sent"))
            assertNotNull(dao.outboxMessage("o-recent-1"))
            assertNotNull(dao.outboxMessage("o-recent-2"))
            assertNull(dao.outboxMessage("o-old-sent"))
            assertNull(dao.outboxMessage("o-old-cancel"))
            assertNull(dao.outboxMessage("o-old-fail"))

            assertEquals(4, dao.pruneOldNonHumanSessions(cutoff))
            assertNotNull(dao.conversation(chatHuman))
            assertNotNull(dao.conversation(chatPaused))
            assertNull(dao.conversation(chatComplete))
            assertNull(dao.conversation(chatStart))
            assertNull(dao.conversation(chatAskName))
            assertNull(dao.conversation(chatService))

            dao.insertAuditEvent(AuditEventEntity("au-1", "BOOKED", null, 100L))
            dao.insertAuditEvent(AuditEventEntity("au-2", "BOOKED", null, 200L))
            dao.insertAuditEvent(AuditEventEntity("au-3", "BOOKED", null, 300L))
            dao.insertAuditEvent(AuditEventEntity("au-4", "BOOKED", null, 400L))
            assertEquals(0, dao.pruneOldAuditEvents(cutoff, -1))
            assertEquals(2, dao.pruneOldAuditEvents(cutoff, 2))
            assertEquals(listOf("au-4", "au-3"), dao.auditEvents().first().map { it.id })
        } finally {
            db.close()
        }
    }

    @Test(timeout = 30_000)
    fun `new BarberDao queries filter sort and aggregate accurately using v17 indices`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            AppDatabase::class.java,
        ).build()
        try {
            val dao = db.dao()
            dao.saveService(ServiceEntity("s1", "Corte", 30, 3500L))
            dao.saveProfessional(ProfessionalEntity("p1", "Rafael"))
            dao.saveClient(ClientEntity("c1", "Andre", "1"))
            dao.saveClient(ClientEntity("c2", "Bruno", "2"))
            dao.saveClient(ClientEntity("c3", "Carlos", "3"))

            val now = 1_000_000L
            dao.insertAppointment(AppointmentEntity("a-past", "c1", "p1", "s1", now - 100L, now + 500L, "CONFIRMED"))
            dao.insertAppointment(AppointmentEntity("a-at-now", "c1", "p1", "s1", now, now + 500L, "CONFIRMED"))
            dao.insertAppointment(AppointmentEntity("a-cancel", "c1", "p1", "s1", now + 100L, now + 500L, "CANCELLED"))
            dao.insertAppointment(AppointmentEntity("a-b", "c2", "p1", "s1", now + 200L, now + 600L, "CONFIRMED"))
            dao.insertAppointment(AppointmentEntity("a-a", "c1", "p1", "s1", now + 200L, now + 600L, "CONFIRMED"))

            assertEquals(listOf("a-a", "a-b"), dao.futureConfirmedAppointmentsStartingAfter(now).map { it.id })
            assertEquals(listOf("a-a"), dao.futureConfirmedAppointmentsStartingAfter(now, limit = 1).map { it.id })
            assertTrue(dao.futureConfirmedAppointmentsStartingAfter(now, limit = 0).isEmpty())
            assertTrue(dao.futureConfirmedAppointmentsStartingAfter(now, limit = -1).isEmpty())
            for (i in 0 until 105) {
                val id = "a-bulk-${i.toString().padStart(3, '0')}"
                dao.insertAppointment(
                    AppointmentEntity(id, "c1", "p1", "s1", now + 10_000L + i * 1_000L, now + 10_500L + i * 1_000L, "CONFIRMED"),
                )
            }
            val defaultLimited = dao.futureConfirmedAppointmentsStartingAfter(now)
            assertEquals(101, defaultLimited.size)
            assertEquals(listOf("a-a", "a-b", "a-bulk-000"), defaultLimited.take(3).map { it.id })
            assertEquals("a-bulk-098", defaultLimited.last().id)
            assertEquals(107, dao.futureConfirmedAppointmentsStartingAfter(now, limit = 200).size)
            assertEquals(setOf("a-past", "a-b"), dao.appointmentsByIds(listOf("a-past", "a-b", "missing")).map { it.id }.toSet())
            assertTrue(dao.appointmentsByIds(emptyList()).isEmpty())
            val manyAppointmentIds = (1..1_050).map { "miss-$it" } + listOf("a-past", "a-b", "a-past")
            assertEquals(setOf("a-past", "a-b"), dao.appointmentsByIds(manyAppointmentIds).map { it.id }.toSet())
            assertEquals(setOf("c1", "c3"), dao.clientsByIds(listOf("c1", "c3", "missing")).map { it.id }.toSet())
            assertTrue(dao.clientsByIds(emptyList()).isEmpty())
            val manyClientIds = (1..1_050).map { "miss-$it" } + listOf("c1", "c3", "c1")
            assertEquals(setOf("c1", "c3"), dao.clientsByIds(manyClientIds).map { it.id }.toSet())

            dao.saveConversation(ConversationSessionEntity("h-old", "c1", "HUMAN", null, null, null, null, false, 10L, "k1"))
            dao.saveConversation(ConversationSessionEntity("h-b", "c2", "HUMAN", null, null, null, null, false, 20L, "k2"))
            dao.saveConversation(ConversationSessionEntity("h-a", "c3", "HUMAN", null, null, null, null, false, 20L, "k3"))
            dao.saveConversation(ConversationSessionEntity("m-1", "c1", "MENU", null, null, null, null, false, 99L, "k4"))
            assertEquals(listOf("h-a", "h-b", "h-old"), dao.humanConversationsFlow().first().map { it.conversationId })

            assertEquals(DiagnosticOutboxCounts(0, 0, 0, 0, 0, 0), dao.outboxCountsFlow().first())
            dao.enqueue(OutboxEntity("o1", "h-a", "1", "d1", state = "PENDING"))
            dao.enqueue(OutboxEntity("o2", "h-a", "2", "d2", state = "SENT"))
            dao.enqueue(OutboxEntity("o3", "h-a", "3", "d3", state = "FAILED"))
            dao.enqueue(OutboxEntity("o4", "h-a", "4", "d4", state = "UNCERTAIN"))
            dao.enqueue(OutboxEntity("o5", "h-a", "5", "d5", state = "CANCELLED"))
            dao.enqueue(OutboxEntity("o6", "h-a", "6", "d6", state = "WEIRD"))
            assertEquals(DiagnosticOutboxCounts(1, 1, 1, 1, 1, 1), dao.outboxCountsFlow().first())

            val readable = db.openHelper.readableDatabase
            val humanPlan = explain(readable, "SELECT * FROM conversation_sessions WHERE step = 'HUMAN' ORDER BY updatedAt DESC,conversationId")
            assertTrue("Esperava index_conversation_sessions_step: $humanPlan", humanPlan.contains("index_conversation_sessions_step"))
            val futurePlan = explain(readable, "SELECT * FROM appointments WHERE status='CONFIRMED' AND startsAtEpochMs > 1000 ORDER BY startsAtEpochMs,id")
            assertTrue(
                "Esperava indice de startsAtEpochMs: $futurePlan",
                futurePlan.contains("index_appointments_status_startsAtEpochMs_endsAtEpochMs"),
            )
            val outboxPlan = explain(
                readable,
                "SELECT COALESCE(SUM(CASE WHEN state='PENDING' THEN 1 ELSE 0 END), 0) FROM outbox",
            )
            assertTrue("Esperava index_outbox_state: $outboxPlan", outboxPlan.contains("index_outbox_state"))
            val pruneInboundPlan = explain(readable, "DELETE FROM inbound_events WHERE receivedAt < 1000")
            assertTrue("Esperava index_inbound_events_receivedAt: $pruneInboundPlan", pruneInboundPlan.contains("index_inbound_events_receivedAt"))
        } finally {
            db.close()
        }
    }

    private fun explain(db: SupportSQLiteDatabase, sql: String): String {
        val lines = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailCol = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) lines += cursor.getString(detailCol)
        }
        return lines.joinToString("\n")
    }
}
