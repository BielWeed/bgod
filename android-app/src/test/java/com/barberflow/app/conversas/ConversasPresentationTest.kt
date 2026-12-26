package com.barberflow.app.conversas

import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.messaging.isAndroidSupportedForRobot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversasPresentationTest {

    @Test
    fun `robotHeaderStatus covers on paused disconnected and missing prerequisites`() {
        val on = robotHeaderStatus(consent = true, permission = true, licensed = true, paused = false, serviceBound = true)
        assertEquals("Respondendo quem escrever", on.statusText)
        assertEquals(RobotHeaderTone.ON, on.tone)
        assertFalse(on.showSetupButton)

        val paused = robotHeaderStatus(consent = true, permission = true, licensed = true, paused = true, serviceBound = true)
        assertEquals("Pausado — ninguém recebe resposta", paused.statusText)
        assertEquals(RobotHeaderTone.PAUSED, paused.tone)
        assertFalse(paused.showSetupButton)

        val disconnected = robotHeaderStatus(consent = true, permission = true, licensed = true, paused = false, serviceBound = false)
        assertEquals(RobotHeaderTone.ATTENTION, disconnected.tone)
        assertTrue(disconnected.showSetupButton)

        val missingSetup = robotHeaderStatus(consent = false, permission = false, licensed = false, paused = true, serviceBound = false)
        assertEquals(RobotHeaderTone.ATTENTION, missingSetup.tone)
        assertTrue(missingSetup.showSetupButton)
        assertTrue(missingSetup.statusText.contains("Ligar o robô"))

        val missingLicense = robotHeaderStatus(consent = true, permission = true, licensed = false, paused = true, serviceBound = true)
        assertEquals(RobotHeaderTone.ATTENTION, missingLicense.tone)
        assertTrue(missingLicense.showSetupButton)
        assertTrue(missingLicense.statusText.contains("ativar", ignoreCase = true))
    }

    @Test
    fun `safeConversationName never leaks technical ids and formats confirmation copy`() {
        val confirmedClient = ClientEntity("c1", "Lucas", "", nameConfirmed = true)
        val unconfirmedClient = ClientEntity("c2", "Contato Auto", "", nameConfirmed = false)

        val withConfirmed = MessagingBindingEntity("wa:abc", "Lucas Zap", "c1", paused = false, lastSeenAt = 100)
        assertEquals("Lucas", safeConversationName(withConfirmed, confirmedClient))

        val withLabel = MessagingBindingEntity("wa:abc", "Bot Externo", "c2", paused = true, lastSeenAt = 100)
        assertEquals("Bot Externo", safeConversationName(withLabel, unconfirmedClient))

        val withTechnicalLabel = MessagingBindingEntity("wa:abc", "wa:123456", null, paused = false, lastSeenAt = 100)
        assertEquals("Contato", safeConversationName(withTechnicalLabel, null))

        assertEquals("Bloquear Rafael?", blockConfirmationTitle("Rafael"))
        assertEquals(
            "O robô não vai mais responder essa pessoa. Você pode desbloquear depois.",
            BLOCK_CONFIRMATION_MESSAGE,
        )
    }

    @Test
    fun `safeContactName and separate confirmation copy never leak technical ids`() {
        val client = ClientEntity("c1", "Carlos", "", nameConfirmed = true)
        val binding = MessagingBindingEntity("wa:abc", "João Zap", "c1", paused = false, lastSeenAt = 100)
        assertEquals("João Zap", safeContactName(binding, client))
        assertEquals("Separar João Zap do cadastro Carlos?", separateConfirmationTitle("João Zap", "Carlos"))
        assertEquals(
            "Os horários continuam no cadastro Carlos. Na próxima mensagem, o robô pergunta o nome dessa pessoa e cria um cadastro novo para ela.",
            separateConfirmationMessage("Carlos"),
        )

        val technicalBinding = MessagingBindingEntity("wa:abc", "wa:999999", "c1", paused = false, lastSeenAt = 100)
        assertEquals("Carlos", safeContactName(technicalBinding, client))
        assertEquals("Contato", safeContactName(technicalBinding, null))
    }

    @Test
    fun `checking state stays neutral before first status read`() {
        val header = robotHeaderStatus(
            consent = true,
            permission = true,
            licensed = false,
            paused = false,
            serviceBound = true,
            statusRead = false,
        )
        assertEquals("Conferindo…", header.statusText)
        assertEquals(RobotHeaderTone.CHECKING, header.tone)
        assertFalse(header.showSetupButton)
    }

    @Test
    fun `missing WhatsApp Business shows install warning in header`() {
        val header = robotHeaderStatus(
            consent = true,
            permission = true,
            licensed = true,
            paused = false,
            serviceBound = true,
            whatsappBusinessInstalled = false,
        )
        assertEquals("Instale o WhatsApp Business para o robô responder.", header.statusText)
        assertEquals(RobotHeaderTone.ATTENTION, header.tone)
        assertTrue(header.showSetupButton)
    }

    @Test
    fun `unsupported android hides setup button and shows android 9 requirement message`() {
        for (sdk in listOf(26, 27)) {
            val supported = isAndroidSupportedForRobot(sdk)
            assertFalse(supported)

            for (paused in listOf(false, true)) {
                val header = robotHeaderStatus(
                    consent = true,
                    permission = true,
                    licensed = true,
                    paused = paused,
                    serviceBound = true,
                    whatsappBusinessInstalled = true,
                    androidSupported = supported,
                )
                assertEquals(UNSUPPORTED_ANDROID_ROBOT_MESSAGE, header.statusText)
                assertEquals(RobotHeaderTone.ATTENTION, header.tone)
                assertFalse(header.showSetupButton)
            }
        }

        val supported28 = isAndroidSupportedForRobot(28)
        assertTrue(supported28)
        val header28 = robotHeaderStatus(
            consent = true,
            permission = true,
            licensed = true,
            paused = false,
            serviceBound = true,
            androidSupported = supported28,
        )
        assertEquals(RobotHeaderTone.ON, header28.tone)
        assertEquals("Respondendo quem escrever", header28.statusText)
    }
}
