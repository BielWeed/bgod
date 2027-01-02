package com.barberflow.app.messaging

import android.os.Build
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.isClearYes
import com.barberflow.app.conversation.menuOptionNumber
import com.barberflow.app.conversation.normalizeUnicodeSpaces
import com.barberflow.app.conversation.smallTalkReply
import com.barberflow.app.conversas.safeConversationName
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

class OperationalMessageProcessor(
    private val db: AppDatabase,
    private val adapter: MessagingAdapter,
    private val enabled: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    // Pass by name only: a trailing lambda would bind here instead of `now`.
    private val onDispatch: (ConversationBinding) -> Unit = {},
    private val settings: MessagingSettings? = null,
    // Pass by name only; defaults to ReplyPacing.None so existing tests never sleep. Production injects ReplyPacing.Default.
    private val replyPacing: ReplyPacing = ReplyPacing.None,
    // Pass by name only: separates "notification snapshot still matches" from robot authorization (`enabled`).
    private val snapshotCurrent: suspend () -> Boolean = { true },
    // Pass by name only: distinguishes a dismissed notification (currentNotification() == null) from an updated one.
    private val notificationDismissed: suspend () -> Boolean = { false },
    // Pass by name only: true when a fresh notification superseded a sleeping retry timer in WhatsAppNotificationService.
    private val resetBackoffOnEmpty: Boolean = false,
    // Pass by name only: Android API level (defaults to Build.VERSION.SDK_INT).
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    // Pass by name only: avisos ao dono (cliente pediu o barbeiro, horário marcado/cancelado/remarcado). Chamado DEPOIS que a
    // transação do lote gravou, nunca dentro dela, e uma falha aqui nunca derruba o robô.
    private val onOwnerNotice: suspend (OwnerNotice) -> Unit = {},
    // Pass by name only: devolve `(blindFrom, blindUntil)` ativos em `now` (limpando janela expirada). `(0L, 0L)` = sem janela.
    private val blindWindow: (Long) -> Pair<Long, Long> = { 0L to 0L },
    // Pass by name only: primeira reconexão da janela ativa em `now` (janela juntada); 0 = sem registro, vale `blindUntil`.
    private val blindResumeAt: (Long) -> Long = { 0L },
    // Pass by name only: segmentos reais `(from, until)` da janela ativa em `now` (janelas juntadas); vazio usa `blindResumeAt`.
    private val blindSegments: (Long) -> List<Pair<Long, Long>> = { emptyList() },
    // Pass by name only: coleta clientes nascidos no escuro que passaram de 60 min (aviso único por janela à dona).
    // `windowFrom` identifica a janela pelo INÍCIO: uma 2ª queda que junta as janelas avança o fim, não o início.
    private val onBlindOverdue: suspend (conversationId: String, displayName: String, windowFrom: Long) -> Unit = { _, _, _ -> },
    // Pass by name only: false quando esta e a ultima tentativa do despachante (sem reagendamento posterior),
    // impedindo OutboxDispatcher de devolver a linha para PENDING sem ninguem para reenvia-la.
    private val allowOutboxRetry: Boolean = true,
    // Pass by name only: leitura pura (zero E/S, zero SharedPreferences.commit()) para uso dentro de db.withTransaction.
    // Quando omitido, delega a [enabled].
    private val enabledInTransaction: (() -> Boolean)? = null,
) {
    /** Linha de outbox preservada de um balão anterior (ex.: lista reconstruída ou pergunta do nome) tentada neste lote. */
    @Volatile
    internal var lastCarriedOutboxId: String? = null
        private set

    /** Instante seguro para reprocessar um lote recusado só por pequeno adiantamento do relógio (<= MAX_RETRY_DELAY_MS). */
    @Volatile
    internal var futureSkewRetryAt: Long? = null
        private set

    // Shares the lock with restore/erase: a batch never writes while local data is being replaced.
    // Lock order: processorMutex -> DataMaintenanceLock.processingMutex -> ownerActionMutex -> Room withTransaction.
    suspend fun process(
        batch: OperationalBatch,
        receivedAt: Map<String, Long> = emptyMap(),
        carriedOwnEvents: List<OperationalEvent> = emptyList(),
    ): SendResult? {
        if (DataMaintenanceLock.isMaintenanceActive) return null
        check(!DataMaintenanceLock.isHoldingProcessingLock(coroutineContext)) {
            "OperationalMessageProcessor.process não pode rodar dentro de withProcessingIfIdle"
        }
        return processorMutex.withLock<SendResult?> outerLock@{
            val initialStep = DataMaintenanceLock.withProcessingIfIdle<DispatchStep> {
                val capturedEpoch = DataMaintenanceLock.currentMaintenanceEpoch
                runPhaseA(capturedEpoch, batch, receivedAt, carriedOwnEvents)
            } ?: return@outerLock null

            var step: DispatchStep = initialStep
            while (step !is DispatchStep.Finished) {
                step = try {
                    when (val current = step) {
                        is DispatchStep.Finished -> current
                        is DispatchStep.NeedsPacing -> {
                            // Aguarda fora de processingMutex (mantendo processorMutex) e antes de reivindicar a outbox
                            // para que manutenção, devolução ao robô ou cancelamento não fiquem bloqueados no pacing.
                            replyPacing.beforeSend()
                            withProcessingSameEpoch(current.state.capturedEpoch) {
                                runDispatchLoop(
                                    state = current.state,
                                    conversationId = batch.identityHash,
                                    startIndex = current.index,
                                    checkingPostPacing = true,
                                )
                            } ?: return@outerLock current.state.finalResult
                        }
                        is DispatchStep.NeedsDismissedCheck -> {
                            // notificationDismissed() pode esperar 1 s (stillGoneFromTray): roda fora de processingMutex.
                            val dismissed = notificationDismissed()
                            withProcessingSameEpoch(current.state.capturedEpoch) {
                                if (dismissed) {
                                    recordDismissedConfirmationIfNeeded(
                                        current.state.expectedClient,
                                        current.state.items,
                                        current.index,
                                    )
                                }
                                if (current.warnCancelledAfter) {
                                    warnConfirmationsCancelledElsewhere(
                                        current.state.items,
                                        current.index,
                                        current.state.expectedClient,
                                        current.state.bookedSlots,
                                    )
                                }
                                DispatchStep.Finished(
                                    if (current.useReturnResult) current.returnResult else current.state.finalResult,
                                )
                            } ?: return@outerLock current.state.finalResult
                        }
                    }
                } catch (cancelled: CancellationException) {
                    warnLostConfirmationsOnShutdown(step.state, cancelled)
                    throw cancelled
                }
            }
            step.result
        }
    }

    /**
     * Serviço encerrado no meio do despacho: a confirmação que já ficou CANCELLED ou FAILED não volta para a fila e ninguém mais a
     * olha, então o aviso à dona sai antes de devolver o cancelamento. A que ainda está PENDING não perdeu nada: segue na fila.
     */
    private suspend fun warnLostConfirmationsOnShutdown(state: DispatchState?, cancelled: CancellationException) {
        if (state == null) return
        withContextExactVm(NonCancellable) {
            try {
                withProcessingSameEpoch(state.capturedEpoch) {
                    warnConfirmationsCancelledElsewhere(state.items, 0, state.expectedClient, state.bookedSlots)
                    val confirmationIds = state.items.filter { it.isConfirmation }.flatMap { it.confirmationIds.ifEmpty { listOf(it.outboxId) } }
                    val failed = db.dao().outboxMessagesByIds(confirmationIds)
                        .filter { it.state == "FAILED" }
                        .map { it.id }
                        .filter { settings?.isConfirmationWarningRecorded(it) != true }
                    if (failed.isNotEmpty()) recordUnsentConfirmationWarning(state.expectedClient, failed)
                }
            } catch (error: Exception) {
                addSuppressedToSameClassRoot(cancelled, error)
            }
        }
    }

    private suspend fun <T : Any> withProcessingSameEpoch(
        capturedEpoch: Long,
        block: suspend () -> T,
    ): T? = DataMaintenanceLock.withProcessingIfIdle<T?> {
        if (DataMaintenanceLock.currentMaintenanceEpoch != capturedEpoch) return@withProcessingIfIdle null
        block()
    }

    private suspend fun runPhaseA(
        capturedEpoch: Long,
        batch: OperationalBatch,
        receivedAt: Map<String, Long>,
        carriedOwnEvents: List<OperationalEvent>,
    ): DispatchStep {
        lastCarriedOutboxId = null
        futureSkewRetryAt = null
        val currentTime = now()
        if (!batch.identityHash.matches(IDENTITY_HASH_REGEX)) return DispatchStep.Finished(null)
        if (currentTime < 0) {
            if (batch.events.any { !it.own && !it.media }) {
                recordSilence(batch, "Horário do aparelho inválido; o robô não respondeu")
            }
            return DispatchStep.Finished(null)
        }
        if (batch.events.isEmpty() || batch.events.size > 25 || batch.events.any {
                it.eventKey.isBlank() || it.body.isBlank() || it.body.length > 4096
            }
        ) return DispatchStep.Finished(null)
        // A fala do dono carregada de uma versão antiga da notificação vale o mesmo: relógio recuado = não se sabe se ela
        // veio antes ou depois da mensagem; na dúvida o robô não responde (o lote inteiro é recusado, como no caso abaixo).
        val hasInvalidTimestamp = batch.events.any { it.timestamp <= 0 }
        var maxFutureTimestamp = Long.MIN_VALUE
        for (event in batch.events) {
            if (event.timestamp > currentTime && event.timestamp > maxFutureTimestamp) {
                maxFutureTimestamp = event.timestamp
            }
        }
        for (event in carriedOwnEvents) {
            if (event.own && event.timestamp > currentTime && event.timestamp > maxFutureTimestamp) {
                maxFutureTimestamp = event.timestamp
            }
        }
        val hasFutureTimestamp = maxFutureTimestamp > currentTime
        if (hasInvalidTimestamp || hasFutureTimestamp) {
            val retryableFutureSkew = !hasInvalidTimestamp &&
                hasFutureTimestamp &&
                (maxFutureTimestamp - currentTime) <= OperationalEventDispatcher.MAX_RETRY_DELAY_MS
            if (retryableFutureSkew) {
                futureSkewRetryAt = if (maxFutureTimestamp > Long.MAX_VALUE - FUTURE_SKEW_BUFFER_MS) {
                    Long.MAX_VALUE
                } else {
                    maxFutureTimestamp + FUTURE_SKEW_BUFFER_MS
                }
            } else if (settings != null && hasUnseenClientTextEvent(db, batch.events)) {
                val reason = if (hasFutureTimestamp) {
                    FUTURE_TIMESTAMP_SILENCE_REASON
                } else {
                    "Mensagem com horário inválido; o robô não respondeu"
                }
                recordSilence(batch, reason)
            }
            return DispatchStep.Finished(null)
        }
        val prepared = prepareBatchEvents(batch, receivedAt, carriedOwnEvents, currentTime)
        // Chegou atrasada (celular sem internet) e fica sem resposta: o "ok" ou o 1 que vier junto não vale para o que saiu antes dela.
        val answerableKeys = prepared.events.mapTo(HashSet()) { it.eventKey }
        forgetSentBeforeUnanswered(batch.identityHash, batch.events.filter { it.eventKey !in answerableKeys }, currentTime)
        if (prepared.eventsAndCarried.isEmpty()) {
            val expiredClientId = if (prepared.expiredOutboxIds.isNotEmpty() && snapshotCurrent()) {
                cancelExpiredPendingConfirmations(batch.identityHash, prepared.expiredOutboxIds)
            } else {
                null
            }
            val collectedBlindOverdue = maybeCollectBlindOverdue(
                batch = batch,
                blindOverdueEvents = prepared.blindOverdueEvents,
                carriedOwnEvents = carriedOwnEvents,
                currentTime = currentTime,
                blindFrom = prepared.blindFrom,
                blindUntil = prepared.blindUntil,
            )
            if (expiredClientId == null && !collectedBlindOverdue && settings != null && hasUnseenClientTextEvent(db, batch.events)) {
                recordSilence(batch, "Mensagem com mais de 5 minutos; o robô não responde mensagens antigas")
            }
            return DispatchStep.Finished(null)
        }
        if (!snapshotCurrent()) {
            // Notificação dispensada ou trocada: o lote não responde, mas a fala do dono nele é fato e precisa pausar a conversa.
            pauseForOwnerSpeechOfStaleBatch(
                batch.identityHash,
                batch.displayLabel,
                prepared.eventsAndCarried.filter { it.own },
                currentTime,
            )
            forgetSentBeforeUnanswered(batch.identityHash, prepared.events, currentTime)
            return DispatchStep.Finished(null)
        }
        if (!isAndroidSupportedForRobot(sdkInt)) {
            if (settings != null && hasUnseenClientTextEvent(db, prepared.events)) {
                recordSilence(batch, UNSUPPORTED_ANDROID_ROBOT_MESSAGE)
            }
            return DispatchStep.Finished(null)
        }
        // O `observe` pode bloquear a conversa pelo nome novo (o dono bloqueou o contato): o aviso "pediu o barbeiro" dela sai,
        // e confirmações de horário já gravado que estavam PENDING (canceladas na mesma transação) avisam o dono uma vez.
        val observedLeftWaiting = mutableListOf<String>()
        var labelBlockedClientId: String? = null
        var labelBlockedConfirmations: List<OutboxEntity> = emptyList()
        val bindings = ConversationBindings(
            db,
            onLeftWaiting = { observedLeftWaiting += it },
            onLabelBlockedConfirmations = { clientId, confirmations ->
                labelBlockedClientId = clientId
                labelBlockedConfirmations = confirmations
            },
        )
        settings?.releaseExpiredHourlyLimitPauseIfNeeded()
        val wasEnabled = enabled()
        // Ouvinte caiu entre a checagem do serviço e aqui: a bandeja não está legível, então "robô desligado" seria falso e
        // queimaria a mensagem em inbound_events. Só a fala do dono pausa a conversa (caso a notificação tenha sido dispensada);
        // a mensagem do cliente volta na releitura da bandeja após a reconexão.
        if (!wasEnabled && listenerDroppedWhileOn()) {
            pauseForOwnerSpeechOfStaleBatch(
                batch.identityHash,
                batch.displayLabel,
                prepared.eventsAndCarried.filter { it.own },
                currentTime,
            )
            forgetSentBeforeUnanswered(batch.identityHash, prepared.events, currentTime)
            return DispatchStep.Finished(null)
        }
        val needsObserve = wasEnabled && (
            prepared.events.any { !it.own && !it.media } || bindings.get(batch.identityHash) != null
            )
        return continueAfterObserveCheck(
            capturedEpoch = capturedEpoch,
            batch = batch,
            carriedOwnEvents = carriedOwnEvents,
            currentTime = currentTime,
            prepared = prepared,
            wasEnabled = wasEnabled,
            needsObserve = needsObserve,
            bindings = bindings,
            observedLeftWaiting = observedLeftWaiting,
            labelBlockedClientId = { labelBlockedClientId },
            labelBlockedConfirmations = { labelBlockedConfirmations },
        )
    }

    private suspend fun prepareBatchEvents(
        batch: OperationalBatch,
        receivedAt: Map<String, Long>,
        carriedOwnEvents: List<OperationalEvent>,
        currentTime: Long,
    ): PreparedBatch {
        // Prazo contado da chegada ao robô: quem chegou fresco ainda vale depois de esperar na fila (até 30 min).
        // Se o processo morreu e perdeu a memória de chegada, o evento já gravado em inbound_events traz o receivedAt original.
        // Exceção de janela de cegueira: mensagem de texto nunca vista (sem linha em inbound_events) que nasceu entre
        // blindFrom e blindUntil e foi vista a partir de blindUntil vale até 60 min; acima disso entra na lista à dona.
        val (blindFrom, blindUntil) = blindWindow(currentTime)
        val blindResumedAt = blindResumeAt(currentTime)
        val activeBlindSegments = blindSegments(currentTime)
        val blindActive = OperationalEventAge.blindWindowActive(blindFrom, blindUntil, currentTime)
        val effectiveReceivedAt = resolveOperationalReceivedAt(db, batch.events + carriedOwnEvents, receivedAt)
        val blindOverdueEvents = mutableListOf<OperationalEvent>()
        val blindClientTextEvents = if (blindActive) {
            batch.events.filter { !it.own && !it.media }
        } else {
            emptyList()
        }
        val blindStoredAtByKey = if (blindActive) {
            loadInboundReceivedAtByKeys(db, blindClientTextEvents.map { it.eventKey })
        } else {
            emptyMap()
        }
        val blindReplyOutboxById = if (blindActive) {
            loadOutboxByIds(db, blindClientTextEvents.map { "reply:${it.eventKey}" })
        } else {
            emptyMap()
        }
        // Nova tentativa de um lote da janela de cegueira: basta UMA mensagem do lote ainda ter a resposta PENDING para o lote
        // todo ser tratado como a tentativa que concluiu o envio. As outras já estão em inbound_events e entram como repetidas
        // ("1" duas vezes não gera 2ª linha), mas precisam estar no lote: sem elas a última mensagem deixa de ser a que o
        // vínculo já processou e a confirmação do horário gravado fica PENDING para sempre.
        val blindRetryInProgress = blindActive && blindClientTextEvents.any { event ->
            val row = blindReplyOutboxById["reply:${event.eventKey}"]
            row != null && row.conversationId == batch.identityHash && row.state == "PENDING" && row.attempts < 3
        }
        val answerableEvents = batch.events.filter { event ->
            if (event.own) {
                OperationalEventAge.observableOwn(event.timestamp, currentTime)
            } else if (event.media || !blindActive) {
                OperationalEventAge.answerable(event.timestamp, effectiveReceivedAt[event.eventKey], currentTime)
            } else {
                val regular = OperationalEventAge.answerable(event.timestamp, effectiveReceivedAt[event.eventKey], currentTime)
                if (regular) {
                    true
                } else {
                    val storedAt = blindStoredAtByKey[event.eventKey]
                    val bornInDark = OperationalEventAge.bornInBlindWindow(
                        timestamp = event.timestamp,
                        receivedAt = effectiveReceivedAt[event.eventKey],
                        now = currentTime,
                        blindFrom = blindFrom,
                        blindUntil = blindUntil,
                        seenInDb = storedAt != null,
                        resumedAt = blindResumedAt,
                        blindSegments = activeBlindSegments,
                    )
                    if (bornInDark) {
                        if (currentTime - event.timestamp <= OperationalEventAge.BLIND_ANSWER_LIMIT_MS) {
                            true
                        } else {
                            blindOverdueEvents += event
                            false
                        }
                    } else if (
                        storedAt != null &&
                        // >= blindFrom (não blindUntil): numa 2ª queda as janelas se juntam e blindUntil avança;
                        // a resposta PENDING da 1ª varredura ainda precisa concluir (só reenvia a mesma linha).
                        storedAt >= blindFrom &&
                        event.timestamp in blindFrom..blindUntil &&
                        currentTime - event.timestamp <= OperationalEventAge.BLIND_ANSWER_LIMIT_MS &&
                        blindRetryInProgress
                    ) {
                        // Retry de uma resposta nascida no escuro que ficou PENDING na tentativa anterior:
                        // como eventKey já está em inbound_events, nunca gera 2ª resposta, apenas conclui o envio.
                        true
                    } else {
                        false
                    }
                }
            }
        }
        // Fala da dona nascida no escuro: com a janela ativa, a hora que conta é a da mensagem do cliente que o robô vai
        // responder, não a da reconexão. Uma fala de mais de 60 min "de agora" que ainda cobre essa mensagem (a pausa de 1 hora
        // começou menos de 1 hora antes dela) precisa chegar ao robô, senão ele responde por cima da dona. Sem limite inferior
        // em blindFrom: a dona que falou 10 min ANTES da queda cobre a mensagem do cliente de 20 min depois dela, e a pausa de
        // 1 hora dessa fala ainda a alcança (mesma conta de maybeCollectBlindOverdue). Fala já vista antes não pausa de novo.
        val answeredKeys = answerableEvents.mapTo(HashSet()) { it.eventKey }
        val oldestAnsweredClient = if (blindActive) {
            answerableEvents.filter { !it.own && !it.media }.minOfOrNull { it.timestamp }
        } else {
            null
        }
        val blindOwnKeys: Set<String> = if (oldestAnsweredClient == null) {
            emptySet()
        } else {
            batch.events.asSequence()
                .filter {
                    it.own && it.eventKey !in answeredKeys &&
                        it.timestamp <= blindUntil &&
                        it.timestamp <= currentTime &&
                        it.timestamp > oldestAnsweredClient - PAUSE_AUTO_RESUME_MS
                }
                .mapTo(HashSet()) { it.eventKey }
        }
        val events = (
            if (blindOwnKeys.isEmpty()) {
                answerableEvents
            } else {
                batch.events.filter { it.eventKey in answeredKeys || it.eventKey in blindOwnKeys }
            }
            ).sortedBy { it.timestamp }
        val answerableKeys = events.mapTo(HashSet()) { it.eventKey }
        val expiredOutboxIds = batch.events.asSequence()
            .filter { !it.own && !it.media && it.eventKey !in answerableKeys }
            .map { "reply:${it.eventKey}" }
            .toSet()
        // Falas próprias de uma versão antiga da notificação que a fila substituiu: não estão em batch.events (que tem de
        // bater com a notificação ao vivo), mas o robô precisa vê-las para pausar por "Você" e checar o eco como sempre.
        val batchKeys = batch.events.mapTo(HashSet()) { it.eventKey }
        val carriedOwn = carriedOwnEvents.asSequence()
            .filter {
                it.own && it.eventKey !in batchKeys && it.eventKey.isNotBlank() && it.body.isNotBlank() &&
                    it.body.length <= 4096 && it.timestamp > 0 && it.timestamp <= currentTime &&
                    (
                        OperationalEventAge.observableOwn(it.timestamp, currentTime) ||
                            (
                                oldestAnsweredClient != null &&
                                    it.timestamp <= blindUntil &&
                                    it.timestamp > oldestAnsweredClient - PAUSE_AUTO_RESUME_MS
                                )
                        )
            }
            .distinctBy { it.eventKey }
            .sortedBy { it.timestamp }
            .toList()
            // Teto de 25: ficam as MAIS RECENTES. A fala que importa é a última da dona; com mais de 25 ecos do robô, pegar
            // as mais antigas a deixava de fora e o robô respondia por cima dela.
            .takeLast(25)
        return PreparedBatch(
            blindFrom = blindFrom,
            blindUntil = blindUntil,
            blindOverdueEvents = blindOverdueEvents,
            events = events,
            carriedOwn = carriedOwn,
            eventsAndCarried = events + carriedOwn,
            expiredOutboxIds = expiredOutboxIds,
        )
    }

    private suspend fun continueAfterObserveCheck(
        capturedEpoch: Long,
        batch: OperationalBatch,
        carriedOwnEvents: List<OperationalEvent>,
        currentTime: Long,
        prepared: PreparedBatch,
        wasEnabled: Boolean,
        needsObserve: Boolean,
        bindings: ConversationBindings,
        observedLeftWaiting: MutableList<String>,
        labelBlockedClientId: () -> String?,
        labelBlockedConfirmations: () -> List<OutboxEntity>,
    ): DispatchStep {
        // Só cria vínculo novo quando o cliente mandou texto: contatos que enviam só mídia/reação não podem ocupar o teto de 100 desconhecidos.
        // Conversa já conhecida continua atualizando nome/lastSeenAt; fala do dono sem vínculo continua pausando dentro da transação.
        if (needsObserve) {
            runObserveWithLabelBlockDelivery(
                observe = { bindings.observe(batch.identityHash, batch.displayLabel, currentTime) },
                observedLeftWaiting = observedLeftWaiting,
                labelBlockedClientId = labelBlockedClientId,
                labelBlockedConfirmations = labelBlockedConfirmations,
            )
        }
        val outboxOwnCutoff = activeOwnSpeechCutoff(currentTime)
        val ctx = ContinueTxContext(
            batch = batch,
            currentTime = currentTime,
            events = prepared.events,
            carriedOwn = prepared.carriedOwn,
            eventsAndCarried = prepared.eventsAndCarried,
            expiredOutboxIds = prepared.expiredOutboxIds,
            wasEnabled = wasEnabled,
            bindings = bindings,
            outboxOwnCutoff = outboxOwnCutoff,
        )
        val collectors = ContinueTxCollectors(observedLeftWaiting)
        val outcome: TransactionOutcome = try {
            db.runCommittedTransaction<ContinueTxResult>(
                needsPostCommit = { txResult ->
                    txResult.ownerNotices.isNotEmpty() ||
                        txResult.expiredConfirmationClientId != null ||
                        txResult.droppedConfirmationClientId != null ||
                        txResult.unsentConfirmationIds.isNotEmpty() ||
                        (
                            settings != null && (
                                txResult.outcome == TransactionOutcome.GlobalQuotaPaused ||
                                    txResult.outcome is TransactionOutcome.ConversationQuotaPaused
                                )
                            )
                },
                postCommit = { txResult ->
                    runContinuePostCommit(batch.identityHash, txResult)
                },
            ) {
                collectors.clear()
                val txOutcome = evaluateContinueTransaction(ctx, collectors)
                collectors.toResult(txOutcome)
            }.outcome
        } catch (_: StaleBatchException) {
            collectors.clear()
            // A transação desfeita levou junto a pausa da fala da dona que estava nela. A fala é um fato que não depende de o lote
            // valer (a notificação sumiu no meio): sem gravá-la, uma queda do serviço (a fila é só RAM) deixa o robô responder
            // por cima da dona na próxima mensagem. É a mesma gravação do ramo "notificação já sumiu" mais acima.
            pauseForOwnerSpeechOfStaleBatch(
                batch.identityHash,
                batch.displayLabel,
                prepared.eventsAndCarried.filter { it.own },
                currentTime,
            )
            forgetSentBeforeUnanswered(batch.identityHash, prepared.events, currentTime)
            TransactionOutcome.Nothing
        } finally {
            observedLeftWaiting.clear()
        }

        return when (outcome) {
            TransactionOutcome.Nothing -> {
                if (prepared.blindOverdueEvents.isNotEmpty() && prepared.events.none { !it.own && !it.media }) {
                    maybeCollectBlindOverdue(
                        batch = batch,
                        blindOverdueEvents = prepared.blindOverdueEvents,
                        carriedOwnEvents = carriedOwnEvents,
                        currentTime = currentTime,
                        blindFrom = prepared.blindFrom,
                        blindUntil = prepared.blindUntil,
                    )
                }
                DispatchStep.Finished(null)
            }
            is TransactionOutcome.Silent -> {
                recordSilence(batch, outcome.reason)
                DispatchStep.Finished(null)
            }
            TransactionOutcome.GlobalQuotaPaused -> DispatchStep.Finished(null)
            is TransactionOutcome.ConversationQuotaPaused -> DispatchStep.Finished(null)
            is TransactionOutcome.Dispatch -> {
                outcome.diagnosticReason?.let { recordSilence(batch, it) }
                lastCarriedOutboxId = outcome.carriedOutboxId
                onDispatch(outcome.binding)
                val state = DispatchState(
                    capturedEpoch = capturedEpoch,
                    binding = outcome.binding,
                    items = outcome.items,
                    bookedSlots = outcome.bookedSlots,
                    batch = batch,
                )
                try {
                    runDispatchLoop(
                        state = state,
                        conversationId = batch.identityHash,
                        startIndex = 0,
                        checkingPostPacing = false,
                    )
                } catch (cancelled: CancellationException) {
                    warnLostConfirmationsOnShutdown(state, cancelled)
                    throw cancelled
                }
            }
        }
    }

    private suspend fun runContinuePostCommit(
        conversationId: String,
        txResult: ContinueTxResult,
    ) {
        var firstError: Throwable? = null
        // A transação gravou (qualquer desfecho que chega aqui): agora o dono pode ser avisado, antes de qualquer envio.
        // Quem deixou de esperar vem primeiro: um pedido novo do mesmo lote não pode perder o aviso dele.
        if (txResult.ownerNotices.isNotEmpty()) {
            firstError = runContinueStep(firstError) { deliverOwnerNotices(txResult.ownerNotices) }
        }
        val singleWarningClient = txResult.expiredConfirmationClientId ?: txResult.droppedConfirmationClientId
        if (singleWarningClient != null) {
            firstError = runContinueStep(firstError) {
                recordUnsentConfirmationWarning(singleWarningClient.takeIf { it.isNotBlank() })
            }
        }
        if (txResult.unsentConfirmationIds.isNotEmpty()) {
            firstError = runContinueStep(firstError) {
                recordUnsentConfirmationWarning(
                    txResult.unsentConfirmationClientId?.takeIf { it.isNotBlank() },
                    txResult.unsentConfirmationIds,
                )
            }
        }
        when (val outcome = txResult.outcome) {
            TransactionOutcome.GlobalQuotaPaused -> {
                if (settings != null) {
                    firstError = runContinueStep(firstError) { settings.pauseForGlobalHourlyLimit() }
                }
            }
            is TransactionOutcome.ConversationQuotaPaused -> {
                if (settings != null) {
                    firstError = runContinueStep(firstError) {
                        settings.recordConversationQuotaPause(conversationId, outcome.reason, outcome.generation)
                    }
                }
            }
            else -> Unit
        }
        if (firstError != null) throw firstError
    }

    private suspend fun runContinueStep(
        currentError: Throwable?,
        step: suspend () -> Unit,
    ): Throwable? = try {
        step()
        currentError
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (error: Throwable) {
        mergePostCommitError(currentError, error)
    }

    private suspend fun cancelAllPendingInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
    ) {
        val dao = db.dao()
        val conversationId = ctx.batch.identityHash
        val unwarned = dao.pendingConfirmations(conversationId)
            .filter { settings?.isConfirmationWarningRecorded(it.id) != true }
        dao.cancelPendingOutbox(conversationId)
        if (unwarned.isNotEmpty()) {
            collectors.unsentConfirmationIds += unwarned.map { it.id }
            collectors.unsentConfirmationClientId = dao.messagingBinding(conversationId)?.clientId
                ?: dao.conversation(conversationId)?.clientId ?: ""
        }
    }

    private suspend fun evaluateContinueTransaction(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
    ): TransactionOutcome {
        if (!snapshotCurrent()) throw StaleBatchException()
        val dao = db.dao()
        val loadedBinding = ctx.bindings.get(ctx.batch.identityHash)
        if (loadedBinding != null && loadedBinding.blocked) {
            return handleBlockedBindingInTx(ctx)
        }
        cancelExpiredOutboxInTx(ctx, collectors, loadedBinding)
        // Pausa de 1 hora por conversa (fala do dono ou limite/anti-loop): retoma de forma preguiçosa na próxima mensagem,
        // a menos que o próprio lote traga uma fala NOVA do dono posterior a pausedAt e à geração atual (nesse caso, renova a hora).
        val expiredPause = loadedBinding != null &&
            pauseExpired(loadedBinding, ctx.currentTime, dao.conversation(ctx.batch.identityHash))
        val autoResume = resolveAutoResumeInTx(ctx, collectors, loadedBinding, expiredPause)
        val afterResumeBinding = autoResume.afterResumeBinding
        val initialClientId = afterResumeBinding?.clientId
        val missingLinkedClient = initialClientId != null && dao.client(initialClientId) == null
        val duplicateLinkedClient = initialClientId != null &&
            ctx.bindings.clientLinkedElsewhere(ctx.batch.identityHash, initialClientId)
        val disabled = !(afterResumeBinding == null || afterResumeBinding.paused || missingLinkedClient || duplicateLinkedClient) &&
            !enabledInTx()
        // Queda do ouvinte dentro da transação não é desligamento: desfaz o lote sem queimar a mensagem nem cancelar a fila.
        // Pausa já vencida que não pôde voltar porque o ouvinte caiu agora há pouco: também não é desligamento.
        if ((disabled || (expiredPause && !autoResume.canAutoResume)) && listenerDroppedWhileOnInTransaction()) {
            throw StaleBatchException()
        }
        val initialBinding = if (afterResumeBinding != null) {
            ctx.bindings.pullBackFutureMarksIfNeeded(afterResumeBinding, ctx.currentTime) ?: afterResumeBinding
        } else {
            null
        }
        // No lote em que automationSince veio do futuro e foi puxado para 5 min, a fala do dono dos últimos 60 min continua valendo.
        val ownAutomationSince = maxOf(
            afterResumeBinding?.let { effectiveOwnClockMark(it.automationSince, ctx.currentTime) } ?: 0L,
            ctx.outboxOwnCutoff,
        )
        if (initialBinding == null || initialBinding.paused || missingLinkedClient || duplicateLinkedClient || disabled) {
            return handleInactiveOrPausedBindingInTx(
                ctx = ctx,
                collectors = collectors,
                afterResumeBinding = afterResumeBinding,
                initialBinding = initialBinding,
                duplicateLinkedClient = duplicateLinkedClient,
                missingLinkedClient = missingLinkedClient,
                disabled = disabled,
                ownAutomationSince = ownAutomationSince,
            )
        }
        val ownOutcome = evaluateOwnAndSuppressedInTx(ctx, collectors, afterResumeBinding, ownAutomationSince)
        if (ownOutcome.silent != null) return ownOutcome.silent
        val classified = classifyInboundEventsInTx(ctx, initialBinding, ownOutcome.newOwnEcho)
        return if (classified.eligibleInbound.isEmpty()) {
            resolveNoEligibleInboundInTx(ctx, collectors, initialBinding, classified)
        } else {
            resolveEligibleInboundInTx(ctx, collectors, initialBinding, classified)
        }
    }

    private suspend fun handleBlockedBindingInTx(ctx: ContinueTxContext): TransactionOutcome {
        val dao = db.dao()
        dao.cancelPendingOutbox(ctx.batch.identityHash)
        val rowIds = dao.insertEvents(ctx.eventsAndCarried.map { InboundEventEntity(it.eventKey, ctx.currentTime) })
        if (ctx.eventsAndCarried.indices.any { rowIds[it] != -1L && clientSpoke(ctx.eventsAndCarried[it]) }) dao.forgetOutboxSentAt(ctx.batch.identityHash)
        var newInbound = false
        for (i in ctx.eventsAndCarried.indices) {
            val event = ctx.eventsAndCarried[i]
            if (rowIds[i] != -1L && !event.own && !event.media) {
                newInbound = true
                break
            }
        }
        return if (newInbound) {
            TransactionOutcome.Silent("Conversa bloqueada; o robô não responde")
        } else {
            TransactionOutcome.Nothing
        }
    }

    private suspend fun cancelExpiredOutboxInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        loadedBinding: ConversationBinding?,
    ) {
        if (ctx.expiredOutboxIds.isEmpty()) return
        val dao = db.dao()
        var cancelledExpired = false
        for (row in dao.pendingConfirmations(ctx.batch.identityHash)) {
            if (row.id in ctx.expiredOutboxIds &&
                dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledExpired = true
            }
        }
        if (cancelledExpired) {
            collectors.expiredConfirmationClientId = loadedBinding?.clientId
                ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
        }
    }

    private suspend fun resolveAutoResumeInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        loadedBinding: ConversationBinding?,
        expiredPause: Boolean,
    ): AutoResumeResult {
        val canAutoResume = expiredPause && ctx.wasEnabled && enabledInTx()
        if (!canAutoResume) {
            return AutoResumeResult(canAutoResume = false, afterResumeBinding = loadedBinding)
        }
        val dao = db.dao()
        val binding = loadedBinding!!
        val ownerSpeechCutoff = maxOf(
            effectiveOwnClockMark(binding.pausedAt, ctx.currentTime),
            effectiveOwnClockMark(binding.automationSince, ctx.currentTime),
            ctx.outboxOwnCutoff,
        )
        val candidateOwn = ctx.eventsAndCarried.filter { event ->
            event.own && event.timestamp > ownerSpeechCutoff
        }.distinctBy { it.eventKey }
        val seenOwnKeys = loadInboundReceivedAtByKeys(db, candidateOwn.map { it.eventKey }).keys
        val newOwnerSpeech = candidateOwn.filter { event ->
            event.eventKey !in seenOwnKeys && isHumanOwnSpeech(ctx.batch.identityHash, event)
        }
        // Só impede a retomada automática se houver fala humana própria cuja pausa ainda esteja vigente.
        val hasNewOwnerSpeech = newOwnerSpeech.any { event ->
            ctx.currentTime - event.timestamp < PAUSE_AUTO_RESUME_MS
        }
        val bindingForResume = if (!hasNewOwnerSpeech && newOwnerSpeech.isNotEmpty()) {
            dao.insertEvents(newOwnerSpeech.map { InboundEventEntity(it.eventKey, ctx.currentTime) })
            val maxOwnerSpeechAt = newOwnerSpeech.maxOf { it.timestamp }
            if (maxOwnerSpeechAt > binding.pausedAt &&
                maxOwnerSpeechAt <= ctx.currentTime &&
                ctx.currentTime - maxOwnerSpeechAt >= PAUSE_AUTO_RESUME_MS
            ) {
                binding.copy(pausedAt = maxOwnerSpeechAt).also { dao.saveMessagingBinding(it) }
            } else {
                binding
            }
        } else {
            binding
        }
        // A volta cancela a fila: confirmação de horário que sobrou nela avisa o dono antes de sumir.
        if (!hasNewOwnerSpeech) cancelAllPendingInTx(ctx, collectors)
        val resumed = if (!hasNewOwnerSpeech && ctx.bindings.autoResumeIfExpired(ctx.batch.identityHash, ctx.currentTime)) {
            collectors.ownerNotices += OwnerNotice.LeftWaiting(ctx.batch.identityHash, resetThrottle = true)
            ctx.bindings.get(ctx.batch.identityHash)
        } else {
            bindingForResume
        }
        return AutoResumeResult(canAutoResume = true, afterResumeBinding = resumed)
    }

    private suspend fun handleInactiveOrPausedBindingInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        afterResumeBinding: ConversationBinding?,
        initialBinding: ConversationBinding?,
        duplicateLinkedClient: Boolean,
        missingLinkedClient: Boolean,
        disabled: Boolean,
        ownAutomationSince: Long,
    ): TransactionOutcome {
        if (!snapshotCurrent()) throw StaleBatchException()
        cancelAllPendingInTx(ctx, collectors)
        val dao = db.dao()
        val rowIds = dao.insertEvents(ctx.eventsAndCarried.map { InboundEventEntity(it.eventKey, ctx.currentTime) })
        if (ctx.eventsAndCarried.indices.any { rowIds[it] != -1L && clientSpoke(ctx.eventsAndCarried[it]) }) dao.forgetOutboxSentAt(ctx.batch.identityHash)
        var ownSeen = false
        var ownSpeechAt = 0L
        var newInbound = false
        for (i in ctx.eventsAndCarried.indices) {
            if (rowIds[i] != -1L) {
                val event = ctx.eventsAndCarried[i]
                if (event.own) {
                    if (event.timestamp > ownAutomationSince &&
                        isHumanOwnSpeech(ctx.batch.identityHash, event)
                    ) {
                        ownSeen = true
                        ownSpeechAt = maxOf(ownSpeechAt, event.timestamp)
                    }
                } else if (!event.media) {
                    newInbound = true
                }
            }
        }
        if (initialBinding != null) {
            when {
                // Cliente ligado a duas conversas pausa sem prazo, mesmo que o dono também tenha falado agora.
                duplicateLinkedClient -> ctx.bindings.pause(ctx.batch.identityHash, now = 0L)
                // Usa pausedAt de antes do pull-back para a fala nova do dono contar da hora dela, não de currentTime.
                ownSeen -> ctx.bindings.pause(
                    ctx.batch.identityHash,
                    now = ownPauseAt(ownSpeechAt, ctx.currentTime, afterResumeBinding?.pausedAt ?: 0L),
                )
            }
        }
        // Sem vínculo ainda (robô desligado/pausado não registra contato novo) mas o dono falou: o evento acabou de ir
        // para inbound_events e não volta; sem o vínculo já pausado o robô responderia na próxima mensagem.
        if (ownSeen && initialBinding == null) {
            dao.saveMessagingBinding(ownerPausedBinding(ctx.batch.identityHash, ctx.batch.displayLabel, ownSpeechAt, ctx.currentTime))
        }
        val silenceReason = when {
            duplicateLinkedClient && (newInbound || (initialBinding != null && !initialBinding.paused)) ->
                "Cliente ligado a mais de uma conversa; o robô pausou por segurança"
            missingLinkedClient && newInbound ->
                "Vínculo da conversa sem cliente cadastrado; o robô não respondeu"
            ownSeen && initialBinding != null && !initialBinding.paused ->
                "Você respondeu nesta conversa; o robô volta nela 1 hora depois da sua última mensagem"
            (disabled || !ctx.wasEnabled) && newInbound ->
                "Robô desligado; não respondeu"
            initialBinding?.paused == true && newInbound ->
                "Conversa com você; o robô volta 1 hora depois da sua última mensagem, ou quando você devolver"
            initialBinding == null && newInbound ->
                "Conversa sem vínculo disponível; o robô não respondeu"
            else -> null
        }
        return silenceReason?.let(TransactionOutcome::Silent) ?: TransactionOutcome.Nothing
    }

    private suspend fun evaluateOwnAndSuppressedInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        afterResumeBinding: ConversationBinding?,
        ownAutomationSince: Long,
    ): OwnEvalResult {
        // Check the entire batch before any provisional client or booking transition, even when a confirmation precedes the own message.
        // An own event may only become visible after a newer inbound event; the inbound watermark must not hide it.
        val dao = db.dao()
        val ownEvents = ctx.eventsAndCarried.filter { it.own && it.timestamp > ownAutomationSince }
        val rowIds = dao.insertEvents(ownEvents.map { InboundEventEntity(it.eventKey, ctx.currentTime) })
        var unseenOwn = false
        var unseenOwnAt = 0L
        var newOwnEcho = false
        for (i in ownEvents.indices) {
            if (rowIds[i] != -1L) {
                val event = ownEvents[i]
                if (isHumanOwnSpeech(ctx.batch.identityHash, event)) {
                    unseenOwn = true
                    unseenOwnAt = maxOf(unseenOwnAt, event.timestamp)
                } else {
                    newOwnEcho = true
                }
            }
        }
        if (unseenOwn) {
            if (!snapshotCurrent()) throw StaleBatchException()
            cancelAllPendingInTx(ctx, collectors)
            ctx.bindings.pause(
                ctx.batch.identityHash,
                now = ownPauseAt(unseenOwnAt, ctx.currentTime, afterResumeBinding?.pausedAt ?: 0L),
            )
            return OwnEvalResult(
                newOwnEcho = newOwnEcho,
                silent = TransactionOutcome.Silent(
                    "Você respondeu nesta conversa; o robô volta nela 1 hora depois da sua última mensagem",
                ),
            )
        }
        return OwnEvalResult(newOwnEcho = newOwnEcho, silent = null)
    }

    private suspend fun classifyInboundEventsInTx(
        ctx: ContinueTxContext,
        initialBinding: ConversationBinding,
        newOwnEcho: Boolean,
    ): ClassifiedInbound {
        // Same-timestamp messages (WhatsApp may truncate timestamps to whole seconds) stay eligible only when
        // another already-seen inbound event with the same timestamp is still in the batch; otherwise a new key
        // at lastProcessedAt is an in-place edit or deletion of the last message and is recorded as seen and ignored.
        // An inbound text repeating the immediately previous customer text without a robot reply in between
        // (no own echo between them, and previous was either unseen in this batch or still PENDING in outbox)
        // is also recorded as seen and ignored so duplicate taps never trigger a second reply.
        val inboundInWindow = ctx.events.filter { !it.own && it.timestamp > initialBinding.automationSince }
        val seenInboundKeys = loadInboundReceivedAtByKeys(db, inboundInWindow.map { it.eventKey }).keys
        val seenInboundTimestamps = inboundInWindow.asSequence()
            .filter { it.eventKey in seenInboundKeys }
            .map { it.timestamp }
            .toSet()
        val seenTextOutboxIds = inboundInWindow.asSequence()
            .filter { !it.media && it.eventKey in seenInboundKeys }
            .map { "reply:${it.eventKey}" }
            .toList()
        val seenOutboxById = loadOutboxByIds(db, seenTextOutboxIds)
        val ownInEvents = ctx.events.withIndex()
            .filter { it.value.own && it.value.timestamp > initialBinding.automationSince }
        val ownInCarried = ctx.carriedOwn.filter { it.timestamp > initialBinding.automationSince }
        val ignoredInbound = mutableListOf<OperationalEvent>()
        val repeatedInbound = mutableListOf<OperationalEvent>()
        val eligibleInbound = mutableListOf<OperationalEvent>()
        var prevCustomer: OperationalEvent? = null
        var prevCustomerIdx = -1
        var prevAwaitingReply = false
        for ((eventIdx, event) in ctx.events.withIndex()) {
            if (event.own || event.timestamp <= initialBinding.automationSince) continue
            val normalizedBody = if (event.media) "" else normalizeRepeatBody(event.body)
            if (event.eventKey in seenInboundKeys) {
                if (event.media || normalizedBody.isEmpty()) {
                    prevCustomer = null
                    prevCustomerIdx = -1
                    prevAwaitingReply = false
                } else {
                    val outbox = seenOutboxById["reply:${event.eventKey}"]
                        ?.takeIf { it.conversationId == ctx.batch.identityHash }
                    val prior = prevCustomer
                    val continuedPendingRepeat = outbox == null &&
                        prior != null &&
                        prevAwaitingReply &&
                        normalizeRepeatBody(prior.body) == normalizedBody &&
                        !hasOwnBetween(ownInEvents, ownInCarried, prior, prevCustomerIdx, event, eventIdx)
                    prevCustomer = event
                    prevCustomerIdx = eventIdx
                    prevAwaitingReply = (outbox?.state == "PENDING" && outbox.attempts < 3) || continuedPendingRepeat
                }
                continue
            }
            if (event.media) {
                ignoredInbound += event
                prevCustomer = null
                prevCustomerIdx = -1
                prevAwaitingReply = false
                continue
            }
            if (event.timestamp < initialBinding.lastProcessedAt) continue
            if (event.timestamp == initialBinding.lastProcessedAt && event.timestamp !in seenInboundTimestamps) {
                ignoredInbound += event
                prevCustomer = null
                prevCustomerIdx = -1
                prevAwaitingReply = false
                continue
            }
            val prior = prevCustomer
            val isUnansweredRepeat = normalizedBody.isNotEmpty() &&
                prior != null &&
                prevAwaitingReply &&
                normalizeRepeatBody(prior.body) == normalizedBody &&
                !hasOwnBetween(ownInEvents, ownInCarried, prior, prevCustomerIdx, event, eventIdx)
            if (isUnansweredRepeat) {
                ignoredInbound += event
                repeatedInbound += event
                prevCustomer = event
                prevCustomerIdx = eventIdx
                continue
            }
            eligibleInbound += event
            if (normalizedBody.isNotEmpty()) {
                prevCustomer = event
                prevCustomerIdx = eventIdx
                prevAwaitingReply = true
            } else {
                prevCustomer = null
                prevCustomerIdx = -1
                prevAwaitingReply = false
            }
        }
        return ClassifiedInbound(
            newOwnEcho = newOwnEcho,
            inboundInWindow = inboundInWindow,
            ignoredInbound = ignoredInbound,
            repeatedInbound = repeatedInbound,
            eligibleInbound = eligibleInbound,
        )
    }

    private fun hasOwnBetween(
        ownInEvents: List<IndexedValue<OperationalEvent>>,
        ownInCarried: List<OperationalEvent>,
        prev: OperationalEvent,
        prevIdx: Int,
        curr: OperationalEvent,
        currIdx: Int,
    ): Boolean {
        val inBatch = ownInEvents.any { (ownIdx, own) ->
            (own.timestamp > prev.timestamp || (own.timestamp == prev.timestamp && ownIdx > prevIdx)) &&
                (own.timestamp < curr.timestamp || (own.timestamp == curr.timestamp && ownIdx < currIdx))
        }
        if (inBatch) return true
        return ownInCarried.any { own -> own.timestamp in prev.timestamp..curr.timestamp }
    }

    private suspend fun resolveNoEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        classified: ClassifiedInbound,
    ): TransactionOutcome {
        val existingClient = initialBinding.clientId
        if (existingClient == null) {
            recordIgnoredInbound(ctx.batch.identityHash, classified.ignoredInbound, ctx.currentTime)
            return TransactionOutcome.Nothing
        }
        val nextProcessedAt = if (classified.repeatedInbound.isNotEmpty()) {
            maxOf(initialBinding.lastProcessedAt, classified.repeatedInbound.maxOf { it.timestamp })
        } else {
            initialBinding.lastProcessedAt
        }
        val advancedBinding = if (nextProcessedAt > initialBinding.lastProcessedAt) {
            initialBinding.copy(lastProcessedAt = nextProcessedAt)
        } else {
            null
        }
        val effectiveBinding = advancedBinding ?: initialBinding
        val inboundEvents = classified.inboundInWindow.filter { !it.media }
        val batchOutboxIds = inboundEvents.asSequence().map { "reply:${it.eventKey}" }.toSet()
        val latestInbound = inboundEvents.lastOrNull()
        val watermarkFallback = if (latestInbound == null || latestInbound.timestamp != effectiveBinding.lastProcessedAt) {
            checkNoEligibleAfterWatermarkInTx(
                ctx = ctx,
                collectors = collectors,
                existingClient = existingClient,
                effectiveBinding = effectiveBinding,
                inboundInWindow = classified.inboundInWindow,
                latestInbound = latestInbound,
                batchOutboxIds = batchOutboxIds,
                ignoredInbound = classified.ignoredInbound,
                advancedBinding = advancedBinding,
            )
        } else {
            WatermarkFallbackResult(continueProcessing = true, confirmationsOnly = false)
        }
        if (!watermarkFallback.continueProcessing || latestInbound == null) {
            return TransactionOutcome.Nothing
        }
        val shouldResetBackoff = resetBackoffOnEmpty || classified.ignoredInbound.isNotEmpty() || classified.newOwnEcho
        val pendingResult = collectNoEligiblePendingRowsInTx(
            ctx = ctx,
            collectors = collectors,
            existingClient = existingClient,
            latestInbound = latestInbound,
            batchOutboxIds = batchOutboxIds,
            confirmationsOnly = watermarkFallback.confirmationsOnly,
        )
        if (pendingResult.dispatchItems.isEmpty()) {
            recordIgnoredInbound(ctx.batch.identityHash, classified.ignoredInbound, ctx.currentTime, advancedBinding)
            return TransactionOutcome.Nothing
        }
        if (!snapshotCurrent()) throw StaleBatchException()
        val quota = settings?.checkOperationalQuota(ctx.batch.identityHash, ctx.currentTime, initialBinding.automationSince)
            ?: OperationalQuotaResult.ALLOWED
        return when (quota) {
            OperationalQuotaResult.ALLOWED -> {
                recordIgnoredInbound(ctx.batch.identityHash, classified.ignoredInbound, ctx.currentTime, advancedBinding)
                val idsToDispatch = buildSet {
                    for (item in pendingResult.dispatchItems) {
                        add(item.outboxId)
                        addAll(item.confirmationIds)
                    }
                }
                val dao = db.dao()
                for ((row, _) in pendingResult.pendingRows) {
                    if (row.id in idsToDispatch && row.nextAttemptAt > 0L && (
                            shouldResetBackoff ||
                                row.nextAttemptAt <= ctx.currentTime ||
                                row.nextAttemptAt - ctx.currentTime > OperationalEventDispatcher.MAX_RETRY_DELAY_MS
                            )
                    ) {
                        dao.resetPendingOutboxBackoff(row.id)
                    }
                }
                TransactionOutcome.Dispatch(
                    binding = effectiveBinding.copy(clientId = existingClient),
                    items = pendingResult.dispatchItems,
                    carriedOutboxId = pendingResult.carriedRetryId,
                    bookedSlots = snapshotBookedSlots(pendingResult.dispatchItems),
                )
            }
            OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT,
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT -> {
                recordIgnoredInbound(ctx.batch.identityHash, classified.ignoredInbound, ctx.currentTime)
                pauseForConversationQuota(effectiveBinding, ctx.currentTime)
                cancelAllPendingInTx(ctx, collectors)
                TransactionOutcome.ConversationQuotaPaused(quota, effectiveBinding.automationSince)
            }
            OperationalQuotaResult.GLOBAL_HOURLY_LIMIT -> {
                recordIgnoredInbound(ctx.batch.identityHash, classified.ignoredInbound, ctx.currentTime, advancedBinding)
                TransactionOutcome.GlobalQuotaPaused
            }
            OperationalQuotaResult.REJECTED ->
                TransactionOutcome.Silent("Limite temporário de envio; o robô não respondeu")
        }
    }

    private suspend fun checkNoEligibleAfterWatermarkInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        existingClient: String,
        effectiveBinding: ConversationBinding,
        inboundInWindow: List<OperationalEvent>,
        latestInbound: OperationalEvent?,
        batchOutboxIds: Set<String>,
        ignoredInbound: List<OperationalEvent>,
        advancedBinding: ConversationBinding?,
    ): WatermarkFallbackResult {
        recordIgnoredInbound(ctx.batch.identityHash, ignoredInbound, ctx.currentTime, advancedBinding)
        val latestSeenTimestamp = inboundInWindow.lastOrNull()?.timestamp
            ?: return WatermarkFallbackResult(continueProcessing = false, confirmationsOnly = false)
        if (latestSeenTimestamp < effectiveBinding.lastProcessedAt) {
            return WatermarkFallbackResult(continueProcessing = false, confirmationsOnly = false)
        }
        val dao = db.dao()
        val confirmationResult = eligiblePendingConfirmations(ctx.batch.identityHash, batchOutboxIds)
        if (confirmationResult.cancelledUnwarned) {
            if (!snapshotCurrent()) throw StaleBatchException()
            collectors.droppedConfirmationClientId = existingClient
        }
        val confirmationsOnly = confirmationResult.eligible.isNotEmpty()
        var survivorRetry = false
        if (!confirmationsOnly && latestInbound != null) {
            val latestOutbox = dao.outboxMessage("reply:${latestInbound.eventKey}")
                ?.takeIf { it.conversationId == ctx.batch.identityHash }
            survivorRetry = if (latestOutbox != null) {
                latestOutbox.state == "PENDING" && latestOutbox.attempts < 3
            } else {
                dao.pendingOutboxForConversation(ctx.batch.identityHash).any {
                    it.state == "PENDING" &&
                        it.attempts < 3 &&
                        !it.deduplicationKey.startsWith(PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX) &&
                        it.id in batchOutboxIds
                }
            }
        }
        return WatermarkFallbackResult(
            continueProcessing = (confirmationsOnly || survivorRetry) && latestInbound != null,
            confirmationsOnly = confirmationsOnly,
        )
    }

    private suspend fun collectNoEligiblePendingRowsInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        existingClient: String,
        latestInbound: OperationalEvent,
        batchOutboxIds: Set<String>,
        confirmationsOnly: Boolean,
    ): PendingRowsResult {
        val dao = db.dao()
        val session = dao.conversation(ctx.batch.identityHash)
        val stillWaitingForBarber = session?.let { it.step == "HUMAN" && !it.paused } == true
        val activePromptSession = session != null && !session.paused && session.step != "HUMAN"
        var carriedRetryId: String? = null
        val confirmationResult = eligiblePendingConfirmations(ctx.batch.identityHash, batchOutboxIds)
        if (confirmationResult.cancelledUnwarned) {
            if (!snapshotCurrent()) throw StaleBatchException()
            collectors.droppedConfirmationClientId = existingClient
        }
        val pendingRows = buildList {
            for (confirmation in confirmationResult.eligible) {
                add(confirmation to true)
            }
            if (confirmationsOnly) {
                // Aviso do pedido de atendente ainda pendente (a conversa já está em HUMAN): sai com a confirmação.
                // Só o aviso; o prompt de um balão velho pode já não casar com o estado da conversa.
                if (stillWaitingForBarber) {
                    dao.pendingOutboxForConversation(ctx.batch.identityHash)
                        .lastOrNull { HumanWaiting.isNotice(it.deduplicationKey) && it.attempts < 3 }
                        ?.let { notice ->
                            if (none { it.first.id == notice.id }) add(notice to false)
                        }
                }
                return@buildList
            }
            val latestOutboxId = "reply:${latestInbound.eventKey}"
            val pendingPrompt = dao.outboxMessage(latestOutboxId)
                ?.takeIf { it.conversationId == ctx.batch.identityHash && it.state == "PENDING" && it.attempts < 3 }
                ?: dao.pendingOutboxForConversation(ctx.batch.identityHash)
                    .lastOrNull {
                        !it.deduplicationKey.startsWith(PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX) &&
                            it.id in batchOutboxIds &&
                            it.attempts < 3
                    }
                // Aviso/lembrete do pedido de barbeiro ainda pendente (inclusive com 0 tentativas, quando a
                // mensagem foi editada durante a espera ou o envio ficou adiado): sai mesmo sem a chave original.
                ?: dao.pendingOutboxForConversation(ctx.batch.identityHash)
                    .lastOrNull {
                        stillWaitingForBarber && HumanWaiting.isNotice(it.deduplicationKey) && it.attempts < 3
                    }
                // Prompt pendente (resposta de mensagem editada na espera, lista reconstruída, pergunta do nome),
                // inclusive com 0 tentativas: é a mesma resposta, mesmo sem a chave original no lote.
                ?: dao.pendingOutboxForConversation(ctx.batch.identityHash)
                    .lastOrNull {
                        activePromptSession &&
                            !it.deduplicationKey.startsWith(PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX) &&
                            !HumanWaiting.isNotice(it.deduplicationKey) &&
                            it.attempts < 3
                    }
            if (pendingPrompt != null && none { it.first.id == pendingPrompt.id }) {
                if (pendingPrompt.id !in batchOutboxIds) carriedRetryId = pendingPrompt.id
                add(pendingPrompt to false)
            }
        }
        if (pendingRows.isEmpty()) {
            return PendingRowsResult(pendingRows = emptyList(), dispatchItems = emptyList(), carriedRetryId = null)
        }
        val bodiesById = pendingRows.associate { (row, _) -> row.id to row.body }
        val rawItems = pendingRows.map { (row, isConfirmation) ->
            DispatchItem(row.id, isConfirmation = isConfirmation, isNotice = HumanWaiting.isNotice(row.deduplicationKey))
        }
        val dispatchItems = if (stillWaitingForBarber) {
            confirmationsInsideNotice(rawItems, bodiesById)
        } else {
            rawItems
        }
        return PendingRowsResult(
            pendingRows = pendingRows,
            dispatchItems = dispatchItems,
            carriedRetryId = carriedRetryId,
        )
    }

    private suspend fun resolveEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        classified: ClassifiedInbound,
    ): TransactionOutcome {
        val dao = db.dao()
        val initialSession = dao.conversation(ctx.batch.identityHash)
        // Conversa esperando o barbeiro (HUMAN, sem pausa do dono): o robô só age para devolver ("0"), terminar de enviar
        // um aviso adiado ou lembrar (a cada 10 min, no máximo 3 por espera). Sem nada disso, segue calado como sempre.
        val waitingPlan = if (initialSession?.step == "HUMAN" && !initialSession.paused) {
            HumanWaiting.plan(dao.humanNoticeRows(ctx.batch.identityHash), ctx.batch.identityHash, ctx.currentTime)
        } else {
            null
        }
        val returnInBatch = classified.eligibleInbound.any { HumanWaiting.isReturnCommand(it.body) }
        val waitingNeedsAction = waitingPlan != null && (returnInBatch || waitingPlan.carry != null || waitingPlan.reminderDue)
        if (initialSession?.paused == true || (initialSession?.step == "HUMAN" && !waitingNeedsAction)) {
            if (!snapshotCurrent()) throw StaleBatchException()
            cancelAllPendingInTx(ctx, collectors)
            val toInsert = ArrayList<InboundEventEntity>(classified.ignoredInbound.size + classified.eligibleInbound.size)
            for (event in classified.ignoredInbound) toInsert += InboundEventEntity(event.eventKey, ctx.currentTime)
            for (event in classified.eligibleInbound) toInsert += InboundEventEntity(event.eventKey, ctx.currentTime)
            dao.insertEvents(toInsert)
            val maxInboundTimestamp = maxOf(
                classified.eligibleInbound.maxOf { it.timestamp },
                classified.repeatedInbound.maxOfOrNull { it.timestamp } ?: 0L,
            )
            dao.saveMessagingBinding(
                initialBinding.copy(lastProcessedAt = maxOf(initialBinding.lastProcessedAt, maxInboundTimestamp)),
            )
            val silenceReason = if (isLoopBreakerHumanWait(initialBinding, initialSession)) {
                NOT_UNDERSTOOD_REASON
            } else {
                "Conversa com você; o robô volta 1 hora depois da sua última mensagem, ou quando você devolver"
            }
            return TransactionOutcome.Silent(silenceReason)
        }
        // Check quota BEFORE creating a provisional client or committing any conversation/booking transition.
        val quota = settings?.checkOperationalQuota(ctx.batch.identityHash, ctx.currentTime, initialBinding.automationSince)
            ?: OperationalQuotaResult.ALLOWED
        when (quota) {
            OperationalQuotaResult.ALLOWED -> Unit
            OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT,
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT -> {
                if (!snapshotCurrent()) throw StaleBatchException()
                pauseForConversationQuota(initialBinding, ctx.currentTime)
                cancelAllPendingInTx(ctx, collectors)
                dao.insertEvents(ctx.events.map { InboundEventEntity(it.eventKey, ctx.currentTime) })
                return TransactionOutcome.ConversationQuotaPaused(quota, initialBinding.automationSince)
            }
            OperationalQuotaResult.GLOBAL_HOURLY_LIMIT -> {
                if (!snapshotCurrent()) throw StaleBatchException()
                dao.insertEvents(ctx.events.map { InboundEventEntity(it.eventKey, ctx.currentTime) })
                dao.forgetOutboxSentAt(ctx.batch.identityHash)
                return TransactionOutcome.GlobalQuotaPaused
            }
            OperationalQuotaResult.REJECTED ->
                return TransactionOutcome.Silent("Limite temporário de envio; o robô não respondeu")
        }
        val activeBinding = prepareEligibleInboundInTx(ctx, initialBinding, classified.eligibleInbound, classified.ignoredInbound)
        val clientId = requireNotNull(activeBinding.clientId)
        val generation = activeBinding.automationSince
        val loopState = processEligibleInboundLoopInTx(
            ctx = ctx,
            collectors = collectors,
            activeBinding = activeBinding,
            clientId = clientId,
            generation = generation,
            eligibleInbound = classified.eligibleInbound,
            waitingPlan = waitingPlan,
            returnInBatch = returnInBatch,
        )
        return finalizeEligibleInboundInTx(
            ctx = ctx,
            collectors = collectors,
            clientId = clientId,
            generation = generation,
            classified = classified,
            loopState = loopState,
            waitingPlan = waitingPlan,
        )
    }

    private suspend fun prepareEligibleInboundInTx(
        ctx: ContinueTxContext,
        initialBinding: ConversationBinding,
        eligibleInbound: List<OperationalEvent>,
        ignoredInbound: List<OperationalEvent>,
    ): ConversationBinding {
        // Figurinha depois do "ok" não desfaz o "ok"; áudio antes dele, sim.
        val lastText = ctx.events.indexOf(eligibleInbound.last())
        recordIgnoredInbound(
            ctx.batch.identityHash,
            ignoredInbound,
            ctx.currentTime,
            unanswered = ignoredInbound.filter { ctx.events.indexOf(it) < lastText },
        )
        if (initialBinding.clientId != null) return initialBinding
        val dao = db.dao()
        val provisionalId = UUID.randomUUID().toString()
        val visible = stripInvisibleChars(
            normalizeUnicodeSpaces(ctx.batch.displayLabel).replace('\u0085', ' '),
            keepZwj = true,
            keepVariationSelectors = true,
        ).trim { it.isWhitespace() || it == '\u200D' }
        val provisionalName = if (!hasVisibleContent(visible)) {
            "Cliente WhatsApp"
        } else {
            visible.substring(0, safeGraphemeEnd(visible, 40))
                .trim { it.isWhitespace() || it == '\u200D' }
                .takeIf(::hasVisibleContent)
                ?: "Cliente WhatsApp"
        }
        dao.saveClient(
            ClientEntity(
                id = provisionalId,
                name = provisionalName,
                phone = "",
                source = "whatsapp",
                nameConfirmed = false,
            ),
        )
        val newAutomationSince = maxOf(
            initialBinding.automationSince,
            (eligibleInbound.first().timestamp - 1L).coerceAtLeast(0L),
        )
        return initialBinding.copy(
            clientId = provisionalId,
            paused = false,
            automationSince = newAutomationSince,
        ).also { dao.saveMessagingBinding(it) }
    }

    private suspend fun processEligibleInboundLoopInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        activeBinding: ConversationBinding,
        clientId: String,
        generation: Long,
        eligibleInbound: List<OperationalEvent>,
        waitingPlan: HumanWaiting.Plan?,
        returnInBatch: Boolean,
    ): EligibleLoopState {
        val dao = db.dao()
        val coordinator = PersistentConversationCoordinator(db, operational = true) { id ->
            if (!snapshotCurrent()) throw StaleBatchException()
            blocked(id, clientId, generation)
        }
        val state = EligibleLoopState(
            streak = activeBinding.invalidStreak,
            nextPausedAt = activeBinding.pausedAt,
            reminderPending = waitingPlan?.reminderDue == true && !returnInBatch,
        )
        for (event in eligibleInbound) {
            if (externallyBlocked(ctx.batch.identityHash, clientId, generation)) throw StaleBatchException()
            val session = dao.conversation(ctx.batch.identityHash)
            val waiting = session?.step == "HUMAN" && session.paused != true
            var leftWaiting = false
            if (waiting && HumanWaiting.isReturnCommand(event.body)) {
                // O próprio cliente devolveu ao robô. Caminho próprio, NÃO é o "devolver" do dono: não anda a geração
                // (a cota por conversa segue contando), não mexe na pausa geral nem desbloqueia. Sai do HUMAN, apaga o que
                // restou da sessão e deixa o coordenador responder com o menu normal.
                dao.cancelSupersededOutbox(ctx.batch.identityHash)
                dao.deleteConversation(ctx.batch.identityHash)
                db.menus().delete(ctx.batch.identityHash)
                // Pediu (ou o robô desistiu) e voltou no mesmo lote: o dono não é avisado de nada. O aviso antigo, se houver, sai da bandeja.
                collectors.ownerNotices.removeAll {
                    it is OwnerNotice.BarberRequested && it.conversationId == ctx.batch.identityHash
                }
                collectors.ownerNotices += OwnerNotice.LeftWaiting(ctx.batch.identityHash)
                if (state.streak >= LOOP_BREAKER_LIMIT) state.streak = LOOP_BREAKER_LIMIT - 1
                state.nextPausedAt = 0L
                state.robotGaveUpInBatch = false
                state.humanNoticeId = null
                state.lastReply = null
                leftWaiting = true
            } else if (session?.paused == true || session?.step == "HUMAN") {
                // Handoff or loop breaker is an intentional transition, not a stale external snapshot. Preserve it and consume history.
                dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime))
                // O aviso do pedido deste lote (ou um adiado) e as confirmações de horário não se cancelam aqui: o resto da fila
                // pendente sim. As confirmações que não são deste lote são canceladas mais abaixo, ao montar o envio.
                dao.cancelPendingOutboxExceptHumanNoticesAndConfirmations(ctx.batch.identityHash)
                if (waiting && state.reminderPending) {
                    state.reminderPending = false
                    val id = "reply:${event.eventKey}"
                    val key = HumanWaiting.waitKey(ctx.batch.identityHash, ctx.currentTime, event.eventKey)
                    if (dao.enqueue(OutboxEntity(id, ctx.batch.identityHash, HumanWaiting.REMINDER, key)) != -1L) {
                        state.humanNoticeId = id
                    }
                }
                if (state.lastReply != state.humanNoticeId) state.lastReply = null
                continue
            }
            val result = coordinator.process(
                event.eventKey,
                ctx.batch.identityHash,
                clientId,
                event.body,
                ctx.currentTime,
                preservePendingPrompt = true,
                handoffOnUnrecognized = state.streak + 1 >= LOOP_BREAKER_LIMIT,
                sentAt = event.timestamp,
            )
            if (!result.duplicate && result.reply != null) {
                if (result.robotGaveUp) {
                    state.streak = LOOP_BREAKER_LIMIT
                    state.nextPausedAt = ctx.currentTime
                    state.robotGaveUpInBatch = true
                } else if (result.unrecognizedInput) {
                    state.streak += 1
                } else if (!result.humanRequested && !leftWaiting) {
                    // Pedir o barbeiro e mandar "0" não zeram o contador anti-laço: alternar os dois não o contorna.
                    state.streak = 0
                }
            }
            if (!result.duplicate) {
                state.lastReply = result.outboxId
                if (result.humanRequested || result.robotGaveUp) {
                    state.humanNoticeId = result.outboxId
                    collectors.ownerNotices += OwnerNotice.BarberRequested(
                        conversationId = ctx.batch.identityHash,
                        at = ctx.currentTime,
                        robotDidNotUnderstand = result.robotGaveUp,
                    )
                }
                result.bookingChange?.let { collectors.ownerNotices += OwnerNotice.BookingChanged(it, ctx.currentTime) }
            }
        }
        return state
    }

    private suspend fun finalizeEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        clientId: String,
        generation: Long,
        classified: ClassifiedInbound,
        loopState: EligibleLoopState,
        waitingPlan: HumanWaiting.Plan?,
    ): TransactionOutcome {
        // A newer notification can replace this snapshot while a confirmation is being persisted.
        // Roll back the entire batch, including provisional client, booking and inbound claims, instead of committing a partial transition.
        if (!enabledInTx() || !snapshotCurrent()) throw StaleBatchException()
        val currentBinding = ctx.bindings.get(ctx.batch.identityHash) ?: throw StaleBatchException()
        if (currentBinding.blocked || currentBinding.clientId != clientId || currentBinding.automationSince != generation ||
            currentBinding.paused || ctx.bindings.clientLinkedElsewhere(ctx.batch.identityHash, clientId)
        ) {
            throw StaleBatchException()
        }
        val dao = db.dao()
        val maxInboundTimestamp = maxOf(
            classified.eligibleInbound.maxOf { it.timestamp },
            classified.repeatedInbound.maxOfOrNull { it.timestamp } ?: 0L,
        )
        val savedBinding = currentBinding.copy(
            lastProcessedAt = maxOf(currentBinding.lastProcessedAt, maxInboundTimestamp),
            invalidStreak = loopState.streak,
            pausedAt = loopState.nextPausedAt,
        )
        dao.saveMessagingBinding(savedBinding)
        val finalSession = dao.conversation(ctx.batch.identityHash)
        val batchOutboxIds = ctx.events.asSequence()
            .filter { !it.own && !it.media && it.timestamp > generation }
            .map { "reply:${it.eventKey}" }
            .toSet()
        if (savedBinding.paused || finalSession?.paused == true || finalSession?.step == "HUMAN") {
            return dispatchHumanNoticeInTx(
                ctx = ctx,
                collectors = collectors,
                savedBinding = savedBinding,
                finalSession = finalSession,
                batchOutboxIds = batchOutboxIds,
                loopState = loopState,
                waitingPlan = waitingPlan,
            )
        }
        val confirmationResult = eligiblePendingConfirmations(ctx.batch.identityHash, batchOutboxIds)
        if (confirmationResult.cancelledUnwarned) {
            collectors.droppedConfirmationClientId = savedBinding.clientId
                ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
        }
        val lastReply = loopState.lastReply
        val dispatchItems = buildList {
            for (confirmation in confirmationResult.eligible) {
                // A fresh inbound notification replaces any sleeping retry timer; make the still-valid confirmation ready now.
                if (confirmation.nextAttemptAt > 0L) {
                    dao.resetPendingOutboxBackoff(confirmation.id)
                }
                add(DispatchItem(confirmation.id, isConfirmation = true))
            }
            if (lastReply != null && none { it.outboxId == lastReply }) {
                val pending = dao.outboxMessage(lastReply)
                if (pending != null && pending.conversationId == ctx.batch.identityHash && pending.state == "PENDING" && pending.attempts < 3) {
                    if (pending.nextAttemptAt > 0L) {
                        dao.resetPendingOutboxBackoff(pending.id)
                    }
                    add(DispatchItem(lastReply, isConfirmation = false, isNotice = HumanWaiting.isNotice(pending.deduplicationKey)))
                }
            }
        }
        if (dispatchItems.isEmpty()) {
            // Replaying notification history is not authorization to resurrect an older unsent prompt.
            cancelAllPendingInTx(ctx, collectors)
            return TransactionOutcome.Nothing
        }
        val carriedId = lastReply?.takeIf { id -> id !in batchOutboxIds && dispatchItems.any { it.outboxId == id } }
        return TransactionOutcome.Dispatch(
            savedBinding,
            dispatchItems,
            carriedOutboxId = carriedId,
            bookedSlots = snapshotBookedSlots(dispatchItems),
        )
    }

    private suspend fun dispatchHumanNoticeInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        savedBinding: ConversationBinding,
        finalSession: com.barberflow.app.data.ConversationSessionEntity?,
        batchOutboxIds: Set<String>,
        loopState: EligibleLoopState,
        waitingPlan: HumanWaiting.Plan?,
    ): TransactionOutcome {
        val dao = db.dao()
        // Esperando o barbeiro e sem pausa: sai UMA mensagem, o aviso/lembrete (do lote, ou o adiado que ainda estava
        // pendente), e com ele a confirmação de um horário já gravado neste lote, se houver.
        val stillWaiting = finalSession?.step == "HUMAN" && finalSession.paused != true && !savedBinding.paused
        val noticeId = if (stillWaiting) loopState.humanNoticeId ?: waitingPlan?.carry?.id else null
        val notice = noticeId?.let { dao.outboxMessage(it) }
            ?.takeIf {
                it.conversationId == ctx.batch.identityHash &&
                    it.state == "PENDING" &&
                    it.attempts < 3 &&
                    HumanWaiting.isNotice(it.deduplicationKey)
            }
        if (notice != null) {
            // O horário já está na agenda: a confirmação vai junto do aviso, desde que o texto combinado caiba no limite.
            // Se passar do limite seguro, sai SÓ o aviso e a confirmação permanece na própria linha. Confirmação velha cai.
            val confirmationResult = eligiblePendingConfirmations(ctx.batch.identityHash, batchOutboxIds)
            val confirmations = confirmationResult.eligible
            cancelUncombinableConfirmationsInTx(ctx, collectors, savedBinding, confirmations, confirmationResult.cancelledUnwarned)
            val combinedConfirmations = if (
                confirmations.isNotEmpty() &&
                OutboxDispatcher.combinedFitsLimit(confirmations.map { it.body }, notice.body)
            ) {
                confirmations
            } else {
                emptyList()
            }
            for (confirmation in combinedConfirmations) {
                if (confirmation.nextAttemptAt > 0L) dao.resetPendingOutboxBackoff(confirmation.id)
            }
            if (notice.nextAttemptAt > 0L) dao.resetPendingOutboxBackoff(notice.id)
            val noticeItems = listOf(
                DispatchItem(
                    notice.id,
                    isConfirmation = combinedConfirmations.isNotEmpty(),
                    isNotice = true,
                    confirmationIds = combinedConfirmations.map { it.id },
                ),
            )
            return TransactionOutcome.Dispatch(
                savedBinding,
                noticeItems,
                carriedOutboxId = notice.id.takeIf { it !in batchOutboxIds },
                bookedSlots = snapshotBookedSlots(noticeItems),
                diagnosticReason = if (loopState.robotGaveUpInBatch) NOT_UNDERSTOOD_REASON else null,
            )
        }
        cancelAllPendingInTx(ctx, collectors)
        val reason = when {
            loopState.robotGaveUpInBatch || isLoopBreakerHumanWait(savedBinding, finalSession) ->
                NOT_UNDERSTOOD_REASON
            finalSession?.step == "HUMAN" ->
                "O cliente pediu para falar com você; o robô não responde até você devolver"
            else -> "Conversa com você; o robô volta 1 hora depois da sua última mensagem, ou quando você devolver"
        }
        return TransactionOutcome.Silent(reason)
    }

    private suspend fun cancelUncombinableConfirmationsInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        savedBinding: ConversationBinding,
        confirmations: List<OutboxEntity>,
        initialCancelledUnwarned: Boolean,
    ) {
        val dao = db.dao()
        var cancelledDropped = initialCancelledUnwarned
        dao.cancelPendingOutboxExceptHumanNoticesAndConfirmations(ctx.batch.identityHash)
        val eligibleIds = confirmations.mapTo(HashSet()) { it.id }
        for (row in dao.pendingConfirmations(ctx.batch.identityHash)) {
            if (row.id !in eligibleIds &&
                dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledDropped = true
            }
        }
        if (cancelledDropped) {
            collectors.droppedConfirmationClientId = savedBinding.clientId
                ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
        }
    }

    // Pergunta/menu da conversa (`reply:<evento>`) não traz metadado que a separe de textos
    // ligados ao horário cancelado ("Essa ação já foi concluída", lista de horários, limite de 2);
    // cancelar evita informação falsa e impede que a linha fique presa em PENDING.
    private suspend fun cancelFollowingPrompts(state: DispatchState, fromIndex: Int) {
        val dao = db.dao()
        for (j in (fromIndex + 1) until state.items.size) {
            val next = state.items[j]
            if (!next.isConfirmation && !next.isNotice) {
                dao.cancelOutboxById(next.outboxId)
                state.cancelledPromptIndices += j
            }
        }
    }

    private suspend fun runDispatchLoop(
        state: DispatchState,
        conversationId: String,
        startIndex: Int,
        checkingPostPacing: Boolean,
    ): DispatchStep {
        val pauseGate: suspend (String, Boolean) -> Boolean = { id, notice ->
            dispatchBlockedInTransaction(id, state.expectedClient, state.generation, notice)
        }
        val deferGate: suspend (String) -> Boolean = {
            DataMaintenanceLock.isMaintenanceActive || !enabledInTx() || !snapshotCurrent()
        }
        for (index in startIndex until state.items.size) {
            if (index in state.cancelledPromptIndices) continue
            val item = state.items[index]
            val isSecondaryAfterSent = state.anySent && index > 0 && !item.isConfirmation
            val postPacingNow = checkingPostPacing && index == startIndex
            val hasConfirmationAhead = (index until state.items.size).any { state.items[it].isConfirmation }
            val gate = evaluateDispatchGateLocked(
                outboxId = item.outboxId,
                expectedClient = state.expectedClient,
                generation = state.generation,
                confirmationIds = item.confirmationIds,
                hasConfirmationAhead = hasConfirmationAhead,
            )
            when (gate) {
                DispatchGate.Ready -> Unit
                is DispatchGate.Cancel -> {
                    cancelRemainingItems(state.items, index, state.expectedClient)
                    if (!state.anySent) recordSilence(state.batch, gate.reason)
                    return DispatchStep.Finished(state.finalResult)
                }
                is DispatchGate.Defer -> {
                    if (!postPacingNow && isSecondaryAfterSent) {
                        db.dao().cancelOutboxById(item.outboxId)
                        break
                    }
                    if (confirmationDroppedByBookingChange(item, state.bookedSlots)) {
                        cancelFollowingPrompts(state, index)
                        continue
                    }
                    if (gate.needsDismissedCheck) {
                        return DispatchStep.NeedsDismissedCheck(
                            state = state,
                            index = index,
                            warnCancelledAfter = true,
                            returnResult = null,
                            useReturnResult = false,
                        )
                    }
                    warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.bookedSlots)
                    return DispatchStep.Finished(state.finalResult)
                }
            }
            if (!postPacingNow && replyPacing !== ReplyPacing.None && !state.paced) {
                state.paced = true
                return DispatchStep.NeedsPacing(state, index)
            }
            val result = OutboxDispatcher(
                db = db,
                adapter = adapter,
                pauseGate = { id -> pauseGate(id, item.isNotice) },
                retryUnavailable = allowOutboxRetry && !isSecondaryAfterSent,
                now = now,
                cancelOnUnavailable = isSecondaryAfterSent,
                deferGate = deferGate,
                beforeClaim = {
                    settings?.releaseExpiredHourlyLimitPauseIfNeeded()
                    enabled()
                },
            ).dispatch(item.outboxId, item.confirmationIds)
            if (result == SendResult.Sent) {
                state.anySent = true
                state.finalResult = SendResult.Sent
            } else if (result != null) {
                if (isSecondaryAfterSent) {
                    // Primary confirmation already succeeded; do not fail or retry a secondary message if the notification closed.
                    break
                }
                val step = handleNonSentDispatchResult(state, conversationId, index, item, result)
                if (step != null) return step
                continue
            } else if (isSecondaryAfterSent) {
                db.dao().cancelOutboxById(item.outboxId)
                break
            } else {
                if (confirmationDroppedByBookingChange(item, state.bookedSlots)) {
                    cancelFollowingPrompts(state, index)
                    continue
                }
                if (!DataMaintenanceLock.isMaintenanceActive &&
                    dispatchBlocked(conversationId, state.expectedClient, state.generation, item.isNotice)
                ) {
                    // Pausa ou mudança de vínculo entre o portão e a reivindicação: OutboxDispatcher não cancela antes do claim.
                    cancelRemainingItems(state.items, index, state.expectedClient)
                    warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.bookedSlots)
                    return DispatchStep.Finished(state.finalResult)
                }
                if (!DataMaintenanceLock.isMaintenanceActive &&
                    db.dao().outboxMessage(item.outboxId)?.state == "PENDING" &&
                    enabled() &&
                    !snapshotCurrent() &&
                    hasConfirmationAhead
                ) {
                    return DispatchStep.NeedsDismissedCheck(
                        state = state,
                        index = index,
                        warnCancelledAfter = true,
                        returnResult = null,
                        useReturnResult = false,
                    )
                }
                warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.bookedSlots)
                return DispatchStep.Finished(state.finalResult)
            }
        }
        return DispatchStep.Finished(state.finalResult ?: state.cancelledConfirmationResult)
    }

    private suspend fun handleNonSentDispatchResult(
        state: DispatchState,
        conversationId: String,
        index: Int,
        item: DispatchItem,
        result: SendResult,
    ): DispatchStep? {
        val dao = db.dao()
        val currentState = dao.outboxMessage(item.outboxId)?.state
        if (item.isConfirmation &&
            currentState == "CANCELLED" &&
            !MessagingSettings.isQuotaUnavailable(result) &&
            result is SendResult.Unavailable &&
            confirmationDroppedByBookingChange(item, state.bookedSlots)
        ) {
            cancelFollowingPrompts(state, index)
            state.cancelledConfirmationResult = result
            return null
        }
        if (result is SendResult.Unavailable &&
            !DataMaintenanceLock.isMaintenanceActive &&
            dispatchBlocked(conversationId, state.expectedClient, state.generation, item.isNotice)
        ) {
            // Pausa do robô ou assunção da conversa durante o envio: o despachante pode ter devolvido
            // a linha a PENDING para uma nova tentativa que não vai acontecer; cancela o que sobrou e avisa.
            cancelRemainingItems(state.items, index, state.expectedClient)
            warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.bookedSlots)
            if (currentState == "FAILED" && item.isConfirmation) {
                val ids = item.confirmationIds.ifEmpty { listOf(item.outboxId) }
                val rowsById = dao.outboxMessagesByIds(ids).associateBy { it.id }
                val failedIds = ids.filter {
                    rowsById[it]?.state == "FAILED" && settings?.isConfirmationWarningRecorded(it) != true
                }
                if (failedIds.isNotEmpty()) {
                    recordUnsentConfirmationWarning(state.expectedClient, failedIds)
                }
            }
            return DispatchStep.Finished(result)
        }
        if (item.isConfirmation) {
            if (currentState == "FAILED" || currentState == "UNCERTAIN") {
                // O lote para aqui: a confirmação seguinte que ficasse PENDING não sairia nunca nem avisaria.
                val unsent = mutableListOf<String>()
                for (j in (index + 1) until state.items.size) {
                    unsent += cancelItem(state.items[j])
                }
                // Só FAILED avisa "não foi enviada": em UNCERTAIN o envio pode ter saído e outbox.uncertain
                // já exibe o alerta dedicado de conferência nas telas Funcionamento e Saúde do sistema.
                if (currentState == "FAILED") {
                    val ids = item.confirmationIds.ifEmpty { listOf(item.outboxId) }
                    val rowsById = dao.outboxMessagesByIds(ids).associateBy { it.id }
                    unsent += ids.filter { rowsById[it]?.state == "FAILED" }
                }
                val unwarned = unsent.filter { settings?.isConfirmationWarningRecorded(it) != true }
                if (unwarned.isNotEmpty()) {
                    recordUnsentConfirmationWarning(state.expectedClient, unwarned)
                }
            } else if (
                currentState == "PENDING" &&
                !DataMaintenanceLock.isMaintenanceActive &&
                enabled() &&
                !snapshotCurrent() &&
                (item.confirmationIds.isEmpty() ||
                    dao.outboxMessagesByIds(item.confirmationIds).any { it.state == "PENDING" })
            ) {
                return DispatchStep.NeedsDismissedCheck(
                    state = state,
                    index = index,
                    warnCancelledAfter = false,
                    returnResult = result,
                    useReturnResult = true,
                )
            } else if (currentState == "CANCELLED") {
                // O despachante cancelou a linha ao reivindicar o envio (a cota do minuto da conversa ou a da hora
                // estourou DENTRO do despacho, depois de o portão ver "pronto"): a confirmação do horário gravado morre,
                // e as seguintes do lote também não saem.
                for (j in (index + 1) until state.items.size) cancelItem(state.items[j])
                warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.bookedSlots)
            }
        }
        return DispatchStep.Finished(result)
    }

    /**
     * O robô segue ligado e sem pausa da dona, mas o ouvinte de notificações está desconectado (queda/religação do Android).
     * Diferente de pausa, desligamento ou licença vencida, que são definitivos para o que chegou: aqui a mensagem volta
     * na releitura da bandeja quando o ouvinte reconecta.
     */
    private suspend fun enabledInTx(): Boolean = enabledInTransaction?.invoke() ?: enabled()

    private fun listenerDroppedWhileOn(): Boolean =
        settings != null && settings.operationalEnabled && !settings.paused && !settings.listenerConnected

    private fun listenerDroppedWhileOnInTransaction(): Boolean =
        settings != null && settings.operationalEnabled && !settings.isPausedAsStored() && !settings.listenerConnected

    private fun mergePostCommitError(current: Throwable?, next: Throwable): Throwable {
        if (current == null) return next
        return if (current !is CancellationException && next is CancellationException) {
            addSuppressedToSameClassRoot(next, current)
            next
        } else {
            addSuppressedToSameClassRoot(current, next)
            current
        }
    }

    // Os avisos já coletados após o commit do bloqueio pelo nome saem sempre em NonCancellable,
    // mesmo sem cancelamento prévio em `observe`; cada bloco isola erro não-VME e preserva a raiz.
    internal suspend fun runObserveWithLabelBlockDelivery(
        observe: suspend () -> Unit,
        observedLeftWaiting: MutableList<String>,
        labelBlockedClientId: () -> String?,
        labelBlockedConfirmations: () -> List<OutboxEntity>,
    ) {
        var observeCancelled: CancellationException? = null
        try {
            try {
                observe()
            } catch (cancelled: CancellationException) {
                observeCancelled = cancelled
            }
            var primaryError: Throwable? = observeCancelled
            val blocked = labelBlockedConfirmations()
            if (blocked.isNotEmpty()) {
                var warnError: Throwable? = null
                val vmError: VirtualMachineError? = withContextExactVm(NonCancellable) {
                    try {
                        val unwarned = blocked
                            .filter { settings?.isConfirmationWarningRecorded(it.id) != true }
                            .map { it.id }
                            .distinct()
                        if (unwarned.isNotEmpty()) {
                            recordUnsentConfirmationWarning(labelBlockedClientId()?.takeIf { it.isNotBlank() }, unwarned)
                        }
                        null
                    } catch (vm: VirtualMachineError) {
                        vm
                    } catch (error: Throwable) {
                        warnError = error
                        null
                    }
                }
                if (vmError != null) throw vmError
                warnError?.let { error -> primaryError = mergePostCommitError(primaryError, error) }
            }
            if (observedLeftWaiting.isNotEmpty()) {
                val leftWaitingNotices = observedLeftWaiting.map { OwnerNotice.LeftWaiting(it, resetThrottle = true) }
                var noticeError: Throwable? = null
                val vmError: VirtualMachineError? = withContextExactVm(NonCancellable) {
                    try {
                        deliverOwnerNotices(leftWaitingNotices)
                        null
                    } catch (vm: VirtualMachineError) {
                        vm
                    } catch (error: Throwable) {
                        noticeError = error
                        null
                    }
                }
                if (vmError != null) throw vmError
                noticeError?.let { error -> primaryError = mergePostCommitError(primaryError, error) }
            }
            val error = primaryError
            if (error != null) throw error
        } finally {
            observedLeftWaiting.clear()
        }
    }

    /**
     * A hora da pausa conta da ÚLTIMA fala da dona, não de quando o robô a viu (fila, ouvinte caído): "o robô volta nela
     * 1 hora depois da sua última mensagem". Nunca no futuro, nunca antes de uma pausa que já conta mais tarde, e nunca 0
     * (0 é "pausa sem prazo").
     */
    private fun ownPauseAt(ownSpeechAt: Long, currentTime: Long, previousPausedAt: Long = 0L): Long {
        val effectivePrevious = if (previousPausedAt - currentTime > FUTURE_GENERATION_TOLERANCE_MS) 0L else previousPausedAt
        return maxOf(effectivePrevious, ownSpeechAt).coerceIn(1L, maxOf(1L, currentTime))
    }

    private fun ownerPausedBinding(
        conversationId: String,
        displayLabel: String,
        ownSpeechAt: Long,
        currentTime: Long,
    ): ConversationBinding = ConversationBinding(
        conversationId = conversationId,
        displayLabel = truncateDisplayLabel(displayLabel),
        clientId = null,
        paused = true,
        lastSeenAt = currentTime,
        automationSince = 0,
        lastProcessedAt = 0,
        blocked = false,
        invalidStreak = 0,
        pausedAt = ownPauseAt(ownSpeechAt, currentTime),
    )

    // Corte da última restauração/limpeza (outbox vazio): evita confundir eco velho do robô com fala do dono em conversa nova.
    private fun activeOwnSpeechCutoff(currentTime: Long): Long {
        val fromSettings = try {
            settings?.activeOwnSpeechCutoff(currentTime)
        } catch (_: RuntimeException) {
            null
        }
        if (fromSettings != null) return fromSettings
        val context = AppDatabase.appContextFor(db) ?: return 0L
        return try {
            RobotWatchState(context).activeOwnSpeechCutoff(currentTime)
        } catch (_: RuntimeException) {
            0L
        }
    }

    /**
     * Lote que a bandeja já não confirma (notificação dispensada ou trocada antes do robô chegar): ele não pode responder,
     * mas a fala do dono nele aconteceu. Sem gravá-la, uma queda do serviço (a memória da fila é só RAM) faria o robô
     * responder por cima do dono na próxima mensagem. Conversa bloqueada fica intocada; sem vínculo ainda, cria na mesma
     * transação o vínculo pausado igual ao caminho normal (reconhecível depois por `ConversationBindings.observe`, fora da
     * cota de 100 desconhecidos); já existente sem pausa, pausa; já pausada, a fala nova renova a hora, e a pausa sem prazo
     * (inclusive a por limite com pedido de barbeiro sem resposta) ganha a hora contada dessa fala, como no caminho normal
     * (só o cliente ligado a outra conversa fica sem prazo).
     * Vale com o robô desligado e em pausa global, como no caminho normal, e também com o ouvinte caído, onde o caminho
     * normal NÃO grava (devolve o lote à releitura): com o ouvinte caído não se
     * sabe se a notificação foi dispensada ou só ficou ilegível, mas gravar é seguro nos dois casos. Dispensada, a fala não
     * volta na releitura e sem isto se perderia; ilegível, a releitura traz a mesma fala já gravada, que não pausa de novo, e a
     * conversa já está pausada como o caminho normal a deixaria. Nunca responde. Repetir é seguro: o evento gravado não pausa
     * duas vezes.
     */
    private suspend fun pauseForOwnerSpeechOfStaleBatch(
        conversationId: String,
        displayLabel: String,
        ownEvents: List<OperationalEvent>,
        currentTime: Long,
    ) {
        // Robô desligado ou em pausa global não impede gravar a pausa da conversa (o caminho normal grava). Com o ouvinte
        // caído o caminho normal NÃO grava, mas aqui sim: esperar a releitura da bandeja perderia a fala de uma notificação
        // já dispensada.
        if (ownEvents.isEmpty() || !isAndroidSupportedForRobot(sdkInt)) return
        val outboxOwnCutoff = activeOwnSpeechCutoff(currentTime)
        db.runCommittedTransaction<StaleOwnerSpeechOutcome>(
            needsPostCommit = { it.leftWaiting || it.unsentConfirmationIds.isNotEmpty() },
            postCommit = { outcome ->
                var firstError: Throwable? = null
                if (outcome.leftWaiting) {
                    firstError = runContinueStep(firstError) {
                        deliverOwnerNotices(listOf(OwnerNotice.LeftWaiting(conversationId, resetThrottle = true)))
                    }
                }
                if (outcome.unsentConfirmationIds.isNotEmpty()) {
                    firstError = runContinueStep(firstError) {
                        recordUnsentConfirmationWarning(
                            outcome.clientId?.takeIf { it.isNotBlank() },
                            outcome.unsentConfirmationIds,
                        )
                    }
                }
                if (firstError != null) throw firstError
            },
        ) {
            val dao = db.dao()
            val binding = dao.messagingBinding(conversationId)
            if (binding != null && binding.blocked) return@runCommittedTransaction StaleOwnerSpeechOutcome()
            // Já pausada: a fala nova renova a hora e dá prazo à pausa sem prazo, igual ao caminho normal (sem isso a conversa
            // ficava presa até alguém devolvê-la); só o cliente ligado a outra conversa segue sem prazo, por segurança.
            if (binding != null && binding.paused &&
                binding.clientId?.let { ConversationBindings(db).clientLinkedElsewhere(conversationId, it) } == true
            ) {
                return@runCommittedTransaction StaleOwnerSpeechOutcome()
            }
            val effectiveAutomationSince = maxOf(
                binding?.let { effectiveOwnClockMark(it.automationSince, currentTime) } ?: 0L,
                outboxOwnCutoff,
            )
            val effectivePausedAt = binding?.let { effectiveOwnClockMark(it.pausedAt, currentTime) } ?: 0L
            val alreadyPaused = binding?.paused == true
            val eligibleOwn = ownEvents.filter { it.timestamp > effectiveAutomationSince }
            val rowIds = dao.insertEvents(eligibleOwn.map { InboundEventEntity(it.eventKey, currentTime) })
            var ownerSpoke = false
            var ownerSpokeAt = 0L
            for (i in eligibleOwn.indices) {
                val event = eligibleOwn[i]
                if (rowIds[i] != -1L &&
                    (!alreadyPaused || event.timestamp > effectivePausedAt) &&
                    isHumanOwnSpeech(conversationId, event)
                ) {
                    ownerSpoke = true
                    ownerSpokeAt = maxOf(ownerSpokeAt, event.timestamp)
                }
            }
            if (!ownerSpoke) return@runCommittedTransaction StaleOwnerSpeechOutcome()
            // `pause()` cancela toda a fila PENDING da conversa: recolhe antes as confirmações de horário
            // ainda não avisadas para o dono saber, uma vez só, que a confirmação não foi enviada.
            val unwarned = dao.pendingConfirmations(conversationId)
                .filter { settings?.isConfirmationWarningRecorded(it.id) != true }
            val unsentIds = unwarned.map { it.id }.distinct()
            val unsentClientId = if (unwarned.isNotEmpty()) {
                binding?.clientId ?: dao.conversation(conversationId)?.clientId
            } else {
                null
            }
            var leftWaiting = false
            if (binding == null) {
                dao.saveMessagingBinding(ownerPausedBinding(conversationId, displayLabel, ownerSpokeAt, currentTime))
                dao.cancelPendingOutbox(conversationId)
            } else {
                ConversationBindings(db, onLeftWaiting = { leftWaiting = true })
                    .pause(conversationId, now = ownPauseAt(ownerSpokeAt, currentTime, binding.pausedAt))
            }
            StaleOwnerSpeechOutcome(
                clientId = unsentClientId,
                unsentConfirmationIds = unsentIds,
                leftWaiting = leftWaiting,
            )
        }
    }

    /** Mesma proteção para o serviço, que descarta o lote antes de chamar [process] quando a bandeja não o confirma. */
    internal suspend fun recordOwnerSpeechOfStaleBatch(
        batch: OperationalBatch,
        carriedOwnEvents: List<OperationalEvent> = emptyList(),
    ) {
        DataMaintenanceLock.withProcessingIfIdle {
            val currentTime = now()
            if (currentTime < 0 || !batch.identityHash.matches(IDENTITY_HASH_REGEX)) return@withProcessingIfIdle Unit
            val own = (batch.events + carriedOwnEvents).asSequence()
                .filter {
                    it.own && it.eventKey.isNotBlank() && it.body.isNotBlank() && it.body.length <= 4096 &&
                        it.timestamp > 0 && it.timestamp <= currentTime &&
                        OperationalEventAge.observableOwn(it.timestamp, currentTime)
                }
                .distinctBy { it.eventKey }
                .sortedBy { it.timestamp }
                .toList()
                // Teto de 25: ficam as MAIS RECENTES (a última fala da dona é a que conta; ver a mesma regra em [process]).
                .takeLast(25)
            pauseForOwnerSpeechOfStaleBatch(batch.identityHash, batch.displayLabel, own, currentTime)
            forgetSentBeforeUnanswered(batch.identityHash, batch.events, currentTime)
        }
    }

    /**
     * Encerra confirmações PENDING deste lote quando a bandeja continuou ilegível até o limite de tentativas
     * (ou sem autorização) e a resposta não vai mais sair, gravando o aviso ao dono para cada uma ainda não avisada.
     */
    internal suspend fun cancelPendingConfirmationsOfStaleBatch(
        batch: OperationalBatch,
        allInConversation: Boolean = false,
    ) {
        DataMaintenanceLock.withProcessingIfIdle {
            if (!batch.identityHash.matches(IDENTITY_HASH_REGEX)) return@withProcessingIfIdle Unit
            val batchOutboxIds = batch.events.asSequence()
                .filter { !it.own && !it.media }
                .map { "reply:${it.eventKey}" }
                .toSet()
            if (!allInConversation && batchOutboxIds.isEmpty()) return@withProcessingIfIdle Unit
            db.runCommittedTransaction<StaleCancelledConfirmations>(
                needsPostCommit = { it.cancelledIds.isNotEmpty() },
                postCommit = { outcome ->
                    val unwarned = outcome.cancelledIds.filter { settings?.isConfirmationWarningRecorded(it) != true }
                    if (unwarned.isNotEmpty()) {
                        recordUnsentConfirmationWarning(outcome.clientId, unwarned)
                    }
                },
            ) {
                val dao = db.dao()
                val binding = dao.messagingBinding(batch.identityHash)
                if (binding?.blocked == true) return@runCommittedTransaction StaleCancelledConfirmations()
                val cancelled = mutableListOf<String>()
                for (row in dao.pendingConfirmations(batch.identityHash)) {
                    if ((allInConversation || row.id in batchOutboxIds) && dao.cancelOutboxById(row.id) == 1) {
                        cancelled += row.id
                    }
                }
                val clientId = if (cancelled.isNotEmpty()) {
                    binding?.clientId ?: dao.conversation(batch.identityHash)?.clientId
                } else {
                    null
                }
                StaleCancelledConfirmations(clientId = clientId, cancelledIds = cancelled.distinct())
            }
            Unit
        }
    }

    /** Cancela o item e as confirmações que iriam junto; devolve as confirmações de horário que de fato estavam PENDING. */
    private suspend fun cancelItem(item: DispatchItem): List<String> {
        val dao = db.dao()
        val cancelledConfirmations = mutableListOf<String>()
        if (dao.cancelOutboxById(item.outboxId) == 1 && item.isConfirmation && item.confirmationIds.isEmpty()) {
            cancelledConfirmations += item.outboxId
        }
        for (id in item.confirmationIds) {
            if (dao.cancelOutboxById(id) == 1) cancelledConfirmations += id
        }
        return cancelledConfirmations
    }

    /**
     * O portão de envio recusou (pausa da dona, robô desligado, vínculo mudado) depois de a transação já ter gravado o horário na
     * agenda: o que ainda estava PENDING não sai mais, e a dona é avisada, uma vez por confirmação, de que o cliente não a recebeu.
     */
    private suspend fun cancelRemainingItems(items: List<DispatchItem>, fromIndex: Int, clientId: String) {
        val unsent = mutableListOf<String>()
        for (j in fromIndex until items.size) unsent += cancelItem(items[j])
        val unwarned = unsent.filter { settings?.isConfirmationWarningRecorded(it) != true }
        if (unwarned.isNotEmpty()) recordUnsentConfirmationWarning(clientId, unwarned)
    }

    /**
     * Quem cancelou a fila durante a espera foi OUTRO caminho (a dona pausou, bloqueou ou separou o cliente; o despachante
     * cancelou depois de reivindicar): a linha da confirmação já está CANCELLED e o portão só a vê como adiada. Se o horário
     * segue na agenda (cancelar o horário também cancela a confirmação, e aí não há nada a avisar), a dona precisa saber.
     */
    private suspend fun warnConfirmationsCancelledElsewhere(
        items: List<DispatchItem>,
        fromIndex: Int,
        clientId: String,
        bookedSlots: Map<String, BookedSlot>,
    ) {
        val candidateIds = items.asSequence()
            .drop(fromIndex)
            .filter { it.isConfirmation }
            .flatMap { it.confirmationIds.ifEmpty { listOf(it.outboxId) }.asSequence() }
            .distinct()
            .toList()
        if (candidateIds.isEmpty()) return
        val dao = db.dao()
        val rowsById = dao.outboxMessagesByIds(candidateIds).associateBy { it.id }
        val appointmentIds = rowsById.values.asSequence()
            .filter { it.state == "CANCELLED" && settings?.isConfirmationWarningRecorded(it.id) != true }
            .map { it.deduplicationKey.substringAfter(PersistentConversationCoordinator.CONFIRMATION_APPOINTMENT_MARKER, "") }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        val appointmentsById = if (appointmentIds.isEmpty()) {
            emptyMap()
        } else {
            dao.appointmentsByIds(appointmentIds).associateBy { it.id }
        }
        val lost = candidateIds.filter { id ->
            val row = rowsById[id]
            row != null && row.state == "CANCELLED" && settings?.isConfirmationWarningRecorded(id) != true &&
                bookedSlotStillOnAgenda(row.deduplicationKey, bookedSlots[id], appointmentsById)
        }
        if (lost.isNotEmpty()) recordUnsentConfirmationWarning(clientId, lost)
    }

    /** Confirmação isolada cancelada porque o próprio horário mudou ou foi cancelado (não por pausa, bloqueio ou cota). */
    private suspend fun confirmationDroppedByBookingChange(
        item: DispatchItem,
        bookedSlots: Map<String, BookedSlot>,
    ): Boolean {
        if (DataMaintenanceLock.isMaintenanceActive || !item.isConfirmation || item.confirmationIds.isNotEmpty()) return false
        val row = db.dao().outboxMessage(item.outboxId) ?: return false
        return row.state == "CANCELLED" && !bookedSlotStillOnAgenda(row.deduplicationKey, bookedSlots[item.outboxId])
    }

    /**
     * O horário que uma confirmação gravada descrevia, tirado DENTRO da transação que a gravou. [warnConfirmationsCancelledElsewhere]
     * compara com a agenda de depois da espera: horário, cliente ou status diferentes é a confirmação VELHA, cancelada de propósito.
     * [status] CANCELLED = é a confirmação DE um cancelamento (o cliente cancelou pelo robô).
     */
    private data class BookedSlot(val startsAtEpochMs: Long, val clientId: String, val status: String)

    /** Retrato do horário de cada confirmação gravada do despacho, pelo ponteiro `|a:<agendamento>` da chave. Sem ponteiro, sem retrato. */
    private suspend fun snapshotBookedSlots(items: List<DispatchItem>): Map<String, BookedSlot> {
        val confirmationIds = items.asSequence()
            .filter { it.isConfirmation }
            .flatMap { it.confirmationIds.ifEmpty { listOf(it.outboxId) }.asSequence() }
            .distinct()
            .toList()
        if (confirmationIds.isEmpty()) return emptyMap()
        val dao = db.dao()
        val outboxById = dao.outboxMessagesByIds(confirmationIds).associateBy { it.id }
        val appointmentIdByOutboxId = HashMap<String, String>(outboxById.size)
        for (id in confirmationIds) {
            val key = outboxById[id]?.deduplicationKey ?: continue
            val appointmentId = key.substringAfter(PersistentConversationCoordinator.CONFIRMATION_APPOINTMENT_MARKER, "")
            if (appointmentId.isNotEmpty()) appointmentIdByOutboxId[id] = appointmentId
        }
        if (appointmentIdByOutboxId.isEmpty()) return emptyMap()
        val appointmentsById = dao.appointmentsByIds(appointmentIdByOutboxId.values.toList()).associateBy { it.id }
        val slots = HashMap<String, BookedSlot>(appointmentIdByOutboxId.size)
        for ((outboxId, appointmentId) in appointmentIdByOutboxId) {
            val appointment = appointmentsById[appointmentId] ?: continue
            slots[outboxId] = BookedSlot(appointment.startsAtEpochMs, appointment.clientId, appointment.status)
        }
        return slots
    }

    /**
     * A chave `confirm:<evento>|a:<agendamento>` aponta o horário; sem o ponteiro não há como conferir e vale avisar. Com ele, a
     * confirmação perdida é a de um horário que a agenda AINDA tem do jeito que ela o descrevia (mesmo cliente, mesmo horário, mesmo
     * status do retrato):
     *  - confirmação de horário marcado (retrato CONFIRMED) cujo horário foi remarcado, trocado de cliente ou cancelado depois: a
     *    confirmação velha foi cancelada de propósito, não avisa (J2);
     *  - confirmação DE cancelamento (retrato CANCELLED) que não saiu: o cliente acha que o pedido não foi atendido e a dona não
     *    sabe, avisa (decisão da hub, revisão do J5).
     * Sem retrato ([snapshot] nulo) só vale o horário confirmado.
     */
    private suspend fun bookedSlotStillOnAgenda(
        deduplicationKey: String,
        snapshot: BookedSlot?,
        prefetchedAppointments: Map<String, AppointmentEntity>? = null,
    ): Boolean {
        val appointmentId = deduplicationKey.substringAfter(PersistentConversationCoordinator.CONFIRMATION_APPOINTMENT_MARKER, "")
        if (appointmentId.isEmpty()) return true
        val current = if (prefetchedAppointments != null) {
            prefetchedAppointments[appointmentId]
        } else {
            db.dao().appointment(appointmentId)
        } ?: return false
        if (snapshot == null) return current.status == "CONFIRMED"
        return current.startsAtEpochMs == snapshot.startsAtEpochMs &&
            current.clientId == snapshot.clientId &&
            current.status == snapshot.status &&
            snapshot.status in setOf("CONFIRMED", "CANCELLED")
    }

    /** O cliente disse algo que pode mudar o combinado? Reagir com 👍 ao resumo não é pedir mudança. */
    private fun clientSpoke(event: OperationalEvent): Boolean =
        !event.own && !(event.media && OperationalNotificationParser.isPlainReaction(event.body))

    /**
     * O cliente escreveu algo que não vai ter resposta ([dropped]: atrasado, ou a notificação sumiu antes de o robô ler). O "ok" ou o 1
     * seguinte não pode marcar o que já estava na tela: o resumo volta e a próxima confirmação vale. Não contam: o que o robô já viu, o
     * próprio sim ou 1 (ele pode voltar na releitura da bandeja) e a figurinha ou o "obrigado" mandado depois dele.
     */
    private suspend fun forgetSentBeforeUnanswered(conversationId: String, dropped: List<OperationalEvent>, currentTime: Long) {
        val spoken = dropped.filter { clientSpoke(it) && it.timestamp in 1..currentTime }.sortedBy { it.timestamp }
        if (spoken.isEmpty()) return
        val seen = loadInboundReceivedAtByKeys(db, spoken.map { it.eventKey })
        val unseen = spoken.filter { it.eventKey !in seen }
        val yes = unseen.indexOfLast { confirms(it) }
        val last = unseen.filterIndexed { i, event ->
            !confirms(event) && (i < yes || yes < 0 || !event.media && smallTalkReply(event.body) == null)
        }.lastOrNull() ?: return
        db.dao().forgetOutboxSentBefore(conversationId, last.timestamp)
    }

    private fun confirms(event: OperationalEvent): Boolean =
        !event.media && (menuOptionNumber(event.body) == 1 || isClearYes(event.body))

    private suspend fun recordIgnoredInbound(
        conversationId: String,
        ignoredInbound: List<OperationalEvent>,
        currentTime: Long,
        bindingToSave: ConversationBinding? = null,
        unanswered: List<OperationalEvent> = ignoredInbound,
    ) {
        if (ignoredInbound.isEmpty() && bindingToSave == null) return
        if (!snapshotCurrent()) throw StaleBatchException()
        val dao = db.dao()
        if (ignoredInbound.isNotEmpty()) {
            val rowIds = dao.insertEvents(ignoredInbound.map { InboundEventEntity(it.eventKey, currentTime) })
            if (ignoredInbound.indices.any { rowIds[it] != -1L && ignoredInbound[it] in unanswered && clientSpoke(ignoredInbound[it]) }) dao.forgetOutboxSentAt(conversationId)
        }
        if (bindingToSave != null) {
            dao.saveMessagingBinding(bindingToSave)
        }
    }

    /**
     * Conversa esperando o barbeiro: a confirmação do horário e o aviso do pedido são UMA mensagem. Duas respostas em seguida
     * perderiam a segunda (o WhatsApp troca ou fecha a notificação depois da primeira).
     * Se o texto combinado passar do limite seguro de envio, sai SÓ o aviso e a confirmação fica na própria linha da fila.
     */
    private fun confirmationsInsideNotice(
        items: List<DispatchItem>,
        bodiesById: Map<String, String>,
    ): List<DispatchItem> {
        val notice = items.firstOrNull { it.isNotice } ?: return items.filterNot { it.isConfirmation }
        val confirmations = items.filter { it.isConfirmation && !it.isNotice }
        if (confirmations.isEmpty()) return items
        val noticeBody = bodiesById[notice.outboxId].orEmpty()
        val confirmationBodies = confirmations.map { bodiesById[it.outboxId].orEmpty() }
        val effectiveNotice = if (OutboxDispatcher.combinedFitsLimit(confirmationBodies, noticeBody)) {
            notice.copy(isConfirmation = true, confirmationIds = confirmations.map { it.outboxId })
        } else {
            notice.copy(isConfirmation = false, confirmationIds = emptyList())
        }
        return listOf(effectiveNotice) + items.filter { it !== notice && it !in confirmations }
    }

    /**
     * Coleta para o aviso único à dona uma conversa cujas mensagens nascidas no escuro passaram de 60 min.
     * Respeita todas as travas do robô: snapshot atual, Android suportado, robô ligado sem pausa geral, licença,
     * conversa não bloqueada/pausada/em espera do barbeiro e nenhuma fala humana própria cobrindo a mensagem.
     */
    private suspend fun maybeCollectBlindOverdue(
        batch: OperationalBatch,
        blindOverdueEvents: List<OperationalEvent>,
        carriedOwnEvents: List<OperationalEvent>,
        currentTime: Long,
        blindFrom: Long,
        blindUntil: Long,
    ): Boolean {
        if (blindOverdueEvents.isEmpty() || blindUntil <= 0L) return false
        if (!snapshotCurrent()) return false
        if (!isAndroidSupportedForRobot(sdkInt)) return false
        if (settings != null && (!settings.operationalEnabled || settings.paused)) return false
        if (!enabled()) return false
        val latestOverdueAt = blindOverdueEvents.maxOf { it.timestamp }
        val outboxOwnCutoff = activeOwnSpeechCutoff(currentTime)
        val ownCutoff = (latestOverdueAt - PAUSE_AUTO_RESUME_MS).coerceAtLeast(0L)
        val ownCandidates = (batch.events.asSequence() + carriedOwnEvents.asSequence())
            .filter { it.own && it.timestamp > outboxOwnCutoff && it.timestamp <= currentTime && it.timestamp >= ownCutoff }
        for (own in ownCandidates) {
            if (isHumanOwnSpeech(batch.identityHash, own)) return false
        }
        val dao = db.dao()
        val binding = dao.messagingBinding(batch.identityHash)
        val session = dao.conversation(batch.identityHash)
        if (binding != null) {
            if (binding.blocked) return false
            val pauseExpiredBeforeOverdue = pauseExpired(binding, latestOverdueAt, session) &&
                pauseExpired(binding, currentTime, session)
            if (binding.paused && !pauseExpiredBeforeOverdue) return false
            val clientId = binding.clientId
            if (clientId != null &&
                (dao.client(clientId) == null || dao.bindingsForClient(clientId).any { it.conversationId != batch.identityHash })
            ) {
                return false
            }
            val minRelevantTimestamp = maxOf(
                effectiveClockMark(binding.automationSince, currentTime),
                effectiveClockMark(binding.lastProcessedAt, currentTime),
            )
            if (blindOverdueEvents.none { it.timestamp > minRelevantTimestamp }) return false
        }
        val pauseExpiredForHuman = binding != null &&
            pauseExpired(binding, latestOverdueAt, session) &&
            pauseExpired(binding, currentTime, session)
        if (session != null && (session.paused || (session.step == "HUMAN" && !pauseExpiredForHuman))) return false
        val client = binding?.clientId?.let { dao.client(it) }
        val nameBinding = when {
            binding == null -> ConversationBinding(
                conversationId = batch.identityHash,
                displayLabel = truncateDisplayLabel(batch.displayLabel),
                clientId = null,
                paused = false,
                lastSeenAt = currentTime,
                automationSince = 0L,
                lastProcessedAt = 0L,
                blocked = false,
                invalidStreak = 0,
                pausedAt = 0L,
            )
            (binding.displayLabel.isBlank() || binding.displayLabel == "Conversa") &&
                batch.displayLabel.isNotBlank() && batch.displayLabel != "Conversa" ->
                binding.copy(displayLabel = truncateDisplayLabel(batch.displayLabel))
            else -> binding
        }
        val displayName = safeConversationName(nameBinding, client)
        try {
            onBlindOverdue(batch.identityHash, displayName, blindFrom)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // O aviso é um extra: nunca pausa nem derruba o robô.
        }
        return true
    }

    internal suspend fun deliverOwnerNotices(notices: List<OwnerNotice>) {
        var firstCancel: CancellationException? = null
        for (notice in consolidateOwnerNotices(notices)) {
            try {
                onOwnerNotice(notice)
            } catch (cancelled: CancellationException) {
                val primary = firstCancel
                if (primary == null) {
                    firstCancel = cancelled
                } else {
                    addSuppressedToSameClassRoot(primary, cancelled)
                }
            } catch (_: Exception) {
                // O aviso é um extra: nunca pausa nem derruba o robô.
            }
        }
        if (firstCancel != null) throw firstCancel
    }

    private fun recordSilence(batch: OperationalBatch, reason: String) {
        val label = batch.displayLabel.trim().ifBlank { "Conversa" }
        settings?.diagnostic("$reason ($label)")
    }

    internal suspend fun recordFutureSkewSilence(batch: OperationalBatch) {
        if (settings != null && hasUnseenClientTextEvent(db, batch.events)) {
            recordSilence(batch, FUTURE_TIMESTAMP_SILENCE_REASON)
        }
    }

    /**
     * A notificação foi fechada: as confirmações que ainda esperam na fila (PENDING) não saem e a dona é avisada. Só conta a linha
     * AINDA PENDING: cancelar o horário, remarcá-lo ou trocar o cliente (BookingStore) cancela a confirmação junto, e uma linha já
     * cancelada ou enviada não é confirmação perdida. Uma confirmação DE cancelamento fica PENDING e avisa como qualquer outra.
     */
    private suspend fun recordDismissedConfirmationIfNeeded(
        clientId: String,
        items: List<DispatchItem>,
        fromIndex: Int,
    ) {
        val candidateIds = items.asSequence()
            .drop(fromIndex)
            .filter { it.isConfirmation }
            .flatMap { item -> item.confirmationIds.ifEmpty { listOf(item.outboxId) }.asSequence() }
            .distinct()
            .toList()
        if (candidateIds.isEmpty()) return
        val rowsById = db.dao().outboxMessagesByIds(candidateIds).associateBy { it.id }
        val confirmationIds = candidateIds.filter { id -> rowsById[id]?.state == "PENDING" }
        if (confirmationIds.isEmpty()) return
        val unwarnedIds = confirmationIds.filter { settings?.isConfirmationWarningRecorded(it) != true }
        if (unwarnedIds.isEmpty()) return
        recordUnsentConfirmationWarning(clientId, unwarnedIds)
    }

    private suspend fun recordUnsentConfirmationWarning(
        clientId: String?,
        warnedOutboxIds: Collection<String> = emptyList(),
    ) {
        val clientName = clientId?.let { db.dao().client(it)?.name?.trim()?.takeIf { name -> name.isNotBlank() } }
        if (warnedOutboxIds.isNotEmpty()) {
            settings?.recordUnsentConfirmationWarningIfNew(clientName, warnedOutboxIds, now())
        } else {
            val message = unsentConfirmationWarningMessage(clientName)
            settings?.recordDismissedConfirmationWarning(message, now(), warnedOutboxIds)
            settings?.diagnostic(message)
        }
    }

    /** Cancela as confirmações vencidas e avisa a dona. Devolve o cliente avisado ("" = sem cliente), ou nulo se não havia o que avisar. */
    private suspend fun cancelExpiredPendingConfirmations(
        conversationId: String,
        expiredOutboxIds: Set<String>,
    ): String? = db.runCommittedTransaction<String?>(
        needsPostCommit = { it != null },
        postCommit = { clientId -> recordUnsentConfirmationWarning(clientId?.takeIf { it.isNotBlank() }) },
    ) {
        val dao = db.dao()
        val binding = dao.messagingBinding(conversationId)
        if (binding?.blocked == true) return@runCommittedTransaction null
        var cancelledAny = false
        for (row in dao.pendingConfirmations(conversationId)) {
            if (row.id in expiredOutboxIds &&
                dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledAny = true
            }
        }
        if (!cancelledAny) return@runCommittedTransaction null
        binding?.clientId ?: dao.conversation(conversationId)?.clientId ?: ""
    }

    /**
     * O dono falou de verdade nesta fala própria? Anexo REAL dele (a notificação traz mime/uri) sempre vale: o robô nunca
     * envia anexo. Qualquer outra coisa, inclusive texto que só COMEÇA com um marcador do WhatsApp ("📍 Endereço..."),
     * vale só se NÃO for o eco de algo que o robô enviou: sem essa comparação, o eco de uma resposta do robô que começa
     * com marcador calava a conversa com "Você respondeu".
     */
    private suspend fun isHumanOwnSpeech(conversationId: String, event: OperationalEvent): Boolean {
        if (event.media && !event.mediaFromBodyOnly) return true
        return !isRobotEcho(conversationId, event.body)
    }

    private suspend fun isRobotEcho(conversationId: String, body: String): Boolean {
        val normalized = normalizeBody(body)
        if (normalized.isEmpty()) return false
        return db.dao().outboxForConversation(conversationId, ROBOT_ECHO_LOOKBACK).any { row ->
            // A confirmation cancelled while adapter.send is in flight leaves the row CANCELLED (attempts > 0)
            // even though the message already went out; recognize its own echo so the chat is not paused as human.
            val echoCandidate = row.state == "SENT" ||
                row.state == "UNCERTAIN" ||
                (row.state == "FAILED" && row.attempts > 0) ||
                (row.state == "CANCELLED" &&
                    row.attempts > 0 &&
                    (row.deduplicationKey.startsWith(PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX) ||
                        HumanWaiting.isNotice(row.deduplicationKey)))
            echoCandidate && (
                normalizeBody(row.body) == normalized ||
                    (row.body.length > MAX_OUTBOUND_BODY_LENGTH && normalizeBody(truncateOutboundBody(row.body)) == normalized)
                )
        }
    }

    private fun normalizeBody(body: String): String =
        body
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .filterNot { it == '*' || it == '_' || it == '~' || it == '`' || (isInvisibleChar(it) && it != '\u200D') }
            .split('\n')
            .joinToString("\n") { line -> line.replace(HORIZONTAL_SPACES, " ").trim() }
            .replace(REPEATED_BLANK_LINES, "\n\n")
            .trim()

    /** "1", "1." e "opção 1" são a mesma escolha: contam como repetição. */
    private fun normalizeRepeatBody(body: String): String =
        menuOptionNumber(body)?.toString() ?: body.trim().lowercase(Locale.ROOT)

    private data class PendingConfirmationsResult(
        val eligible: List<OutboxEntity>,
        val cancelledUnwarned: Boolean,
    )

    private suspend fun eligiblePendingConfirmations(
        conversationId: String,
        batchOutboxIds: Set<String>,
    ): PendingConfirmationsResult {
        val dao = db.dao()
        val eligible = mutableListOf<OutboxEntity>()
        var cancelledUnwarned = false
        for (row in dao.pendingConfirmations(conversationId)) {
            if (row.id in batchOutboxIds) {
                if (row.attempts < 3) eligible += row
            } else if (dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledUnwarned = true
            }
        }
        return PendingConfirmationsResult(eligible, cancelledUnwarned)
    }

    private suspend fun blocked(conversationId: String, expectedClient: String, generation: Long): Boolean {
        if (externallyBlocked(conversationId, expectedClient, generation)) return true
        val session = db.dao().conversation(conversationId)
        return session != null && (session.clientId != expectedClient || session.paused || session.step == "HUMAN")
    }

    private suspend fun externallyBlocked(conversationId: String, expectedClient: String, generation: Long): Boolean {
        if (!enabledInTx() || !snapshotCurrent()) return true
        val dao = db.dao()
        val current = dao.messagingBinding(conversationId) ?: return true
        if (current.blocked || current.paused || current.clientId != expectedClient || current.automationSince != generation ||
            dao.client(expectedClient) == null || dao.bindingsForClient(expectedClient).any { it.conversationId != conversationId }
        ) return true
        val session = dao.conversation(conversationId)
        return session != null && session.clientId != expectedClient
    }

    private suspend fun dispatchBlocked(conversationId: String, expectedClient: String, generation: Long, notice: Boolean = false): Boolean {
        if (settings != null && (settings.paused || !settings.operationalEnabled)) return true
        if (!enabled() && !listenerDroppedWhileOn()) return true
        return bindingBlocksDispatch(conversationId, expectedClient, generation, notice)
    }

    private suspend fun dispatchBlockedInTransaction(conversationId: String, expectedClient: String, generation: Long, notice: Boolean = false): Boolean {
        if (settings != null && (settings.isPausedAsStored() || !settings.operationalEnabled)) return true
        if (!enabledInTx() && !listenerDroppedWhileOnInTransaction()) return true
        return bindingBlocksDispatch(conversationId, expectedClient, generation, notice)
    }

    private suspend fun bindingBlocksDispatch(conversationId: String, expectedClient: String, generation: Long, notice: Boolean): Boolean {
        val dao = db.dao()
        val current = dao.messagingBinding(conversationId) ?: return true
        if (current.blocked || current.paused || current.clientId != expectedClient || current.automationSince != generation ||
            dao.client(expectedClient) == null || dao.bindingsForClient(expectedClient).any { it.conversationId != conversationId }
        ) return true
        val session = dao.conversation(conversationId)
        if (notice) return session == null || session.clientId != expectedClient || session.paused || session.step != "HUMAN"
        return session != null && (session.clientId != expectedClient || session.paused || session.step == "HUMAN")
    }

    private suspend fun evaluateDispatchGateLocked(
        outboxId: String,
        expectedClient: String,
        generation: Long,
        confirmationIds: List<String> = emptyList(),
        hasConfirmationAhead: Boolean,
    ): DispatchGate {
        if (DataMaintenanceLock.isMaintenanceActive) return DispatchGate.Defer()
        val dao = db.dao()
        val row = dao.outboxMessage(outboxId) ?: return DispatchGate.Defer()
        if (row.state != "PENDING" || row.attempts >= 3) return DispatchGate.Defer()
        val nowMs = now()
        val needsPrimaryBackoffReset = row.nextAttemptAt > nowMs
        if (needsPrimaryBackoffReset &&
            !resetBackoffOnEmpty &&
            row.nextAttemptAt - nowMs <= OperationalEventDispatcher.MAX_RETRY_DELAY_MS
        ) {
            return DispatchGate.Defer()
        }
        val current = dao.messagingBinding(row.conversationId)
            ?: return DispatchGate.Cancel("Conversa sem vínculo disponível; o robô não respondeu")
        if (current.blocked) {
            return DispatchGate.Cancel("Conversa bloqueada; o robô não responde")
        }
        if (current.paused) {
            return DispatchGate.Cancel("Conversa com você; o robô volta 1 hora depois da sua última mensagem, ou quando você devolver")
        }
        if (current.clientId != expectedClient || current.automationSince != generation) {
            return DispatchGate.Cancel("Vínculo da conversa mudou; o robô não respondeu")
        }
        if (dao.client(expectedClient) == null) {
            return DispatchGate.Cancel("Vínculo da conversa sem cliente cadastrado; o robô não respondeu")
        }
        if (dao.bindingsForClient(expectedClient).any { it.conversationId != row.conversationId }) {
            return DispatchGate.Cancel("Cliente ligado a mais de uma conversa; o robô pausou por segurança")
        }
        val session = dao.conversation(row.conversationId)
        if (HumanWaiting.isNotice(row.deduplicationKey)) {
            // Aviso/lembrete do pedido de barbeiro: só sai com a conversa AINDA esperando o barbeiro (HUMAN, sem pausa do dono).
            // Se o dono devolveu (sessão apagada) ou o barbeiro respondeu (pausa), o aviso ficou velho e é cancelado.
            if (session == null || session.clientId != expectedClient || session.paused || session.step != "HUMAN") {
                return DispatchGate.Cancel("Conversa com você; o robô volta 1 hora depois da sua última mensagem, ou quando você devolver")
            }
        } else if (session != null && (session.clientId != expectedClient || session.paused || session.step == "HUMAN")) {
            val reason = if (session.clientId != expectedClient) {
                "Vínculo da conversa mudou; o robô não respondeu"
            } else {
                "Conversa com você; o robô volta 1 hora depois da sua última mensagem, ou quando você devolver"
            }
            return DispatchGate.Cancel(reason)
        }
        if (settings != null && (settings.paused || !settings.operationalEnabled)) {
            return DispatchGate.Cancel("Robô desligado; não respondeu")
        }
        if (!enabled()) {
            return if (listenerDroppedWhileOn()) {
                DispatchGate.Defer()
            } else {
                DispatchGate.Cancel("Robô desligado; não respondeu")
            }
        }
        if (!snapshotCurrent()) {
            return DispatchGate.Defer(needsDismissedCheck = hasConfirmationAhead)
        }
        if (needsPrimaryBackoffReset) {
            dao.resetPendingOutboxBackoff(outboxId)
        }
        if (confirmationIds.isNotEmpty()) {
            val partnersById = dao.outboxMessagesByIds(confirmationIds).associateBy { it.id }
            for (partnerId in confirmationIds) {
                val partner = partnersById[partnerId] ?: continue
                if (partner.state == "PENDING" && partner.nextAttemptAt > nowMs &&
                    (resetBackoffOnEmpty || partner.nextAttemptAt - nowMs > OperationalEventDispatcher.MAX_RETRY_DELAY_MS)
                ) {
                    dao.resetPendingOutboxBackoff(partnerId)
                }
            }
        }
        return DispatchGate.Ready
    }

    private class PreparedBatch(
        val blindFrom: Long,
        val blindUntil: Long,
        val blindOverdueEvents: List<OperationalEvent>,
        val events: List<OperationalEvent>,
        val carriedOwn: List<OperationalEvent>,
        val eventsAndCarried: List<OperationalEvent>,
        val expiredOutboxIds: Set<String>,
    )

    private class ContinueTxContext(
        val batch: OperationalBatch,
        val currentTime: Long,
        val events: List<OperationalEvent>,
        val carriedOwn: List<OperationalEvent>,
        val eventsAndCarried: List<OperationalEvent>,
        val expiredOutboxIds: Set<String>,
        val wasEnabled: Boolean,
        val bindings: ConversationBindings,
        val outboxOwnCutoff: Long,
    )

    private class ContinueTxCollectors(
        val observedLeftWaiting: MutableList<String>,
        val ownerNotices: MutableList<OwnerNotice> = mutableListOf(),
        var expiredConfirmationClientId: String? = null,
        var droppedConfirmationClientId: String? = null,
        val unsentConfirmationIds: MutableList<String> = mutableListOf(),
        var unsentConfirmationClientId: String? = null,
    ) {
        fun clear() {
            ownerNotices.clear()
            observedLeftWaiting.clear()
            expiredConfirmationClientId = null
            droppedConfirmationClientId = null
            unsentConfirmationIds.clear()
            unsentConfirmationClientId = null
        }

        fun toResult(outcome: TransactionOutcome): ContinueTxResult {
            val combinedNotices = (
                observedLeftWaiting.map { OwnerNotice.LeftWaiting(it, resetThrottle = true) } + ownerNotices
                ).distinct()
            return ContinueTxResult(
                outcome = outcome,
                ownerNotices = combinedNotices,
                expiredConfirmationClientId = expiredConfirmationClientId,
                droppedConfirmationClientId = droppedConfirmationClientId,
                unsentConfirmationIds = unsentConfirmationIds.distinct(),
                unsentConfirmationClientId = unsentConfirmationClientId,
            )
        }
    }

    private data class AutoResumeResult(
        val canAutoResume: Boolean,
        val afterResumeBinding: ConversationBinding?,
    )

    private data class OwnEvalResult(
        val newOwnEcho: Boolean,
        val silent: TransactionOutcome.Silent?,
    )

    private class ClassifiedInbound(
        val newOwnEcho: Boolean,
        val inboundInWindow: List<OperationalEvent>,
        val ignoredInbound: List<OperationalEvent>,
        val repeatedInbound: List<OperationalEvent>,
        val eligibleInbound: List<OperationalEvent>,
    )

    private data class WatermarkFallbackResult(
        val continueProcessing: Boolean,
        val confirmationsOnly: Boolean,
    )

    private data class PendingRowsResult(
        val pendingRows: List<Pair<OutboxEntity, Boolean>>,
        val dispatchItems: List<DispatchItem>,
        val carriedRetryId: String?,
    )

    private class EligibleLoopState(
        var streak: Int,
        var nextPausedAt: Long,
        var reminderPending: Boolean,
        var lastReply: String? = null,
        var robotGaveUpInBatch: Boolean = false,
        var humanNoticeId: String? = null,
    )

    private sealed interface DispatchGate {
        data object Ready : DispatchGate
        data class Defer(val needsDismissedCheck: Boolean = false) : DispatchGate
        data class Cancel(val reason: String) : DispatchGate
    }

    private class DispatchState(
        val capturedEpoch: Long,
        val binding: ConversationBinding,
        val items: List<DispatchItem>,
        val bookedSlots: Map<String, BookedSlot>,
        val expectedClient: String = requireNotNull(binding.clientId),
        val generation: Long = binding.automationSince,
        var finalResult: SendResult? = null,
        var cancelledConfirmationResult: SendResult? = null,
        var anySent: Boolean = false,
        var paced: Boolean = false,
        val cancelledPromptIndices: HashSet<Int> = HashSet(),
        val batch: OperationalBatch,
    )

    private sealed interface DispatchStep {
        /** O despacho em andamento; nulo quando já acabou. */
        val state: DispatchState? get() = null

        data class Finished(val result: SendResult?) : DispatchStep
        data class NeedsPacing(
            override val state: DispatchState,
            val index: Int,
        ) : DispatchStep
        data class NeedsDismissedCheck(
            override val state: DispatchState,
            val index: Int,
            val warnCancelledAfter: Boolean,
            val returnResult: SendResult?,
            val useReturnResult: Boolean,
        ) : DispatchStep
    }

    /**
     * [confirmationIds]: confirmações de horário já gravado que saem NA MESMA mensagem deste aviso (só com [isNotice]); o item
     * conta como confirmação ([isConfirmation]) para o resto do despacho, mas o gate é o do aviso (conversa esperando o barbeiro).
     */
    private data class DispatchItem(
        val outboxId: String,
        val isConfirmation: Boolean,
        val isNotice: Boolean = false,
        val confirmationIds: List<String> = emptyList(),
    )

    private data class ContinueTxResult(
        val outcome: TransactionOutcome,
        val ownerNotices: List<OwnerNotice> = emptyList(),
        val expiredConfirmationClientId: String? = null,
        val droppedConfirmationClientId: String? = null,
        val unsentConfirmationIds: List<String> = emptyList(),
        val unsentConfirmationClientId: String? = null,
    )

    private data class StaleOwnerSpeechOutcome(
        val clientId: String? = null,
        val unsentConfirmationIds: List<String> = emptyList(),
        val leftWaiting: Boolean = false,
    )

    private data class StaleCancelledConfirmations(
        val clientId: String? = null,
        val cancelledIds: List<String> = emptyList(),
    )

    private sealed interface TransactionOutcome {
        data object Nothing : TransactionOutcome
        data class Silent(val reason: String) : TransactionOutcome
        data object GlobalQuotaPaused : TransactionOutcome
        data class ConversationQuotaPaused(val reason: OperationalQuotaResult, val generation: Long) : TransactionOutcome
        data class Dispatch(
            val binding: ConversationBinding,
            val items: List<DispatchItem>,
            val carriedOutboxId: String? = null,
            /** O horário de cada confirmação, tirado na MESMA transação que a gravou (a dona não remarca entre o commit e o retrato). */
            val bookedSlots: Map<String, BookedSlot> = emptyMap(),
            val diagnosticReason: String? = null,
        ) : TransactionOutcome
    }

    private class StaleBatchException : RuntimeException()

    /**
     * Pausa por limite: conta 1 hora da pausa, MENOS quando o cliente pediu o barbeiro e ainda espera (sessão HUMAN):
     * o vínculo não estava pausado, então ninguém respondeu o pedido; pausedAt = 0 nunca volta sozinho. Quando o barbeiro
     * responder, a fala dele grava a hora (ver [ConversationBindings.pause]). Parada pela 3ª mensagem não entendida
     * ([isLoopBreakerHumanWait]) não muda: já está calada e já tem a hora da volta.
     */
    private suspend fun pauseForConversationQuota(binding: ConversationBinding, currentTime: Long) {
        val dao = db.dao()
        val session = dao.conversation(binding.conversationId)
        if (isLoopBreakerHumanWait(binding, session)) return
        val nextStreak = maxOf(binding.invalidStreak, LOOP_BREAKER_LIMIT)
        val pausedAt = if (session?.step == "HUMAN") 0L else currentTime
        dao.saveMessagingBinding(binding.copy(paused = true, invalidStreak = nextStreak, pausedAt = pausedAt))
    }

    companion object {
        // The service may be recreated while a callback is finishing. Serialize all instances in this process.
        private val processorMutex = Mutex()
        internal const val LOOP_BREAKER_LIMIT = 3
        private const val NOT_UNDERSTOOD_REASON =
            "O cliente mandou mensagens que o robô não entendeu; a conversa precisa de você"
        internal const val FUTURE_SKEW_BUFFER_MS = 50L
        internal const val FUTURE_TIMESTAMP_SILENCE_REASON =
            "Mensagem com horário adiantado em relação ao relógio; o robô não respondeu"
        private const val ROBOT_ECHO_LOOKBACK = 30
        private val IDENTITY_HASH_REGEX = Regex("wa:[0-9a-f]{64}")
        private val HORIZONTAL_SPACES = Regex("[ \t]+")
        private val REPEATED_BLANK_LINES = Regex("\n{3,}")
    }
}

