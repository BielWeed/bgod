package com.barberflow.app.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import android.os.Bundle
import android.os.Parcelable
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.os.BundleCompat
import com.barberflow.app.contatos.contactDisplayName

object NotificationParser {
    private const val MAX_IDENTITY = 1024

    private data class SelfProfile(
        val keys: Set<String>,
        val uris: Set<String>,
        val displayName: String?,
    )

    private sealed interface PlatformUserOutcome {
        data class Ok(val user: Person?) : PlatformUserOutcome
        data object InvalidType : PlatformUserOutcome
    }

    private fun readPlatformUser(notification: Notification): PlatformUserOutcome =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val extras = notification.extras
            if (extras != null && extras.containsKey(Notification.EXTRA_MESSAGING_PERSON)) {
                @Suppress("DEPRECATION")
                val rawUser = extras.get(Notification.EXTRA_MESSAGING_PERSON)
                if (rawUser != null && rawUser !is android.app.Person) {
                    PlatformUserOutcome.InvalidType
                } else {
                    val platformUser = BundleCompat.getParcelable(
                        extras,
                        Notification.EXTRA_MESSAGING_PERSON,
                        android.app.Person::class.java,
                    )
                    PlatformUserOutcome.Ok(
                        if (platformUser == null) {
                            null
                        } else {
                            Person.Builder()
                                .setName(platformUser.name)
                                .setKey(platformUser.key)
                                .setUri(platformUser.uri)
                                .build()
                        },
                    )
                }
            } else {
                PlatformUserOutcome.Ok(null)
            }
        } else {
            PlatformUserOutcome.Ok(null)
        }

    private fun validIdentityKey(key: String?): String? =
        key?.takeIf { it.isNotBlank() && it.length <= MAX_IDENTITY }

    private fun validIdentityUri(uri: String?): String? =
        uri?.takeIf {
            it.isNotBlank() &&
                it.length <= MAX_IDENTITY &&
                !it.startsWith("name:", ignoreCase = true)
        }

    private fun normalizedVisibleName(raw: CharSequence?): String? =
        raw?.toString()?.let(::contactDisplayName)?.takeIf(::hasVisibleContent)

    private fun selfProfile(style: NotificationCompat.MessagingStyle, platformUser: Person?): SelfProfile {
        val compatUser = style.user
        val keys = setOfNotNull(
            validIdentityKey(platformUser?.key),
            validIdentityKey(compatUser.key),
        )
        val uris = setOfNotNull(
            validIdentityUri(platformUser?.uri),
            validIdentityUri(compatUser.uri),
        )
        val displayName = normalizedVisibleName(platformUser?.name) ?: normalizedVisibleName(compatUser.name)
        return SelfProfile(keys, uris, displayName)
    }

    private fun hasInvalidIdentity(person: Person): Boolean {
        val key = person.key
        val uri = person.uri
        return (key != null && (key.isBlank() || key.length > MAX_IDENTITY)) ||
            (uri != null && (uri.isBlank() || uri.length > MAX_IDENTITY))
    }

    private fun isOwnPerson(person: Person, self: SelfProfile): Boolean {
        if (hasInvalidIdentity(person)) return false
        val validKey = validIdentityKey(person.key)
        val validUri = validIdentityUri(person.uri)
        if (validKey != null && self.keys.isNotEmpty() && validKey !in self.keys) return false
        if (validUri != null && self.uris.isNotEmpty() && validUri !in self.uris) return false
        if (validKey != null && validKey in self.keys) return true
        if (validUri != null && validUri in self.uris) return true
        if (validKey != null || validUri != null) return false
        val name = normalizedVisibleName(person.name)
        return self.displayName != null && name == self.displayName
    }

    /** Fail closed when a notification cannot distinguish inbound messages from our own replies. */
    @Suppress("UNUSED_PARAMETER")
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
        val platformUser = when (
            val outcome = try {
                readPlatformUser(notification)
            } catch (_: RuntimeException) {
                return null
            }
        ) {
            is PlatformUserOutcome.Ok -> outcome.user
            PlatformUserOutcome.InvalidType -> return null
        }
        val self = selfProfile(style, platformUser)
        val peers = mutableSetOf<Pair<OperationalIdentitySource, String>>()
        var anonymousName: String? = null
        for (message in style.messages) {
            val person = message.person ?: return null
            if (hasInvalidIdentity(person)) return null
            if (isOwnPerson(person, self)) continue
            val identity = OperationalNotificationParser.personIdentity(person)
            if (identity != null) {
                peers += identity
            } else {
                val msgSender = normalizedVisibleName(person.name) ?: return null
                if (self.displayName != null && msgSender == self.displayName) {
                    return null
                }
                if (anonymousName != null && anonymousName != msgSender) {
                    return null
                }
                anonymousName = msgSender
            }
            if (peers.size > 1 || (anonymousName != null && peers.isNotEmpty())) {
                return null
            }
        }
        val latestPerson = latest.person ?: return null
        if (isOwnPerson(latestPerson, self)) return null
        val sender = normalizedVisibleName(latestPerson.name) ?: return null
        val body = latest.text?.toString()?.trim().orEmpty()
        if (!hasVisibleContent(body) || latest.timestamp <= 0) return null
        val conversation = notification.shortcutId?.takeIf { it.isNotBlank() } ?: key
        // Length prefixes make the encoding unambiguous even if a message includes separators.
        val identity = listOf(conversation, sender, body, latest.timestamp.toString())
            .joinToString("") { "${it.length}:$it" }
        return IncomingMessage(digest(identity), conversation, sender, body, latest.timestamp)
    }

    internal fun digest(value: String): String = sha256Hex(value)

    /** Bounded support metadata only: never include text, names, keys or exception messages. */
    @Suppress("DEPRECATION")
    internal fun observation(notification: Notification, parsed: IncomingMessage?): String = try {
        val raw = notification.extras?.let {
            BundleCompat.getParcelableArray(it, Notification.EXTRA_MESSAGES, Parcelable::class.java)
        }.orEmpty()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val last = style?.messages?.lastOrNull()
        val self = if (style != null) {
            val platformUser = (readPlatformUser(notification) as? PlatformUserOutcome.Ok)?.user
            selfProfile(style, platformUser)
        } else {
            null
        }
        fun command(value: CharSequence?) = value?.toString()?.trim()?.lowercase(java.util.Locale.ROOT) == "teste barber flow"
        fun yes(value: Boolean) = if (value) "sim" else "não"
        val rawLast = raw.lastOrNull() as? Bundle
        val lastPerson = last?.person
        val sender = normalizedVisibleName(lastPerson?.name)
        val own = lastPerson != null && self != null && isOwnPerson(lastPerson, self)
        "Leitura segura: ${if (parsed != null) "aceita" else "recusada"}. " +
            "Comando reconhecido: ${yes(command(parsed?.body))}. " +
            "Mensagens Android/compat: ${raw.size}/${style?.messages?.size ?: 0}. " +
            "Último comando Android/compat: ${yes(command(rawLast?.get("text") as? CharSequence))}/${yes(command(last?.text))}. " +
            "Grupo: ${yes(style?.isGroupConversation == true)}; título: ${yes(style?.conversationTitle != null)}; " +
            "remetente ausente: ${yes(sender == null)}; próprio: ${yes(own)}."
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
