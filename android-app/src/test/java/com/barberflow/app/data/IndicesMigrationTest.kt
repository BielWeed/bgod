package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class IndicesMigrationTest {
    private data class ExpectedIndex(
        val table: String,
        val name: String,
        val columns: List<String>,
        val unique: Boolean = false,
    )

    private val newIndices = listOf(
        ExpectedIndex("appointments", "index_appointments_professionalId_status_startsAtEpochMs", listOf("professionalId", "status", "startsAtEpochMs")),
        ExpectedIndex("appointments", "index_appointments_clientId_status_startsAtEpochMs", listOf("clientId", "status", "startsAtEpochMs")),
        ExpectedIndex("appointments", "index_appointments_status_endsAtEpochMs", listOf("status", "endsAtEpochMs")),
        ExpectedIndex("outbox", "index_outbox_conversationId_state", listOf("conversationId", "state")),
        ExpectedIndex("outbox", "index_outbox_state", listOf("state")),
        ExpectedIndex("messaging_bindings", "index_messaging_bindings_clientId_blocked", listOf("clientId", "blocked")),
        ExpectedIndex("messaging_bindings", "index_messaging_bindings_blocked_lastSeenAt", listOf("blocked", "lastSeenAt")),
        ExpectedIndex("conversation_sessions", "index_conversation_sessions_clientId", listOf("clientId")),
        ExpectedIndex("time_blocks", "index_time_blocks_professionalId_endsAtEpochMs", listOf("professionalId", "endsAtEpochMs")),
        ExpectedIndex("time_blocks", "index_time_blocks_endsAtEpochMs", listOf("endsAtEpochMs")),
    )

    private val v16NewIndices = listOf(
        ExpectedIndex("appointments", "index_appointments_professionalId_status_endsAtEpochMs", listOf("professionalId", "status", "endsAtEpochMs")),
        ExpectedIndex("clients", "index_clients_source", listOf("source")),
    )

    private val existingIndices = listOf(
        ExpectedIndex("appointments", "index_appointments_professionalId", listOf("professionalId")),
        ExpectedIndex("appointments", "index_appointments_clientId", listOf("clientId")),
        ExpectedIndex("outbox", "index_outbox_deduplicationKey", listOf("deduplicationKey"), unique = true),
        ExpectedIndex("time_blocks", "index_time_blocks_professionalId", listOf("professionalId")),
    )

    private fun createSchemaDatabase(
        version: Int,
        context: Context,
        name: String,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) {
        context.deleteDatabase(name)
        val path = "schemas/com.barberflow.app.data.AppDatabase/$version.json"
        val schema = JSONObject(listOf(File(path), File("android-app/$path")).first { it.isFile }.readText())
            .getJSONObject("database")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(version) {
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

    private fun createV14Database(
        context: Context,
        name: String,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) = createSchemaDatabase(14, context, name, seed)

    private fun createV15Database(
        context: Context,
        name: String,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) = createSchemaDatabase(15, context, name, seed)

    private fun assertIndicesPresent(sqlite: SupportSQLiteDatabase, expected: List<ExpectedIndex>) {
        val uniqueByTableAndName = mutableMapOf<Pair<String, String>, Boolean>()
        val tables = expected.map { it.table }.distinct()
        for (table in tables) {
            sqlite.query("PRAGMA index_list('$table')").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                val uniqueCol = cursor.getColumnIndexOrThrow("unique")
                while (cursor.moveToNext()) {
                    uniqueByTableAndName[table to cursor.getString(nameCol)] = cursor.getInt(uniqueCol) == 1
                }
            }
        }
        for (index in expected) {
            val masterRow = sqlite.query(
                "SELECT tbl_name, sql FROM sqlite_master WHERE type = 'index' AND name = ?",
                arrayOf<Any?>(index.name),
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null
            }
            assertNotNull("index ausente em sqlite_master: ${index.name}", masterRow)
            assertEquals("tabela incorreta para ${index.name}", index.table, masterRow!!.first)
            assertNotNull("sql ausente em sqlite_master para ${index.name}", masterRow.second)
            assertEquals(
                "uniqueness incorreta para ${index.name}",
                index.unique,
                uniqueByTableAndName[index.table to index.name],
            )
            val cols = mutableListOf<Pair<Int, String>>()
            sqlite.query("PRAGMA index_info('${index.name}')").use { cursor ->
                val seqCol = cursor.getColumnIndexOrThrow("seqno")
                val nameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    cols += cursor.getInt(seqCol) to cursor.getString(nameCol)
                }
            }
            assertEquals(
                "colunas ou ordem incorretas para ${index.name}",
                index.columns,
                cols.sortedBy { it.first }.map { it.second },
            )
        }
    }

    private fun queryPlan(sqlite: SupportSQLiteDatabase, sql: String): String =
        sqlite.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailCol = cursor.getColumnIndexOrThrow("detail")
            val lines = mutableListOf<String>()
            while (cursor.moveToNext()) lines += cursor.getString(detailCol)
            lines.joinToString("\n")
        }

    private fun assertUsesIndex(sqlite: SupportSQLiteDatabase, sql: String, expectedIndex: String) =
        assertUsesAnyIndex(sqlite, sql, expectedIndex)

    private fun assertUsesAnyIndex(sqlite: SupportSQLiteDatabase, sql: String, vararg expectedIndices: String) {
        val plan = queryPlan(sqlite, sql)
        assertFalse("esperava uso de indice em vez de SCAN para [$sql]: $plan", plan.contains("SCAN "))
        assertTrue(
            "esperava um de ${expectedIndices.toList()} no plano de [$sql]: $plan",
            expectedIndices.any { plan.contains("USING INDEX $it") || plan.contains("USING COVERING INDEX $it") },
        )
    }

    @Test
    fun `v14 migration creates all ten additive indices preserves rows and uses indices in query plans`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "indices-migration-15.db"
        val chatA = "wa:" + "1".repeat(64)
        val chatB = "wa:" + "2".repeat(64)
        val chatNull = "wa:" + "3".repeat(64)
        val chatBlocked = "wa:" + "4".repeat(64)
        val startFuture = 1_800_000_000_000L
        val endFuture = startFuture + 1_800_000L
        val startPast = 1_700_000_000_000L
        val endPast = startPast + 1_800_000L

        createV14Database(context, name) { db ->
            db.execSQL("INSERT INTO clients VALUES ('c1','Maria','11900000001',NULL,1)")
            db.execSQL("INSERT INTO clients VALUES ('c2','Carlos','11900000002',NULL,1)")
            db.execSQL("INSERT INTO professionals VALUES ('p1','Rafael',1)")
            db.execSQL("INSERT INTO professionals VALUES ('p2','Lucas',1)")
            db.execSQL("INSERT INTO services VALUES ('s1','Corte',30,3500,1)")

            db.execSQL(
                "INSERT INTO appointments(id,clientId,professionalId,serviceId,startsAtEpochMs,endsAtEpochMs,status,priceCents) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf("a-future", "c1", "p1", "s1", startFuture, endFuture, "CONFIRMED", 3500L),
            )
            db.execSQL(
                "INSERT INTO appointments(id,clientId,professionalId,serviceId,startsAtEpochMs,endsAtEpochMs,status,priceCents) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf("a-cancel", "c2", "p2", "s1", startPast, endPast, "CANCELLED", 4000L),
            )

            db.execSQL(
                "INSERT INTO outbox(id,conversationId,body,deduplicationKey,state,attempts,nextAttemptAt) VALUES (?,?,?,?,?,?,?)",
                arrayOf("o-pending", chatA, "Oi", "reply:1", "PENDING", 0, 0L),
            )
            db.execSQL(
                "INSERT INTO outbox(id,conversationId,body,deduplicationKey,state,attempts,nextAttemptAt) VALUES (?,?,?,?,?,?,?)",
                arrayOf("o-sent", chatB, "Confirmado", "confirm:1", "SENT", 1, 0L),
            )

            db.execSQL(
                "INSERT INTO messaging_bindings(conversationId,displayLabel,clientId,paused,lastSeenAt,automationSince,lastProcessedAt,blocked,invalidStreak,pausedAt) VALUES (?,?,?,?,?,?,?,?,?,?)",
                arrayOf(chatA, "Maria", "c1", 0, 1000L, 500L, 900L, 0, 0, 0L),
            )
            db.execSQL(
                "INSERT INTO messaging_bindings(conversationId,displayLabel,clientId,paused,lastSeenAt,automationSince,lastProcessedAt,blocked,invalidStreak,pausedAt) VALUES (?,?,?,?,?,?,?,?,?,?)",
                arrayOf(chatNull, "Desconhecido", null, 1, 2000L, 0L, 0L, 0, 1, 1500L),
            )
            db.execSQL(
                "INSERT INTO messaging_bindings(conversationId,displayLabel,clientId,paused,lastSeenAt,automationSince,lastProcessedAt,blocked,invalidStreak,pausedAt) VALUES (?,?,?,?,?,?,?,?,?,?)",
                arrayOf(chatBlocked, "Bloqueado", "c2", 1, 0L, 0L, 0L, 1, 0, 0L),
            )

            db.execSQL(
                "INSERT INTO conversation_sessions(conversationId,clientId,step,service,professional,date,time,paused,updatedAt,bookingKey,mode,targetAppointmentId) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf(chatA, "c1", "REVIEW", "s1", "p1", "2027-01-10", "10:00", 0, 1000L, "bk-1", "BOOK", null),
            )
            db.execSQL(
                "INSERT INTO conversation_sessions(conversationId,clientId,step,service,professional,date,time,paused,updatedAt,bookingKey,mode,targetAppointmentId) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf(chatB, "c2", "HUMAN", null, null, null, null, 1, 2000L, "bk-2", "RESCHEDULE", "a-cancel"),
            )

            db.execSQL(
                "INSERT INTO time_blocks(id,professionalId,startsAtEpochMs,endsAtEpochMs,reason) VALUES (?,?,?,?,?)",
                arrayOf("tb-1", "p1", startFuture, endFuture, "Almoco"),
            )
            db.execSQL(
                "INSERT INTO time_blocks(id,professionalId,startsAtEpochMs,endsAtEpochMs,reason) VALUES (?,?,?,?,?)",
                arrayOf("tb-2", "p2", startPast, endPast, "Folga"),
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17)
            .build()
        try {
            val sqlite = db.openHelper.readableDatabase
            assertEquals(17, sqlite.version)

            assertIndicesPresent(sqlite, existingIndices + newIndices + v16NewIndices)

            assertEquals(
                AppointmentEntity("a-future", "c1", "p1", "s1", startFuture, endFuture, "CONFIRMED", priceCents = 3500L),
                db.dao().appointment("a-future"),
            )
            assertEquals(
                AppointmentEntity("a-cancel", "c2", "p2", "s1", startPast, endPast, "CANCELLED", priceCents = 4000L),
                db.dao().appointment("a-cancel"),
            )
            assertEquals(OutboxEntity("o-pending", chatA, "Oi", "reply:1", "PENDING", 0, 0L), db.dao().outboxMessage("o-pending"))
            assertEquals(OutboxEntity("o-sent", chatB, "Confirmado", "confirm:1", "SENT", 1, 0L), db.dao().outboxMessage("o-sent"))
            assertEquals("c1", db.dao().messagingBinding(chatA)?.clientId)
            assertNull(db.dao().messagingBinding(chatNull)?.clientId)
            assertEquals(1500L, db.dao().messagingBinding(chatNull)?.pausedAt)
            assertTrue(requireNotNull(db.dao().messagingBinding(chatBlocked)).blocked)
            assertEquals("bk-1", db.dao().conversation(chatA)?.bookingKey)
            assertEquals("a-cancel", db.dao().conversation(chatB)?.targetAppointmentId)
            assertEquals(2, db.dao().allTimeBlocks().size)

            assertUsesAnyIndex(
                sqlite,
                "SELECT * FROM appointments WHERE professionalId='p1' AND status='CONFIRMED' AND startsAtEpochMs>1000 ORDER BY startsAtEpochMs",
                "index_appointments_professionalId_status_startsAtEpochMs",
                "index_appointments_professionalId_status_startsAtEpochMs_endsAtEpochMs",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM appointments WHERE clientId='c1' AND status='CONFIRMED' AND startsAtEpochMs>=1000 ORDER BY startsAtEpochMs",
                "index_appointments_clientId_status_startsAtEpochMs",
            )
            assertUsesAnyIndex(
                sqlite,
                "SELECT * FROM appointments WHERE status='CONFIRMED' AND startsAtEpochMs<2000 AND endsAtEpochMs>1000 ORDER BY startsAtEpochMs",
                "index_appointments_status_endsAtEpochMs",
                "index_appointments_status_startsAtEpochMs_endsAtEpochMs",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM outbox WHERE conversationId='$chatA' AND state='PENDING' ORDER BY rowid LIMIT 100",
                "index_outbox_conversationId_state",
            )
            assertUsesIndex(
                sqlite,
                "UPDATE outbox SET state='CANCELLED' WHERE state='PENDING'",
                "index_outbox_state",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM messaging_bindings WHERE clientId='c1' AND blocked=0",
                "index_messaging_bindings_clientId_blocked",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM messaging_bindings WHERE blocked=1 AND lastSeenAt=0 ORDER BY conversationId",
                "index_messaging_bindings_blocked_lastSeenAt",
            )
            assertUsesIndex(
                sqlite,
                "SELECT COUNT(*) FROM conversation_sessions WHERE clientId='c1'",
                "index_conversation_sessions_clientId",
            )
            assertUsesAnyIndex(
                sqlite,
                "SELECT COUNT(*) FROM time_blocks WHERE professionalId='p1' AND startsAtEpochMs<2000 AND endsAtEpochMs>1000",
                "index_time_blocks_professionalId_endsAtEpochMs",
                "index_time_blocks_professionalId_startsAtEpochMs_endsAtEpochMs",
            )
            assertUsesAnyIndex(
                sqlite,
                "SELECT * FROM time_blocks WHERE startsAtEpochMs<2000 AND endsAtEpochMs>1000 ORDER BY startsAtEpochMs",
                "index_time_blocks_endsAtEpochMs",
                "index_time_blocks_startsAtEpochMs_endsAtEpochMs",
            )
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun `v14 migration is idempotent and handles empty tables without errors`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "indices-migration-15-empty.db"
        createV14Database(context, name) { }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17)
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            assertEquals(17, writable.version)
            AppDatabase.MIGRATION_14_15.migrate(writable)
            AppDatabase.MIGRATION_15_16.migrate(writable)
            AppDatabase.MIGRATION_16_17.migrate(writable)
            assertEquals(17, writable.version)
            assertIndicesPresent(writable, existingIndices + newIndices + v16NewIndices)
            for (table in listOf("appointments", "outbox", "messaging_bindings", "conversation_sessions", "time_blocks", "clients")) {
                writable.query("SELECT COUNT(*) FROM $table").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun `v15 migration creates additive indices preserves rows uses indices and keeps clientsFromContacts parity`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "indices-migration-16.db"
        val startOverlap = 1_800_000_000_000L
        val endOverlap = startOverlap + 1_800_000L
        val startOther = 1_700_000_000_000L
        val endOther = startOther + 1_800_000L

        val edgeClients: List<Triple<String, String, String?>> = listOf(
            Triple("c-null", "Ana", null),
            Triple("c-empty", "Ana", ""),
            Triple("c-space", "Ana", " "),
            Triple("c-exact", "Bia", "contatos"),
            Triple("c-exact-space", "Bia", "contatos "),
            Triple("c-exact-x", "Bia", "contatosX"),
            Triple("c-upper", "Bia", "Contatos"),
            Triple("c-upper-all", "Bia", "CONTATOS"),
            Triple("c-short", "Bia", "contato"),
            Triple("c-newline", "Bia", "contatos\n"),
            Triple("c-8290", "Carlos", "contatos\u2062"),
            Triple("c-8290-a", "Carlos", "contatos\u2062a"),
            Triple("c-8291", "Carlos", "contatos\u2063"),
            Triple("c-8291-a", "Carlos", "contatos\u2063a"),
            Triple("c-8291-nick", "Diego", "contatos\u2063Diego Costa\u2063Dieguinho"),
            Triple("c-8291-dup-b", "Empate", "contatos\u2063B"),
            Triple("c-8291-dup-a", "Empate", "contatos\u2063A"),
            Triple("c-8291-8291", "Eva", "contatos\u2063\u2063"),
            Triple("c-8291-8292", "Eva", "contatos\u2063\u2064"),
            Triple("c-8291-emoji", "Fabio", "contatos\u2063\uD83D\uDE00\uD83D\uDC88"),
            Triple("c-8291-accents", "Gabi", "contatos\u2063Jo\u00E3o \u00C9rico \u00E7\u00E3\u00F5"),
            Triple("c-8291-comb", "Hugo", "contatos\u2063e\u0301"),
            Triple("c-8292", "Iris", "contatos\u2064"),
            Triple("c-8292-a", "Iris", "contatos\u2064a"),
            Triple("c-8293", "Joao", "contatos\u2065"),
            Triple("c-lead-8291", "Lia", "\u2063contatos\u2063a"),
            Triple("c-whatsapp", "Marcos", "whatsapp"),
            Triple("c-upper-8291", "Nina", "Contatos\u2063a"),
        )

        createV15Database(context, name) { db ->
            db.execSQL("INSERT INTO professionals VALUES ('p1','Rafael',1)")
            db.execSQL("INSERT INTO professionals VALUES ('p2','Lucas',1)")
            db.execSQL("INSERT INTO services VALUES ('s1','Corte',30,3500,1)")
            for ((idx, row) in edgeClients.withIndex()) {
                db.execSQL(
                    "INSERT INTO clients(id,name,phone,source,nameConfirmed) VALUES (?,?,?,?,?)",
                    arrayOf<Any?>(row.first, row.second, "1190000%04d".format(idx), row.third, 1),
                )
            }
            db.execSQL(
                "INSERT INTO appointments(id,clientId,professionalId,serviceId,startsAtEpochMs,endsAtEpochMs,status,priceCents) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf("a-overlap", "c-exact", "p1", "s1", startOverlap, endOverlap, "CONFIRMED", 3500L),
            )
            db.execSQL(
                "INSERT INTO appointments(id,clientId,professionalId,serviceId,startsAtEpochMs,endsAtEpochMs,status,priceCents) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf("a-cancel", "c-null", "p1", "s1", startOverlap, endOverlap, "CANCELLED", 3500L),
            )
            db.execSQL(
                "INSERT INTO appointments(id,clientId,professionalId,serviceId,startsAtEpochMs,endsAtEpochMs,status,priceCents) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf("a-other-prof", "c-8291-a", "p2", "s1", startOther, endOther, "CONFIRMED", 4000L),
            )
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17)
            .build()
        try {
            val sqlite = db.openHelper.writableDatabase
            assertEquals(17, sqlite.version)

            assertIndicesPresent(sqlite, existingIndices + newIndices + v16NewIndices)
            assertIndicesPresent(
                sqlite,
                listOf(
                    ExpectedIndex("reminders", "index_reminders_appointmentId", listOf("appointmentId")),
                    ExpectedIndex("reminders", "index_reminders_requestKey", listOf("requestKey"), unique = true),
                ),
            )

            assertEquals(
                AppointmentEntity("a-overlap", "c-exact", "p1", "s1", startOverlap, endOverlap, "CONFIRMED", priceCents = 3500L),
                db.dao().appointment("a-overlap"),
            )
            assertEquals(
                AppointmentEntity("a-other-prof", "c-8291-a", "p2", "s1", startOther, endOther, "CONFIRMED", priceCents = 4000L),
                db.dao().appointment("a-other-prof"),
            )
            assertEquals(1, db.dao().overlapCount("p1", startOverlap + 1, endOverlap - 1))
            assertEquals(0, db.dao().conflicting("p1", startOverlap + 1, endOverlap - 1, "a-overlap"))
            assertEquals(1, db.dao().conflicting("p1", startOverlap + 1, endOverlap - 1, "a-cancel"))

            val oldQuery = "SELECT * FROM clients WHERE source = 'contatos' OR substr(source, 1, 9) = 'contatos' || char(8291) ORDER BY name, id"
            val newQuery = "SELECT * FROM clients WHERE source = 'contatos' OR (source >= 'contatos' || char(8291) AND source < 'contatos' || char(8292)) ORDER BY name, id"

            val expectedIds = mutableListOf<String>()
            sqlite.query(oldQuery).use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow("id")
                while (cursor.moveToNext()) expectedIds += cursor.getString(idCol)
            }
            val actualClients = db.clientesDao().clientsFromContacts()
            assertEquals(expectedIds, actualClients.map { it.id })
            assertEquals(
                listOf(
                    "c-exact",
                    "c-8291",
                    "c-8291-a",
                    "c-8291-nick",
                    "c-8291-dup-a",
                    "c-8291-dup-b",
                    "c-8291-8291",
                    "c-8291-8292",
                    "c-8291-emoji",
                    "c-8291-accents",
                    "c-8291-comb",
                ),
                actualClients.map { it.id },
            )
            for (row in edgeClients) {
                assertEquals(row.third, db.dao().client(row.first)?.source)
            }

            assertUsesAnyIndex(
                sqlite,
                "SELECT COUNT(*) FROM appointments WHERE professionalId='p1' AND status='CONFIRMED' AND startsAtEpochMs < 2000 AND endsAtEpochMs > 1000",
                "index_appointments_professionalId_status_endsAtEpochMs",
                "index_appointments_professionalId_status_startsAtEpochMs_endsAtEpochMs",
            )
            assertUsesAnyIndex(
                sqlite,
                "SELECT COUNT(*) FROM appointments WHERE id != 'a-overlap' AND professionalId='p1' AND status='CONFIRMED' AND startsAtEpochMs<2000 AND endsAtEpochMs>1000",
                "index_appointments_professionalId_status_endsAtEpochMs",
                "index_appointments_professionalId_status_startsAtEpochMs_endsAtEpochMs",
            )
            assertUsesIndex(sqlite, newQuery, "index_clients_source")

            // Paridade também para valores não-TEXT gravados diretamente fora do Room.
            sqlite.execSQL("INSERT INTO clients(id,name,phone,source,nameConfirmed) VALUES ('c-int','ZInt','1',12345,1)")
            sqlite.execSQL("INSERT INTO clients(id,name,phone,source,nameConfirmed) VALUES ('c-real','ZReal','2',3.14,1)")
            sqlite.execSQL("INSERT INTO clients(id,name,phone,source,nameConfirmed) VALUES ('c-blob','ZBlob','3',X'636F6E7461746F73E281A3616263',1)")
            sqlite.execSQL("INSERT INTO clients(id,name,phone,source,nameConfirmed) VALUES ('c-blob-exact','ZBlobExact','4',X'636F6E7461746F73',1)")
            val oldIdsWithNonText = mutableListOf<String>()
            sqlite.query(oldQuery).use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow("id")
                while (cursor.moveToNext()) oldIdsWithNonText += cursor.getString(idCol)
            }
            val newIdsWithNonText = mutableListOf<String>()
            sqlite.query(newQuery).use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow("id")
                while (cursor.moveToNext()) newIdsWithNonText += cursor.getString(idCol)
            }
            assertEquals(oldIdsWithNonText, newIdsWithNonText)
            assertEquals(expectedIds, newIdsWithNonText)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun `v15 migration is idempotent and handles empty tables without errors`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "indices-migration-16-empty.db"
        createV15Database(context, name) { }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_15_16, AppDatabase.MIGRATION_16_17)
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            assertEquals(17, writable.version)
            AppDatabase.MIGRATION_15_16.migrate(writable)
            AppDatabase.MIGRATION_16_17.migrate(writable)
            assertEquals(17, writable.version)
            assertIndicesPresent(writable, existingIndices + newIndices + v16NewIndices)
            for (table in listOf("appointments", "clients")) {
                writable.query("SELECT COUNT(*) FROM $table").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
