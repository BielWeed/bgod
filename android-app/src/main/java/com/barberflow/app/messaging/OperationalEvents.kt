package com.barberflow.app.messaging

import com.barberflow.app.conversation.REFUSAL_SIGNS
import java.util.Locale

enum class OperationalIdentitySource { SHORTCUT, PERSON_KEY, PERSON_URI }
data class OperationalEvent(
    val eventKey: String,
    val body: String,
    val timestamp: Long,
    val own: Boolean,
    val media: Boolean = false,
    /**
     * `media` veio SO do texto (começa com um marcador do WhatsApp, como "📷 Foto" ou "📍 ..."), sem anexo real na notificação
     * (nenhum mime/uri). Texto não prova anexo: o eco de uma resposta do robô que COMEÇA com um marcador cai aqui, e o
     * processador compara o texto com a fila antes de tratá-lo como fala do dono. `false` = anexo real (ou não é mídia).
     */
    val mediaFromBodyOnly: Boolean = false,
) {
    init {
        require(!mediaFromBodyOnly || media) { "mediaFromBodyOnly exige media" }
    }
}
data class OperationalBatch(
    val identityHash: String,
    val identitySource: OperationalIdentitySource,
    val displayLabel: String,
    val events: List<OperationalEvent>,
)

// Caracteres invisíveis fora de Char.isWhitespace() que podem mascarar mensagens vazias ou marcadores.
internal fun isInvisibleChar(ch: Char): Boolean =
    ch == '\u00AD' || ch == '\u034F' || ch == '\u061C' || ch == '\u180E' ||
        ch in '\u200B'..'\u200F' || ch in '\u202A'..'\u202E' || ch == '\u2060' ||
        ch in '\u2061'..'\u2065' || ch in '\u2066'..'\u2069' ||
        ch in '\uFE00'..'\uFE0F' || ch == '\uFEFF'

internal fun hasVisibleContent(text: String): Boolean =
    text.any { !it.isWhitespace() && !isInvisibleChar(it) }

internal fun stripInvisibleChars(
    text: String,
    keepZwj: Boolean = false,
    keepVariationSelectors: Boolean = false,
): String = text.filterNot { ch ->
    isInvisibleChar(ch) &&
        (!keepZwj || ch != '\u200D') &&
        (!keepVariationSelectors || ch !in '\uFE00'..'\uFE0F')
}

/** Corpos exatos que o WhatsApp usa para mídia ou mensagem apagada (em minúsculas, sem `\uFE0F` nem ponto final). */
internal val WHATSAPP_NON_TEXT_EXACT_BODIES = setOf(
    "gif",
    "\uD83D\uDC7E gif", // 👾 GIF
    "figurinha",
    "sticker",
    "mensagem apagada",
    "esta mensagem foi apagada",
    "você apagou esta mensagem",
    "voce apagou esta mensagem",
    "this message was deleted",
    "you deleted this message",
    "se eliminó este mensaje",
    "eliminaste este mensaje",
    "mensaje eliminado",
    "esta mensagem foi eliminada",
    "eliminaste esta mensagem",
    "apagou esta mensagem",
)

/** Corta [text] para no máximo [maxChars] unidades UTF-16 sem partir grafemas visíveis (emojis, ZWJ, bandeiras, acentos combinantes). */
internal fun safeTake(text: String, maxChars: Int): String {
    if (maxChars <= 0 || text.isEmpty()) return ""
    return text.substring(0, graphemeCutIndex(text, maxChars))
}

/** Espera máxima antes de o despachante tentar de novo (o processador também a usa para o relógio adiantado). */
internal const val OPERATIONAL_MAX_RETRY_DELAY_MS = 5_000L

internal val REACTION_PREFIX = Regex(
    "^(?:reagiu\\s+com\\s+\\S+\\s+[aà]|reacted\\s+\\S+\\s+to|reaccion[oó]\\s+con\\s+\\S+\\s+a)(?::|\\s+[\"\u201C\u00AB])",
)

/** O emoji da reação: nem letra, nem número, nem pontuação de quem digita ("Reagiu com ... a pomada" é o cliente falando). */
private const val REACTION_EMOJI = "(?:[0-9#*]\u20E3|[^\\p{L}\\p{N}\\s!-/:-@\\[-`\\{-~\u2013\u2014\u2026]+)"

/** Reação a foto, vídeo ou áudio vem sem aspas: "Reagiu com 👍 a uma foto". */
internal val MEDIA_REACTION_PREFIX = Regex(
    "^(?:reagiu\\s+com\\s+$REACTION_EMOJI\\s+(?:a|à|ao|às|aos)|reacted\\s+$REACTION_EMOJI\\s+to|" +
        "reaccion[oó]\\s+con\\s+$REACTION_EMOJI\\s+(?:a|al))\\s+\\S",
)

/** Reação que não traz pedido nenhum ("Reagiu com 👍 a: ..."). A de recusa (👎, ❌) conta como fala do cliente. */
internal fun isPlainReactionBody(body: String): Boolean {
    val normalized = stripInvisibleChars(body.trim { it.isWhitespace() || isInvisibleChar(it) }).lowercase(Locale.ROOT)
    val reaction = REACTION_PREFIX.find(normalized) ?: MEDIA_REACTION_PREFIX.find(normalized) ?: return false
    return REFUSAL_SIGNS.none { it in reaction.value }
}
