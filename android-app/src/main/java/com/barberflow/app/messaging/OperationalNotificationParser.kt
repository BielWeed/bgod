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

    internal fun isPlainReaction(body: String): Boolean = isPlainReactionBody(body)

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
