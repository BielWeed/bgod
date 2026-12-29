package com.barberflow.app.messaging

import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Testes dedicados da Fatia 1 da 0.5.86 (fix-0586-omp-tx-epoch):
 * 1) maintenanceEpoch e liberacao de processingMutex em replyPacing/notificationDismissed (com G5).
 * 2) Batch queries em BarberDao (chunked em 500, duplicatas, vazio) e helpers em lote no OMP.
 * 3) withContextExactVm, AppDatabase.runCommittedTransaction, deliverOwnerNotices e
 *    runObserveWithLabelBlockDelivery.
 */
class OmpTxEpoch0586Test : BarberWaitingTestBase() {

    private suspend fun goToReview() {
        for ((i, body) in listOf("oi", "1", "1", "1", "1", "1").withIndex()) {
            t += 1_000L
            assertEquals(SendResult.Sent, proc().process(batch(event("rev-$i", body, t))))
        }
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
        fake.sent.clear()
    }

    // ---------- Frente 1: maintenanceEpoch e processingMutex ----------

    @Test(timeout = 30_000)
    fun `maintenanceEpoch increments on reset and stays unchanged on markDatabaseUntouched`() = runBlocking {
        val before = DataMaintenanceLock.currentMaintenanceEpoch
        DataMaintenanceLock.withMaintenance {
            DataMaintenanceLock.markDatabaseUntouched()
        }
        assertEquals("G5: markDatabaseUntouched nao pode alterar maintenanceEpoch", before, DataMaintenanceLock.currentMaintenanceEpoch)

        DataMaintenanceLock.withMaintenance { }
        assertEquals(before + 1L, DataMaintenanceLock.currentMaintenanceEpoch)
    }

    @Test(timeout = 30_000)
    fun `process rejects reentrant call inside withProcessingIfIdle`() = runBlocking {
        assertFalse(DataMaintenanceLock.isHoldingProcessingLock(currentCoroutineContext()))
        var failed = false
        DataMaintenanceLock.withProcessingIfIdle {
            assertTrue(DataMaintenanceLock.isHoldingProcessingLock(currentCoroutineContext()))
            try {
                proc().process(batch(event("reent-1", "oi", t)))
            } catch (_: IllegalStateException) {
                failed = true
            }
        }
        assertTrue("process dentro de withProcessingIfIdle deve falhar rapido", failed)
    }

    @Test(timeout = 30_000)
    fun `maintenance completing during replyPacing aborts stale batch without sending`() = runBlocking {
        withTimeout(15_000) {
            val enteredPacing = CompletableDeferred<Unit>()
            val finishPacing = CompletableDeferred<Unit>()
            val maintenanceCompleted = AtomicBoolean(false)

            val job = async(Dispatchers.IO) {
                proc(
                    pacing = ReplyPacing {
                        enteredPacing.complete(Unit)
                        finishPacing.await()
                    },
                ).process(batch(event("ep-1", "oi", t)))
            }

            enteredPacing.await()
            // Com processingMutex liberado no pacing, withMaintenance precisa concluir imediatamente.
            withTimeout(5_000) {
                DataMaintenanceLock.withMaintenance {
                    maintenanceCompleted.set(true)
                }
            }
            assertTrue(maintenanceCompleted.get())

            finishPacing.complete(Unit)
            assertNull("Epoca mudou durante pacing: nao pode enviar", job.await())
            assertTrue("Adaptador nao pode enviar apos manutencao: ${fake.sent}", fake.sent.isEmpty())
        }
    }

    @Test(timeout = 30_000)
    fun `untouched maintenance during replyPacing preserves epoch and allows send`() = runBlocking {
        withTimeout(15_000) {
            val enteredPacing = CompletableDeferred<Unit>()
            val finishPacing = CompletableDeferred<Unit>()

            val job = async(Dispatchers.IO) {
                proc(
                    pacing = ReplyPacing {
                        enteredPacing.complete(Unit)
                        finishPacing.await()
                    },
                ).process(batch(event("g5-1", "oi", t)))
            }

            enteredPacing.await()
            DataMaintenanceLock.withMaintenance {
                DataMaintenanceLock.markDatabaseUntouched()
            }
            finishPacing.complete(Unit)

            assertEquals(SendResult.Sent, job.await())
            assertEquals(1, fake.sent.size)
        }
    }

