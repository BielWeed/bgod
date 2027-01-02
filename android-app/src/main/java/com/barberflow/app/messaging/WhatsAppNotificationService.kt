package com.barberflow.app.messaging

import android.app.Notification
import android.content.ComponentName
import android.os.PowerManager
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.barberflow.app.BuildConfig
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.conversation.OutboxSend
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal const val LISTENER_DISCONNECTED_DIAGNOSTIC =
    "Android desligou a leitura de notificações; tentando religar"
internal const val TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC =
    "Não foi possível ler a notificação no momento."

internal data class QueuedOperationalWork(
    val batch: OperationalBatch,
    val notificationKey: String,
    val attempt: Int = 0,
    /** eventKey -> robot clock when the robot first saw the event (prazo contado da chegada, ver [OperationalEventAge]). */
    val receivedAt: Map<String, Long> = emptyMap(),
    /** Own events of snapshots this one replaced in the queue; not part of `batch.events`, which must match the live notification. */
    val carriedOwnEvents: List<OperationalEvent> = emptyList(),
    val skewAttempt: Int = 0,
    val trayAttempt: Int = 0,
    val backoffElapsed: Boolean = false,
) {
    fun isSameSnapshot(otherBatch: OperationalBatch, otherNotificationKey: String): Boolean =
        notificationKey == otherNotificationKey &&
            batch.identityHash == otherBatch.identityHash &&
            batch.identitySource == otherBatch.identitySource &&
            batch.displayLabel == otherBatch.displayLabel &&
            batch.events == otherBatch.events
}

internal data class RetryDirective(
    val nextAttemptAt: Long,
    val futureSkew: Boolean = false,
    val trayRetry: Boolean = false,
    val delayMs: Long? = null,
)

/**
 * Decouples operational notification consumption from per-conversation retry backoff so one
 * temporarily unavailable chat never stalls replies for other clients.
 *
 * The queue holds ONE entry per conversation, in order of first arrival (pico de mensagens: um cliente que manda
 * várias mensagens não ocupa várias vagas nem vai para o fim da fila). A notification from a conversation that is
 * already waiting REPLACES the snapshot to process and keeps its place; the item the worker already took is never
 * touched (a notification that arrives meanwhile becomes a new entry behind the others). Own events ("Você"/robot
 * echo) of a replaced snapshot travel as [QueuedOperationalWork.carriedOwnEvents], apart from `batch.events`, which
 * must keep matching the live notification. The own events of an item the worker took are also remembered (bounded)
 * until the conversation's next entry, because the worker may discard the item as stale without recording them.
 */
