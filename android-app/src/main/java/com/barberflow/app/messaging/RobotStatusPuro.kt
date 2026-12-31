package com.barberflow.app.messaging

import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.RobotStatusAttentionRow
import java.time.Instant

/** `Build.VERSION_CODES.P`, sem depender do SDK: este arquivo também compila no computador. */
private const val ANDROID_9 = 28

const val UNSUPPORTED_ANDROID_ROBOT_MESSAGE =
    "O robô precisa do Android 9 ou mais novo para responder. A agenda funciona normalmente."

internal fun isAndroidSupportedForRobot(sdkInt: Int = robotSdkIntProvider()): Boolean =
    sdkInt >= ANDROID_9

/** Estado exibido na tela Conversas para cada conversa observada. */
enum class ConversationDisplayState { ROBOT_ACTIVE, OWNER_TOOK_OVER, NEEDS_YOU, BLOCKED }

/** Clientes ligados a mais de uma conversa não bloqueada. */
fun sharedClientIds(bindings: List<MessagingBindingEntity>): Set<String> {
    val firstOwner = HashMap<String, String>()
    val duplicated = HashSet<String>()
    for (binding in bindings) {
        if (binding.blocked) continue
        val clientId = binding.clientId ?: continue
        val previous = firstOwner[clientId]
        if (previous == null) {
            firstOwner[clientId] = binding.conversationId
        } else if (previous != binding.conversationId) {
            duplicated.add(clientId)
        }
    }
    return duplicated
}

fun conversationDisplayState(
    binding: MessagingBindingEntity,
    session: ConversationSessionEntity?,
    sharedClients: Set<String> = emptySet(),
    now: Long = System.currentTimeMillis(),
): ConversationDisplayState {
    val expired = pauseExpired(binding, now, session)
    val effectivePaused = binding.paused && !expired
    val effectiveInvalidStreak = if (expired) 0 else binding.invalidStreak
    val waitingHuman = session?.step == "HUMAN" && !expired
    return when {
        binding.blocked -> ConversationDisplayState.BLOCKED
        binding.clientId != null && binding.clientId in sharedClients ->
            ConversationDisplayState.NEEDS_YOU
        effectiveInvalidStreak >= OperationalMessageProcessor.LOOP_BREAKER_LIMIT || waitingHuman ->
            ConversationDisplayState.NEEDS_YOU
        effectivePaused -> ConversationDisplayState.OWNER_TOOK_OVER
        else -> ConversationDisplayState.ROBOT_ACTIVE
    }
}

/** Estado real dos avisos do app no celular: distingue parada sem aviso de um canal específico desligado. */
sealed interface RobotAlertsState {
    data object Enabled : RobotAlertsState
    data object StopAlertsOff : RobotAlertsState
    data class ChannelsOff(
        val channelNames: List<String>,
        val includesBarberRequest: Boolean,
    ) : RobotAlertsState
}

/**
 * O robô do WhatsApp está respondendo ou não? UMA resposta só, lida por Hoje e por Instalação, para as duas
 * telas nunca discordarem. O robô só está ativo quando TODOS os sinais estão a favor; basta um falhar para
 * a tela dizer "desligado".
 *
 * `paused` é o de [MessagingSettings] (o que o WhatsAppNotificationService obedece). O `paused` da tabela
 * `bot_settings` só vale para o simulador e não entra aqui.
 */