private suspend fun loadInboundReceivedAtByKeys(
    db: AppDatabase,
    keys: Collection<String>,
): Map<String, Long> {
    if (keys.isEmpty()) return emptyMap()
    val rows = db.dao().inboundEventsByKeys(if (keys is List<String>) keys else keys.toList())
    if (rows.isEmpty()) return emptyMap()
    val result = HashMap<String, Long>(rows.size)
    for (row in rows) {
        result[row.eventKey] = row.receivedAt
    }
    return result
}

private suspend fun loadOutboxByIds(
    db: AppDatabase,
    ids: Collection<String>,
): Map<String, OutboxEntity> {
    if (ids.isEmpty()) return emptyMap()
    val rows = db.dao().outboxMessagesByIds(if (ids is List<String>) ids else ids.toList())
    if (rows.isEmpty()) return emptyMap()
    val result = HashMap<String, OutboxEntity>(rows.size)
    for (row in rows) {
        result[row.id] = row
    }
    return result
}

private suspend fun hasUnseenClientTextEvent(
    db: AppDatabase,
    events: List<OperationalEvent>,
): Boolean {
    val candidateKeys = events.asSequence()
        .filter { !it.own && !it.media }
        .map { it.eventKey }
        .distinct()
        .toList()
    if (candidateKeys.isEmpty()) return false
    val seen = loadInboundReceivedAtByKeys(db, candidateKeys)
    return candidateKeys.any { it !in seen }
}

internal suspend fun resolveOperationalReceivedAt(
    db: AppDatabase,
    events: List<OperationalEvent>,
    inMemory: Map<String, Long>,
): Map<String, Long> {
    val keysToLoad = mutableListOf<String>()
    for (event in events) {
        if (event.eventKey.isBlank()) continue
        val existing = inMemory[event.eventKey]
        // Se já chegou fresco na memória, o prazo de 30 min já está ativo: não precisa consultar o banco.
        if (existing != null && existing - event.timestamp <= OperationalEventAge.ARRIVAL_LIMIT_MS) continue
        keysToLoad += event.eventKey
    }
    if (keysToLoad.isEmpty()) return inMemory
    val storedByKey = loadInboundReceivedAtByKeys(db, keysToLoad)
    if (storedByKey.isEmpty()) return inMemory
    val resolved = HashMap<String, Long>(inMemory.size + storedByKey.size).apply { putAll(inMemory) }
    for ((key, stored) in storedByKey) {
        val existing = inMemory[key]
        resolved[key] = if (existing == null) stored else minOf(existing, stored)
    }
    return resolved
}
