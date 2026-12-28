package com.barberflow.app.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.content.Context
import kotlinx.coroutines.CancellationException
import android.os.Bundle
import android.os.Parcelable
import androidx.core.app.NotificationCompat
import androidx.core.os.BundleCompat
import java.security.MessageDigest

internal const val MAX_OUTBOUND_BODY_LENGTH = 4000

/**
 * Calcula o maior índice UTF-16 <= [maxUtf16] que não parte um cluster de grafema visível ao meio
 * (pares substitutos, marcas combinantes/NFD, ZWNJ, seletores de variação, keycaps, tags,
 * modificadores Fitzpatrick, sequências ZWJ só entre pictogramas e pares de Regional Indicator).
 * Varredura linear O(min(N, max)) baseada nas regras UAX #29 (GB3/GB4/GB9/GB11/GB12/GB13),
 * em Kotlin puro (evita `java.text.BreakIterator`, cuja versão do JDK 17 parte sequências ZWJ,
 * bandeiras e tons de pele).
 */
internal fun graphemeCutIndex(text: String, maxUtf16: Int): Int {
    if (maxUtf16 <= 0 || text.isEmpty()) return 0
    var end = if (text.length <= maxUtf16) {
        text.length
    } else {
        var clusterEnd = 0
        while (clusterEnd < text.length) {
            val nextEnd = nextGraphemeClusterEnd(text, clusterEnd)
            if (nextEnd > maxUtf16) break
            clusterEnd = nextEnd
        }
        clusterEnd
    }
    while (end > 0 && text[end - 1].isHighSurrogate()) {
        end -= 1
    }
    return end
}

private fun nextGraphemeClusterEnd(text: String, start: Int): Int {
    val firstCp = Character.codePointAt(text, start)
    var end = start + Character.charCount(firstCp)
    if (firstCp == '\r'.code) {
        return if (end < text.length && text[end] == '\n') end + 1 else end
    }
    if (isControlOrNewline(firstCp)) {
        return end
    }
    if (isRegionalIndicator(firstCp) && end < text.length) {
        val secondCp = Character.codePointAt(text, end)
        if (isRegionalIndicator(secondCp)) {
            end += Character.charCount(secondCp)
        }
    }
    var canJoinAfterZwj = isZwjJoinablePictograph(firstCp)
    while (end < text.length) {
        val cp = Character.codePointAt(text, end)
        when {
            isGraphemeExtender(cp) -> end += Character.charCount(cp)
            cp == 0x200D -> {
                end += 1
                if (canJoinAfterZwj && end < text.length) {
                    val joined = Character.codePointAt(text, end)
                    if (isZwjJoinablePictograph(joined)) {
                        end += Character.charCount(joined)
                    } else {
                        canJoinAfterZwj = false
                    }
                } else {
                    canJoinAfterZwj = false
                }
            }
            else -> break
        }
    }
    return end
}

private fun isControlOrNewline(codePoint: Int): Boolean =
    codePoint == '\n'.code ||
        when (Character.getType(codePoint)) {
            Character.CONTROL.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            -> true
            else -> false
        }

private fun isRegionalIndicator(codePoint: Int): Boolean =
    codePoint in 0x1F1E6..0x1F1FF

private fun isZwjJoinablePictograph(codePoint: Int): Boolean =
    (codePoint in 0x1F000..0x1FAFF && !isRegionalIndicator(codePoint) && codePoint !in 0x1F3FB..0x1F3FF) ||
        codePoint in 0x2600..0x27BF ||
        codePoint in 0x2B00..0x2BFF ||
        codePoint in 0x2194..0x21AA ||
        codePoint in 0x2300..0x23FF ||
        codePoint in 0x25A0..0x25FF ||
        codePoint == 0x2934 ||
        codePoint == 0x2935 ||
        codePoint == 0x3030 ||
        codePoint == 0x303D ||
        codePoint == 0x3297 ||
        codePoint == 0x3299