data class RobotStatus(
    /** Ativação válida neste aparelho (`ActivationView.automationAllowed`). */
    val licensed: Boolean,
    val notificationPermission: Boolean,
    val listenerConnected: Boolean,
    /** `MessagingSettings.operationalEnabled`: o consentimento do dono. */
    val operationalConsent: Boolean,
    val paused: Boolean,
    /** Mantido por compatibilidade; aguardando vínculo deixou de existir como alerta. */
    val awaitingLink: Int = 0,
    /** Conversas não bloqueadas que precisam do barbeiro (cadastro compartilhado, pausadas, atendimento humano ou corta-loop). */
    val pausedConversations: Int = 0,
    /** Conversas bloqueadas pelo barbeiro (não geram alerta). */
    val blockedConversations: Int = 0,
    /** WhatsApp Business (`com.whatsapp.w4b`) instalado neste aparelho. */
    val whatsappBusinessInstalled: Boolean = true,
    /** Android 9 (API 28) ou mais novo, necessário para responder notificações do WhatsApp com segurança. */
    val androidSupported: Boolean = true,
    /** Avisos do robô (notificação no próprio celular) podem aparecer. Não entra em [isActive]: sem aviso o robô responde igual. */
    val alertsEnabled: Boolean = true,
    /** Fim do teste grátis ativo (`null` fora de teste ou com teste vencido). */
    val trialEndsAt: Instant? = null,
    /** Faltam 2 dias ou menos para o teste grátis ativo acabar. */
    val trialEndingSoon: Boolean = false,
    /** O teste grátis guardado neste aparelho já venceu (o robô parou, os dados continuam). */
    val trialExpired: Boolean = false,
    /** Código do aparelho já formatado (botão de enviar pelo WhatsApp na faixa de teste/plano vencido). */
    val deviceCode: String? = null,
    /** Fim do plano pago (ativo OU vencido, para a frase "Seu plano terminou em dd/MM"; `null` fora de plano pago). */
    val paidEndsAt: Instant? = null,
    /** Faltam 5 dias ou menos para o plano pago ativo acabar (só aí a faixa do painel aparece). */
    val paidEndingSoon: Boolean = false,
    /** O plano pago guardado neste aparelho já venceu (o robô parou, os dados continuam). */
    val paidExpired: Boolean = false,
    /** `false` quando a leitura das conversas falhou (diferencia falha de zero conversas de verdade). */
    val contagemConferida: Boolean = true,
    /** Detalhe de qual aviso está desligado (null em construções antigas cai em [alertsEnabled]). */
    val alertsState: RobotAlertsState? = null,
) {
    val isActive: Boolean get() =
        !paused &&
            operationalConsent &&
            notificationPermission &&
            listenerConnected &&
            licensed &&
            whatsappBusinessInstalled &&
            androidSupported
    val needsAttention: Boolean get() = pausedConversations > 0
    val unsupportedAndroidMessage: String? get() = if (androidSupported) null else UNSUPPORTED_ANDROID_ROBOT_MESSAGE
    val effectiveAlertsState: RobotAlertsState get() =
        alertsState ?: if (alertsEnabled) RobotAlertsState.Enabled else RobotAlertsState.StopAlertsOff
}

/** Contagens atuais: conversas que precisam do barbeiro e conversas bloqueadas. */
data class ConversationStatusCounts(
    val needsYou: Int = 0,
    val blocked: Int = 0,
)

internal data class StatusCountsWindow(
    val counts: ConversationStatusCounts,
    val validFromNow: Long? = null,
    val validUntilNow: Long? = null,
) {
    fun isValidFor(now: Long): Boolean =
        (validFromNow == null || now >= validFromNow) &&
            (validUntilNow == null || now < validUntilNow)
}

private fun sharedClientIdsFromAttentionRows(rows: List<RobotStatusAttentionRow>): Set<String> {
    val seen = HashSet<String>()
    val duplicated = HashSet<String>()
    for (row in rows) {
        if (row.blocked) continue
        val clientId = row.clientId ?: continue
        if (!seen.add(clientId)) duplicated.add(clientId)
    }
    return duplicated
}