internal class OperationalEventDispatcher(
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val capacity: Int = MAX_QUEUE_CAPACITY,
    private val maxReceipts: Int = MAX_RECEIPTS,
    private val onFatalError: (Exception) -> Unit = {},
    private val keepAwake: suspend (Long, suspend () -> Unit) -> Unit = { _, block -> block() },
    private val cacheStore: DispatcherCacheStore? = null,
    private val processAttempt: suspend (QueuedOperationalWork) -> RetryDirective?,
) {
    private val lock = Any()
    // Insertion order = first arrival; `waiting[id] = newer` keeps the position of an existing key.
    private val waiting = LinkedHashMap<String, QueuedOperationalWork>()
    // eventKey -> robot clock when the event was first seen; ordered by sighting time and pruned by age (see recordReceipts).
    private val firstSeenAt = LinkedHashMap<String, Long>()
    // The item the worker took and has not finished (under `lock`). A notification of the same conversation that arrives
    // meanwhile supersedes it: its retry is stale (see scheduleRetry).
    private var inFlight: QueuedOperationalWork? = null
    private var inFlightSuperseded = false
    private var inFlightRedeliverable = false
    private var inFlightSameSnapshotSeen = false
    private var cacheLoaded = cacheStore == null
    private var snapshotGeneration = 0L
    private var persistedGeneration = 0L
    private var snapshotClearEpoch = cacheStore?.currentClearEpoch() ?: 0L
    // Own events ("Você"/robot echo) of items the worker took, per conversation, until the conversation's next entry. The
    // worker may discard an item as stale (notification dismissed, replaced mid-processing) without ever recording the
    // owner's reply; the next notification no longer carries it, and without this memory the robot would answer after the owner.
    private val ownMemory = LinkedHashMap<String, RememberedOwn>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val persistWake = Channel<Unit>(Channel.CONFLATED)
    private val pendingRetries = ConcurrentHashMap<String, Job>()
    private val closed = AtomicBoolean(false)
    private val fatalHandled = AtomicBoolean(false)
    val isClosed: Boolean get() = closed.get()
    val isFatalHandled: Boolean get() = fatalHandled.get()
    /** Conversations waiting for the worker (the item being processed is not counted). */
    internal val pendingConversations: Int get() = synchronized(lock) { waiting.size }
    /** Events whose first sighting is remembered (tests only look at it). */
    internal val trackedReceipts: Int get() = synchronized(lock) { firstSeenAt.size }

    private class RememberedOwn(
        val events: List<OperationalEvent>,
        val receivedAt: Map<String, Long>,
        val rememberedAt: Long,
        val displayLabel: String = "",
        val identitySource: OperationalIdentitySource = OperationalIdentitySource.SHORTCUT,
    )

    internal fun setInFlightRedeliverable(work: QueuedOperationalWork, allowed: Boolean) {
        synchronized(lock) {
            if (inFlight === work && !inFlightSuperseded && !closed.get()) {
                inFlightRedeliverable = allowed
            }
        }
    }

    /** Costura de teste: expõe o job de persistência assíncrona do snapshot. */
    internal fun currentPersistJobForTest(): Job? = persistJob

    private val persistJob: Job? = if (cacheStore == null) {
        null
    } else {
        scope.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            var flushedAfterClose = false
            try {
                while (true) {
                    val closedChannel = persistWake.receiveCatching().isClosed
                    flushPersistSnapshot()
                    if (closedChannel) {
                        flushedAfterClose = true
                        break
                    }
                }
            } finally {
                if (closed.get() && !flushedAfterClose) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        try {
                            flushPersistSnapshot()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Log.w(
                                "BarberFlow",
                                "falha ao persistir snapshot no encerramento: ${error.javaClass.simpleName.ifBlank { "Exception" }}",
                            )
                        }
                    }
                }
            }
        }
    }

    private val consumer: Job = scope.launch {
        while (true) {
            val work = nextWork() ?: break
            var completedNoRetry = false
            try {
                val retry = processAttempt(work)
                if (retry != null && !closed.get()) {
                    if (retry.futureSkew) {
                        if (work.skewAttempt < MAX_SKEW_RETRIES) {
                            scheduleRetry(work.copy(skewAttempt = work.skewAttempt + 1), retry)
                        }
                    } else if (retry.trayRetry) {
                        if (work.trayAttempt < MAX_TRAY_RETRIES) {
                            scheduleRetry(work.copy(trayAttempt = work.trayAttempt + 1), retry)
                        }
                    } else if (work.attempt < MAX_RETRIES) {
                        scheduleRetry(work.copy(attempt = work.attempt + 1), retry)
                    }
                } else if (retry == null) {
                    completedNoRetry = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                close()
                try {
                    onFatalError(error)
                } finally {
                    fatalHandled.set(true)
                }
                break
            } finally {
                var wakeForRedeliver = false
                synchronized(lock) {
                    if (completedNoRetry &&
                        !closed.get() &&
                        !inFlightSuperseded &&
                        inFlight === work &&
                        inFlightRedeliverable &&
                        inFlightSameSnapshotSeen
                    ) {
                        val id = work.batch.identityHash
                        if (!waiting.containsKey(id) && !pendingRetries.containsKey(id) && waiting.size < capacity) {
                            waiting[id] = work.copy(attempt = 0, skewAttempt = 0, trayAttempt = 0)
                            wakeForRedeliver = true
                        }
                    }
                    inFlight = null
                    inFlightSuperseded = false
                    inFlightRedeliverable = false
                    inFlightSameSnapshotSeen = false
                }
                if (wakeForRedeliver) wake.trySend(Unit)
            }
        }
    }

    private suspend fun nextWork(): QueuedOperationalWork? {
        while (true) {
            takeFirst()?.let { return it }
            // Producers add under the lock and then signal, so a signal can never be lost between the check and the wait.
            if (wake.receiveCatching().isClosed) return takeFirst()
        }
    }

    private fun takeFirst(): QueuedOperationalWork? = synchronized(lock) {
        val iterator = waiting.entries.iterator()
        if (!iterator.hasNext()) return null
        val first = iterator.next()
        iterator.remove()
        val work = first.value
        inFlight = work
        inFlightSuperseded = false
        inFlightRedeliverable = false
        inFlightSameSnapshotSeen = false
        rememberOwn(work)
        work
    }

    private fun ensureCacheLoadedLocked(currentTime: Long) {
        if (cacheLoaded) return
        cacheLoaded = true
        val store = cacheStore ?: return
        val snapshot = store.read()
        for ((key, seenAt) in snapshot.firstSeenAt) {
            if (seenAt > 0L &&
                currentTime - seenAt <= OperationalEventAge.ANSWER_LIMIT_MS &&
                seenAt - currentTime <= FUTURE_GENERATION_TOLERANCE_MS
            ) {
                firstSeenAt.putIfAbsent(key, seenAt)
            }
        }
        for (entry in snapshot.ownConversations) {
            if (entry.rememberedAt > 0L &&
                currentTime - entry.rememberedAt <= OperationalEventAge.OWN_OBSERVABLE_MS &&
                entry.rememberedAt - currentTime <= FUTURE_GENERATION_TOLERANCE_MS &&
                entry.events.isNotEmpty()
            ) {
                val validEvents = entry.events
                    .filter {
                        it.own &&
                            currentTime - it.timestamp <= OperationalEventAge.OWN_OBSERVABLE_MS + OperationalEventAge.BLIND_ANSWER_LIMIT_MS &&
                            it.timestamp - currentTime <= FUTURE_GENERATION_TOLERANCE_MS
                    }
                    .distinctBy { it.eventKey }
                    .sortedBy { it.timestamp }
                    .takeLast(MAX_CARRIED_OWN_EVENTS)
                if (validEvents.isNotEmpty()) {
                    ownMemory[entry.id] = RememberedOwn(
                        events = validEvents,
                        receivedAt = entry.receivedAt,
                        rememberedAt = entry.rememberedAt,
                        displayLabel = entry.displayLabel,
                        identitySource = entry.identitySource,
                    )
                }
            }
        }
    }

    private fun buildPersistSnapshotLocked(currentTime: Long): DispatcherCacheSnapshot {
        val validReceipts = ArrayList<Pair<String, Long>>(minOf(firstSeenAt.size, DispatcherCacheStore.MAX_PERSISTED_RECEIPTS))
        for ((key, seenAt) in firstSeenAt) {
            if (seenAt > 0L &&
                currentTime - seenAt <= OperationalEventAge.ANSWER_LIMIT_MS &&
                seenAt - currentTime <= FUTURE_GENERATION_TOLERANCE_MS
            ) {
                validReceipts.add(key to seenAt)
            }
        }
        val trimmedReceipts = LinkedHashMap<String, Long>()
        val receiptStart = (validReceipts.size - DispatcherCacheStore.MAX_PERSISTED_RECEIPTS).coerceAtLeast(0)
        for (i in receiptStart until validReceipts.size) {
            val pair = validReceipts[i]
            trimmedReceipts[pair.first] = pair.second
        }
        val mergedOwn = LinkedHashMap<String, PersistedOwnConversation>()
        fun mergeOwn(
            id: String,
            displayLabel: String,
            identitySource: OperationalIdentitySource,
            rememberedAt: Long,
            receivedAt: Map<String, Long>,
            events: List<OperationalEvent>,
        ) {
            if (rememberedAt <= 0L ||
                currentTime - rememberedAt > OperationalEventAge.OWN_OBSERVABLE_MS ||
                rememberedAt - currentTime > FUTURE_GENERATION_TOLERANCE_MS
            ) {
                return
            }
            val existing = mergedOwn.remove(id)
            val combinedEvents = ((existing?.events ?: emptyList()) + events)
                .asSequence()
                .filter {
                    it.own &&
                        currentTime - it.timestamp <= OperationalEventAge.OWN_OBSERVABLE_MS + OperationalEventAge.BLIND_ANSWER_LIMIT_MS &&
                        it.timestamp - currentTime <= FUTURE_GENERATION_TOLERANCE_MS
                }
                .distinctBy { it.eventKey }
                .sortedBy { it.timestamp }
                .toList()
                .takeLast(DispatcherCacheStore.MAX_PERSISTED_OWN_EVENTS)
            if (combinedEvents.isEmpty()) return
            val ownKeys = combinedEvents.mapTo(HashSet()) { it.eventKey }
            val combinedReceived = ((existing?.receivedAt ?: emptyMap()) + receivedAt)
                .filterKeys { it in ownKeys }
            val label = displayLabel.ifEmpty { existing?.displayLabel ?: "" }
            val source = if (displayLabel.isNotEmpty()) identitySource else (existing?.identitySource ?: identitySource)
            mergedOwn[id] = PersistedOwnConversation(
                id = id,
                displayLabel = label,
                identitySource = source,
                rememberedAt = maxOf(existing?.rememberedAt ?: 0L, rememberedAt),
                receivedAt = combinedReceived,
                events = combinedEvents,
            )
        }
        fun mergeWork(work: QueuedOperationalWork) {
            val own = (work.carriedOwnEvents + work.batch.events.filter { it.own })
            if (own.isEmpty()) return
            mergeOwn(
                id = work.batch.identityHash,
                displayLabel = work.batch.displayLabel,
                identitySource = work.batch.identitySource,
                rememberedAt = currentTime,
                receivedAt = work.receivedAt,
                events = own,
            )
        }
        for ((id, entry) in ownMemory) {
            mergeOwn(id, entry.displayLabel, entry.identitySource, entry.rememberedAt, entry.receivedAt, entry.events)
        }
        inFlight?.let(::mergeWork)
        for (work in waiting.values) {
            mergeWork(work)
        }
        while (mergedOwn.size > DispatcherCacheStore.MAX_PERSISTED_CONVERSATIONS) {
            val oldest = mergedOwn.entries.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
        return DispatcherCacheSnapshot(
            firstSeenAt = trimmedReceipts,
            ownConversations = mergedOwn.values.toList(),
        )
    }

    private fun flushPersistSnapshot() {
        val store = cacheStore ?: return
        val pending = synchronized(lock) {
            if (!cacheLoaded || snapshotGeneration == persistedGeneration) {
                null
            } else {
                val gen = snapshotGeneration
                val epoch = snapshotClearEpoch
                val snapshot = buildPersistSnapshotLocked(now())
                Triple(gen, epoch, snapshot)
            }
        } ?: return
        val (gen, epoch, snapshot) = pending
        if (store.write(snapshot, epoch)) {
            synchronized(lock) {
                if (persistedGeneration < gen) persistedGeneration = gen
            }
        }
    }

    fun enqueue(batch: OperationalBatch, notificationKey: String): Boolean {
        var shouldWakePersist = false
        val enqueued = synchronized(lock) {
            if (closed.get()) return false
            val arrivedAt = now()
            ensureCacheLoadedLocked(arrivedAt)
            val id = batch.identityHash
            val previous = waiting[id]
            val active = inFlight
            if (previous == null && !inFlightSuperseded && active != null &&
                active.batch.identityHash == id && active.isSameSnapshot(batch, notificationKey)
            ) {
                inFlightSameSnapshotSeen = true
                return true
            }
            val remembered = forgetOwn(id, arrivedAt)
            // Where an event was first seen when the global record already dropped it: the entries this one replaces know.
            val earlierReceipts = (remembered?.receivedAt ?: emptyMap()) + (previous?.receivedAt ?: emptyMap())
            // The first sighting of a notification the queue refuses is recorded too: it keeps a fresh message fresh
            // when it fits later. The record is bounded (age and size), so refusing does not make it grow.
            val (receipts, receiptAdded) = recordReceipts(batch.events, arrivedAt, earlierReceipts)
            // Conversations, not notifications, fill the queue. Over capacity the notification stays in the Android tray
            // and is picked up again by the next sweep (onListenerConnected) or by the conversation's next message.
            if (previous == null && waiting.size >= capacity) {
                // Not queued: the own events stay remembered for the conversation's next entry.
                if (remembered != null) ownMemory[id] = remembered
                if (receiptAdded && cacheStore != null) {
                    snapshotGeneration += 1L
                    snapshotClearEpoch = cacheStore.currentClearEpoch()
                    shouldWakePersist = true
                }
                return@synchronized false
            }
            val carried = carryOwnEvents(previous, remembered, batch, arrivedAt)
            var carriedAdded = false
            for (event in carried) {
                receipts[event.eventKey] = firstSeenAt.getOrPut(event.eventKey) {
                    carriedAdded = true
                    earlierReceipts[event.eventKey] ?: arrivedAt
                }
            }
            // A newer notification snapshot supersedes any sleeping retry, and the retry of the item being processed.
            pendingRetries.remove(id)?.cancel()
            if (inFlight?.batch?.identityHash == id) inFlightSuperseded = true
            val ownChanged = remembered != null ||
                batch.events.any { it.own } ||
                previous?.carriedOwnEvents?.isNotEmpty() == true ||
                previous?.batch?.events?.any { it.own } == true ||
                carried.isNotEmpty()
            waiting[id] = QueuedOperationalWork(
                batch = batch,
                notificationKey = notificationKey,
                attempt = 0,
                receivedAt = receipts,
                carriedOwnEvents = carried,
                skewAttempt = 0,
                trayAttempt = 0,
                backoffElapsed = false,
            )
            if ((receiptAdded || carriedAdded || ownChanged) && cacheStore != null) {
                snapshotGeneration += 1L
                snapshotClearEpoch = cacheStore.currentClearEpoch()
                shouldWakePersist = true
            }
            true
        }
        if (shouldWakePersist) persistWake.trySend(Unit)
        if (enqueued) wake.trySend(Unit)
        return enqueued
    }

    /**
     * Remembers when the robot first saw each event; an event seen again keeps its first time. [earlier] has the times
     * recorded by the entries this one replaces, used when the global record no longer has the event.
     */
    private fun recordReceipts(
        events: List<OperationalEvent>,
        arrivedAt: Long,
        earlier: Map<String, Long>,
    ): Pair<MutableMap<String, Long>, Boolean> {
        // An entry older than the answer window can never change a decision again (the event would be too old either
        // way), so pruning by age is lossless and keeps the map small. The size cap is only a backstop for clock jumps.
        val iterator = firstSeenAt.entries.iterator()
        while (iterator.hasNext()) {
            val oldest = iterator.next()
            if (firstSeenAt.size > maxReceipts || arrivedAt - oldest.value > OperationalEventAge.ANSWER_LIMIT_MS) {
                iterator.remove()
            } else if (oldest.value <= arrivedAt) {
                break
            }
            // Otherwise it was written by a clock that was ahead: it stays and must not freeze the pruning behind it.
        }
        var added = false
        val receipts = HashMap<String, Long>(events.size * 2)
        for (event in events) {
            receipts[event.eventKey] = firstSeenAt.getOrPut(event.eventKey) {
                added = true
                earlier[event.eventKey] ?: arrivedAt
            }
        }
        return receipts to added
    }

    private fun rememberOwn(work: QueuedOperationalWork) {
        val rememberedAt = now()
        val own = (work.carriedOwnEvents + work.batch.events.filter { it.own })
            .asSequence()
            .filter { it.timestamp - rememberedAt <= FUTURE_GENERATION_TOLERANCE_MS }
            .distinctBy { it.eventKey }
            .toList()
        if (own.isEmpty()) return
        val id = work.batch.identityHash
        ownMemory.remove(id)
        ownMemory[id] = RememberedOwn(own, work.receivedAt, rememberedAt, work.batch.displayLabel, work.batch.identitySource)
        val iterator = ownMemory.entries.iterator()
        while (iterator.hasNext()) {
            val oldest = iterator.next().value
            val expired = rememberedAt - oldest.rememberedAt > OperationalEventAge.OWN_OBSERVABLE_MS
            val farInFuture = oldest.rememberedAt - rememberedAt > FUTURE_GENERATION_TOLERANCE_MS
            if (ownMemory.size > MAX_REMEMBERED_CONVERSATIONS || expired || farInFuture) {
                iterator.remove()
            } else if (oldest.rememberedAt <= rememberedAt) {
                break
            }
            // Gravado com relógio levemente adiantado (dentro da tolerância): fica sem travar a poda do que vem atrás.
        }
    }

    private fun forgetOwn(conversationId: String, arrivedAt: Long): RememberedOwn? {
        val remembered = ownMemory.remove(conversationId) ?: return null
        return remembered.takeIf {
            arrivedAt - it.rememberedAt <= OperationalEventAge.OWN_OBSERVABLE_MS &&
                it.rememberedAt - arrivedAt <= FUTURE_GENERATION_TOLERANCE_MS
        }
    }

    private fun carryOwnEvents(
        replaced: QueuedOperationalWork?,
        remembered: RememberedOwn?,
        incoming: OperationalBatch,
        arrivedAt: Long,
    ): List<OperationalEvent> {
        val live = incoming.events.mapTo(HashSet()) { it.eventKey }
        val candidates = buildList {
            if (remembered != null) addAll(remembered.events)
            if (replaced != null) {
                addAll(replaced.carriedOwnEvents)
                addAll(replaced.batch.events.filter { it.own })
            }
        }
        return candidates
            .asSequence()
            // Folga da janela de cegueira: fala de até 60 min mais 60 min ainda pode valer; o processador filtra de novo.
            .filter {
                it.eventKey !in live &&
                    arrivedAt - it.timestamp <= OperationalEventAge.OWN_OBSERVABLE_MS + OperationalEventAge.BLIND_ANSWER_LIMIT_MS &&
                    it.timestamp - arrivedAt <= FUTURE_GENERATION_TOLERANCE_MS
            }
            .distinctBy { it.eventKey }
            .sortedBy { it.timestamp }
            .toList()
            .takeLast(MAX_CARRIED_OWN_EVENTS)
    }

    /**
     * A retry follows the same rule: a newer snapshot already waiting wins, and one conversation never holds two places.
     * Only the retry still registered for its conversation may come back: [enqueue] unregisters (and cancels) it, so a
     * timer that had already passed its delay cannot put an old snapshot behind the new one.
     */
    private fun requeueRetry(work: QueuedOperationalWork, self: Job) {
        synchronized(lock) {
            if (closed.get()) return
            val id = work.batch.identityHash
            if (pendingRetries[id] !== self) return
            // Best effort: if the queue is saturated, drop the retry without pausing all clients.
            if (waiting.containsKey(id) || waiting.size >= capacity) return
            waiting[id] = work
        }
        wake.trySend(Unit)
    }

    private fun scheduleRetry(nextWork: QueuedOperationalWork, retry: RetryDirective) {
        val conversationId = nextWork.batch.identityHash
        val retryAt = retry.nextAttemptAt
        val waitMs = computeRetryWaitMs(retry, now())
        val retryJob = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                keepAwake(waitMs + RETRY_WAKE_LOCK_BUFFER_MS) {
                    delay(waitMs)
                    // Guard against minor nanoTime vs wall-clock skew so claimOutbox sees now() >= nextAttemptAt.
                    if (retry.delayMs == null) {
                        val remaining = retryAt - now()
                        if (remaining in 1L..50L) delay(remaining)
                    }
                }
                val deliveredWork = if (!retry.futureSkew && !retry.trayRetry) {
                    nextWork.copy(backoffElapsed = true)
                } else {
                    nextWork
                }
                if (!closed.get() && self != null) requeueRetry(deliveredWork, self)
            } finally {
                if (self != null) pendingRetries.remove(conversationId, self)
            }
        }
        // Registered under the lock, together with the checks that make it worth having: a newer snapshot of this
        // conversation (already waiting, or that arrived while this one was processed) makes this retry stale.
        val register = synchronized(lock) {
            val superseded = inFlightSuperseded && inFlight?.batch?.identityHash == conversationId
            if (closed.get() || superseded || waiting.containsKey(conversationId)) {
                false
            } else {
                pendingRetries.put(conversationId, retryJob)?.cancel()
                true
            }
        }
        if (register) retryJob.start() else retryJob.cancel()
    }

    fun resetState() {
        val snapshot = synchronized(lock) {
            cacheLoaded = true
            waiting.clear()
            firstSeenAt.clear()
            ownMemory.clear()
            snapshotGeneration += 1L
            persistedGeneration = snapshotGeneration
            if (inFlight != null) inFlightSuperseded = true
            inFlightRedeliverable = false
            inFlightSameSnapshotSeen = false
            pendingRetries.values.toList().also { pendingRetries.clear() }
        }
        snapshot.forEach { it.cancel() }
        cacheStore?.clear()
    }

    fun close() {
        synchronized(lock) { closed.set(true) }
        val snapshot = pendingRetries.values.toList()
        pendingRetries.clear()
        snapshot.forEach { it.cancel() }
        wake.close()
        persistWake.close()
    }

    suspend fun stopAndJoin() {
        synchronized(lock) { closed.set(true) }
        val snapshot = pendingRetries.values.toList()
        pendingRetries.clear()
        snapshot.forEach { it.cancel() }
        wake.close()
        persistWake.close()
        consumer.cancelAndJoin()
        snapshot.forEach { it.join() }
        persistJob?.join()
    }

    companion object {
        /** Conversations waiting (not notifications). */
        internal const val MAX_QUEUE_CAPACITY = 2_048
        internal const val MAX_RETRIES = 2
        internal const val MAX_SKEW_RETRIES = 2
        internal const val MAX_TRAY_RETRIES = 2
        internal const val MAX_RETRY_DELAY_MS = 5_000L
        private const val RETRY_WAKE_LOCK_BUFFER_MS = 5_000L
        private const val MAX_CARRIED_OWN_EVENTS = 25
        private const val MAX_RECEIPTS = 65_536
        /** Conversations whose own events are remembered after the worker took them; each is forgotten after 30 min. */
        private const val MAX_REMEMBERED_CONVERSATIONS = 256

        internal fun computeRetryWaitMs(retry: RetryDirective, nowMs: Long): Long {
            val maxDelayMs = if (retry.futureSkew) {
                MAX_RETRY_DELAY_MS + OperationalMessageProcessor.FUTURE_SKEW_BUFFER_MS
            } else {
                MAX_RETRY_DELAY_MS
            }
            val rawDelay = retry.delayMs ?: run {
                if (retry.nextAttemptAt <= nowMs) {
                    1L
                } else {
                    val diff = retry.nextAttemptAt - nowMs
                    if (diff < 0L) maxDelayMs else diff
                }
            }
            return rawDelay.coerceIn(1L, maxDelayMs)
        }
    }
}

