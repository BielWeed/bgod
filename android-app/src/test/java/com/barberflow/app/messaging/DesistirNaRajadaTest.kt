package com.barberflow.app.messaging

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Desistir no resumo passando pelo robô de verdade: rajada, resumo que não chegou e a trava contra robô falando com robô. */
class DesistirNaRajadaTest : BarberWaitingTestBase() {
    private suspend fun step() = db.dao().conversation(chat)?.step
    private suspend fun agenda() = db.dao().appointments().first()
    private val newBooking = listOf("oi", "1", "1", "1", "1", "1")
    private val reschedule = newBooking + listOf("1", "0", "2", "1", "1", "1", "1")

    private suspend fun open(path: List<String>) {
        for ((i, text) in path.withIndex()) clientSays("p$i", text, i.toLong())
        assertEquals("REVIEW", step())
    }

    /** O 1 que veio colado no "cancelar" não vale: a explicação ainda não tinha chegado. */
    private suspend fun burst(path: List<String>, notice: String) {
        open(path)
        val before = agenda()
        t = clock + 14 * 60_000L
        proc().process(batch(event("x1", "cancelar", t - 1), event("x2", "1", t)))
        assertEquals("REVIEW", step())
        assertEquals(before, agenda())
        assertTrue(sent().last(), sent().last().startsWith(notice))
    }

    /** O resumo não saiu: a explicação vai junto no reenvio, com o resumo inteiro. */
    private suspend fun undelivered(path: List<String>, notice: String, header: String) {
        for ((i, text) in path.dropLast(1).withIndex()) clientSays("p$i", text, i.toLong())
        val before = agenda()
        t = clock + 14 * 60_000L
        proc(adapter = FakeMessagingAdapter(fail = true)).process(batch(event("u1", path.last(), t)))
        assertEquals("REVIEW", step())
        clientSays("u2", "cancelar", 15)
        val reply = sent().last()
        assertTrue(reply, reply.contains(notice) && reply.contains(header) && reply.contains("1️⃣ *Confirmar*"))
        assertTrue("a explicação vem antes das opções", reply.indexOf(notice) < reply.indexOf("1️⃣ *Confirmar*"))
        assertEquals("REVIEW", step())
        assertEquals(before, agenda())
    }

    private suspend fun repeated(path: List<String>) {
        open(path)
        val before = agenda()
        clientSays("r1", "cancelar", 15)
        clientSays("r2", "cancelar", 16)
        assertEquals("REVIEW", step())
        clientSays("r3", "cancelar", 17)
        assertEquals("HUMAN", step())
        assertEquals(confirmation, sent().last())
        assertEquals(before, agenda())
    }

    @Test fun `new booking burst`() = runBlocking { burst(newBooking, "*Ainda não marquei este horário.*") }
    @Test fun `reschedule burst`() = runBlocking { burst(reschedule, "*Ainda não mudei o horário.*") }
    @Test fun `new booking undelivered`() = runBlocking { undelivered(newBooking, "*Ainda não marquei este horário.*", "*Serviço:*") }
    @Test fun `reschedule undelivered`() = runBlocking { undelivered(reschedule, "*Ainda não mudei o horário.*", "*Novo horário:*") }
    @Test fun `new booking repeated three times calls the barber`() = runBlocking { repeated(newBooking) }
    @Test fun `reschedule repeated three times calls the barber`() = runBlocking { repeated(reschedule) }
}
