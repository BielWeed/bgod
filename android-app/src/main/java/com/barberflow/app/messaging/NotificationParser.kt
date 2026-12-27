package com.barberflow.app.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.content.Context
import kotlinx.coroutines.CancellationException
import android.os.Bundle
import androidx.core.app.NotificationCompat
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale

internal const val MAX_OUTBOUND_BODY_LENGTH = 4000

private fun isGraphemeExtender(cp: Int): Boolean =
    cp == 0x200D ||
        cp == 0x20E3 ||
        cp in 0xFE00..0xFE0F ||
        cp in 0xE0100..0xE01EF ||
        cp in 0x1F3FB..0x1F3FF ||
        cp in 0xE0020..0xE007F ||
        when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            -> true
            else -> false
        }

private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

private fun trailingRegionalIndicatorCount(text: String, end: Int): Int {
    var count = 0
    var idx = end
    while (idx > 0) {
        val cp = Character.codePointBefore(text, idx)
        if (!isRegionalIndicator(cp)) break
        count += 1
        idx -= Character.charCount(cp)
    }
    return count
}

/**
 * Maior índice UTF-16 `<= maxChars` sem partir grafemas visíveis no JDK 17 nem no Android
 * (pares substitutos, bandeiras, ZWJ, tom de pele, `\uFE0F`, keycap, tags e marcas combinantes).
 */
internal fun safeGraphemeEnd(text: String, maxChars: Int): Int {
    if (maxChars <= 0) return 0
    if (text.length <= maxChars) return text.length
    val iterator = BreakIterator.getCharacterInstance(Locale.forLanguageTag("pt-BR"))
    iterator.setText(text)
    var cut = iterator.preceding(maxChars + 1)
    if (cut == BreakIterator.DONE) cut = 0
    while (cut > 0 && cut < text.length) {
        val prevCut = cut
        if (Character.isLowSurrogate(text[cut]) && Character.isHighSurrogate(text[cut - 1])) {
            cut -= 1
        }
        if (cut > 0 && cut < text.length) {
            val prevCp = Character.codePointBefore(text, cut)
            val nextCp = Character.codePointAt(text, cut)
            if (prevCp == 0x200D || isGraphemeExtender(nextCp)) {
                cut -= Character.charCount(prevCp)
            } else if (isRegionalIndicator(nextCp) && trailingRegionalIndicatorCount(text, cut) % 2 == 1) {
                cut -= Character.charCount(prevCp)
            }
        }
        if (cut == prevCut) break
    }
    return cut.coerceIn(0, text.length)
}

/**
 * Corta um rótulo de exibição para no máximo [maxChars] unidades UTF-16 sem partir grafemas (pares substitutos,
 * ZWJ, bandeiras, tom de pele ou marcas combinantes), removendo espaço ou ZWJ solto que sobrar na ponta cortada.
 * Strings já dentro do limite são preservadas intactas.
 */
internal fun truncateDisplayLabel(raw: String, maxChars: Int = 120): String {
    if (maxChars <= 0) return ""
    if (raw.length <= maxChars) return raw
    return raw.substring(0, safeGraphemeEnd(raw, maxChars))
        .trimEnd { it.isWhitespace() || it == '\u200D' }
}

/**
 * Corta [text] para no máximo [maxChars] unidades UTF-16 terminando com "…" quando excede o limite,
 * sem partir grafemas ao meio. Com [preferWordBoundary], recua até um espaço mantendo >= 60% do limite.
 */
internal fun truncateWithEllipsis(
    text: String,
    maxChars: Int,
    preferWordBoundary: Boolean = false,
): String {
    if (maxChars <= 0) return ""
    if (text.length <= maxChars) return text
    if (maxChars == 1) return "…"
    var cut = safeGraphemeEnd(text, maxChars - 1)
    if (cut == 0) return "…"
    if (preferWordBoundary && cut < text.length) {
        if (text[cut].isWhitespace()) {
            var trimmed = cut
            while (trimmed > 0 && text[trimmed - 1].isWhitespace()) trimmed -= 1
            if (trimmed > 0) cut = trimmed
        } else {
            val minCut = (cut * 6 + 9) / 10
            var spaceIndex = cut - 1
            while (spaceIndex >= minCut && !text[spaceIndex].isWhitespace()) spaceIndex -= 1
            if (spaceIndex >= minCut) {
                while (spaceIndex > 0 && text[spaceIndex - 1].isWhitespace()) spaceIndex -= 1
                if (spaceIndex >= minCut) cut = spaceIndex
            }
        }
    }
    return text.substring(0, cut) + "…"
}

/** Guarda final de envio: nenhuma resposta do robô sai com mais de [MAX_OUTBOUND_BODY_LENGTH] caracteres. */
internal fun truncateOutboundBody(body: String): String =
    truncateWithEllipsis(body, MAX_OUTBOUND_BODY_LENGTH)