internal suspend fun measurePacingWaitMs(
    elapsedClock: () -> Long,
    beforeSend: suspend () -> Unit,
): Long {
    val started = elapsedClock()
    beforeSend()
    val finished = elapsedClock()
    val raw = if (finished < started) {
        0L
    } else {
        val diff = finished - started
        if (diff < 0L) Long.MAX_VALUE else diff
    }
    return raw.coerceIn(0L, ReplyPacing.MAX_DELAY_MS + 1_000L)
}

internal suspend fun deliverOperationalReply(
    bindings: ConversationBindings,
    settings: MessagingSettings,
    expected: ConversationBinding?,
    conversationId: String,
    now: () -> Long,
    extraPermitted: () -> Boolean,
    effect: () -> SendResult,
): SendResult {
    if (expected == null) return SendResult.Unavailable("Conversa não vinculada")
    var quotaOutcome = OperationalQuotaResult.ALLOWED
    val delivery = bindings.deliverIfCurrent(
        expected = expected,
        permitted = {
            val baseOk = settings.operationalEnabled && !settings.isPausedAsStored() && settings.listenerConnected && extraPermitted()
            if (!baseOk) {
                false
            } else {
                val outcome = settings.claimOperationalReplyOutcomeIfActive(conversationId, now(), expected.automationSince)
                if (outcome == null) {
                    false
                } else {
                    quotaOutcome = outcome
                    quotaOutcome == OperationalQuotaResult.ALLOWED
                }
            }
        },
        effect = effect,
    )
    return when (quotaOutcome) {
        OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT -> {
            bindings.pauseIfCurrent(expected, needsAttention = true, now = now())
            SendResult.Unavailable(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON)
        }
        OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT -> {
            bindings.pauseIfCurrent(expected, needsAttention = true, now = now())
            SendResult.Unavailable(MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON)
        }
        OperationalQuotaResult.GLOBAL_HOURLY_LIMIT ->
            SendResult.Unavailable(MessagingSettings.HOURLY_LIMIT_DIAGNOSTIC)
        OperationalQuotaResult.REJECTED ->
            SendResult.Unavailable(MessagingSettings.RATE_LIMIT_UNAVAILABLE_REASON)
        OperationalQuotaResult.ALLOWED -> delivery
    }
}

