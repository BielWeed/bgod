package com.barberflow.app.messaging

import com.barberflow.app.contatos.contactDisplayName
import java.security.MessageDigest

internal enum class OperationalQuotaResult {
    ALLOWED,
    CONVERSATION_MINUTE_LIMIT,
    CONVERSATION_HOURLY_LIMIT,
    GLOBAL_HOURLY_LIMIT,
    REJECTED,
}

private const val MAX_OWNER_DISPLAY_NAME_CHARS = 120

/**
 * Sanitiza um nome de cliente para exibição ao dono (notificações e painel de saúde): remove marcas
 * invisíveis/bidi e controles C0/DEL/C1, normaliza espaços/quebras de linha (inclusive `\u0085`),
 * rejeita nomes vazios, só-ZWJ ou códigos técnicos (`wa:...`) e limita a 120 chars sem partir emoji.
 */
internal fun sanitizeClientDisplayNameOrNull(raw: String?): String? {
    if (raw == null) return null
    val cleaned = contactDisplayName(raw)
    val probe = cleaned.replace("\u200D", "").trim { it.isWhitespace() || Character.isSpaceChar(it) }
    if (probe.isEmpty() || probe.startsWith("wa:", ignoreCase = true)) return null
    val truncated = safeTake(cleaned, MAX_OWNER_DISPLAY_NAME_CHARS)
        .trimEnd { it.isWhitespace() || Character.isSpaceChar(it) }
    val truncatedProbe = truncated.replace("\u200D", "").trim { it.isWhitespace() || Character.isSpaceChar(it) }
    return truncated.takeIf { truncatedProbe.isNotEmpty() }
}

internal fun unsentConfirmationWarningMessage(clientName: String?): String {
    val resolved = sanitizeClientDisplayNameOrNull(clientName) ?: "cliente"
    return "A resposta para $resolved já foi gravada na agenda, mas não foi enviada. Confira a conversa no WhatsApp."
}

/** Motivos de "não enviei" por limite de envio: o despachante guarda a resposta em vez de contar como falha. */
internal const val HOURLY_LIMIT_REASON = "Muitas respostas em pouco tempo; robô pausado por segurança."
internal const val CONVERSATION_MINUTE_LIMIT_REASON =
    "Conversa pausada por excesso de mensagens em 1 minuto; demais clientes seguem normalmente."
internal const val CONVERSATION_HOURLY_LIMIT_REASON =
    "Conversa pausada por excesso de respostas na última hora; demais clientes seguem normalmente."
internal const val RATE_LIMIT_REASON = "Limite de envio atingido nesta conversa."

private val QUOTA_UNAVAILABLE_REASONS = setOf(
    HOURLY_LIMIT_REASON,
    CONVERSATION_MINUTE_LIMIT_REASON,
    CONVERSATION_HOURLY_LIMIT_REASON,
    RATE_LIMIT_REASON,
)

internal fun isQuotaUnavailableResult(result: SendResult): Boolean =
    result is SendResult.Unavailable && result.reason in QUOTA_UNAVAILABLE_REASONS

/** Por que o robô parou (spec A). Os avisos graves tocam; a pausa da hora é só um aviso silencioso. */
enum class RobotAlertKind { FALHAS, DESCONECTADO, PERMISSAO, PAUSA_HORA, ATIVACAO, TESTE_VENCIDO, PLANO_VENCIDO }

/** Resumo estável de uma conversa ou evento: é ele que entra nas chaves dos ajustes, nunca o identificador. */
internal fun sha256Hex(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