object NotificationParser {
    /** Fail closed when a notification cannot distinguish inbound messages from our own replies. */
    @Suppress("DEPRECATION", "UNUSED_PARAMETER")
    fun parse(packageName: String, key: String, notification: Notification, postedAt: Long): IncomingMessage? {
        if (packageName != "com.whatsapp.w4b" || key.isBlank()) return null
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) ?: return null
        if (style.isGroupConversation) return null
        if (style.conversationTitle != null) return null
        val latest = style.messages.lastOrNull() ?: return null
        val sender = latest.sender?.toString()?.trim().orEmpty()
        val body = latest.text?.toString()?.trim().orEmpty()
        if (!hasVisibleContent(sender) || !hasVisibleContent(body) || latest.timestamp <= 0) return null
        if (sender == style.userDisplayName?.toString()) return null
        val conversation = notification.shortcutId?.takeIf { it.isNotBlank() } ?: key
        // Length prefixes make the encoding unambiguous even if a message includes separators.
        val identity = listOf(conversation, sender, body, latest.timestamp.toString())
            .joinToString("") { "${it.length}:$it" }
        return IncomingMessage(digest(identity), conversation, sender, body, latest.timestamp)
    }

    internal fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Bounded support metadata only: never include text, names, keys or exception messages. */
    @Suppress("DEPRECATION")
    internal fun observation(notification: Notification, parsed: IncomingMessage?): String = try {
        val raw = notification.extras?.getParcelableArray(Notification.EXTRA_MESSAGES).orEmpty()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val last = style?.messages?.lastOrNull()
        fun command(value: CharSequence?) = value?.toString()?.trim()?.lowercase(java.util.Locale.ROOT) == "teste barber flow"
        fun yes(value: Boolean) = if (value) "sim" else "não"
        val rawLast = raw.lastOrNull() as? Bundle
        val sender = last?.sender?.toString()?.trim().orEmpty()
        "Leitura segura: ${if (parsed != null) "aceita" else "recusada"}. " +
            "Comando reconhecido: ${yes(command(parsed?.body))}. " +
            "Mensagens Android/compat: ${raw.size}/${style?.messages?.size ?: 0}. " +
            "Último comando Android/compat: ${yes(command(rawLast?.get("text") as? CharSequence))}/${yes(command(last?.text))}. " +
            "Grupo: ${yes(style?.isGroupConversation == true)}; título: ${yes(style?.conversationTitle != null)}; " +
            "remetente ausente: ${yes(sender.isBlank())}; próprio: ${yes(sender.isNotBlank() && sender == style?.userDisplayName?.toString())}."
    } catch (_: RuntimeException) {
        "Metadados de notificação incompatíveis; conteúdo omitido."
    }

    fun replyAction(notification: Notification): Pair<Notification.Action, RemoteInput>? = notification.actions.orEmpty()
        .asSequence().filter { it.actionIntent != null }
        .flatMap { action -> action.remoteInputs.orEmpty().asSequence().map { action to it } }
        .firstOrNull { (_, input) -> input.allowFreeFormInput && !input.resultKey.isNullOrBlank() }

    fun reply(context: Context, action: Notification.Action, input: RemoteInput, body: String): SendResult = try {
        val safeBody = truncateOutboundBody(body)
        val intent = Intent()
        RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, safeBody) })
        action.actionIntent.send(context, 0, intent)
        SendResult.Sent
    } catch (_: PendingIntent.CanceledException) {
        // O Android recusa a PendingIntent cancelada antes de entregar qualquer coisa: o WhatsApp trocou a notificação
        // entre a leitura e o envio. É corrida (nada saiu, pode tentar de novo com a notificação nova), não falha do aparelho.
        SendResult.Unavailable("Notificação substituída")
    } catch (_: SecurityException) {
        SendResult.Failed("A resposta não foi autorizada pelo Android")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        // Dispatch may already have started. Never retry an uncertain external effect.
        SendResult.Failed("Falha na ação Android; resultado incerto, sem reenvio automático")
    }
}

/** A notification action is ephemeral; the caller must supply the current notification. */
class AndroidMessagingAdapter(context: Context, private val notificationFor: (String) -> Notification?) : MessagingAdapter {
    private val applicationContext = context.applicationContext
    override suspend fun send(conversationId: String, body: String): SendResult {
        val notification = notificationFor(conversationId) ?: return SendResult.Unavailable("Notificação indisponível")
        val (action, input) = NotificationParser.replyAction(notification)
            ?: return SendResult.Unavailable("Sem ação de resposta")
        return NotificationParser.reply(applicationContext, action, input, body)
    }
}