/**
 * Records an operational send result only when the outcome is terminal (no further retry scheduled),
 * so a single unavailable message never consumes all global failure strikes across its own retries.
 */
internal fun isRedeliverableOperationalOutcome(
    result: SendResult?,
    snapshotMismatchSeen: Boolean,
    trayUnreadableSeen: Boolean,
    unreadableInSend: Boolean,
): Boolean = when {
    result == null -> snapshotMismatchSeen || trayUnreadableSeen
    result is SendResult.Unavailable && !MessagingSettings.isQuotaUnavailable(result) ->
        unreadableInSend ||
            result.reason == "Notificação substituída" ||
            result.reason == "Notificação atualizada" ||
            result.reason == "Notificação indisponível" ||
            (result.reason == "Vínculo ou autorização alterados" && snapshotMismatchSeen)
    else -> false
}

internal suspend fun finalizeOperationalAttempt(
    result: SendResult?,
    work: QueuedOperationalWork,
    settings: MessagingSettings,
    canRetry: suspend () -> Boolean,
    findPendingRetryAt: suspend () -> Long?,
    futureSkewRetryAt: Long? = null,
    onFutureSkewExhausted: (suspend () -> Unit)? = null,
): RetryDirective? {
    if (result == null && futureSkewRetryAt != null) {
        if (work.skewAttempt < OperationalEventDispatcher.MAX_SKEW_RETRIES && canRetry()) {
            return RetryDirective(futureSkewRetryAt, futureSkew = true)
        }
        if (work.skewAttempt >= OperationalEventDispatcher.MAX_SKEW_RETRIES) {
            if (onFutureSkewExhausted != null) {
                onFutureSkewExhausted()
            } else if (work.batch.events.any { !it.own && !it.media }) {
                val label = work.batch.displayLabel.trim().ifBlank { "Conversa" }
                settings.diagnostic("${OperationalMessageProcessor.FUTURE_TIMESTAMP_SILENCE_REASON} ($label)")
            }
        }
        return null
    }
    val retry = if (
        result is SendResult.Unavailable &&
        !MessagingSettings.isQuotaUnavailable(result) &&
        work.attempt < OperationalEventDispatcher.MAX_RETRIES &&
        canRetry()
    ) {
        findPendingRetryAt()?.let { RetryDirective(it) }
    } else {
        null
    }
    if (result != null && retry == null) {
        settings.recordOperationalResult(result)
    }
    return retry
}

internal suspend fun findOperationalPendingRetryAt(
    db: AppDatabase,
    batch: OperationalBatch,
    carriedOutboxId: String? = null,
    allowZeroNextAttempt: Boolean = false,
): Long? {
    val batchOutboxIds = batch.events.asSequence()
        .filter { !it.own && !it.media }
        .map { "reply:${it.eventKey}" }
        .toSet()
    if (batchOutboxIds.isEmpty()) return null
    val session = db.dao().conversation(batch.identityHash)
    val activePromptSession = session != null && !session.paused && session.step != "HUMAN"
    return db.dao().pendingOutboxForConversation(batch.identityHash)
        // O aviso/lembrete do pedido de barbeiro ou um prompt preservado (lista reconstruída, pergunta do nome)
        // que saiu de carona neste lote tem o id do balão em que foi criado, não o de agora.
        .firstOrNull {
            val matchesBatch = it.id in batchOutboxIds ||
                (carriedOutboxId != null && it.id == carriedOutboxId) ||
                HumanWaiting.isNotice(it.deduplicationKey) ||
                (activePromptSession &&
                    !it.deduplicationKey.startsWith(PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX))
            matchesBatch && it.attempts in 0..2 && (it.nextAttemptAt > 0L || (allowZeroNextAttempt && it.nextAttemptAt == 0L))
        }
        ?.nextAttemptAt
}

internal sealed interface TrayNotificationLookup {
    data class Found(val notification: StatusBarNotification) : TrayNotificationLookup
    data object Missing : TrayNotificationLookup
    data object Unreadable : TrayNotificationLookup
}

/**
 * Separa "li a bandeja e a notificação não está mais lá" ([TrayNotificationLookup.Missing]) de
 * "não consegui ler a bandeja" ([TrayNotificationLookup.Unreadable]: `activeNotifications` nulo ou exceção).
 * Só `Missing` conta como notificação dispensada pelo dono/WhatsApp.
 */
