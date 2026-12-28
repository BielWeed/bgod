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
    fun `invisible-only labels fall back to Contato and visible names are cleaned preserving internal ZWJ`() {
        listOf("\u200B", "\uFEFF", "\u200D", "\u200Ewa:123", "wa:\u200B123", "wa\u200D:123", "w\u200Da:123").forEach { raw ->
            val binding = MessagingBindingEntity("wa:abc", raw, "c1", paused = false, lastSeenAt = 100)
            val invisibleClient = ClientEntity("c1", raw, "", nameConfirmed = true)
            assertEquals("safeConversationName($raw)", "Contato", safeConversationName(binding, invisibleClient))
            assertEquals("safeContactName($raw)", "Contato", safeContactName(binding, invisibleClient))
        }

        val fallbackClient = ClientEntity("c2", "Carlos", "", nameConfirmed = true)
        val invisibleBinding = MessagingBindingEntity("wa:abc", "\u200B", "c2", paused = false, lastSeenAt = 100)
        assertEquals("Carlos", safeContactName(invisibleBinding, fallbackClient))
        assertEquals("Carlos", safeConversationName(invisibleBinding, fallbackClient))

        val invisibleConfirmedClient = ClientEntity("c3", "\uFEFF", "", nameConfirmed = true)
        val validLabelBinding = MessagingBindingEntity("wa:abc", "\u200EJoão Silva\u200F", "c3", paused = false, lastSeenAt = 100)
        assertEquals("João Silva", safeConversationName(validLabelBinding, invisibleConfirmedClient))
        assertEquals("João Silva", safeContactName(validLabelBinding, invisibleConfirmedClient))

        val zwjEdgesBinding = MessagingBindingEntity("wa:abc", "\u200DBianca\u200D", null, paused = false, lastSeenAt = 100)
        assertEquals("Bianca", safeConversationName(zwjEdgesBinding, null))
        assertEquals("Bianca", safeContactName(zwjEdgesBinding, null))

        val zwjEmoji = "\uD83D\uDC68\u200D\uD83D\uDD27"
        val emojiBinding = MessagingBindingEntity("wa:abc", "\u200EJoão $zwjEmoji", null, paused = false, lastSeenAt = 100)
        assertEquals("João $zwjEmoji", safeConversationName(emojiBinding, null))
        assertEquals("João $zwjEmoji", safeContactName(emojiBinding, null))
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

    @Test(timeout = 30_000)
    fun `safe names convert unicode line and paragraph separators to spaces and fall back when empty or technical`() {
        for (sep in listOf("\u2028", "\u2029")) {
            val client = ClientEntity("c-ls", "Ana${sep}Silva", "", nameConfirmed = true)
            val binding = MessagingBindingEntity("wa:ls", "Ana${sep}Silva", "c-ls", paused = false, lastSeenAt = 100)
            assertEquals("Ana Silva", safeConversationName(binding, client))
            assertEquals("Ana Silva", safeContactName(binding, client))

            val onlySepBinding = MessagingBindingEntity("wa:ls-only", "$sep  $sep", null, paused = false, lastSeenAt = 100)
            val onlySepClient = ClientEntity("c-ls-only", "\u0000$sep", "", nameConfirmed = true)
            assertEquals("Contato", safeConversationName(onlySepBinding, onlySepClient))
            assertEquals("Contato", safeContactName(onlySepBinding, onlySepClient))

            val maskedWaBinding = MessagingBindingEntity("wa:ls-wa", "${sep}wa:123456", null, paused = false, lastSeenAt = 100)
            val maskedWaClient = ClientEntity("c-ls-wa", "${sep}WA:123456", "", nameConfirmed = true)
            assertEquals("Contato", safeConversationName(maskedWaBinding, maskedWaClient))
            assertEquals("Contato", safeContactName(maskedWaBinding, maskedWaClient))
        }
    }

    @Test(timeout = 30_000)
    fun `safe names reject variation selectors fillers and supplementary format tags while preserving valid emojis and pt-BR accents`() {
        val ignoredTokens = listOf(
            "\uFE0E",
            "\uFE0F",
            "\uFE0F\u20E3",
            "\u20E3",
            "\u034F",
            "\u115F",
            "\u1160",
            "\u17B4",
            "\u17B5",
            "\u180E",
            "\u2800",
            "\u3164",
            "\uFFA0",
            "\u2061",
            "\u2062",
            "\u2063",
            "\u2064",
            "\uDB40\uDC01", // U+E0001 Language Tag (Cf)
            "\uDB40\uDC61\uDB40\uDC7F", // U+E0061 + U+E007F Cancel Tag (Cf)
        )
        for ((idx, token) in ignoredTokens.withIndex()) {
            val emptyBinding = MessagingBindingEntity("wa:ign-$idx", token, null, paused = false, lastSeenAt = 100)
            val emptyClient = ClientEntity("c-ign-$idx", token, "", nameConfirmed = true)
            assertEquals("Contato", safeConversationName(emptyBinding, emptyClient))
            assertEquals("Contato", safeContactName(emptyBinding, emptyClient))

            val maskedInside = "w${token}a:123456"
            val maskedLead = "${token}WA:987654"
            for (masked in listOf(maskedInside, maskedLead)) {
                val waBinding = MessagingBindingEntity("wa:mask-$idx", masked, null, paused = false, lastSeenAt = 100)
                val waClient = ClientEntity("c-mask-$idx", masked, "", nameConfirmed = true)
                assertEquals("Contato", safeConversationName(waBinding, waClient))
                assertEquals("Contato", safeContactName(waBinding, waClient))
            }
        }

        val preservedNames = listOf(
            "Ana \u2702\uFE0F",
            "Combo 1\uFE0F\u20E3",
            "Ana \uD83D\uDC69\u200D\uD83D\uDCBB",
            "Érica Conceição Çãõ",
        )
        for ((idx, valid) in preservedNames.withIndex()) {
            val client = ClientEntity("c-ok-$idx", valid, "", nameConfirmed = true)
            val binding = MessagingBindingEntity("wa:ok-$idx", valid, client.id, paused = false, lastSeenAt = 100)
            assertEquals(valid, safeConversationName(binding, client))
            assertEquals(valid, safeContactName(binding, client))
        }
    }
}
