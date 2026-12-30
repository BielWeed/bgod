package com.barberflow.app.messaging

import android.app.Notification
import android.app.RemoteInput
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.RemoteException
import android.os.UserHandle
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.os.BundleCompat
import com.barberflow.app.contatos.contactDisplayName
import com.barberflow.app.conversation.REFUSAL_SIGNS
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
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

/** O WhatsApp varia a frase ("apagada pelo admin Bia", "Bia apagou esta mensagem"): basta falar de apagar E de mensagem. */
private val SPEAKS_OF_DELETING = Regex("""\b(?:apagad\w*|apagou|deleted|eliminad\w*|eliminaste|eliminó)""")
private val SPEAKS_OF_MESSAGE = Regex("""\b(?:mensage\w*|message|mensaje)""")

/** Corta [text] para no máximo [maxChars] unidades UTF-16 sem partir grafemas visíveis (emojis, ZWJ, bandeiras, acentos combinantes). */
internal fun safeTake(text: String, maxChars: Int): String {
    if (maxChars <= 0 || text.isEmpty()) return ""
    return text.substring(0, graphemeCutIndex(text, maxChars))
}

/** Resultado da busca de ação de resposta separando ausência real de falha transitória de IPC. */
internal sealed interface OperationalReplyActionOutcome {
    data class Found(val action: Notification.Action, val remoteInput: RemoteInput) : OperationalReplyActionOutcome
    data object Missing : OperationalReplyActionOutcome
    data object TransientIpcFailure : OperationalReplyActionOutcome
}

object OperationalNotificationParser {
    private const val PACKAGE = "com.whatsapp.w4b"
    private const val MAX_EVENTS = 25
    private const val MAX_BODY = 4096
    private const val MAX_IDENTITY = 1024

    private data class ParsedMessage(
        val body: String,
        val timestamp: Long,
        val own: Boolean,
        val media: Boolean,
        val mediaFromBodyOnly: Boolean,
    )

    private data class SelfIdentity(
        val keys: Set<String>,
        val uris: Set<String>,
    ) {
        val isNotEmpty: Boolean get() = keys.isNotEmpty() || uris.isNotEmpty()
    }

    private const val DELETED_PREFIX = "\uD83D\uDEAB" // 🚫 Mensagem apagada

    private val NON_TEXT_PREFIXES = listOf(
        "\uD83D\uDCF7", // 📷 Foto
        "\uD83C\uDFA5", // 🎥 Vídeo
        "\uD83D\uDCF9", // 📹 Vídeo
        "\uD83C\uDF9E", // 🎞 GIF
        "\uD83D\uDC7E", // 👾 GIF
        "\uD83C\uDFA4", // 🎤 Mensagem de voz
        "\uD83C\uDFB5", // 🎵 Áudio
        "\uD83C\uDFA7", // 🎧 Áudio
        "\uD83D\uDC9F", // 💟 Figurinha
        "\uD83D\uDCC4", // 📄 Documento
        "\uD83D\uDCCA", // 📊 Enquete
        "\uD83D\uDCCD", // 📍 Localização
        "\uD83D\uDC64", // 👤 Contato
        DELETED_PREFIX,
    )

    private val REACTION_PREFIX = Regex(
        "^(?:reagiu\\s+com\\s+\\S+\\s+[aà]|reacted\\s+\\S+\\s+to|reaccion[oó]\\s+con\\s+\\S+\\s+a)(?::|\\s+[\"\u201C\u00AB])",
    )

    /** O emoji da reação: nem letra, nem número, nem pontuação de quem digita ("Reagiu com ... a pomada" é o cliente falando). */
    private const val REACTION_EMOJI = "(?:[0-9#*]\u20E3|[^\\p{L}\\p{N}\\s!-/:-@\\[-`\\{-~\u2013\u2014\u2026]+)"

    /** Reação a foto, vídeo ou áudio vem sem aspas: "Reagiu com 👍 a uma foto". */
    private val MEDIA_REACTION_PREFIX = Regex(
        "^(?:reagiu\\s+com\\s+$REACTION_EMOJI\\s+(?:a|à|ao|às|aos)|reacted\\s+$REACTION_EMOJI\\s+to|" +
            "reaccion[oó]\\s+con\\s+$REACTION_EMOJI\\s+(?:a|al))\\s+\\S",
    )

