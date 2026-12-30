package com.barberflow.app.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Só a mensagem inteira sendo cumprimento ou agradecimento. Qualquer pedido junto segue o caminho normal. */
class SmallTalkTest {
    @Test
    fun `greetings thanks and is anyone there get a short answer`() {
        val hello = listOf("opa", "Opa!", "opaaa", "oi", "oii", "oie", "olá", "alô?", "e aí", "E aí, mano", "eai", "eae", "fala aí", "salve", "beleza?", "opa beleza", "👋 oi", "oi pessoal", "hey")
        for (text in hello) assertEquals(text, "Olá!", smallTalkReply(text))
        for (text in listOf("tudo bem?", "Opa, tudo bem?", "e aí, tudo certo?", "td bem", "oi, como vai você?", "tudo bom amigo", "tudo bem com você?")) {
            assertEquals(text, "Olá! Tudo bem por aqui.", smallTalkReply(text))
        }
        for (text in listOf("tá aí?", "vc ta ai", "tem alguém aí?", "opa, tá aí?")) assertEquals(text, "Olá! Estou por aqui.", smallTalkReply(text))
        for (text in listOf("valeu", "valeuuu", "vlw", "obrigado", "Obrigada!", "muito obrigado", "obg", "obrigadão", "valeu mesmo")) assertEquals(text, "Por nada!", smallTalkReply(text))
        assertEquals("Até mais!", smallTalkReply("tchau"))
        assertEquals("Bom dia!", smallTalkReply("bom dia"))
        assertEquals("Boa tarde!", smallTalkReply("oi, boa tarde pessoal"))
        assertEquals("Boa noite! Tudo bem por aqui.", smallTalkReply("boa noite\ntudo bem?"))
    }

    @Test
    fun `requests answers names numbers and refusals are never small talk`() {
        val others = listOf(
            "", "?", "👍", "👎", "opa 👎", "opa 1", "opa 1️⃣", "1", "0", "sim", "ok", "beleza", "não", "opa, não", "Opa, quero cortar o cabelo",
            "bom dia, quero marcar", "oi, barba", "tudo", "bem", "dia", "noite", "mano", "amigo", "Rafael", "oi Rafael", "menu", "voltar",
            "cancelar", "valeu, pode cancelar", "obrigado, mas muda o horário", "até amanhã", "boa", "de noite", "opala",
            "como vai voce ta ai ".repeat(30) + "x", "oi ".repeat(1300),
        )
        for (text in others) assertNull("\"$text\" não é só cumprimento", smallTalkReply(text))
    }
}
