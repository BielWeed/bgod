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
    client != null && client.nameConfirmed && !isTechnicalConversationId(client.name) -> cleanConversationName(client.name)
    !isTechnicalConversationId(conversation.displayLabel) -> cleanConversationName(conversation.displayLabel)
    client != null && !isTechnicalConversationId(client.name) -> cleanConversationName(client.name)
    else -> "Contato"
}

private fun cleanConversationName(value: String): String =
    stripInvisibleChars(value, keepZwj = true).trim { it.isWhitespace() || it == '\u200D' }

private fun isTechnicalConversationId(value: String): Boolean {
    if (!hasVisibleContent(value)) return true
    return stripInvisibleChars(value, keepZwj = false).trim().startsWith("wa:", ignoreCase = true)
}

/** Nome do contato observado no WhatsApp (com fallback seguro caso o rótulo esteja vazio ou técnico). */
internal fun safeContactName(conversation: MessagingBindingEntity, client: ClientEntity?): String = when {
    !isTechnicalConversationId(conversation.displayLabel) -> cleanConversationName(conversation.displayLabel)
    client != null && !isTechnicalConversationId(client.name) -> cleanConversationName(client.name)
    else -> "Contato"
}

/** Título da confirmação antes de bloquear uma conversa. */
internal fun blockConfirmationTitle(name: String): String = "Bloquear $name?"

/** Título da confirmação antes de separar uma conversa do cadastro de cliente atual. */
internal fun separateConfirmationTitle(contactName: String, clientName: String): String =
    "Separar $contactName do cadastro $clientName?"

/** Explicação exibida na confirmação antes de separar uma conversa do cadastro de cliente atual. */
internal fun separateConfirmationMessage(clientName: String): String =
    "Os horários continuam no cadastro $clientName. Na próxima mensagem, o robô pergunta o nome dessa pessoa e cria um cadastro novo para ela."