    /** Metadata identifies an app conversation, not an authenticated customer. A local binding is still required. */
    fun parse(packageName: String, profileSerial: Long, notification: Notification): OperationalBatch? {
        if (packageName != PACKAGE || profileSerial < 0 || notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val rawMessages = try {
            notification.extras?.let {
                BundleCompat.getParcelableArray(it, Notification.EXTRA_MESSAGES, Parcelable::class.java)
            }
        } catch (_: RuntimeException) {
            return null
        }
        if (rawMessages != null && rawMessages.size > MAX_EVENTS) return null
        val style = try {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        } catch (_: RuntimeException) {
            return null
        } ?: return null
        if (style.isGroupConversation || style.conversationTitle != null) return null
        val messages = style.messages
        if (messages.isEmpty() || messages.size > MAX_EVENTS) return null
        val shortcut = notification.shortcutId
        if (shortcut != null && (shortcut.isBlank() || shortcut.length > MAX_IDENTITY)) return null
        // Core 1.15's compat extractor restores only the display name for platform-built styles.
        val identityUser = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val platformUser = try {
                val extras = notification.extras
                if (extras != null && extras.containsKey(Notification.EXTRA_MESSAGING_PERSON)) {
                    @Suppress("DEPRECATION")
                    val rawUser = extras.get(Notification.EXTRA_MESSAGING_PERSON)
                    if (rawUser != null && rawUser !is android.app.Person) return null
                    BundleCompat.getParcelable(extras, Notification.EXTRA_MESSAGING_PERSON, android.app.Person::class.java)
                } else {
                    null
                }
            } catch (_: RuntimeException) {
                return null
            }
            if (platformUser == null) style.user else Person.Builder().setName(platformUser.name)
                .setKey(platformUser.key).setUri(platformUser.uri).build()
        } else style.user
        val self = selfIdentities(identityUser)
        val selfName = identityUser.name?.toString()?.let(::contactDisplayName)?.takeIf(::hasVisibleContent)
        val peers = mutableSetOf<Pair<OperationalIdentitySource, String>>()
        var label = "Conversa"
        val parsed = mutableListOf<ParsedMessage>()
        var anonymousName: String? = null
        val alignedRaw = rawMessages?.takeIf { it.size == messages.size }
        for ((index, message) in messages.withIndex()) {
            val rawBundle = alignedRaw?.get(index) as? Bundle
            val rawMime = try {
                rawBundle?.getString("type")
            } catch (_: RuntimeException) {
                return null
            }
            val rawUri = try {
                if (rawBundle != null && rawBundle.containsKey("uri")) {
                    @Suppress("DEPRECATION")
                    val rawValue = rawBundle.get("uri")
                    if (rawValue != null && rawValue !is Uri) return null
                    BundleCompat.getParcelable(rawBundle, "uri", Uri::class.java)
                } else {
                    null
                }
            } catch (_: RuntimeException) {
                return null
            }
            val hasMediaData = message.dataMimeType != null || message.dataUri != null || rawMime != null || rawUri != null
            if (message.timestamp <= 0) return null
            val person = message.person
            if (person != null && hasInvalidIdentity(person)) return null
            val identity = person?.let { personIdentity(it) }
            val senderName = person?.name?.toString()?.let(::contactDisplayName)?.takeIf(::hasVisibleContent)
            val own = person == null || isOwnPerson(person, self, selfName, senderName)
            if (!own) {
                if (identity == null) {
                    // WhatsApp omits key/uri for a sender it has not linked to a phonebook contact (new chats),
                    // and may also omit key/uri on the self Person (leaving only its display name, e.g. "Você").
                    // The conversation shortcut still identifies the 1:1 chat while our own messages stay
                    // distinguishable through either a self identity or a non-empty self display name.
                    if (shortcut == null || (!self.isNotEmpty && selfName.isNullOrEmpty())) return null
                    // One anonymous sender per batch, always named and never with our own name: anything else is ambiguous.
                    if (selfName.isNullOrEmpty() || senderName.isNullOrEmpty() || senderName == selfName) return null
                    if (anonymousName != null && anonymousName != senderName) return null
                    anonymousName = senderName
                } else {
                    peers += identity
                }
                if (peers.size > 1 || (anonymousName != null && peers.isNotEmpty())) return null
                person?.name?.toString()?.let { safeTake(it, 160) }?.takeIf(::hasVisibleContent)?.let { label = it }
            }
            val fullBody = message.text?.toString()
            // Mensagem do cliente acima de MAX_BODY é ignorada sozinha, sem derrubar o lote nem as mensagens curtas dele.
            // Fala própria acima de MAX_BODY nunca é eco do robô (todo envio sai com no máximo MAX_OUTBOUND_BODY_LENGTH):
            // é o dono escrevendo. Ela segue cortada, para o robô reconhecer a fala do dono e se calar.
            if (fullBody != null && fullBody.length > MAX_BODY && !own) continue
            val rawBody = fullBody?.let { if (it.length > MAX_BODY) truncateWithEllipsis(it, MAX_BODY) else it }
            val body = rawBody?.takeIf(::hasVisibleContent)
                ?: if (hasMediaData) {
                    (message.dataMimeType ?: rawMime)?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_BODY } ?: "media"
                } else if (!own) {
                    // Mensagem vazia/só espaços invisíveis do cliente (ou anexo sem mime/uri) é ignorada sozinha,
                    // sem derrubar o lote. Fala própria sem texto/mime falha fechado para não responder por cima do dono.
                    continue
                } else {
                    return null
                }
            val media = hasMediaData || isNonTextBody(body, own)
            // Anexo real = a notificação traz mime/uri (hasMediaData). Só o texto parecer mídia não conta como anexo.
            parsed += ParsedMessage(body, message.timestamp, own, media, mediaFromBodyOnly = media && !hasMediaData)
        }
        if (parsed.isEmpty()) return null
        val source = if (shortcut != null) OperationalIdentitySource.SHORTCUT else peers.singleOrNull()?.first ?: return null
        val value = shortcut ?: peers.single().second
        val conversation = "wa:" + digest(packageName, profileSerial.toString(), source.name, value)
        val events = parsed.sortedBy { it.timestamp }.map { (body, timestamp, own, media, mediaFromBodyOnly) ->
            OperationalEvent(
                digest(conversation, timestamp.toString(), own.toString(), body),
                body,
                timestamp,
                own,
                media,
                mediaFromBodyOnly,
            )
        }.distinctBy { it.eventKey }
        return OperationalBatch(conversation, source, label, events)
    }

    private fun hasLetterOrDigit(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val cp = Character.codePointAt(text, index)
            if (Character.isLetterOrDigit(cp)) return true
            index += Character.charCount(cp)
        }
        return false
    }

    /** "🚫 hoje não consigo ir" é recado do cliente. Só é mensagem apagada o 🚫 sozinho ou com uma frase que fala de apagar mensagem. */
    private fun isTypedForbiddenSign(trimmed: String): Boolean {
        if (!trimmed.startsWith(DELETED_PREFIX)) return false
        val rest = stripInvisibleChars(trimmed.removePrefix(DELETED_PREFIX)).trim().lowercase(Locale.ROOT)
        return hasLetterOrDigit(rest) && !(SPEAKS_OF_DELETING.containsMatchIn(rest) && SPEAKS_OF_MESSAGE.containsMatchIn(rest))
    }

    /** Reação que não traz pedido nenhum ("Reagiu com 👍 a: ..."). A de recusa (👎, ❌) conta como fala do cliente. */
    internal fun isPlainReaction(body: String): Boolean {
        val normalized = stripInvisibleChars(body.trim { it.isWhitespace() || isInvisibleChar(it) }).lowercase(Locale.ROOT)
        val reaction = REACTION_PREFIX.find(normalized) ?: MEDIA_REACTION_PREFIX.find(normalized) ?: return false
        return REFUSAL_SIGNS.none { it in reaction.value }
    }

    private fun isNonTextBody(body: String, own: Boolean): Boolean {
        val trimmed = body.trim { it.isWhitespace() || isInvisibleChar(it) }
        if (trimmed.isEmpty()) return false
        // A mensagem da própria barbearia fica como está: o eco do robô é reconhecido a partir dela.
        if (!own && isTypedForbiddenSign(trimmed)) return false
        if (NON_TEXT_PREFIXES.any { trimmed.startsWith(it) }) return true
        val normalized = stripInvisibleChars(trimmed).trimEnd('.').lowercase(Locale.ROOT)
        return normalized in WHATSAPP_NON_TEXT_EXACT_BODIES || REACTION_PREFIX.containsMatchIn(normalized) ||
            MEDIA_REACTION_PREFIX.containsMatchIn(normalized)
    }

    private fun validIdentityKey(key: String?): String? =
        key?.takeIf { it.isNotBlank() && it.length <= MAX_IDENTITY }

    private fun validIdentityUri(uri: String?): String? =
        uri?.takeIf {
            it.isNotBlank() &&
                it.length <= MAX_IDENTITY &&
                !it.startsWith("name:", ignoreCase = true)
        }

    // Alinhado a NotificationParser.selfProfile: filtra key e uri do usuário separadamente.
    private fun selfIdentities(user: Person): SelfIdentity = SelfIdentity(
        keys = setOfNotNull(validIdentityKey(user.key)),
        uris = setOfNotNull(validIdentityUri(user.uri)),
    )

    private fun isOwnPerson(
        person: Person,
        self: SelfIdentity,
        selfName: String?,
        senderName: String?,
    ): Boolean {
        val validKey = validIdentityKey(person.key)
        val validUri = validIdentityUri(person.uri)
        if (validKey != null && self.keys.isNotEmpty() && validKey !in self.keys) return false
        if (validUri != null && self.uris.isNotEmpty() && validUri !in self.uris) return false
        if (validKey != null && validKey in self.keys) return true
        if (validUri != null && validUri in self.uris) return true
        if (validKey != null || validUri != null) return false
        return !selfName.isNullOrEmpty() && senderName == selfName
    }

    private fun hasInvalidIdentity(person: Person): Boolean {
        val key = person.key
        val uri = person.uri
        return (key != null && (key.isBlank() || key.length > MAX_IDENTITY)) ||
            (uri != null && (uri.isBlank() || uri.length > MAX_IDENTITY))
    }

    internal fun personIdentity(person: Person): Pair<OperationalIdentitySource, String>? {
        // Do not synthesize Person's legacy name URI: display names are never stable identity.
        if (hasInvalidIdentity(person)) return null
        val key = person.key
        val uri = person.uri
        return when {
            key != null -> OperationalIdentitySource.PERSON_KEY to key
            uri != null && !uri.startsWith("name:", ignoreCase = true) -> OperationalIdentitySource.PERSON_URI to uri
            else -> null
        }
    }

    private fun digest(vararg values: String): String {
        val encoded = values.joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun replyAction(
        packageName: String,
        profileSerial: Long,
        notification: Notification,
        profileSerialForUser: (UserHandle) -> Long,
    ): Pair<Notification.Action, RemoteInput>? =
        (replyActionOutcome(packageName, profileSerial, notification, profileSerialForUser) as? OperationalReplyActionOutcome.Found)
            ?.let { it.action to it.remoteInput }

    internal fun replyActionOutcome(
        packageName: String,
        profileSerial: Long,
        notification: Notification,
        profileSerialForUser: (UserHandle) -> Long,
    ): OperationalReplyActionOutcome {
        if (packageName != PACKAGE || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return OperationalReplyActionOutcome.Missing
        }
        if (profileSerial < 0L) return OperationalReplyActionOutcome.TransientIpcFailure
        var transientIpcFailure = false
        for (action in notification.actions.orEmpty().filterNotNull()) {
            if (action.semanticAction != Notification.Action.SEMANTIC_ACTION_REPLY) continue
            val pending = action.actionIntent ?: continue
            val creatorPackage = try {
                pending.creatorPackage
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RemoteException) {
                transientIpcFailure = true
                continue
            } catch (_: RuntimeException) {
                transientIpcFailure = true
                continue
            }
            if (creatorPackage != packageName) continue
            val creator = try {
                pending.creatorUserHandle
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RemoteException) {
                transientIpcFailure = true
                continue
            } catch (_: RuntimeException) {
                transientIpcFailure = true
                continue
            } ?: continue
            val serial = try {
                profileSerialForUser(creator)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RemoteException) {
                transientIpcFailure = true
                continue
            } catch (_: RuntimeException) {
                transientIpcFailure = true
                continue
            }
            if (serial < 0L) {
                transientIpcFailure = true
                continue
            }
            if (serial != profileSerial) continue
            val input = action.remoteInputs.orEmpty().filterNotNull()
                .firstOrNull { it.allowFreeFormInput && !it.resultKey.isNullOrBlank() } ?: continue
            return OperationalReplyActionOutcome.Found(action, input)
        }
        return if (transientIpcFailure) {
            OperationalReplyActionOutcome.TransientIpcFailure
        } else {
            OperationalReplyActionOutcome.Missing
        }
    }
}