internal fun evaluateStatusAttentionRows(
    rows: List<RobotStatusAttentionRow>,
    now: Long,
): StatusCountsWindow {
    val sharedClients = sharedClientIdsFromAttentionRows(rows)
    var needsYou = 0
    var blocked = 0
    var validFromNow: Long? = null
    var validUntilNow: Long? = null
    for (row in rows) {
        if (row.blocked) {
            blocked += row.rowCount
            continue
        }
        val clientId = row.clientId
        if (clientId != null && clientId in sharedClients) {
            needsYou += row.rowCount
            continue
        }
        val isHuman = row.sessionStep == "HUMAN"
        val isLoopBreakerWait = !row.paused &&
            row.pausedAt > 0L &&
            row.invalidStreak >= OperationalMessageProcessor.LOOP_BREAKER_LIMIT &&
            isHuman
        val isUnansweredHumanLimit = row.paused &&
            isHuman &&
            row.invalidStreak >= OperationalMessageProcessor.LOOP_BREAKER_LIMIT
        // Espelha pauseExpired() de ConversationBindings.kt e guarda a menor janela [validFromNow, validUntilNow).
        val canExpire = row.pausedAt > 0L &&
            row.pausedAt <= Long.MAX_VALUE - PAUSE_AUTO_RESUME_MS &&
            ((row.paused && !isUnansweredHumanLimit) || isLoopBreakerWait)
        val expired = if (canExpire) {
            val expiry = row.pausedAt + PAUSE_AUTO_RESUME_MS
            if (expiry <= now) {
                val previousFrom = validFromNow
                validFromNow = if (previousFrom == null) expiry else maxOf(previousFrom, expiry)
                true
            } else {
                val previousUntil = validUntilNow
                validUntilNow = if (previousUntil == null) expiry else minOf(previousUntil, expiry)
                false
            }
        } else {
            false
        }
        if (!expired && (row.paused || row.invalidStreak >= OperationalMessageProcessor.LOOP_BREAKER_LIMIT || isHuman)) {
            needsYou += row.rowCount
        }
    }
    return StatusCountsWindow(
        counts = ConversationStatusCounts(needsYou = needsYou, blocked = blocked),
        validFromNow = validFromNow,
        validUntilNow = validUntilNow,
    )
}

fun conversationStatusCounts(
    bindings: List<MessagingBindingEntity>,
    sessions: List<ConversationSessionEntity>,
    now: Long = System.currentTimeMillis(),
): ConversationStatusCounts {
    val sharedClients = sharedClientIds(bindings)
    val sessionsByConversation = sessions.associateBy { it.conversationId }
    var needsYou = 0
    var blocked = 0
    for (binding in bindings) {
        when (conversationDisplayState(binding, sessionsByConversation[binding.conversationId], sharedClients, now)) {
            ConversationDisplayState.BLOCKED -> blocked++
            ConversationDisplayState.OWNER_TOOK_OVER, ConversationDisplayState.NEEDS_YOU -> needsYou++
            ConversationDisplayState.ROBOT_ACTIVE -> Unit
        }
    }
    return ConversationStatusCounts(needsYou = needsYou, blocked = blocked)
}

/** Compatibilidade com `instalacao/InstalacaoLogic.kt`: retorna `(semVínculo, pausadasOuHumanas)` ignorando bloqueados. */
fun conversationAttention(
    bindings: List<MessagingBindingEntity>,
    sessions: List<ConversationSessionEntity>,
    now: Long = System.currentTimeMillis(),
): Pair<Int, Int> {
    val awaiting = bindings.count { !it.blocked && it.clientId == null }
    // Conjunto antes do laço: esta conta roda a cada 1,5 s com a tela Hoje aberta o dia inteiro.
    val sharedClients = sharedClientIds(bindings)
    val sessionsByConversation = sessions.associateBy { it.conversationId }
    val stopped = bindings.count { binding ->
        !binding.blocked && binding.clientId != null &&
            conversationDisplayState(binding, sessionsByConversation[binding.conversationId], sharedClients, now) !=
            ConversationDisplayState.ROBOT_ACTIVE
    }
    return awaiting to stopped
}
