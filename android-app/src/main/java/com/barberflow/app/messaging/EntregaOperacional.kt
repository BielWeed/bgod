package com.barberflow.app.messaging

/**
 * A entrega de uma resposta do robô: confere o vínculo e a autorização e CONTA a resposta nas cotas, tudo junto. É aqui que
 * os limites por minuto e por hora valem; o processador só consulta. Celular e computador enviam por esta função.
 */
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
