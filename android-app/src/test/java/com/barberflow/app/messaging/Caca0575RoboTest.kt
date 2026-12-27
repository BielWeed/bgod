package com.barberflow.app.messaging

import android.content.Context
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Caca 0575 (robo): regressao deterministica dos 4 bugs confirmados no robo do WhatsApp:
 * 1) Retry de bandeja consumindo `work.attempt` + defesa contra `PENDING` orfao no `OutboxDispatcher`.
 * 2) Perda silenciosa de mensagens nascidas na 2a queda quando uma 3a queda junta janelas de cegueira.
 * 3) Recuo do relogio (> 50 ms) durante backoff de 1 s / 5 s ou durante `replyPacing.beforeSend()`.
 * 4) `ConversationBindings.returnToRobot` serializado em `DataMaintenanceLock.withProcessingIfIdle`.
 */
class Caca0575RoboTest : BarberWaitingTestBase() {
    private val minute = 60_000L

    @Before fun clearWatchStateBefore() {
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun clearWatchStateAfter() {
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun watch(nowProvider: () -> Long = { t }) = RobotWatchState(context, now = nowProvider)

    private fun procFull(
        adapter: MessagingAdapter = gated,
        nowProvider: () -> Long = { t },
        pacing: ReplyPacing = ReplyPacing.None,
        snapshotCurrent: suspend () -> Boolean = { true },
        resetBackoffOnEmpty: Boolean = false,
        allowOutboxRetry: Boolean = true,
    ) = OperationalMessageProcessor(
        db = db,
        adapter = adapter,
        enabled = { !settings.paused },
        now = nowProvider,
        onDispatch = { expected = it },
        settings = settings,
        replyPacing = pacing,
        snapshotCurrent = snapshotCurrent,
        resetBackoffOnEmpty = resetBackoffOnEmpty,
        onOwnerNotice = { notice -> OwnerNoticeDelivery.deliver(context, db, notice) },
        blindWindow = { at -> watch(nowProvider).activeBlindWindow(at) },
        blindResumeAt = { at -> watch(nowProvider).activeBlindResumeAt(at) },
        blindSegments = { at -> watch(nowProvider).activeBlindSegments(at) },
        allowOutboxRetry = allowOutboxRetry,
    )

    private suspend fun goToReview() {
        for ((i, body) in listOf("oi", "1", "1", "1", "1", "1").withIndex()) {
            t += 1_000L
            proc().process(batch(event("pre-$i", body, t)))
        }
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
        fake.sent.clear()
    }

    // ---------- Bug 1: tray retries separados de work.attempt + defesa contra PENDING orfao ----------

    @Test(timeout = 30_000)
    fun `bug1 - tray retries use separate counter and keep full outbox retry budget`() = runBlocking {
        val fakeClock = AtomicLong(clock)
        val seen = CopyOnWriteArrayList<Triple<Int, Int, Boolean>>()
        val calls = AtomicInteger(0)
        val done = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { fakeClock.get() },
            processAttempt = { work ->
                seen += Triple(work.attempt, work.trayAttempt, work.backoffElapsed)
                when (calls.incrementAndGet()) {
                    1, 2 -> RetryDirective(fakeClock.get() + 10L, trayRetry = true)
                    3, 4 -> RetryDirective(fakeClock.get() + 10L)
                    else -> {
                        // A 3a diretiva de bandeja ja estaria acima de MAX_TRAY_RETRIES e nao pode reagendar.
                        done.complete(Unit)
                        RetryDirective(fakeClock.get() + 10L, trayRetry = true)
                    }
                }
            },
        )
        try {
            assertTrue(dispatcher.enqueue(batch(event("b1-tray", "oi", clock)), "k-b1-tray"))
            withTimeout(10_000) { done.await() }
            delay(80)
            assertEquals(
                listOf(
                    Triple(0, 0, false),
                    Triple(0, 1, false),
                    Triple(0, 2, false),
                    Triple(1, 2, true),
                    Triple(2, 2, true),
                ),
                seen.toList(),
            )
            assertEquals("nao reagenda alem de MAX_TRAY_RETRIES", 5, calls.get())
        } finally {
            dispatcher.stopAndJoin()
            scope.cancel()
        }
    }

    @Test(timeout = 30_000)
    fun `bug1 - two tray retries followed by outbox failures never strand confirmation in PENDING`() = runBlocking {
        goToReview()
        val tConfirm = t + 1_000L
        val confirmBatch = batch(event("b1-confirm", "1", tConfirm))
        val testClock = AtomicLong(tConfirm)
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                SendResult.Unavailable("Notificação indisponível")
        }
        val trayFaults = AtomicInteger(2)
        val seenAttempts = CopyOnWriteArrayList<Pair<Int, Int>>()
        val outboxAttemptsObserved = CopyOnWriteArrayList<Int>()
        val finished = CompletableDeferred<SendResult?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { testClock.get() },
            processAttempt = { work ->
                seenAttempts += work.attempt to work.trayAttempt
                if (trayFaults.getAndDecrement() > 0 && work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES) {
                    RetryDirective(testClock.get() + 10L, trayRetry = true)
                } else {
                    val processor = procFull(
                        adapter = unavailable,
                        nowProvider = { testClock.get() },
                        resetBackoffOnEmpty = work.attempt == 0 || work.backoffElapsed,
                        allowOutboxRetry = work.attempt < OperationalEventDispatcher.MAX_RETRIES,
                    )
                    val result = processor.process(work.batch, work.receivedAt, work.carriedOwnEvents)
                    outboxAttemptsObserved += db.dao().outboxMessage("reply:b1-confirm")?.attempts ?: -1
                    val directive = finalizeOperationalAttempt(
                        result = result,
                        work = work,
                        settings = settings,
                        canRetry = { true },
                        findPendingRetryAt = { findOperationalPendingRetryAt(db, work.batch, processor.lastCarriedOutboxId) },
                        futureSkewRetryAt = processor.futureSkewRetryAt,
                        onFutureSkewExhausted = { processor.recordFutureSkewSilence(work.batch) },
                    )
                    if (directive != null) {
                        testClock.set(directive.nextAttemptAt - 15L)
                    } else {
                        finished.complete(result)
                    }
                    directive
                }
            },
        )
        try {
            assertTrue(dispatcher.enqueue(confirmBatch, "k-b1-confirm"))
            val terminal = withTimeout(10_000) { finished.await() }
            assertTrue(terminal is SendResult.Unavailable)
            assertEquals(1, db.dao().appointments().first().count { it.status == "CONFIRMED" })
            assertEquals(
                listOf(0 to 0, 0 to 1, 0 to 2, 1 to 2, 2 to 2),
                seenAttempts.toList(),
            )
            assertEquals(listOf(1, 2, 3), outboxAttemptsObserved.toList())
            val finalRow = requireNotNull(db.dao().outboxMessage("reply:b1-confirm"))
            assertEquals("confirmacao nao pode ficar presa em PENDING", "FAILED", finalRow.state)
            assertEquals(3, finalRow.attempts)
            assertNull(findOperationalPendingRetryAt(db, confirmBatch))
            assertTrue(
                "dono precisa ser avisado quando confirmacao termina em FAILED",
                settings.isConfirmationWarningRecorded("reply:b1-confirm"),
            )
            assertEquals(
                listOf("A resposta para João Silva já foi gravada na agenda, mas não foi enviada. Confira a conversa no WhatsApp."),
                settings.dismissedConfirmationWarnings.map { it.message },
            )
        } finally {
            dispatcher.stopAndJoin()
            scope.cancel()
        }
    }

    @Test(timeout = 30_000)
    fun `bug1 defense in depth - allowOutboxRetry false finalizes confirmation as FAILED even with zero prior outbox attempts`() = runBlocking {
        goToReview()
        t += 1_000L
        val confirmBatch = batch(event("b1-def", "1", t))
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                SendResult.Unavailable("Notificação indisponível")
        }

        val result = procFull(
            adapter = unavailable,
            allowOutboxRetry = false,
        ).process(confirmBatch)

        assertTrue(result is SendResult.Unavailable)
        assertEquals(1, db.dao().appointments().first().count { it.status == "CONFIRMED" })
        val row = requireNotNull(db.dao().outboxMessage("reply:b1-def"))
        assertEquals("sem reagendamento permitido, outbox deve encerrar em FAILED e nunca PENDING orfao", "FAILED", row.state)
        assertEquals(1, row.attempts)
        assertNull(findOperationalPendingRetryAt(db, confirmBatch))
        assertTrue(settings.isConfirmationWarningRecorded("reply:b1-def"))
        assertEquals(1, settings.dismissedConfirmationWarnings.size)
    }

    // ---------- Bug 2: 3 quedas juntadas preservam segmentos reais e nao perdem M2 ----------

    @Test
    fun `bug2 - three merged blind outages answer message born in second outage and keep first outage working`() = runBlocking {
        val t0 = clock
        val state = watch()
        // 1a queda: t0 .. t0 + 10 min
        state.recordAlive(t0, force = true)
        val u1 = t0 + 10 * minute
        t = u1
        assertTrue(state.onListenerConnectedHeartbeat(at = u1))

        // Vivo 5 min; 2a queda: (t0 + 15 min) .. (t0 + 25 min)
        val a1 = t0 + 15 * minute
        t = a1
        state.recordAlive(a1, force = true)
        val u2 = t0 + 25 * minute
        t = u2
        assertTrue(state.onListenerConnectedHeartbeat(at = u2))

        // M2 nasceu na 2a queda (t0 + 17 min), enfileirada na reconexao u2 (ainda nao gravada em inbound_events).
        val m2 = event("b2-m2", "oi", time = t0 + 17 * minute)
        // M1 nasceu na 1a queda (t0 + 4 min), enfileirada em u1.
        val m1 = event("b2-m1", "oi", time = t0 + 4 * minute)

        // Vivo 1 min; 3a queda: (t0 + 26 min) .. (t0 + 28 min)
        val a2 = t0 + 26 * minute
        t = a2
        state.recordAlive(a2, force = true)
        val u3 = t0 + 28 * minute
        t = u3
        assertTrue(state.onListenerConnectedHeartbeat(at = u3))

        assertEquals(t0 to u3, watch().activeBlindWindow(u3))
        assertEquals(u1, watch().activeBlindResumeAt(u3))
        assertEquals(
            listOf(t0 to u1, a1 to u2, a2 to u3),
            watch().activeBlindSegments(u3),
        )

        // Idade de M2 em u3 e 11 min (> 5 min), firstSeen = u2 (< u3): so passa com segmentos reais.
        val resM2 = procFull().process(batch(m2), receivedAt = mapOf(m2.eventKey to u2))
        assertEquals("mensagem nascida na 2a queda nao pode ser descartada apos 3a queda", SendResult.Sent, resM2)
        assertEquals(1, sent().size)

        // M1 da 1a queda continua valida tambem.
        assertTrue(
            OperationalEventAge.bornInBlindWindow(
                timestamp = m1.timestamp,
                receivedAt = u1,
                now = u3,
                blindFrom = t0,
                blindUntil = u3,
                seenInDb = false,
                resumedAt = u1,
                blindSegments = watch().activeBlindSegments(u3),
            ),
        )
    }

    @Test
    fun `bug2 - messages refused live between outages remain rejected after third outage merge`() = runBlocking {
        val t0 = clock
        val state = watch()
        // 1a queda: t0 .. t0 + 5 min
        state.recordAlive(t0, force = true)
        val u1 = t0 + 5 * minute
        t = u1
        state.onListenerConnectedHeartbeat(at = u1)

        // Robo vivo entre 1a e 2a queda: mensagem nasceu em t0 + 8 min e chegou atrasada em t0 + 14 min (recusada).
        val live1 = event("b2-live1", "oi", time = t0 + 8 * minute)
        t = t0 + 14 * minute
        assertNull(procFull().process(batch(live1), receivedAt = mapOf(live1.eventKey to t)))
        state.recordAlive(t, force = true)

        // 2a queda: (t0 + 14 min) .. (t0 + 20 min)
        val u2 = t0 + 20 * minute
        t = u2
        state.onListenerConnectedHeartbeat(at = u2)

        // Robo vivo entre 2a e 3a queda: mensagem nasceu em t0 + 21 min e chegou atrasada em t0 + 27 min (recusada).
        val live2 = event("b2-live2", "oi", time = t0 + 21 * minute)
        t = t0 + 27 * minute
        assertNull(procFull().process(batch(live2), receivedAt = mapOf(live2.eventKey to t)))
        state.recordAlive(t, force = true)

        // 3a queda: (t0 + 27 min) .. (t0 + 30 min)
        val u3 = t0 + 30 * minute
        t = u3
        state.onListenerConnectedHeartbeat(at = u3)

        assertNull(procFull().process(batch(live1), receivedAt = mapOf(live1.eventKey to t0 + 14 * minute)))
        assertNull(procFull().process(batch(live1), receivedAt = mapOf(live1.eventKey to u3)))
        assertNull(procFull().process(batch(live2), receivedAt = mapOf(live2.eventKey to t0 + 27 * minute)))
        assertNull(procFull().process(batch(live2), receivedAt = mapOf(live2.eventKey to u3)))
        assertTrue("nenhuma mensagem recusada ao vivo pode ser respondida", sent().isEmpty())

        // Controle: mensagem nascida na 2a queda mas vista ANTES do fim dela (mid-segment) segue rejeitada.
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = t0 + 15 * minute,
                receivedAt = t0 + 16 * minute,
                now = u3,
                blindFrom = t0,
                blindUntil = u3,
                seenInDb = false,
                resumedAt = u1,
                blindSegments = watch().activeBlindSegments(u3),
            ),
        )
    }

    @Test
    fun `bug2 - blind segments respect cap of 16, clear on reset or expiry, and preserve legacy fallback`() {
        val state = watch()
        var cursor = clock
        state.recordAlive(cursor, force = true)
        val expectedLast16 = mutableListOf<Pair<Long, Long>>()
        for (i in 1..20) {
            val from = cursor
            val until = from + minute
            t = until
            assertTrue(state.onListenerConnectedHeartbeat(at = until))
            expectedLast16 += from to until
            cursor = until + 30_000L
            t = cursor
            state.recordAlive(cursor, force = true)
        }
        val active = state.activeBlindSegments(t)
        assertEquals(16, active.size)
        assertEquals(expectedLast16.takeLast(16), active)

        // Limpeza por expiracao (> 60 min) remove segmentos.
        assertTrue(state.clearBlindWindowIfExpired(t + 61 * minute))
        assertTrue(state.activeBlindSegments(t + 61 * minute).isEmpty())

        // Estado legado (sem blind_window_segments) continua funcionando via fallback resumedAt e reconstroi ao juntar.
        val t0 = clock + 200 * minute
        val u1 = t0 + 10 * minute
        state.blindFrom = t0
        state.blindUntil = u1
        state.blindResumeAt = u1
        state.lastAliveAt = t0 + 12 * minute
        assertTrue(state.activeBlindSegments(u1).isEmpty())
        assertTrue(
            OperationalEventAge.bornInBlindWindow(
                timestamp = t0 + 4 * minute,
                receivedAt = u1,
                now = u1 + 2 * minute,
                blindFrom = t0,
                blindUntil = u1,
                resumedAt = u1,
                blindSegments = emptyList(),
            ),
        )
        val u2 = t0 + 20 * minute
        t = u2
        assertTrue(state.onListenerConnectedHeartbeat(at = u2))
        assertEquals(listOf(t0 to u1, (t0 + 12 * minute) to u2), state.activeBlindSegments(u2))

        // clearBlindWindow e markOwnerResumed limpam segmentos.
        assertTrue(state.clearBlindWindow())
        assertTrue(state.activeBlindSegments(u2).isEmpty())
    }

    // ---------- Bug 3: recuo do relogio (> 50 ms) durante backoff ou replyPacing ----------

    @Test(timeout = 30_000)
    fun `bug3 - backward clock jump larger than 50ms during retry backoff still dispatches outbox row`() = runBlocking {
        val t0 = clock
        val testClock = AtomicLong(t0)
        val ev = event("b3-backoff", "oi", t0)
        val b = batch(ev)
        val failFirst = AtomicInteger(1)
        val flaky = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                if (failFirst.getAndDecrement() > 0) {
                    SendResult.Unavailable("Notificação indisponível")
                } else {
                    gated.send(conversationId, body)
                }
        }
        val seenWork = CopyOnWriteArrayList<Pair<Int, Boolean>>()
        val finished = CompletableDeferred<SendResult?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { testClock.get() },
            keepAwake = { _, block ->
                // Recua o relogio de parede em 580 ms (> 50 ms) enquanto scheduleRetry dorme no relogio monotonico.
                testClock.set(t0 + 400L)
                block()
            },
            processAttempt = { work ->
                seenWork += work.attempt to work.backoffElapsed
                val processor = procFull(
                    adapter = flaky,
                    nowProvider = { testClock.get() },
                    resetBackoffOnEmpty = work.attempt == 0 || work.backoffElapsed,
                    allowOutboxRetry = work.attempt < OperationalEventDispatcher.MAX_RETRIES,
                )
                val result = processor.process(work.batch, work.receivedAt, work.carriedOwnEvents)
                val directive = finalizeOperationalAttempt(
                    result = result,
                    work = work,
                    settings = settings,
                    canRetry = { true },
                    findPendingRetryAt = { findOperationalPendingRetryAt(db, work.batch, processor.lastCarriedOutboxId) },
                )
                if (directive != null) {
                    // Posiciona o relogio a 20 ms do vencimento para scheduleRetry dormir 20 ms reais.
                    testClock.set(directive.nextAttemptAt - 20L)
                } else {
                    finished.complete(result)
                }
                directive
            },
        )
        try {
            assertTrue(dispatcher.enqueue(b, "k-b3-backoff"))
            val finalResult = withTimeout(10_000) { finished.await() }
            assertEquals("recuo do relogio durante backoff nao pode travar a linha em PENDING", SendResult.Sent, finalResult)
            assertEquals(listOf(0 to false, 1 to true), seenWork.toList())
            assertEquals("SENT", db.dao().outboxMessage("reply:b3-backoff")?.state)
            assertEquals(1, sent().size)
        } finally {
            dispatcher.stopAndJoin()
            scope.cancel()
        }
    }

    @Test
    fun `bug3 - backward clock jump during replyPacing or beyond max retry delay dispatches without breaking normal backoff`() = runBlocking {
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                SendResult.Unavailable("Notificação indisponível")
        }

        // Caso A: backoff ja venceu na transacao, mas o relogio recua 500 ms durante replyPacing.beforeSend().
        t = clock
        val evA = event("b3-pacing", "oi", t)
        assertTrue(procFull(adapter = unavailable).process(batch(evA)) is SendResult.Unavailable)
        assertEquals(t + 1_000L, db.dao().outboxMessage("reply:b3-pacing")?.nextAttemptAt)

        // Controle negativo: no meio do backoff legitimo (200 ms < 1 s) sem resetBackoffOnEmpty continua adiando.
        t = clock + 200L
        assertNull(procFull(adapter = gated, resetBackoffOnEmpty = false).process(batch(evA)))
        assertEquals("PENDING", db.dao().outboxMessage("reply:b3-pacing")?.state)
        assertTrue(sent().isEmpty())

        // Na hora do vencimento, durante replyPacing.beforeSend(), o relogio recua 500 ms.
        t = clock + 1_000L
        val resA = procFull(
            adapter = gated,
            pacing = ReplyPacing { t = clock + 500L },
            resetBackoffOnEmpty = false,
        ).process(batch(evA))
        assertEquals(SendResult.Sent, resA)
        assertEquals("SENT", db.dao().outboxMessage("reply:b3-pacing")?.state)
        assertEquals(1, sent().size)

        // Caso B: salto impossivel para tras (> MAX_RETRY_DELAY_MS = 5 s) mesmo com resetBackoffOnEmpty = false.
        val tMsg = clock + 5_000L
        val tAttempt0 = tMsg + 2 * minute
        t = tAttempt0
        val evB = event("b3-jump", "1", tMsg)
        assertTrue(procFull(adapter = unavailable).process(batch(evB)) is SendResult.Unavailable)
        assertEquals(tAttempt0 + 1_000L, db.dao().outboxMessage("reply:b3-jump")?.nextAttemptAt)

        // Relogio recua 1 min 50 s (nextAttemptAt - now = 111 s > 5 s): nao pode ficar preso em PENDING.
        t = tMsg + 10_000L
        val resB = procFull(
            adapter = gated,
            resetBackoffOnEmpty = false,
        ).process(batch(evB), receivedAt = mapOf(evB.eventKey to tAttempt0))
        assertEquals(SendResult.Sent, resB)
        assertEquals("SENT", db.dao().outboxMessage("reply:b3-jump")?.state)
        assertEquals(2, sent().size)
    }

    // ---------- Bug 4: returnToRobot dentro de DataMaintenanceLock.withProcessingIfIdle ----------

    @Test(timeout = 30_000)
    fun `bug4 - returnToRobot serializes with DataMaintenanceLock withMaintenance and never writes warning after clear`() = runBlocking {
        proc().process(batch(event("b4-ask", "atendente", clock - 10)))
        assertEquals("HUMAN", db.dao().conversation(chat)?.step)
        db.dao().enqueue(OutboxEntity("reply:b4-conf", chat, "Horário confirmado", "confirm:b4-conf|a:apt-b4"))

        val insideReturnCallback = CompletableDeferred<Unit>()
        val allowReturnFinish = CompletableDeferred<Unit>()
        val maintenanceStarted = CompletableDeferred<Unit>()
        val protectedBindings = ConversationBindings(
            db,
            onLeftWaiting = { BarberRequestAlerts(context).ownerReturned(it) },
            onLabelBlockedConfirmations = { clientId, confirmations ->
                insideReturnCallback.complete(Unit)
                allowReturnFinish.await()
                recordUnsentConfirmationWarning(db, settings, clientId, confirmations)
            },
        )

        val returnDeferred = async(Dispatchers.Default) {
            protectedBindings.returnToRobot(chat, requireWaitingForBarber = true, now = clock)
        }
        withTimeout(10_000) { insideReturnCallback.await() }

        val maintenanceDeferred = async(Dispatchers.Default) {
            DataMaintenanceLock.withMaintenance {
                maintenanceStarted.complete(Unit)
                settings.clearLocalData()
            }
        }
        delay(80)
        assertFalse(
            "withMaintenance nao pode rodar enquanto returnToRobot ainda grava aviso na trava",
            maintenanceStarted.isCompleted,
        )

        allowReturnFinish.complete(Unit)
        assertEquals(ReturnToRobotResult.RETURNED, withTimeout(10_000) { returnDeferred.await() })
        withTimeout(10_000) { maintenanceDeferred.await() }
        assertTrue(
            "aviso gravado por returnToRobot nao pode sobreviver apos clearLocalData da manutencao",
            settings.dismissedConfirmationWarnings.isEmpty(),
        )
    }

    @Test(timeout = 30_000)
    fun `bug4 - returnToRobot returns MAINTENANCE for both safe and conversations paths while maintenance holds lock`() = runBlocking {
        proc().process(batch(event("b4-ask2", "atendente", clock - 10)))
        assertEquals("HUMAN", db.dao().conversation(chat)?.step)
        val callbackCalled = AtomicInteger(0)
        val observedBindings = ConversationBindings(
            db,
            onLeftWaiting = { callbackCalled.incrementAndGet() },
            onLabelBlockedConfirmations = { _, _ -> callbackCalled.incrementAndGet() },
        )

        val holdingLock = CompletableDeferred<Unit>()
        val releaseMaintenance = CompletableDeferred<Unit>()
        val maintenance = async(Dispatchers.Default) {
            DataMaintenanceLock.withMaintenance {
                holdingLock.complete(Unit)
                releaseMaintenance.await()
            }
        }
        try {
            withTimeout(10_000) { holdingLock.await() }
            assertEquals(
                ReturnToRobotResult.MAINTENANCE,
                observedBindings.returnToRobot(chat, requireWaitingForBarber = true, now = clock),
            )
            assertEquals(
                ReturnToRobotResult.MAINTENANCE,
                observedBindings.returnToRobot(chat, requireWaitingForBarber = false, now = clock),
            )
            assertEquals("HUMAN", db.dao().conversation(chat)?.step)
            assertEquals(0, callbackCalled.get())
        } finally {
            releaseMaintenance.complete(Unit)
            withTimeout(10_000) { maintenance.await() }
        }
    }

    @Test(timeout = 30_000)
    fun `bug4 - returnToRobot inside withProcessingIfIdle and during replyPacing never deadlocks`() = runBlocking {
        t = clock
        withTimeout(10_000) {
            procFull(
                pacing = ReplyPacing {
                    assertEquals(
                        ReturnToRobotResult.RETURNED,
                        bindings.returnToRobot(chat, requireWaitingForBarber = true, now = t),
                    )
                },
            ).process(batch(event("b4-pacing", "atendente", clock)))
        }
        assertTrue(sent().isEmpty())
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:b4-pacing")?.state)
        assertNull(db.dao().conversation(chat))
    }
}