private fun isGraphemeExtender(codePoint: Int): Boolean =
    when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        -> true
        else -> codePoint == 0x200C ||
            codePoint in 0xFE00..0xFE0F ||
            codePoint in 0xE0100..0xE01EF ||
            codePoint in 0x1F3FB..0x1F3FF ||
            codePoint in 0xE0020..0xE007F
    }

/**
 * Maior índice UTF-16 `<= maxChars` sem partir grafemas visíveis no JDK 17 nem no Android
 * (delega ao corte UAX #29 puro [graphemeCutIndex] e também recua sobre `\u200D` solto na borda do corte).
 */
internal fun safeGraphemeEnd(text: String, maxChars: Int): Int {
    if (maxChars <= 0 || text.isEmpty()) return 0
    var cut = graphemeCutIndex(text, maxChars)
    if (cut < text.length) {
        while (cut > 0 && text[cut - 1] == '\u200D') {
            cut -= 1
            if (cut > 0) {
                cut -= Character.charCount(Character.codePointBefore(text, cut))
            }
        }
        while (cut > 0 && text[cut - 1].isHighSurrogate()) {
            cut -= 1
        }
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
    if (text.length <= maxChars) return safeTake(text, maxChars)
    if (maxChars == 1) return "…"
    var cut = graphemeCutIndex(text, maxChars - 1)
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
        val style = try {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        } catch (_: RuntimeException) {
            return null
        } ?: return null
        if (style.isGroupConversation) return null
        if (style.conversationTitle != null) return null
        val latest = style.messages.lastOrNull() ?: return null
        val sender = latest.sender?.toString()?.trim().orEmpty()
        val body = latest.text?.toString()?.trim().orEmpty()
        if (!hasVisibleContent(sender) || !hasVisibleContent(body) || latest.timestamp <= 0) return null
        if (sender == style.userDisplayName?.toString()?.trim()) return null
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
        val raw = notification.extras?.let {
            BundleCompat.getParcelableArray(it, Notification.EXTRA_MESSAGES, Parcelable::class.java)
        }.orEmpty()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val last = style?.messages?.lastOrNull()
        fun command(value: CharSequence?) = value?.toString()?.trim()?.lowercase(java.util.Locale.ROOT) == "teste barber flow"
        fun yes(value: Boolean) = if (value) "sim" else "não"
        val rawLast = raw.lastOrNull() as? Bundle
        val sender = last?.sender?.toString()?.trim().orEmpty()
        val rawOwn = sender.isNotBlank() && sender == style?.userDisplayName?.toString()
        val trimmedOwn = sender.isNotBlank() && sender == style?.userDisplayName?.toString()?.trim()
        val text = "Leitura segura: ${if (parsed != null) "aceita" else "recusada"}. " +
            "Comando reconhecido: ${yes(command(parsed?.body))}. " +
            "Mensagens Android/compat: ${raw.size}/${style?.messages?.size ?: 0}. " +
            "Último comando Android/compat: ${yes(command(rawLast?.get("text") as? CharSequence))}/${yes(command(last?.text))}. " +
            "Grupo: ${yes(style?.isGroupConversation == true)}; título: ${yes(style?.conversationTitle != null)}; " +
            "remetente ausente: ${yes(sender.isBlank())}; próprio: ${yes(sender.isNotBlank() && sender == style?.userDisplayName?.toString())}."
        if (trimmedOwn && !rawOwn) text.dropLast(4) + yes(true) + "." else text
    } catch (_: RuntimeException) {
        "Metadados de notificação incompatíveis; conteúdo omitido."
    }

    fun replyAction(notification: Notification): Pair<Notification.Action, RemoteInput>? = notification.actions.orEmpty()
        .asSequence().filterNotNull().filter { it.actionIntent != null }
        .flatMap { action -> action.remoteInputs.orEmpty().asSequence().filterNotNull().map { action to it } }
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
        val notification = try {
            notificationFor(conversationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        } ?: return SendResult.Unavailable("Notificação indisponível")
        val (action, input) = try {
            NotificationParser.replyAction(notification)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        } ?: return SendResult.Unavailable("Sem ação de resposta")
        return NotificationParser.reply(applicationContext, action, input, body)
    }
}
