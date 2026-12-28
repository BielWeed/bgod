package com.barberflow.app.conversas

import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.messaging.hasVisibleContent
import com.barberflow.app.messaging.stripInvisibleChars

internal const val BLOCK_CONFIRMATION_MESSAGE =
    "O robô não vai mais responder essa pessoa. Você pode desbloquear depois."

/** Tom visual do cartão do interruptor principal "Robô respondendo". */
internal enum class RobotHeaderTone { CHECKING, ON, PAUSED, ATTENTION }

/** Texto de estado e visibilidade do botão do passo a passo no cartão principal. */
internal data class RobotHeaderStatus(
    val statusText: String,
    val tone: RobotHeaderTone,
    val showSetupButton: Boolean,
)

/** Deriva a frase de estado e se deve mostrar o botão do passo a passo "Ligar o robô" no cartão do topo. */
internal fun robotHeaderStatus(
    consent: Boolean,
    permission: Boolean,
    licensed: Boolean,
    paused: Boolean,
    serviceBound: Boolean,
    statusRead: Boolean = true,
    whatsappBusinessInstalled: Boolean = true,
    androidSupported: Boolean = true,
): RobotHeaderStatus {
    if (!statusRead) {
        return RobotHeaderStatus(
            statusText = "Conferindo…",
            tone = RobotHeaderTone.CHECKING,
            showSetupButton = false,
        )
    }
    if (!androidSupported) {
        return RobotHeaderStatus(
            statusText = UNSUPPORTED_ANDROID_ROBOT_MESSAGE,
            tone = RobotHeaderTone.ATTENTION,
            showSetupButton = false,
        )
    }
    val prerequisitesMet = consent && permission && licensed && whatsappBusinessInstalled
    if (!prerequisitesMet) {
        val reason = when {
            !consent && !permission -> "Termine o passo a passo “Ligar o robô”."
            !permission -> "Falta liberar as notificações no passo a passo."
            !consent -> "Falta aceitar o termo no passo a passo “Ligar o robô”."
            !licensed -> "Falta ativar este aparelho na Instalação."
            else -> "Instale o WhatsApp Business para o robô responder."
        }
        return RobotHeaderStatus(
            statusText = reason,
            tone = RobotHeaderTone.ATTENTION,
            showSetupButton = true,
        )
    }
    val robotOn = !paused
    return when {
        robotOn && serviceBound -> RobotHeaderStatus(
            statusText = "Respondendo quem escrever",
            tone = RobotHeaderTone.ON,
            showSetupButton = false,
        )
        robotOn -> RobotHeaderStatus(
            statusText = "Serviço de notificações desconectado.",
            tone = RobotHeaderTone.ATTENTION,
            showSetupButton = true,
        )
        else -> RobotHeaderStatus(
            statusText = "Pausado — ninguém recebe resposta",
            tone = RobotHeaderTone.PAUSED,
            showSetupButton = !serviceBound,
        )
    }
}

/** Nome legível exibido no cartão, garantindo que nenhum código técnico (`wa:...`) vaze para a tela. */
internal fun safeConversationName(conversation: MessagingBindingEntity, client: ClientEntity?): String = when {
    client != null && client.nameConfirmed -> readableDisplayNameOrNull(client.name)
        ?: readableDisplayNameOrNull(conversation.displayLabel)
        ?: "Contato"
    else -> readableDisplayNameOrNull(conversation.displayLabel)
        ?: client?.let { readableDisplayNameOrNull(it.name) }
        ?: "Contato"
}

private val EXTRA_INVISIBLE_AND_CONTROL_CHARS =
    Regex("[\\u00AD\\u061C\\u2063\\u0000-\\u0008\\u000E-\\u001F\\u007F-\\u0084\\u0086-\\u009F]+")

private val CONTROL_WHITESPACE = Regex("[\\t\\n\\u000B\\u000C\\r\\u0085\\u2028\\u2029]+")

private fun isTrimmedSpace(c: Char): Boolean =
    c.isWhitespace() || Character.isSpaceChar(c) || c <= '\u0020'

private fun isIgnoredDisplayNameProbeCodePoint(cp: Int): Boolean =
    cp == 0x200D ||
        cp in 0xFE00..0xFE0F || // inclui \uFE0E e \uFE0F
        cp == 0x20E3 ||
        cp == 0x034F ||
        cp in 0x115F..0x1160 ||
        cp in 0x17B4..0x17B5 ||
        cp == 0x180E ||
        cp == 0x2800 ||
        cp == 0x3164 ||
        cp == 0xFFA0 ||
        cp in 0x2061..0x2064 ||
        Character.getType(cp) == Character.FORMAT.toInt() // inclui tags Unicode suplementares U+E0000..U+E007F e demais Cf

private fun stripProbeInvisibleCodePoints(value: String): String = buildString(value.length) {
    var i = 0
    while (i < value.length) {
        val cp = Character.codePointAt(value, i)
        val count = Character.charCount(cp)
        if (!isIgnoredDisplayNameProbeCodePoint(cp)) {
            append(value, i, i + count)
        }
        i += count
    }
}

private fun cleanConversationName(value: String): String {
    val noMarks = stripInvisibleChars(value, keepZwj = true, keepVariationSelectors = true)
    val noControls = EXTRA_INVISIBLE_AND_CONTROL_CHARS.replace(noMarks, "")
    return CONTROL_WHITESPACE.replace(noControls, " ").trim { isTrimmedSpace(it) || it == '\u200D' }
}

private fun readableDisplayNameOrNull(value: String): String? {
    if (!hasVisibleContent(value)) return null
    val sanitized = cleanConversationName(value)
    val probe = stripProbeInvisibleCodePoints(sanitized).trim(::isTrimmedSpace)
    return sanitized.takeUnless { probe.isEmpty() || probe.startsWith("wa:", ignoreCase = true) }
}

/** Nome do contato observado no WhatsApp (com fallback seguro caso o rótulo esteja vazio ou técnico). */
internal fun safeContactName(conversation: MessagingBindingEntity, client: ClientEntity?): String =
    readableDisplayNameOrNull(conversation.displayLabel)
        ?: client?.let { readableDisplayNameOrNull(it.name) }
        ?: "Contato"

/** Título da confirmação antes de bloquear uma conversa. */
internal fun blockConfirmationTitle(name: String): String = "Bloquear $name?"

/** Título da confirmação antes de separar uma conversa do cadastro de cliente atual. */
internal fun separateConfirmationTitle(contactName: String, clientName: String): String =
    "Separar $contactName do cadastro $clientName?"

/** Explicação exibida na confirmação antes de separar uma conversa do cadastro de cliente atual. */
internal fun separateConfirmationMessage(clientName: String): String =
    "Os horários continuam no cadastro $clientName. Na próxima mensagem, o robô pergunta o nome dessa pessoa e cria um cadastro novo para ela."