    @Test(timeout = 30_000)
    fun `returnToRobot during replyPacing never deadlocks and cancels stale reply`() = runBlocking {
        withTimeout(15_000) {
            val result = proc(
                pacing = ReplyPacing {
                    assertEquals(
                        ReturnToRobotResult.RETURNED,
                        bindings.returnToRobot(chat, requireWaitingForBarber = false, now = t),
                    )
                },
            ).process(batch(event("rtr-1", "oi", t)))

            assertNull(result)
            assertTrue(fake.sent.isEmpty())
            assertEquals("CANCELLED", db.dao().outboxMessage("reply:rtr-1")?.state)
        }
    }

    @Test(timeout = 30_000)
    fun `notificationDismissed skips when no confirmation ahead and releases mutex when called`() = runBlocking {
        withTimeout(15_000) {
            // Sem confirmacao a frente: notificationDismissed nao deve ser chamado.
            val noConfirmDismissedCalls = AtomicInteger(0)
            var validNoConfirm = true
            val procNoConfirm = OperationalMessageProcessor(
                db = db,
                adapter = gated,
                enabled = { !settings.paused },
                now = { t },
                onDispatch = { expected = it },
                settings = settings,
                replyPacing = ReplyPacing { validNoConfirm = false },
                snapshotCurrent = { validNoConfirm },
                notificationDismissed = {
                    noConfirmDismissedCalls.incrementAndGet()
                    true
                },
            )
            assertNull(procNoConfirm.process(batch(event("nd-no-confirm", "oi", t))))
            assertEquals(0, noConfirmDismissedCalls.get())

            // Com confirmacao a frente: notificationDismissed roda fora de processingMutex e respeita epoch.
            goToReview()
            t += 2_000L
            var validConfirm = true
            val enteredDismissed = CompletableDeferred<Unit>()
            val finishDismissed = CompletableDeferred<Unit>()
            val procConfirm = OperationalMessageProcessor(
                db = db,
                adapter = gated,
                enabled = { !settings.paused },
                now = { t },
                onDispatch = { expected = it },
                settings = settings,
                replyPacing = ReplyPacing { validConfirm = false },
                snapshotCurrent = { validConfirm },
                notificationDismissed = {
                    enteredDismissed.complete(Unit)
                    finishDismissed.await()
                    true
                },
            )
            val job = async(Dispatchers.IO) {
                procConfirm.process(batch(event("nd-confirm", "1", t)))
            }
            enteredDismissed.await()
            withTimeout(5_000) {
                DataMaintenanceLock.withMaintenance { }
            }
            finishDismissed.complete(Unit)
            assertNull(job.await())
            assertTrue(
                "Apos manutencao durante notificationDismissed nao deve gravar aviso zumbi",
                settings.dismissedConfirmationWarnings.isEmpty(),
            )
        }
    }

    @Test(timeout = 30_000)
    fun `processorMutex serializes concurrent process calls`() = runBlocking {
        withTimeout(15_000) {
            val active = AtomicInteger(0)
            val maxActive = AtomicInteger(0)
            val pacing = ReplyPacing {
                val nowActive = active.incrementAndGet()
                maxActive.accumulateAndGet(nowActive, ::maxOf)
                try {
                    kotlinx.coroutines.delay(50)
                } finally {
                    active.decrementAndGet()
                }
            }
            val first = async(Dispatchers.IO) {
                proc(pacing = pacing).process(batch(event("ser-1", "oi", t)))
            }
            val second = async(Dispatchers.IO) {
                proc(pacing = pacing).process(batch(event("ser-2", "oi", t + 10L)))
            }
            first.await()
            second.await()
            assertEquals("processorMutex deve impedir execucao concorrente entre process()", 1, maxActive.get())
        }
    }

    // ---------- Frente 2: Batch queries (chunked 500, vazio, duplicatas) ----------

