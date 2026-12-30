package com.barberflow.app.messaging

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Opa" passando pelo robô de verdade: rajada, resposta que não saiu e a trava contra robô falando com robô. */
class CumprimentosNaRajadaTest : BarberWaitingTestBase() {
    private suspend fun step() = db.dao().conversation(chat)?.step
    private suspend fun agenda() = db.dao().appointments().first()

    @Test fun `greeting and request in two balloons show the service`() = runBlocking {
        clientSays("a1", "oi", 0)
        val before = sent().size
        t = clock + 60_000L
        proc().process(batch(event("a2", "Opa", t - 2), event("a3", "quero cortar o cabelo", t - 1), event("a4", "1", t)))
        assertEquals("uma resposta só", before + 1, sent().size)
        assertTrue(sent().last(), sent().last().startsWith("Você quis dizer *Corte*?"))
        assertNull("o 1 da rajada não escolhe nada", db.dao().conversation(chat)?.service)
        clientSays("a5", "1", 2)
        assertEquals("cut", db.dao().conversation(chat)?.service)
    }

    @Test fun `greetings alone still reach the limit but a request after two of them is served`() = runBlocking {
        clientSays("b1", "oi", 0)
        clientSays("b2", "opa", 1)
        clientSays("b3", "tudo bem?", 2)
        clientSays("b4", "quero cortar o cabelo", 3)
        assertEquals("SERVICE", step())
        assertTrue(sent().last(), sent().last().startsWith("Você quis dizer *Corte*?"))
        clientSays("b5", "opa", 4)
        clientSays("b6", "e aí", 5)
        assertEquals("SERVICE", step())
        clientSays("b7", "bom dia", 6)
        assertEquals("três seguidos chamam o barbeiro, como antes", "HUMAN", step())
        assertEquals(confirmation, sent().last())
    }

    @Test fun `automatic answer about cancelling cannot loop with the robot`() = runBlocking {
        clientSays("d1", "oi", 0)
        clientSays("d2", "Para remarcar ou cancelar, ligue", 1)
        assertTrue(sent().last(), sent().last().startsWith("Você ainda não tem próximos horários marcados.\n\n1️⃣ *Agendar horário*"))
        clientSays("d3", "Para remarcar ou cancelar, ligue", 2)
        assertEquals("SERVICE", step())
        clientSays("d4", "Para remarcar ou cancelar, ligue", 3)
        assertEquals("HUMAN", step())
    }

    /** Cada resposta na sua conversa: cumprimento, "ok" recusado e outro cumprimento já somam os três que chamam o barbeiro. */
    private suspend fun neverBooksBlindly(answer: String) {
        for ((i, text) in listOf("oi", "1", "1", "1", "1", "1").withIndex()) clientSays("c$i", text, i.toLong())
        assertEquals("REVIEW", step())
        t = clock + 10 * 60_000L
        proc(adapter = FakeMessagingAdapter(fail = true)).process(batch(event("c-opa", "opa", t)))
        clientSays("c-answer", answer, 11)
        assertEquals("REVIEW", step())
        assertTrue(agenda().isEmpty())
        clientSays("c-yes", "1", 12)
        assertEquals("COMPLETE", step())
        assertEquals(1, agenda().size)
    }

    @Test fun `ok after a greeting whose answer failed never books blindly`() = runBlocking { neverBooksBlindly("ok") }
    @Test fun `1 after a greeting whose answer failed never books blindly`() = runBlocking { neverBooksBlindly("1") }
}
