package com.barberflow.app.data

import android.content.Context
import android.content.Intent
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.ConversationStatusCounts
import com.barberflow.app.messaging.FileDispatcherCacheStore
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.PAUSE_AUTO_RESUME_MS
import com.barberflow.app.messaging.STATUS_COUNTS_CACHE_MAX_TTL_MS
import com.barberflow.app.messaging.conversationStatusCounts
import com.barberflow.app.messaging.evaluateStatusAttentionRows
import com.barberflow.app.messaging.readConversationStatusCounts
import com.barberflow.app.messaging.stopRobotExtras
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Testes da CTE `robotStatusAttentionRows`, cache reativo de `RobotStatus`, throttle de podas em
 * `ConversationBindings.observe` e limpeza de `FileDispatcherCacheStore` em `stopRobotExtras`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DaoAttentionCteAndStatus0582Test {
    private val dayMs = 86_400_000L
    private val baseNow = 100L * dayMs

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
        KeepAlive.enabled = { false }
        KeepAlive.starter = { _: Context, _: Intent -> }
    }

    @After
    fun tearDown() {
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        KeepAlive.resetPendingForTest()
        db.close()
    }

    private fun waId(index: Int): String = "wa:" + index.toString(16).padStart(64, '0')

    private fun queryPlanDetails(sqlite: SupportSQLiteDatabase, sql: String): String {
        val lines = mutableListOf<String>()
        sqlite.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailIdx = cursor.getColumnIndexOrThrow("detail")
            while (cursor.moveToNext()) {
                lines.add(cursor.getString(detailIdx))
            }
        }
        return lines.joinToString("\n")
    }

    private fun binding(
        id: String,
        clientId: String? = "c-$id",
        paused: Boolean = false,
        blocked: Boolean = false,
        invalidStreak: Int = 0,
        pausedAt: Long = 0L,
    ) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = "Label-$id",
        clientId = clientId,
        paused = paused,
        lastSeenAt = baseNow,
        blocked = blocked,
        invalidStreak = invalidStreak,
        pausedAt = pausedAt,
    )

    private fun session(
        id: String,
        step: String,
        clientId: String = "c-$id",
        updatedAt: Long = baseNow,
    ) = ConversationSessionEntity(
        conversationId = id,
        clientId = clientId,
        step = step,
        service = null,
        professional = null,
        date = null,
        time = null,
        paused = false,
        updatedAt = updatedAt,
        bookingKey = "bk-$id",
    )

    private fun insertRawBinding(
        sqlite: SupportSQLiteDatabase,
        id: String,
        clientId: String,
        rawPaused: Int = 0,
        rawBlocked: Int = 0,
        invalidStreak: Int = 0,
        pausedAt: Long = 0L,
    ) {
        sqlite.execSQL(
            "INSERT INTO messaging_bindings " +
                "(conversationId, displayLabel, clientId, paused, lastSeenAt, automationSince, lastProcessedAt, blocked, invalidStreak, pausedAt) " +
                "VALUES ('$id', 'Raw-$id', '$clientId', $rawPaused, $baseNow, 0, 0, $rawBlocked, $invalidStreak, $pausedAt)",
        )
    }

    private fun attentionCteQuerySql(loopBreakerLimit: Int): String =
        "WITH dup_clients AS (" +
            "SELECT clientId FROM messaging_bindings " +
            "WHERE clientId IS NOT NULL AND +blocked = 0 " +
            "GROUP BY clientId HAVING COUNT(*) > 1" +
            "), " +
            "matched_ids AS (" +
            "SELECT conversationId FROM messaging_bindings " +
            "WHERE blocked = 0 AND (paused != 0 OR invalidStreak >= $loopBreakerLimit) " +
            "UNION " +
            "SELECT b.conversationId FROM conversation_sessions s " +
            "CROSS JOIN messaging_bindings b " +
            "WHERE s.step = 'HUMAN' AND b.conversationId = s.conversationId AND b.blocked = 0 " +
            "UNION " +
            "SELECT b.conversationId FROM dup_clients d " +
            "CROSS JOIN messaging_bindings b " +
            "WHERE b.clientId = d.clientId AND b.blocked = 0" +
            ") " +
            "SELECT b.blocked AS blocked, b.clientId AS clientId, b.paused AS paused, b.invalidStreak AS invalidStreak, " +
            "b.pausedAt AS pausedAt, s.step AS sessionStep, 1 AS rowCount " +
            "FROM matched_ids m " +
            "INNER JOIN messaging_bindings b ON b.conversationId = m.conversationId " +
            "LEFT JOIN conversation_sessions s ON s.conversationId = b.conversationId AND s.step = 'HUMAN' " +
            "UNION ALL " +
            "SELECT 1 AS blocked, CAST(NULL AS TEXT) AS clientId, 0 AS paused, 0 AS invalidStreak, " +
            "0 AS pausedAt, CAST(NULL AS TEXT) AS sessionStep, " +
            "(SELECT COUNT(*) FROM messaging_bindings WHERE blocked < 0) + " +
            "(SELECT COUNT(*) FROM messaging_bindings WHERE blocked > 0) AS rowCount"

    @Test(timeout = 30_000)
    fun `robotStatusAttentionRows CTE plan avoids correlated subquery and uses expected indices`() = runBlocking {
        val writable = db.openHelper.writableDatabase
        db.withTransaction {
            val dao = db.dao()
            for (i in 0 until 200) {
                val id = waId(i)
                dao.saveMessagingBinding(binding(id, clientId = "c-ok-$i"))
                dao.saveConversation(session(id, step = "COMPLETE", clientId = "c-ok-$i"))
            }
            for (i in 200 until 210) {
                dao.saveMessagingBinding(binding(waId(i), clientId = "c-blk-$i", blocked = true))
            }
            dao.saveMessagingBinding(binding("wa:human", clientId = "c-human"))
            dao.saveConversation(session("wa:human", step = "HUMAN", clientId = "c-human"))
            dao.saveMessagingBinding(binding("wa:dup-1", clientId = "c-dup"))
            dao.saveMessagingBinding(binding("wa:dup-2", clientId = "c-dup"))
        }

        val sql = attentionCteQuerySql(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        val plans = mutableListOf(queryPlanDetails(writable, sql))
        writable.execSQL("ANALYZE")
        plans.add(queryPlanDetails(writable, sql))

        val seekLt = Regex(
            """SEARCH (?:TABLE )?messaging_bindings USING COVERING INDEX """ +
                """index_messaging_bindings_blocked_lastSeenAt \(blocked<(?:0|\?)\)""",
        )
        val seekGt = Regex(
            """SEARCH (?:TABLE )?messaging_bindings USING COVERING INDEX """ +
                """index_messaging_bindings_blocked_lastSeenAt \(blocked>(?:0|\?)\)""",
        )
        for (plan in plans) {
            assertFalse("CTE nao deve usar CORRELATED SCALAR SUBQUERY: $plan", plan.contains("CORRELATED SCALAR SUBQUERY"))
            assertFalse("dup_clients nao deve criar TEMP B-TREE FOR GROUP BY: $plan", plan.contains("USE TEMP B-TREE FOR GROUP BY"))
            assertFalse("Join de dup_clients nao deve criar AUTOMATIC COVERING INDEX: $plan", plan.contains("AUTOMATIC COVERING INDEX"))
            assertTrue("Ramo HUMAN deve usar index_conversation_sessions_step: $plan", plan.contains("index_conversation_sessions_step"))
            assertTrue(
                "Ramo de duplicados deve usar index_messaging_bindings_clientId_blocked: $plan",
                plan.contains("index_messaging_bindings_clientId_blocked"),
            )
            assertTrue("Ramo de bloqueados deve manter seek blocked < 0: $plan", seekLt.containsMatchIn(plan))
            assertTrue("Ramo de bloqueados deve manter seek blocked > 0: $plan", seekGt.containsMatchIn(plan))
            assertTrue(
                "Projecao final deve usar chave primaria de conversation_sessions: $plan",
                plan.contains("sqlite_autoindex_conversation_sessions_1"),
            )
        }
    }

    @Test(timeout = 30_000)
    fun `robotStatusAttentionRows deduplicates multi-branch matches and handles empty or only-blocked tables`() = runBlocking {
        val writable = db.openHelper.writableDatabase
        val dao = db.dao()

        val emptyRows = db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        assertEquals(1, emptyRows.size)
        assertTrue(emptyRows.single().blocked)
        assertNull(emptyRows.single().clientId)
        assertEquals(0, emptyRows.single().rowCount)

        insertRawBinding(writable, "wa:b-neg5", "c-dup-blk", rawPaused = 1, rawBlocked = -5, invalidStreak = 5, pausedAt = baseNow)
        insertRawBinding(writable, "wa:b-2", "c-dup-blk", rawPaused = 0, rawBlocked = 2, invalidStreak = 0, pausedAt = 0L)
        insertRawBinding(writable, "wa:b-999", "c-b999", rawPaused = 1, rawBlocked = 999, invalidStreak = 9, pausedAt = baseNow)
        dao.saveConversation(session("wa:b-neg5", step = "HUMAN", clientId = "c-dup-blk"))

        val onlyBlocked = db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        assertEquals(1, onlyBlocked.size)
        assertEquals(3, onlyBlocked.single().rowCount)

        db.withTransaction {
            dao.saveMessagingBinding(binding("wa:all-1", clientId = "c-multi", paused = true, invalidStreak = 5, pausedAt = baseNow))
            dao.saveConversation(session("wa:all-1", step = "HUMAN", clientId = "c-multi"))
            dao.saveConversation(session("wa:all-2", step = "HUMAN", clientId = "c-multi"))
        }
        insertRawBinding(writable, "wa:all-2", "c-multi", rawPaused = -1, rawBlocked = 0, invalidStreak = 3, pausedAt = baseNow)

        val rows = db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        assertEquals(2, rows.count { !it.blocked })
        assertEquals(3, rows.single { it.blocked }.rowCount)
        val allBindings = dao.messagingBindings().first()
        val allSessions = dao.conversations().first()
        assertEquals(conversationStatusCounts(allBindings, allSessions, baseNow), evaluateStatusAttentionRows(rows, baseNow).counts)
    }

    @Test(timeout = 30_000)
    fun `robotStatusAttentionRows matches conversationStatusCounts across boundaries and overflow-safe pausedAt`() = runBlocking {
        val writable = db.openHelper.writableDatabase
        val dao = db.dao()
        db.withTransaction {
            dao.saveMessagingBinding(binding("wa:paused-1", clientId = "c-p1", paused = true, pausedAt = baseNow))
            dao.saveMessagingBinding(binding("wa:paused-max", clientId = "c-pmax", paused = true, pausedAt = Long.MAX_VALUE))
            dao.saveMessagingBinding(binding("wa:paused-neg", clientId = "c-pneg", paused = true, pausedAt = -10L))
            dao.saveMessagingBinding(binding("wa:streak-2", clientId = "c-s2", invalidStreak = 2))
            dao.saveMessagingBinding(binding("wa:streak-3", clientId = "c-s3", invalidStreak = 3))
            dao.saveMessagingBinding(binding("wa:human", clientId = "c-h"))
            dao.saveConversation(session("wa:human", step = "HUMAN", clientId = "c-h"))
            dao.saveConversation(session("wa:human-orphan", step = "HUMAN", clientId = "c-orphan"))
            dao.saveMessagingBinding(binding("wa:dup-a", clientId = "c-dup"))
            dao.saveMessagingBinding(binding("wa:dup-b", clientId = "c-dup"))
            dao.saveMessagingBinding(binding("wa:null-a", clientId = null))
            dao.saveMessagingBinding(binding("wa:null-b", clientId = null))
            dao.saveMessagingBinding(binding("wa:share-active", clientId = "c-share"))
        }
        insertRawBinding(writable, "wa:share-blk", "c-share", rawBlocked = 2)
        insertRawBinding(writable, "wa:blk-neg", "c-blk-neg", rawBlocked = -1)

        val rows = db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        assertEquals(2, rows.single { it.blocked }.rowCount)
        val allBindings = dao.messagingBindings().first()
        val allSessions = dao.conversations().first()
        for (now in listOf(baseNow, baseNow + PAUSE_AUTO_RESUME_MS - 1L, baseNow + PAUSE_AUTO_RESUME_MS)) {
            assertEquals(
                "Divergencia em now=$now",
                conversationStatusCounts(allBindings, allSessions, now),
                evaluateStatusAttentionRows(rows, now).counts,
            )
        }
    }

    @Test(timeout = 30_000)
    fun `readConversationStatusCounts caches hits invalidates on DAO writes window expiry and TTL`() = runBlocking {
        val dao = db.dao()
        dao.saveMessagingBinding(binding("wa:p1", clientId = "c1", paused = true, pausedAt = baseNow))
        val fetches = AtomicInteger(0)
        val fetcher: suspend () -> List<RobotStatusAttentionRow> = {
            fetches.incrementAndGet()
            db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
        }

        // 1a leitura popula o cache.
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), readConversationStatusCounts(db, baseNow, 1_000L, fetcher))
        assertEquals(1, fetches.get())

        // Dentro da janela e do TTL: hit sem nova consulta.
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), readConversationStatusCounts(db, baseNow + 10_000L, 2_000L, fetcher))
        assertEquals(1, fetches.get())

        // Cruzar o vencimento da pausa invalida mesmo dentro do TTL.
        assertEquals(
            ConversationStatusCounts(needsYou = 0, blocked = 0),
            readConversationStatusCounts(db, baseNow + PAUSE_AUTO_RESUME_MS, 2_500L, fetcher),
        )
        assertEquals(2, fetches.get())

        // TTL monotonico expirado forca nova consulta (autocura de execSQL cru).
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO messaging_bindings " +
                "(conversationId, displayLabel, clientId, paused, lastSeenAt, automationSince, lastProcessedAt, blocked, invalidStreak, pausedAt) " +
                "VALUES ('wa:raw-blk', 'Raw', 'c-raw', 0, $baseNow, 0, 0, 1, 0, 0)",
        )
        assertEquals(
            ConversationStatusCounts(needsYou = 0, blocked = 1),
            readConversationStatusCounts(db, baseNow + PAUSE_AUTO_RESUME_MS, 2_500L + STATUS_COUNTS_CACHE_MAX_TTL_MS, fetcher),
        )
        assertEquals(3, fetches.get())

        // Recuo do relogio monotonico tambem invalida.
        assertEquals(
            ConversationStatusCounts(needsYou = 0, blocked = 1),
            readConversationStatusCounts(db, baseNow + PAUSE_AUTO_RESUME_MS, 100L, fetcher),
        )
        assertEquals(4, fetches.get())

        // Mudanca via DAO notifica InvalidationTracker e invalida na proxima leitura.
        awaitInvalidation(db, arrayOf("messaging_bindings")) {
            dao.saveMessagingBinding(binding("wa:h1", clientId = "c-h1", paused = true, pausedAt = baseNow + PAUSE_AUTO_RESUME_MS))
        }
        assertEquals(
            ConversationStatusCounts(needsYou = 1, blocked = 1),
            readConversationStatusCounts(db, baseNow + PAUSE_AUTO_RESUME_MS, 200L, fetcher),
        )
        assertEquals(5, fetches.get())
    }

    private suspend fun awaitInvalidation(
        database: AppDatabase,
        tables: Array<String>,
        write: suspend () -> Unit,
    ) {
        val notified = CountDownLatch(1)
        val observer = object : InvalidationTracker.Observer(tables) {
            override fun onInvalidated(tables: Set<String>) {
                notified.countDown()
            }
        }
        database.invalidationTracker.addObserver(observer)
        try {
            write()
            assertTrue("InvalidationTracker deve notificar alteracao", notified.await(5, TimeUnit.SECONDS))
        } finally {
            database.invalidationTracker.removeObserver(observer)
        }
    }

    @Test(timeout = 30_000)
    fun `ConversationBindings observe throttles heavy prunes to 1h and retries on clock rollback`() = runBlocking {
        val dao = db.dao()
        val bindings = ConversationBindings(db)
        val t0 = 1_800_000_000_000L
        val oldEventAt = t0 - 31L * dayMs
        val oldAuditAt = t0 - 91L * dayMs
        val chat = waId(1)

        // 1a chamada poda imediatamente (preservando dano_recuperado: e mantendo 1.000 auditorias mais recentes).
        dao.insertEvent(InboundEventEntity("msg:1", oldEventAt))
        dao.insertEvent(InboundEventEntity("${BancoDanificado.PREFIXO_SENTINELA_RECUPERACAO}1", oldEventAt))
        dao.insertAuditEvent(AuditEventEntity("au-1", "BOOKED", null, oldAuditAt - 1_000L))
        db.withTransaction {
            val writable = db.openHelper.writableDatabase
            for (i in 2..1_001) {
                writable.execSQL(
                    "INSERT INTO local_audit_events (id, kind, appointmentId, occurredAt) VALUES ('au-$i', 'BOOKED', NULL, $oldAuditAt)",
                )
            }
        }
        bindings.observe(chat, "Cliente", t0)
        assertNull(dao.inboundEventAt("msg:1"))
        assertNotNull(dao.inboundEventAt("${BancoDanificado.PREFIXO_SENTINELA_RECUPERACAO}1"))
        val auditIdsAfterPrune = db.openHelper.readableDatabase.query("SELECT COUNT(*), SUM(CASE WHEN id = 'au-1' THEN 1 ELSE 0 END) FROM local_audit_events").use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0) to cursor.getInt(1)
        }
        assertEquals("Auditoria deve manter 1.000 linhas e podar au-1", 1_000 to 0, auditIdsAfterPrune)

        // Dentro de 1 h: NAO roda poda pesada de novo.
        dao.insertEvent(InboundEventEntity("msg:2", oldEventAt))
        bindings.observe(chat, "Cliente", t0 + ConversationBindings.PRUNE_INTERVAL_MS - 1L)
        assertNotNull("Dentro do throttle de 1 h nao deve podar", dao.inboundEventAt("msg:2"))

        // Ao completar 1 h: roda poda de novo.
        bindings.observe(chat, "Cliente", t0 + ConversationBindings.PRUNE_INTERVAL_MS)
        assertNull("Apos 1 h deve voltar a podar", dao.inboundEventAt("msg:2"))

        // Recuo de relogio (now < last): roda poda novamente.
        dao.insertEvent(InboundEventEntity("msg:3", oldEventAt))
        bindings.observe(chat, "Cliente", t0)
        assertNull("Recuo de relogio deve podar imediatamente", dao.inboundEventAt("msg:3"))
    }

    @Test(timeout = 30_000)
    fun `stopRobotExtras clears FileDispatcherCacheStore files and increments clear epoch`() {
        val cacheFile = File(context.noBackupFilesDir, FileDispatcherCacheStore.FILE_NAME)
        val tmpFile = File(cacheFile.path + ".tmp")
        cacheFile.parentFile?.mkdirs()
        cacheFile.writeText("""{"v":1}""")
        tmpFile.writeText("""{"tmp":true}""")
        val store = FileDispatcherCacheStore.forContext(context)
        val epochBefore = store.currentClearEpoch()

        assertTrue(stopRobotExtras(context))

        assertFalse("dispatcher_cache.v1 deve ser removido ao parar extras", cacheFile.exists())
        assertFalse("dispatcher_cache.v1.tmp deve ser removido ao parar extras", tmpFile.exists())
        assertTrue("clearEpoch deve avancar", store.currentClearEpoch() > epochBefore)
        // Idempotente mesmo sem arquivo em disco.
        assertTrue(stopRobotExtras(context))
    }
}