    @Test(timeout = 30_000)
    fun `batch dao helpers handle empty lists duplicates and more than 500 items`() = runBlocking {
        val dao = db.dao()
        assertTrue(dao.inboundEventsByKeys(emptyList()).isEmpty())
        assertTrue(dao.insertEvents(emptyList()).isEmpty())
        assertTrue(dao.outboxMessagesByIds(emptyList()).isEmpty())

        val events = (0 until 520).map { i -> InboundEventEntity("bulk-ev-$i", clock + i) } +
            listOf(InboundEventEntity("bulk-ev-10", clock + 9999))
        val rowIds = dao.insertEvents(events)
        assertEquals(521, rowIds.size)
        assertTrue((0 until 520).all { rowIds[it] != -1L })
        assertEquals(-1L, rowIds[520])

        val queryKeys = (0 until 520).map { "bulk-ev-$it" } + listOf("bulk-ev-5", "missing-ev")
        val loaded = dao.inboundEventsByKeys(queryKeys)
        assertEquals(520, loaded.size)
        assertEquals(clock + 10L, loaded.first { it.eventKey == "bulk-ev-10" }.receivedAt)

        for (i in 0 until 520) {
            dao.enqueue(OutboxEntity("bulk-ob-$i", chat, "msg $i", "dedup-bulk-$i"))
        }
        val outboxIds = (0 until 520).map { "bulk-ob-$it" } + listOf("bulk-ob-0", "missing-ob")
        val loadedOutbox = dao.outboxMessagesByIds(outboxIds)
        assertEquals(520, loadedOutbox.size)
    }

    @Test(timeout = 30_000)
    fun `resolveOperationalReceivedAt batches more than 500 events and keeps earliest timestamp`() = runBlocking {
        val dao = db.dao()
        dao.insertEvents((0 until 510).map { i -> InboundEventEntity("res-$i", clock - 10_000L - i) })
        val events = (0 until 510).map { i -> event("res-$i", "oi", clock - 400_000L) }
        val inMemory = mapOf("res-0" to (clock - 5_000L))
        val resolved = resolveOperationalReceivedAt(db, events, inMemory)
        assertEquals(clock - 10_000L, resolved["res-0"])
        assertEquals(clock - 10_509L, resolved["res-509"])
    }

    @Test(timeout = 30_000)
    fun `recordFutureSkewSilence checks unseen client text events via batch query`() = runBlocking {
        settings.diagnostic("Nenhum evento")
        val seenEvent = event("skew-seen", "oi", t + 10_000L)
        db.dao().insertEvent(InboundEventEntity("skew-seen", t))
        val processor = proc()
        processor.recordFutureSkewSilence(batch(seenEvent))
        assertEquals("Nenhum evento", settings.lastDiagnostic)

        val unseenEvent = event("skew-unseen", "oi", t + 10_000L)
        processor.recordFutureSkewSilence(batch(seenEvent, unseenEvent))
        assertTrue(settings.lastDiagnostic.contains("adiantado", ignoreCase = true))
    }

    // ---------- Frente 3: withContextExactVm, runCommittedTransaction e avisos ----------

    @Test(timeout = 30_000)
    fun `withContextExactVm preserves exact VirtualMachineError identity and propagates normal errors`() = runBlocking {
        val oom = OutOfMemoryError("oom-exact")
        val caught = try {
            withContextExactVm(NonCancellable) { throw oom }
            null
        } catch (e: OutOfMemoryError) {
            e
        }
        assertSame(oom, caught)

        val normal = IllegalStateException("boom")
        val caughtNormal = try {
            withContextExactVm(NonCancellable) { throw normal }
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertEquals(normal.message, caughtNormal?.message)

        val value: String? = withContextExactVm(NonCancellable) { null }
        assertNull(value)
    }

    @Test(timeout = 30_000)
    fun `withContextExactVm gives VirtualMachineError precedence over exit CancellationException`() = runBlocking {
        val oom = OutOfMemoryError("oom-cancel")
        val job = Job()
        val caught = try {
            withContextExactVm(job) {
                job.cancel()
                throw oom
            }
            null
        } catch (e: OutOfMemoryError) {
            e
        }
        assertSame(oom, caught)
    }

    @Test(timeout = 30_000)
    fun `runCommittedTransaction skips postCommit on rollback and runs it on commit`() = runBlocking {
        val postCalls = AtomicInteger(0)
        try {
            db.runCommittedTransaction<String>(
                needsPostCommit = { true },
                postCommit = { postCalls.incrementAndGet() },
            ) {
                throw CancellationException("before-commit")
            }
            fail("esperava CancellationException")
        } catch (_: CancellationException) {
            // esperado
        }
        assertEquals(0, postCalls.get())

        val oom = OutOfMemoryError("post-oom")
        val caughtOom = try {
            db.runCommittedTransaction<String>(
                needsPostCommit = { true },
                postCommit = { throw oom },
            ) {
                "ok"
            }
            null
        } catch (e: OutOfMemoryError) {
            e
        }
        assertSame(oom, caughtOom)
    }

    @Test(timeout = 30_000)
    fun `deliverOwnerNotices delivers remaining notices when earlier ones throw CancellationException`() = runBlocking {
        val seen = CopyOnWriteArrayList<String>()
        val c1 = CancellationException("cancel-1")
        val c2 = CancellationException("cancel-2")
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
            onOwnerNotice = { notice ->
                val id = (notice as OwnerNotice.LeftWaiting).conversationId
                seen += id
                if (id == "wa:" + "1".repeat(64)) throw c1
                if (id == "wa:" + "2".repeat(64)) throw c2
            },
        )
        val caught = try {
            processor.deliverOwnerNotices(
                listOf(
                    OwnerNotice.LeftWaiting("wa:" + "1".repeat(64)),
                    OwnerNotice.LeftWaiting("wa:" + "2".repeat(64)),
                    OwnerNotice.LeftWaiting("wa:" + "3".repeat(64)),
                ),
            )
            null
        } catch (e: CancellationException) {
            e
        }
        assertEquals(3, seen.size)
        assertSame(c1, caught)
        assertTrue(c1.suppressed.contains(c2))
    }