internal fun lookupTrayNotification(
    notificationKey: String,
    readActiveNotifications: () -> Array<StatusBarNotification>?,
    onUnreadable: () -> Unit = {},
): TrayNotificationLookup = try {
    val active = readActiveNotifications()
    if (active == null) {
        TrayNotificationLookup.Unreadable
    } else {
        val found = active.firstOrNull { it.key == notificationKey }
        if (found != null) TrayNotificationLookup.Found(found) else TrayNotificationLookup.Missing
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RemoteException) {
    onUnreadable()
    TrayNotificationLookup.Unreadable
} catch (_: RuntimeException) {
    onUnreadable()
    TrayNotificationLookup.Unreadable
}

class WhatsAppNotificationService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Pair<IncomingMessage, Notification>>(32)
    private val settings by lazy { MessagingSettings(this, now = { clock() }) }
    private val dispatcherLock = Any()
    @Volatile private var operationalDispatcher: OperationalEventDispatcher? = null
    private val maintenanceResetHook: () -> Unit = {
        synchronized(dispatcherLock) { operationalDispatcher }?.resetState()
        try {
            watchState().clearBlindWindow()
            BlindWindowNotice(applicationContext).clear()
        } catch (_: RuntimeException) { }
    }
    @Volatile private var serviceDestroyed = false
    @Volatile private var fatalPauseFailed = false
    internal var databaseProvider: (() -> AppDatabase)? = null
    internal var cacheStoreProvider: (() -> DispatcherCacheStore)? = null
    private val db by lazy { databaseProvider?.invoke() ?: AppDatabase.open(this) }
    internal var replyPacing: ReplyPacing = ReplyPacing.Default
    internal var profileSerialProvider: ((UserHandle) -> Long)? = null
    internal var activeNotificationsProvider: (() -> Array<StatusBarNotification>?)? = null
    internal var operationalAttemptHandler: (suspend (QueuedOperationalWork) -> RetryDirective?)? = null
    internal var rebindRequester: ((ComponentName) -> Unit)? = null
    /** Costura de teste: relógio usado pelo sinal de vida, janela de cegueira, fila e processador. */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis
    /** Costura de teste: relógio monotônico usado para medir esperas de cadência sem salto de hora de parede. */
    @Volatile internal var elapsedClock: () -> Long = SystemClock::elapsedRealtime

    private fun watchState(): RobotWatchState = RobotWatchState(applicationContext, now = { clock() })

    private fun recordAliveSignal(force: Boolean = false) {
        try {
            val state = watchState()
            // Sem horário: o relógio é lido dentro da trava do sinal de vida (ver [RobotWatchState.recordAlive]).
            state.recordAlive(force = force)
            state.clearBlindWindowIfExpired(clock())
        } catch (_: RuntimeException) { }
    }

    private data class TraySweepSnapshot(
        val notificationKey: String,
        val eventKeys: List<String>,
    )

    private data class SweepTriggerBudget(
        val snapshot: TraySweepSnapshot,
        val cycles: Int,
        val exhausted: Boolean = false,
    )

    /** Costura de teste: expõe o job de persistência assíncrona do snapshot do despachante. */
    internal fun currentPersistJobForTest(): Job? =
        synchronized(dispatcherLock) { operationalDispatcher }?.currentPersistJobForTest()

    /** Costura de teste: atrasos das releituras quando activeNotifications falha ou vem nulo na reconexão ou ao esgotar tentativas. */
    @Volatile
    internal var reconnectSweepRetryDelaysMs: List<Long> = RECONNECT_SWEEP_RETRY_DELAYS_MS
    private val sweepLock = Any()
    // Ler a bandeja e pôr na fila é um passo só: sem isto, o retrato lido há pouco entraria por cima da mensagem que
    // acabou de chegar, seria descartado por não bater com a bandeja, e o cliente ficaria sem resposta.
    private val trayOrderLock = Any()
    @Volatile private var reconnectSweepJob: Job? = null
    // Bandeja que oscila: a releitura seguinte parte da próxima espera, senão o robô releria tudo a cada poucos segundos.
    private var nextSweepStep = 0
    private var lastGoodSweepAt = -1L
    private var consecutiveGoodSweeps = 0
    private val sweepBudgetsByConversation = LinkedHashMap<String, SweepTriggerBudget>()

    private fun traySweepSnapshot(notificationKey: String, batch: OperationalBatch): TraySweepSnapshot =
        TraySweepSnapshot(notificationKey = notificationKey, eventKeys = batch.events.map { it.eventKey })

    private fun putSweepBudgetLocked(conversationId: String, budget: SweepTriggerBudget) {
        sweepBudgetsByConversation.remove(conversationId)
        sweepBudgetsByConversation[conversationId] = budget
        while (sweepBudgetsByConversation.size > MAX_SWEEP_BUDGET_CONVERSATIONS) {
            val oldest = sweepBudgetsByConversation.entries.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
    }

    private fun isExhaustedSweepSnapshot(conversationId: String, snapshot: TraySweepSnapshot): Boolean =
        synchronized(sweepLock) {
            val budget = sweepBudgetsByConversation[conversationId]
            budget != null && budget.exhausted && budget.snapshot == snapshot
        }

    private fun cancelTraySweep() {
        val job = synchronized(sweepLock) {
            nextSweepStep = 0
            lastGoodSweepAt = -1L
            consecutiveGoodSweeps = 0
            sweepBudgetsByConversation.clear()
            reconnectSweepJob.also { reconnectSweepJob = null }
        }
        job?.cancel()
    }

    // Releitura tardia única: não acumula corrotinas, encerra na primeira leitura boa e avisa no diagnóstico se esgotar.
    private fun scheduleTraySweep(triggerWork: QueuedOperationalWork? = null) {
        val delays = reconnectSweepRetryDelaysMs
        var budgetExhausted = false
        val jobToStart = synchronized(sweepLock) {
            if (serviceDestroyed || !isCurrentConnectedInstance()) return
            if (reconnectSweepJob?.isCompleted == false) return
            val sinceGoodSweep = if (lastGoodSweepAt >= 0L) clock() - lastGoodSweepAt else -1L
            val withinMemory = sinceGoodSweep in 0..SWEEP_BACKOFF_MEMORY_MS
            if (!withinMemory) {
                nextSweepStep = 0
                consecutiveGoodSweeps = 0
            }
            val maxSnapshotCycles = delays.size.coerceAtLeast(1)
            val maxGlobalCycles = maxOf(delays.size, MAX_GLOBAL_CONSECUTIVE_SWEEPS)
            if (triggerWork != null) {
                val conversationId = triggerWork.batch.identityHash
                val snapshot = traySweepSnapshot(triggerWork.notificationKey, triggerWork.batch)
                val existing = sweepBudgetsByConversation[conversationId]
                val previousCycles = if (existing != null && existing.snapshot == snapshot) existing.cycles else 0
                if (previousCycles >= maxSnapshotCycles || consecutiveGoodSweeps >= maxGlobalCycles) {
                    if (previousCycles >= maxSnapshotCycles) {
                        putSweepBudgetLocked(
                            conversationId,
                            SweepTriggerBudget(snapshot = snapshot, cycles = previousCycles, exhausted = true),
                        )
                    }
                    budgetExhausted = true
                    return@synchronized null
                }
                putSweepBudgetLocked(
                    conversationId,
                    SweepTriggerBudget(snapshot = snapshot, cycles = previousCycles + 1, exhausted = false),
                )
            } else if (consecutiveGoodSweeps >= maxGlobalCycles) {
                budgetExhausted = true
                return@synchronized null
            }
            // Em listas curtas de teste (<= 2 esperas) para no penúltimo passo; em produção (5 esperas) avança até 120 s (sem WakeLock).
            val maxStart = if (delays.size <= 2) (delays.lastIndex - 1).coerceAtLeast(0) else delays.lastIndex
            val firstStep = if (withinMemory) nextSweepStep.coerceIn(0, maxStart) else 0
            scope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    for (step in firstStep..delays.lastIndex) {
                        val delayMs = delays[step]
                        // Com a tela apagada o celular dormiria no meio da espera curta e a mensagem venceria sem resposta.
                        if (delayMs <= SWEEP_AWAKE_LIMIT_MS) withCpuAwake(delayMs + 5_000L) { delay(delayMs) } else delay(delayMs)
                        if (serviceDestroyed || !isCurrentConnectedInstance()) return@launch
                        val read = synchronized(trayOrderLock) {
                            readActiveNotificationsOrNull()?.also { retry ->
                                synchronized(sweepLock) {
                                    if (reconnectSweepJob === self) {
                                        nextSweepStep = step + 1
                                        lastGoodSweepAt = clock()
                                        consecutiveGoodSweeps += 1
                                    }
                                }
                                retry.sortedBy { it.postTime }.forEach { sbn ->
                                    handlePosted(sbn, skipExhaustedSweepSnapshot = true)
                                }
                            }
                        }
                        if (read != null) return@launch
                    }
                    if (!serviceDestroyed && isCurrentConnectedInstance()) {
                        settings.diagnostic(TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC)
                    }
                } finally {
                    synchronized(sweepLock) {
                        if (reconnectSweepJob === self) reconnectSweepJob = null
                    }
                }
            }.also { reconnectSweepJob = it }
        }
        if (budgetExhausted) {
            if (!serviceDestroyed && isCurrentConnectedInstance()) {
                settings.diagnostic(TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC)
            }
            return
        }
        jobToStart?.start()
    }

    /** Costura de teste: simula fila operacional indisponível com o serviço ainda vivo. */
    internal fun closeOperationalDispatcherForTest() {
        val dispatcher = synchronized(dispatcherLock) {
            operationalDispatcher.also { operationalDispatcher = null }
        }
        dispatcher?.close()
    }

    private fun readActiveNotificationsOrNull(): Array<StatusBarNotification>? = try {
        val provider = activeNotificationsProvider
        if (provider != null) provider() else activeNotifications
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RemoteException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun isCurrentConnectedInstance(): Boolean = synchronized(activeInstanceLock) {
        activeInstance === this && settings.listenerConnected
    }

    /** Costura de teste: lê se o acesso às notificações está liberado (lança `RuntimeException` quando o sistema falha). */
    @Volatile
    internal var listenerAccessReader: () -> Boolean = {
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
    }
    internal val operationalDispatcherFatalHandled: Boolean get() = operationalDispatcher?.isFatalHandled == true
    private fun markListenerConnected(): Boolean = synchronized(activeInstanceLock) {
        if (serviceDestroyed) return false
        activeInstance = this
        settings.setListenerConnected(true)
        true
    }

    private fun clearListenerConnectedIfCurrent(skipIfDestroyed: Boolean = false): Boolean = synchronized(activeInstanceLock) {
        if (skipIfDestroyed && serviceDestroyed) return false
        if (activeInstance != null && activeInstance !== this) return false
        activeInstance = null
        settings.setListenerConnected(false)
        true
    }

    private fun serial(user: UserHandle): Long = profileSerialProvider?.invoke(user) ?: try {
        getSystemService(UserManager::class.java)?.getSerialNumberForUser(user) ?: -1L
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RemoteException) {
        -1L
    } catch (_: RuntimeException) {
        -1L
    }
    private suspend fun authorized(): Boolean {
        if (!isAndroidSupportedForRobot()) return false
        val activation = ActivationRuntime.get(this)
        activation.initialize()
        if (settings.paused || !settings.operationalEnabled || !settings.listenerConnected) return false
        return activation.view().automationAllowed
    }

    /** Leitura pura para uso dentro de `db.withTransaction`: zero E/S, zero `commit()`, zero `Mutex`. */
    private fun authorizedInTransaction(activation: ActivationController): Boolean {
        if (!isAndroidSupportedForRobot()) return false
        if (settings.isPausedAsStored() || !settings.operationalEnabled || !settings.listenerConnected) return false
        return activation.view().automationAllowed
    }

    /**
     * Entrega o aviso que a trava de segurança deixou gravado (3 falhas, limite da hora, fim da pausa) FORA dela.
     * Nunca lança: o aviso é um extra e jamais pode derrubar o robô.
     */
    private fun deliverPendingAlert() {
        try {
            RobotAlerts(applicationContext, now = { clock() }).drain(settings)
        } catch (error: RuntimeException) {
            Log.w("BarberFlow", "Aviso do robô não entregue: ${error.javaClass.simpleName}")
        }
    }

    private suspend fun processOperationalAttempt(work: QueuedOperationalWork): RetryDirective? =
        try {
            processOperationalAttemptCore(work)
        } finally {
            // A 3ª falha ou a 301ª resposta da hora acabaram de pausar o robô dentro da trava: agora, fora dela, avisa.
            deliverPendingAlert()
        }

    /**
     * Grava a fala do dono de um item que a bandeja não confirma (ou que o ouvinte caído não deixa conferir) e anota que o cliente
     * ficou sem resposta, para o "ok" ou o 1 seguinte não marcar o horário que ele pediu para mudar. Nunca responde.
     */
    private suspend fun recordOwnerSpeechOfStaleWork(work: QueuedOperationalWork) {
        // Lido ANTES de gravar: reler dentro do catch acusa o estado de depois da falha, e o ouvinte pode ter mudado no meio.
        val wasConnected = settings.listenerConnected
        val activation = ActivationRuntime.get(this)
        try {
            OperationalMessageProcessor(
                db = db,
                adapter = object : MessagingAdapter {
                    override suspend fun send(conversationId: String, body: String): SendResult =
                        SendResult.Unavailable("Notificação indisponível")
                },
                enabled = { authorized() },
                enabledInTransaction = { authorizedInTransaction(activation) },
                now = { clock() },
                settings = settings,
                // Sem isto o aviso "o robô não entendeu" ficava na bandeja depois de o dono já ter respondido.
                onOwnerNotice = { notice -> OwnerNoticeDelivery.deliver(applicationContext, db, notice) },
            ).recordOwnerSpeechOfStaleBatch(work.batch, work.carriedOwnEvents)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            // Com o ouvinte caído isto é um extra: falha ao gravar não pode virar parada fatal do robô (antes nada era gravado).
            if (wasConnected) throw error
            Log.w("BarberFlow", "Fala do dono não gravada com o ouvinte caído: ${error.javaClass.simpleName}")
        }
    }

    private suspend fun hasPendingConfirmationForBatch(batch: OperationalBatch): Boolean {
        val batchOutboxIds = batch.events.asSequence()
            .filter { !it.own && !it.media }
            .map { "reply:${it.eventKey}" }
            .toSet()
        if (batchOutboxIds.isEmpty()) return false
        return DataMaintenanceLock.withProcessingIfIdle {
            db.dao().pendingConfirmations(batch.identityHash).any { it.id in batchOutboxIds && it.attempts < 3 }
        } == true
    }

    private suspend fun hasPendingConfirmationForConversation(conversationId: String): Boolean =
        DataMaintenanceLock.withProcessingIfIdle {
            db.dao().pendingConfirmations(conversationId).isNotEmpty()
        } == true

    private suspend fun cancelPendingConfirmationsOfStaleWork(
        work: QueuedOperationalWork,
        allInConversation: Boolean = false,
    ) {
        val activation = ActivationRuntime.get(this)
        OperationalMessageProcessor(
            db = db,
            adapter = object : MessagingAdapter {
                override suspend fun send(conversationId: String, body: String): SendResult =
                    SendResult.Unavailable("Notificação indisponível")
            },
            enabled = { authorized() },
            enabledInTransaction = { authorizedInTransaction(activation) },
            now = { clock() },
            settings = settings,
        ).cancelPendingConfirmationsOfStaleBatch(work.batch, allInConversation = allInConversation)
    }

    private suspend fun processOperationalAttemptCore(work: QueuedOperationalWork): RetryDirective? {
        if (!settings.operationalEnabled) return null
        // Android unbound the listener (rebind, service teardown): the tray is not readable, so recording the message as
        // "robô desligado" in inbound_events would burn it for good. Leave the database alone; onListenerConnected re-reads
        // the active notifications and they come back through the queue.
        if (!settings.listenerConnected) {
            // Só a fala do dono entra no banco, e nunca a mensagem do cliente: se a notificação já foi dispensada, a releitura
            // não a traz de volta e a fala se perderia (o robô responderia por cima do dono); se ela só ficou ilegível, a
            // releitura traz a mesma fala, já gravada, que não pausa de novo.
            recordOwnerSpeechOfStaleWork(work)
            return null
        }
        if (!isAndroidSupportedForRobot()) {
            if (!settings.paused) settings.diagnostic(UNSUPPORTED_ANDROID_ROBOT_MESSAGE)
            return null
        }
        val batch = work.batch
        val notificationKey = work.notificationKey
        // A bandeja que não pôde ser lida (nula/exceção) NÃO é notificação dispensada: a resposta ainda vale e tenta de novo.
        val trayUnreadableSeen = AtomicBoolean(false)
        val trayUnreadableInSend = AtomicBoolean(false)
        val snapshotMismatchSeen = AtomicBoolean(false)
        var notificationDismissedChecked = false
        fun lookupCurrentWithTray(): Pair<TrayNotificationLookup, Array<StatusBarNotification>?> {
            var active: Array<StatusBarNotification>? = null
            val lookup = lookupTrayNotification(
                notificationKey = notificationKey,
                readActiveNotifications = {
                    val provider = activeNotificationsProvider
                    (if (provider != null) provider() else activeNotifications).also { active = it }
                },
                onUnreadable = {
                    settings.diagnostic("Notificações do Android indisponíveis no momento.")
                },
            ).also { if (it === TrayNotificationLookup.Unreadable) trayUnreadableSeen.set(true) }
            return lookup to active
        }
        fun matchesLookup(lookup: TrayNotificationLookup): Boolean? = try {
            when (lookup) {
                TrayNotificationLookup.Unreadable -> null
                TrayNotificationLookup.Missing -> {
                    snapshotMismatchSeen.set(true)
                    false
                }
                is TrayNotificationLookup.Found -> {
                    val current = lookup.notification
                    if (current.user != Process.myUserHandle()) {
                        snapshotMismatchSeen.set(true)
                        false
                    } else {
                        val userSerial = serial(current.user)
                        if (userSerial < 0L) {
                            trayUnreadableSeen.set(true)
                            settings.diagnostic("Notificações do Android indisponíveis no momento.")
                            null
                        } else {
                            val parsed = OperationalNotificationParser.parse(current.packageName, userSerial, current.notification)
                            val matched = parsed?.identityHash == batch.identityHash && parsed.events == batch.events
                            if (!matched) snapshotMismatchSeen.set(true)
                            matched
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RemoteException) {
            trayUnreadableSeen.set(true)
            settings.diagnostic("Notificações do Android indisponíveis no momento.")
            null
        } catch (_: RuntimeException) {
            trayUnreadableSeen.set(true)
            settings.diagnostic(TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC)
            null
        }
        fun currentMatches(): Boolean = matchesLookup(lookupCurrentWithTray().first) == true
        fun hasSameConversationOrUnreadable(active: Array<StatusBarNotification>?): Boolean? {
            if (active == null) return null
            var serialUnavailable = false
            for (sbn in active) {
                if (sbn.packageName != "com.whatsapp.w4b" ||
                    sbn.user != Process.myUserHandle() ||
                    sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
                ) {
                    continue
                }
                val same = try {
                    val userSerial = serial(sbn.user)
                    if (userSerial < 0L) {
                        serialUnavailable = true
                        trayUnreadableSeen.set(true)
                        false
                    } else {
                        OperationalNotificationParser.parse(sbn.packageName, userSerial, sbn.notification)
                            ?.identityHash == batch.identityHash
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RemoteException) {
                    false
                } catch (_: RuntimeException) {
                    false
                }
                if (same) return true
            }
            return if (serialUnavailable) null else false
        }
        fun goneFromTray(): Boolean {
            val (lookup, active) = lookupCurrentWithTray()
            if (matchesLookup(lookup) != false) return false
            return hasSameConversationOrUnreadable(active) == false
        }
        // O WhatsApp pode ter tirado a notificação só para pôr a seguinte: "sumiu" só vale se continuar assim 1 s depois.
        suspend fun stillGoneFromTray(): Boolean {
            delay(TRAY_UNREADABLE_RETRY_MS)
            return goneFromTray()
        }
        val (initialLookup, initialTray) = lookupCurrentWithTray()
        val initialMatch = matchesLookup(initialLookup)
        if (initialMatch != true) {
            // Bandeja ilegível por um instante (não "sumiu"): nada foi gravado ainda, relê em 1 s (o despachante limita as tentativas).
            // Na última tentativa o despachante descarta o pedido de nova leitura: segue o caminho normal, senão a fala do dono
            // nunca chega ao banco e confirmações já gravadas ficariam PENDING para sempre.
            if (trayUnreadableSeen.get() && work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES) {
                return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
            }
            // Notificação dispensada ou trocada antes do robô chegar: não responde, mas a fala do dono nela precisa pausar a
            // conversa NO BANCO (a memória da fila some se o serviço for recriado).
            recordOwnerSpeechOfStaleWork(work)
            // Notificação sumiu da bandeja (ou foi atualizada para algo rejeitado limpamente pelo parser) sem outra da mesma
            // conversa: encerra confirmação PENDING (também em lote novo que substituiu outro com confirmação pendente) e avisa o dono.
            val missingFromTray = initialMatch == false &&
                hasSameConversationOrUnreadable(initialTray) == false
            // Num lote novo, relê em 1 s antes de cancelar: o WhatsApp pode ter tirado a notificação só para pôr a seguinte.
            if (missingFromTray && work.trayAttempt == 0 && settings.listenerConnected &&
                hasPendingConfirmationForConversation(batch.identityHash)
            ) {
                return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
            }
            // Nas novas tentativas espera aqui mesmo: elas são contadas, e a última não ganha outra passada.
            val waitsReturn = missingFromTray && work.trayAttempt > 0 && settings.listenerConnected &&
                hasPendingConfirmationForConversation(batch.identityHash)
            val notificationMissing = waitsReturn && stillGoneFromTray()
            if (trayUnreadableSeen.get() && work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES) {
                return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
            }
            // Voltou a mesma notificação durante a espera: segue atendendo. Desistir aqui deixaria a confirmação parada.
            val cameBack = waitsReturn && !notificationMissing && currentMatches()
            if (!cameBack) {
                if ((trayUnreadableSeen.get() || notificationMissing) && settings.listenerConnected) {
                    // Chega aqui só com sumiço confirmado ou bandeja ilegível: `waitsReturn` encerra também confirmações de lotes anteriores.
                    cancelPendingConfirmationsOfStaleWork(work, allInConversation = waitsReturn)
                }
                if (trayUnreadableSeen.get() && authorized()) {
                    scheduleTraySweep(work)
                }
                return null
            }
        }
        val bindings = ConversationBindings(db)
        val state = watchState()
        val (blindFrom, blindUntil) = state.activeBlindWindow(clock())
        val effectiveReceivedAt = resolveOperationalReceivedAt(db, batch.events, work.receivedAt)
        var expectedBinding: ConversationBinding? = null
        var pacingElapsedMs = 0L
        val pacedRunner = ReplyPacing {
            val waited = measurePacingWaitMs(elapsedClock) { replyPacing.beforeSend() }
            pacingElapsedMs = (pacingElapsedMs + waited).coerceAtMost(OperationalAndroidAdapter.MAX_PACING_EXTENSION_MS)
        }
        // Capturado fora de qualquer transação SQLite para não reexecutar limpeza/IPC se instance ainda for null.
        val activation = ActivationRuntime.get(this)
        val adapter = OperationalAndroidAdapter(
            applicationContext,
            batch,
            notificationKey,
            currentNotification = {
                trayUnreadableInSend.set(false)
                when (val lookup = lookupCurrentWithTray().first) {
                    is TrayNotificationLookup.Found -> lookup.notification
                    TrayNotificationLookup.Missing -> null
                    TrayNotificationLookup.Unreadable -> {
                        // Marca leitura falhada durante envio sem lançar SecurityException, preservando o contrato 0.5.80
                        // (OutboxDispatcher agenda retryOutbox com attempts=1/nextAttemptAt>0 e late sweep recupera).
                        trayUnreadableInSend.set(true)
                        null
                    }
                }
            },
            profileSerial = ::serial,
            authorized = { authorized() },
            deliver = { effect ->
                val activeOutboxSend = currentCoroutineContext()[OutboxSend]
                deliverOperationalReply(
                    bindings = bindings,
                    settings = settings,
                    expected = expectedBinding,
                    conversationId = batch.identityHash,
                    now = { clock() },
                    extraPermitted = {
                        if (!activation.view().automationAllowed) {
                            trayUnreadableInSend.set(false)
                            false
                        } else {
                            val matched = matchesLookup(lookupCurrentWithTray().first)
                            if (matched == null) {
                                trayUnreadableInSend.set(true)
                                activeOutboxSend?.trayUnreadable?.set(true)
                                false
                            } else {
                                trayUnreadableInSend.set(false)
                                matched
                            }
                        }
                    },
                    effect = effect,
                )
            },
            now = { clock() },
            maxEventAgeMs = { OperationalAndroidAdapter.MAX_EVENT_AGE_MS + pacingElapsedMs },
            eventReceivedAt = effectiveReceivedAt,
            blindFrom = blindFrom,
            blindUntil = blindUntil,
        )
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = adapter,
            enabled = { authorized() },
            enabledInTransaction = { authorizedInTransaction(activation) },
            now = { clock() },
            onDispatch = { expectedBinding = it },
            settings = settings,
            replyPacing = pacedRunner,
            snapshotCurrent = { currentMatches() },
            notificationDismissed = {
                notificationDismissedChecked = true
                goneFromTray() && stillGoneFromTray()
            },
            resetBackoffOnEmpty = work.attempt == 0 || work.backoffElapsed,
            onOwnerNotice = { notice -> OwnerNoticeDelivery.deliver(applicationContext, db, notice) },
            blindWindow = { at -> state.activeBlindWindow(at) },
            blindResumeAt = { at -> state.activeBlindResumeAt(at) },
            blindSegments = { at -> state.activeBlindSegments(at) },
            onBlindOverdue = { conversationId, displayName, windowFrom ->
                BlindWindowNotice(applicationContext).record(windowFrom, conversationId, displayName)
            },
            allowOutboxRetry = work.attempt < OperationalEventDispatcher.MAX_RETRIES,
        )
        // Inicializa licença e libera eventual pausa horária vencida FORA de qualquer transação SQLite.
        activation.initialize()
        settings.releaseExpiredHourlyLimitPauseIfNeeded()
        val result = processor.process(batch, effectiveReceivedAt, work.carriedOwnEvents)
        val unreadableInSend = trayUnreadableInSend.get() &&
            result is SendResult.Unavailable &&
            !MessagingSettings.isQuotaUnavailable(result)
        if (unreadableInSend &&
            work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES &&
            authorized()
        ) {
            return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
        }
        val directive = finalizeOperationalAttempt(
            result = result,
            work = work,
            settings = settings,
            canRetry = { !unreadableInSend && authorized() && (currentMatches() || trayUnreadableSeen.get()) },
            findPendingRetryAt = { findOperationalPendingRetryAt(db, batch, processor.lastCarriedOutboxId) },
            futureSkewRetryAt = processor.futureSkewRetryAt,
            onFutureSkewExhausted = { processor.recordFutureSkewSilence(batch) },
        )
        if (result == SendResult.Sent && !trayUnreadableSeen.get()) {
            synchronized(sweepLock) {
                sweepBudgetsByConversation.remove(batch.identityHash)
                consecutiveGoodSweeps = 0
            }
        }
        val redeliverableOutcome = directive == null &&
            processor.futureSkewRetryAt == null &&
            isRedeliverableOperationalOutcome(
                result = result,
                snapshotMismatchSeen = snapshotMismatchSeen.get(),
                trayUnreadableSeen = trayUnreadableSeen.get(),
                unreadableInSend = unreadableInSend,
            )
        // A espera terminou (ou a 1ª confirmação saiu), a bandeja falhou na leitura e restou resposta/confirmação PENDING:
        // tenta de novo enquanto houver tentativas; sem novas tentativas, encerra confirmações pendentes e avisa o dono.
        val currentDispatcher = synchronized(dispatcherLock) { operationalDispatcher }
        var cancelledOrphanConfirmations = false
        if (directive == null && processor.futureSkewRetryAt == null && trayUnreadableSeen.get()) {
            val canScheduleRetry = work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES && authorized()
            val needsRetry = result == null || (result == SendResult.Sent && hasPendingConfirmationForBatch(batch)) || unreadableInSend
            if (needsRetry && canScheduleRetry) {
                return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
            }
            if (!canScheduleRetry && settings.listenerConnected) {
                if (redeliverableOutcome) {
                    currentDispatcher?.setInFlightRedeliverable(work, true)
                }
                cancelledOrphanConfirmations = true
                processor.cancelPendingConfirmationsOfStaleBatch(batch)
                val stillNeedsLateSweep = result == null || (
                    result is SendResult.Unavailable &&
                        !MessagingSettings.isQuotaUnavailable(result) &&
                        findOperationalPendingRetryAt(
                            db,
                            batch,
                            processor.lastCarriedOutboxId,
                            allowZeroNextAttempt = unreadableInSend,
                        ) != null
                    )
                if (stillNeedsLateSweep && authorized()) {
                    scheduleTraySweep(work)
                }
            }
        }
        if (!cancelledOrphanConfirmations && redeliverableOutcome) {
            currentDispatcher?.setInFlightRedeliverable(work, true)
        }
        // Caminho A (0.5.102 #1): notificação sumiu ou virou inválida entre initialLookup e snapshotCurrent()
        // dentro de OperationalMessageProcessor.process() (StaleBatchException / snapshotMismatchSeen=true,
        // trayUnreadableSeen=false, result=null). Sem isto, confirmações PENDING ficavam órfãs sem aviso.
        if (result == null &&
            directive == null &&
            processor.futureSkewRetryAt == null &&
            snapshotMismatchSeen.get() &&
            !trayUnreadableSeen.get() &&
            !notificationDismissedChecked &&
            settings.listenerConnected &&
            hasPendingConfirmationForConversation(batch.identityHash)
        ) {
            val confirmationGone = goneFromTray() && stillGoneFromTray()
            if (trayUnreadableSeen.get()) {
                val canScheduleRetry = work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES && authorized()
                if (canScheduleRetry) {
                    return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
                }
                if (settings.listenerConnected) {
                    cancelPendingConfirmationsOfStaleWork(work, allInConversation = false)
                    if (authorized()) scheduleTraySweep(work)
                }
            } else if (confirmationGone) {
                if (settings.listenerConnected) {
                    cancelPendingConfirmationsOfStaleWork(work, allInConversation = true)
                }
            } else if (work.trayAttempt < OperationalEventDispatcher.MAX_TRAY_RETRIES && authorized() && currentMatches()) {
                return RetryDirective(clock() + TRAY_UNREADABLE_RETRY_MS, trayRetry = true, delayMs = TRAY_UNREADABLE_RETRY_MS)
            }
        }
        return directive
    }

    private suspend fun <T> withCpuAwake(
        timeoutMs: Long = WAKE_LOCK_TIMEOUT_MS,
        block: suspend () -> T,
    ): T {
        val wakeLock: PowerManager.WakeLock? = try {
            val powerManager: PowerManager? = getSystemService(PowerManager::class.java)
            val lock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            if (lock != null) {
                lock.setReferenceCounted(false)
                lock.acquire(timeoutMs)
            }
            lock
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        return try {
            block()
        } finally {
            if (wakeLock != null) {
                try {
                    if (wakeLock.isHeld) wakeLock.release()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RemoteException) {
                } catch (_: RuntimeException) {
                }
            }
        }
    }

    private fun createOperationalDispatcher(): OperationalEventDispatcher = OperationalEventDispatcher(
        scope = scope,
        now = { clock() },
        onFatalError = {
            Log.e("BarberFlow", "Falha operacional; automação interrompida sem repetição de envio.")
            try {
                // Se a dona já tinha pausado, não há novidade para avisar. A pausa da hora conta como "rodando": o erro
                // fatal a troca por uma pausa que não volta sozinha, e o aviso quieto "volta às HH:mm" ficaria mentindo.
                val wasRunning = settings.pauseForSafety()
                settings.diagnostic("Automação pausada após falha. Confira a conversa antes de retomar.")
                if (wasRunning) {
                    RobotAlerts(applicationContext, now = { clock() }).raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) }
                }
            } catch (_: RuntimeException) {
                fatalPauseFailed = true
                clearListenerConnectedIfCurrent()
                Log.e("BarberFlow", "Não foi possível persistir a pausa; serviço interrompido.")
            }
        },
        keepAwake = { timeoutMs, block -> withCpuAwake(timeoutMs, block) },
        cacheStore = cacheStoreProvider?.invoke() ?: FileDispatcherCacheStore.forContext(applicationContext),
        processAttempt = { work -> withCpuAwake { operationalAttemptHandler?.invoke(work) ?: processOperationalAttempt(work) } },
    )

    private fun ensureOperationalDispatcher(): OperationalEventDispatcher? = synchronized(dispatcherLock) {
        if (serviceDestroyed || fatalPauseFailed) return null
        val current = operationalDispatcher ?: return null
        if (!current.isClosed) return current
        if (!current.isFatalHandled || settings.pausedAsStored) return current
        createOperationalDispatcher().also { operationalDispatcher = it }
    }

    override fun onCreate() {
        super.onCreate()
        synchronized(dispatcherLock) {
            serviceDestroyed = false
            fatalPauseFailed = false
            operationalDispatcher = createOperationalDispatcher()
        }
        DataMaintenanceLock.addMaintenanceHook(maintenanceResetHook)
        scope.launch {
            for ((message, notification) in events) {
                try {
                    val adapter = AndroidMessagingAdapter(applicationContext) { conversation ->
                        if (conversation == message.conversationId) notification else null
                    }
                    TestReplyProcessor(settings, adapter).process(message)
                } catch (_: IllegalStateException) {
                    // Persistence failure: stop consuming before any additional external effect.
                    Log.e("BarberFlow", "Armazenamento de segurança indisponível; processamento interrompido.")
                    clearListenerConnectedIfCurrent()
                    events.close()
                    break
                }
            }
        }
    }

    override fun onListenerConnected() {
        if (serviceDestroyed) return
        cancelTraySweep()
        if (!markListenerConnected()) return
        try {
            val state = watchState()
            val heartbeat = recordListenerConnected(settings, state)
            if (heartbeat.opened) {
                val duration = state.lastBlindDurationMs
                Log.i("BarberFlow", "Janela de cegueira aberta: $duration ms")
                RobotDiary(applicationContext, now = { clock() }).recordOutage(from = heartbeat.at - duration, durationMs = duration)
            }
        } catch (error: RuntimeException) {
            Log.w("BarberFlow", "Não consegui atualizar janela de cegueira: ${error.javaClass.simpleName}")
        }
        if (serviceDestroyed) return
        robotIsBack()
        val active = synchronized(trayOrderLock) {
            readActiveNotificationsOrNull()?.also { read -> read.sortedBy { it.postTime }.forEach { handlePosted(it) } }
        }
        if (active != null) return
        // A bandeja falhou ou veio nula logo na reconexão: o que chegou com o robô fora ainda está lá. Relê após atrasos
        // crescentes (uma notificação repetida é normal: a fila e o processador já descartam o que foi visto).
        scheduleTraySweep()
    }
    override fun onListenerDisconnected() {
        if (serviceDestroyed) return
        val cleared = clearListenerConnectedIfCurrent(skipIfDestroyed = true)
        cancelTraySweep()
        if (!cleared || serviceDestroyed) return
        recordAliveSignal(force = true)
        RobotDiary(applicationContext, now = { clock() }).recordDisconnected()
        settings.diagnostic(LISTENER_DISCONNECTED_DIAGNOSTIC)
        // `null` = o sistema falhou ao responder: NÃO é "permissão tirada". Sem prova, não avisa e ainda pede para religar.
        val hasPermission: Boolean? = try {
            listenerAccessReader()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        if (hasPermission == false) {
            // O celular tirou a permissão de ler as mensagens: sem ela o Android não religa nada sozinho, então avisa já.
            // Robô pausado pela dona ou nunca ligado: não há o que avisar. A pausa da hora volta sozinha: ali avisa.
            try {
                if (settings.operationalEnabled && (!settings.pausedAsStored || settings.pausedOnlyForHourlyLimit())) {
                    RobotAlerts(applicationContext, now = { clock() }).raise(RobotAlertKind.PERMISSAO) { settings.alertStillApplies(RobotAlertKind.PERMISSAO) }
                }
            } catch (error: RuntimeException) {
                Log.w("BarberFlow", "Aviso de permissão não entregue: ${error.javaClass.simpleName}")
            }
        }
        if (hasPermission != false) {
            val component = ComponentName(this, WhatsAppNotificationService::class.java)
            try {
                val customRebind = rebindRequester
                if (customRebind != null) {
                    customRebind(component)
                } else {
                    NotificationListenerService.requestRebind(component)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RemoteException) {
            } catch (_: RuntimeException) { }
        }
    }

    /**
     * O ouvinte voltou a ficar conectado: se o robô está ligado, o aviso de parada acabou; o vigia recomeça a contar
     * do zero; o modo "robô ligado" e o alarme do vigia são garantidos. Nada daqui pode derrubar a conexão.
     */
    private fun robotIsBack() {
        try {
            RobotWatchState(applicationContext, now = { clock() }).disconnectedStrikes = 0
            val alerts = RobotAlerts(applicationContext, now = { clock() })
            alerts.drain(settings)
            alerts.clearIfRunning(settings)
            if (settings.operationalEnabled) {
                BlindWindowNotice(applicationContext, now = { clock() }).retryPending()
            }
            KeepAlive.start(applicationContext)
            RobotWatchdog.ensureArmed(applicationContext)
        } catch (error: RuntimeException) {
            Log.w("BarberFlow", "Não consegui atualizar o aviso do robô: ${error.javaClass.simpleName}")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Instância já destruída recebendo notificação atrasada do Android (o Handler do sistema não é limpo no
        // onDestroy): não grava sinal de vida nem pausa o robô; a instância nova relê a bandeja em onListenerConnected.
        if (serviceDestroyed) return
        recordAliveSignal()
        synchronized(trayOrderLock) { handlePosted(sbn) }
        // Uma pausa da hora que terminou sozinha avisa o fim aqui (a trava só grava; quem fala com o sistema é fora dela).
        deliverPendingAlert()
    }

    private fun handlePosted(
        sbn: StatusBarNotification?,
        skipExhaustedSweepSnapshot: Boolean = false,
    ) {
        if (serviceDestroyed) return
        val value = sbn ?: return
        if (value.packageName != "com.whatsapp.w4b") return
        if (value.user != Process.myUserHandle()) return
        try {
            if (settings.operationalEnabled) {
                if (value.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
                if (!isAndroidSupportedForRobot()) {
                    if (!settings.pausedAsStored) {
                        settings.diagnostic(UNSUPPORTED_ANDROID_ROBOT_MESSAGE)
                    }
                    return
                }
                val userSerial = try { serial(value.user) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: RemoteException) { return }
                catch (_: RuntimeException) { return }
                if (userSerial < 0L) return
                val batch = try { OperationalNotificationParser.parse(value.packageName, userSerial, value.notification) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: RemoteException) { null }
                catch (_: RuntimeException) { null }
                if (batch == null) {
                    if (!settings.pausedAsStored) {
                        val style = try {
                            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(value.notification)
                        } catch (_: RuntimeException) {
                            null
                        }
                        if (style != null && !style.isGroupConversation && style.conversationTitle == null) {
                            settings.diagnostic("Notificação sem metadados seguros; nenhum agendamento processado.")
                        }
                    }
                    return
                }
                if (skipExhaustedSweepSnapshot &&
                    isExhaustedSweepSnapshot(batch.identityHash, traySweepSnapshot(value.key, batch))
                ) {
                    return
                }
                val dispatcher = ensureOperationalDispatcher()
                if (dispatcher == null || !dispatcher.enqueue(batch, value.key)) {
                    // Destruído no meio do caminho: teardown normal, não é falha da fila.
                    if (serviceDestroyed) return
                    if (dispatcher == null || dispatcher.isClosed) {
                        val wasRunning = settings.pauseForSafety()
                        if (wasRunning) {
                            settings.diagnostic("Pausado: fila operacional indisponível.")
                            RobotAlerts(applicationContext, now = { clock() }).raise(RobotAlertKind.FALHAS) {
                                settings.alertStillApplies(RobotAlertKind.FALHAS)
                            }
                        }
                    } else {
                        settings.diagnostic("Fila operacional momentaneamente cheia; novas mensagens serão reavaliadas.")
                    }
                }
                return
            }
            val parsed = try {
                NotificationParser.parse(value.packageName, value.key, value.notification, value.postTime)
            } catch (_: RuntimeException) {
                settings.diagnostic("Notificação inválida; conteúdo ignorado.")
                null
            }
            if (value.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
                settings.recordNotificationObservation(NotificationParser.observation(value.notification, parsed))
            }
            if (parsed == null) return
            if (events.trySend(parsed to value.notification).isFailure) {
                if (serviceDestroyed) return
                settings.paused = true
                settings.diagnostic("Pausado: fila de eventos indisponível ou cheia.")
            }
        } catch (_: RuntimeException) {
            try {
                clearListenerConnectedIfCurrent()
            } catch (_: RuntimeException) {
                synchronized(activeInstanceLock) {
                    if (activeInstance === this) activeInstance = null
                }
            }
        }
    }

    /** `adb shell dumpsys activity service com.barberflow.app/.messaging.WhatsAppNotificationService`: o diário do robô. */
    override fun dump(fd: java.io.FileDescriptor?, writer: java.io.PrintWriter?, args: Array<out String>?) {
        val out = writer ?: return
        try {
            out.println("Diário do robô (versão ${BuildConfig.VERSION_NAME}, distribuição ${if (BuildConfig.PLAY_DISTRIBUTION) "play" else "apk"})")
            RobotDiary(applicationContext).report(watchState()).forEach(out::println)
        } catch (_: RuntimeException) {
            out.println("Diário indisponível")
        }
    }

    override fun onDestroy() {
        // Stop the worker first: it must never see "listener disconnected" while it still drains the queue.
        DataMaintenanceLock.removeMaintenanceHook(maintenanceResetHook)
        // Marca destruído ANTES de fechar a fila de eventos: uma notificação no meio do teardown não pode achar a fila
        // fechada e pausar o robô.
        val dispatcher = synchronized(dispatcherLock) {
            serviceDestroyed = true
            operationalDispatcher
        }
        cancelTraySweep()
        events.close()
        dispatcher?.close()
        scope.cancel()
        clearListenerConnectedIfCurrent()
        super.onDestroy()
    }

    companion object {
        private const val WAKE_LOCK_TAG = "BarberFlow:resposta"
        private const val WAKE_LOCK_TIMEOUT_MS = 30_000L
        private const val TRAY_UNREADABLE_RETRY_MS = 1_000L
        private const val SWEEP_AWAKE_LIMIT_MS = 30_000L
        private const val SWEEP_BACKOFF_MEMORY_MS = 10 * 60_000L
        internal const val MAX_SWEEP_BUDGET_CONVERSATIONS = 256
        internal const val MAX_GLOBAL_CONSECUTIVE_SWEEPS = 8
        /** Atrasos crescentes (1 s, 3 s, 10 s, 30 s e 2 min) para reler activeNotifications na reconexão ou após esgotar tentativas. */
        internal val RECONNECT_SWEEP_RETRY_DELAYS_MS = listOf(1_000L, 3_000L, 10_000L, 30_000L, 120_000L)
        private val activeInstanceLock = Any()
        @Volatile internal var activeInstance: WhatsAppNotificationService? = null

        /** Verdadeiro só quando há uma instância viva e conectada do ouvinte NESTE processo (marca em memória). */
        internal fun isLiveListenerConnected(): Boolean = synchronized(activeInstanceLock) {
            val current = activeInstance
            current != null && !current.serviceDestroyed
        }
    }
}
