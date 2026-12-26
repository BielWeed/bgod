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

    private val existingIndices = listOf(
        ExpectedIndex("appointments", "index_appointments_professionalId", listOf("professionalId")),
        ExpectedIndex("appointments", "index_appointments_clientId", listOf("clientId")),
        ExpectedIndex("outbox", "index_outbox_deduplicationKey", listOf("deduplicationKey"), unique = true),
        ExpectedIndex("time_blocks", "index_time_blocks_professionalId", listOf("professionalId")),
    )

    private fun createV14Database(
        context: Context,
        name: String,
        seed: (SupportSQLiteDatabase) -> Unit,
    ) {
        context.deleteDatabase(name)
        val path = "schemas/com.barberflow.app.data.AppDatabase/14.json"
        val schema = JSONObject(listOf(File(path), File("android-app/$path")).first { it.isFile }.readText())
            .getJSONObject("database")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(14) {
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

    private fun assertUsesIndex(sqlite: SupportSQLiteDatabase, sql: String, expectedIndex: String) {
        val plan = queryPlan(sqlite, sql)
        assertFalse("esperava uso de indice em vez de SCAN para [$sql]: $plan", plan.contains("SCAN "))
        assertTrue(
            "esperava $expectedIndex no plano de [$sql]: $plan",
            plan.contains("USING INDEX $expectedIndex") || plan.contains("USING COVERING INDEX $expectedIndex"),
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
            .addMigrations(AppDatabase.MIGRATION_14_15)
            .build()
        try {
            val sqlite = db.openHelper.readableDatabase
            assertEquals(15, sqlite.version)

            assertIndicesPresent(sqlite, existingIndices + newIndices)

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

            assertUsesIndex(
                sqlite,
                "SELECT * FROM appointments WHERE professionalId='p1' AND status='CONFIRMED' AND startsAtEpochMs>1000 ORDER BY startsAtEpochMs",
                "index_appointments_professionalId_status_startsAtEpochMs",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM appointments WHERE clientId='c1' AND status='CONFIRMED' AND startsAtEpochMs>=1000 ORDER BY startsAtEpochMs",
                "index_appointments_clientId_status_startsAtEpochMs",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM appointments WHERE status='CONFIRMED' AND startsAtEpochMs<2000 AND endsAtEpochMs>1000 ORDER BY startsAtEpochMs",
                "index_appointments_status_endsAtEpochMs",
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
            assertUsesIndex(
                sqlite,
                "SELECT COUNT(*) FROM time_blocks WHERE professionalId='p1' AND startsAtEpochMs<2000 AND endsAtEpochMs>1000",
                "index_time_blocks_professionalId_endsAtEpochMs",
            )
            assertUsesIndex(
                sqlite,
                "SELECT * FROM time_blocks WHERE startsAtEpochMs<2000 AND endsAtEpochMs>1000 ORDER BY startsAtEpochMs",
                "index_time_blocks_endsAtEpochMs",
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
            .addMigrations(AppDatabase.MIGRATION_14_15)
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            assertEquals(15, writable.version)
            AppDatabase.MIGRATION_14_15.migrate(writable)
            assertEquals(15, writable.version)
            assertIndicesPresent(writable, existingIndices + newIndices)
            for (table in listOf("appointments", "outbox", "messaging_bindings", "conversation_sessions", "time_blocks")) {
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