    @Test(timeout = 30_000)
    fun `runObserveWithLabelBlockDelivery delivers warnings and leftWaiting even after observe cancel`() = runBlocking {
        val leftWaitingSeen = CopyOnWriteArrayList<String>()
        val observedLeft = mutableListOf(chat)
        val outboxRow = OutboxEntity("blk-conf-1", chat, "ok", "confirm:blk-1")
        val observeCancel = CancellationException("obs-cancel")
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
            onOwnerNotice = { notice ->
                leftWaitingSeen += (notice as OwnerNotice.LeftWaiting).conversationId
            },
        )
        val caught = try {
            processor.runObserveWithLabelBlockDelivery(
                observe = { throw observeCancel },
                observedLeftWaiting = observedLeft,
                labelBlockedClientId = { "client" },
                labelBlockedConfirmations = { listOf(outboxRow) },
            )
            null
        } catch (e: CancellationException) {
            e
        }
        assertSame(observeCancel, caught)
        assertEquals(listOf(chat), leftWaitingSeen.toList())
        assertTrue("observedLeftWaiting precisa ser limpo mesmo apos cancelamento", observedLeft.isEmpty())
        assertTrue(settings.isConfirmationWarningRecorded("blk-conf-1"))
    }

    @Test(timeout = 30_000)
    fun `runObserveWithLabelBlockDelivery preserves exact OutOfMemoryError from notice delivery`() = runBlocking {
        val oom = OutOfMemoryError("obs-oom")
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
            onOwnerNotice = { throw oom },
        )
        val observedLeft = mutableListOf(chat)
        val caught = try {
            processor.runObserveWithLabelBlockDelivery(
                observe = { },
                observedLeftWaiting = observedLeft,
                labelBlockedClientId = { null },
                labelBlockedConfirmations = { emptyList() },
            )
            null
        } catch (e: OutOfMemoryError) {
            e
        }
        assertSame(oom, caught)
        assertTrue(observedLeft.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `ConversationBindings pause and unlink fire onLeftWaiting via shared runCommittedTransaction`() = runBlocking {
        val left = CopyOnWriteArrayList<String>()
        val localBindings = ConversationBindings(db, onLeftWaiting = { left += it })
        // Simula espera de loop breaker para pause() disparar onLeftWaiting.
        val current = localBindings.get(chat)
        assertNotNull(current)
        db.dao().saveMessagingBinding(
            current!!.copy(
                paused = false,
                pausedAt = t,
                invalidStreak = OperationalMessageProcessor.LOOP_BREAKER_LIMIT,
            ),
        )
        db.dao().saveConversation(
            com.barberflow.app.data.ConversationSessionEntity(
                conversationId = chat,
                clientId = "client",
                step = "HUMAN",
                service = null,
                professional = null,
                date = null,
                time = null,
                paused = false,
                updatedAt = t,
                bookingKey = "bk-1",
            ),
        )
        assertTrue(localBindings.pause(chat, needsAttention = false, now = t + 1_000L))
        assertEquals(listOf(chat), left.toList())
        assertTrue(localBindings.unlink(chat))
        assertEquals(listOf(chat, chat), left.toList())
    }
}
