package com.barberflow.app.messaging

import com.barberflow.app.conversation.OutboxSend
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O cliente confirma o horario e pede o barbeiro logo em seguida (mesmo lote, ou o lote seguinte). O horario ja esta
 * gravado na agenda: a confirmacao TEM de sair, e so depois o aviso do pedido. Antes, o pedido do barbeiro cancelava a
 * confirmacao pendente e o cliente nunca sabia que o horario tinha sido marcado.
 */
class BarberRequestAfterBookingTest : BarberWaitingTestBase() {
    /** Leva a conversa ate a tela de revisao ("1" confirma), um segundo entre cada mensagem. */
    private suspend fun goToReview() {
        for ((i, body) in listOf("oi", "1", "1", "1", "1", "1").withIndex()) {
            t += 1000
            proc().process(batch(event("pre$i", body, t)))
        }
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
        fake.sent.clear()
    }

    private suspend fun booked(): AppointmentEntity = db.dao().appointments().first().single { it.status == "CONFIRMED" }

    private suspend fun assertBookingConfirmationThenNotice() {
        val booking = booked()
        val row = requireNotNull(db.dao().outboxMessage("reply:c1"))
        assertEquals("confirm:c1|a:${booking.id}", row.deduplicationKey)
        assertEquals("SENT", row.state)
        assertEquals(listOf(row.body, confirmation), sent())
        assertTrue("a confirmação do horário diz o horário, não é o aviso do barbeiro", row.body != confirmation && row.body.contains("Corte"))
    }

    @Test fun `confirming the booking and asking for the barber in the same batch sends the confirmation and then the barber notice`() = runBlocking {
        goToReview()
        t += 2000
        proc().process(batch(event("c1", "1", t - 1), event("c2", "atendente", t)))
        assertBookingConfirmationThenNotice()
        assertEquals("HUMAN", db.dao().conversation(chat)?.step)
        assertEquals("SENT", db.dao().outboxMessage("reply:c2")?.state)
        assertNotNull("o dono continua sabendo que o cliente pediu o barbeiro", posted())
    }

    @Test fun `a confirmation that was deferred still goes out, before the notice, when the client asks for the barber in the next batch`() = runBlocking {
        goToReview()
        t += 2000
        var valid = true
        proc(pacing = ReplyPacing { valid = false }, snapshotCurrent = { valid }).process(batch(event("c1", "1", t)))
        assertTrue(sent().isEmpty())
        assertEquals("PENDING", db.dao().outboxMessage("reply:c1")?.state)
        // A notificação nova traz o "1" de antes e o pedido do barbeiro.
        t += 2000
        proc().process(batch(event("c1", "1", t - 2000), event("c2", "atendente", t)))
        assertBookingConfirmationThenNotice()
        assertEquals("HUMAN", db.dao().conversation(chat)?.step)
    }

    @Test fun `bubbles that follow the request in the same batch add neither a reminder nor lose the confirmation`() = runBlocking {
        goToReview()
        t += 3000
        proc().process(batch(event("c1", "1", t - 2), event("c2", "atendente", t - 1), event("c3", "alô?", t)))
        assertBookingConfirmationThenNotice()
        assertNull(db.dao().outboxMessage("reply:c3"))
    }

    @Test fun `confirming, asking and then sending zero in the same batch still confirms the booking and shows the menu`() = runBlocking {
        goToReview()
        t += 3000
        proc().process(batch(event("c1", "1", t - 2), event("c2", "atendente", t - 1), event("c3", "0", t)))
        val booking = booked()
        val row = requireNotNull(db.dao().outboxMessage("reply:c1"))
        assertEquals("SENT", row.state)
        assertEquals(2, sent().size)
        assertEquals(row.body, sent()[0])
        assertTrue("depois da confirmação vem o menu, nunca o aviso do barbeiro", sent()[1] != confirmation)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:c2")?.state)
        assertFalse(db.dao().conversation(chat)?.step == "HUMAN")
        assertNull("pediu e voltou no mesmo lote: o dono não é avisado", posted())
        assertEquals(booking.id, row.deduplicationKey.substringAfter("|a:"))
    }

    @Test fun `replaying the same batch never sends the confirmation or the notice twice`() = runBlocking {
        goToReview()
        t += 2000
        val same = batch(event("c1", "1", t - 1), event("c2", "atendente", t))
        proc().process(same)
        proc().process(same)
        assertBookingConfirmationThenNotice()
    }

    @Test fun `when the owner answers while the confirmation waits for pacing, neither the confirmation nor the notice is sent`() = runBlocking {
        goToReview()
        t += 2000
        proc(pacing = ReplyPacing { bindings.pause(chat) }).process(batch(event("c1", "1", t - 1), event("c2", "atendente", t)))
        assertTrue(sent().isEmpty())
        assertEquals("CONFIRMED", booked().status)
    }

    @Test fun `an old confirmation left in a waiting conversation is dropped, not sent when the client writes again`() = runBlocking {
        db.dao().saveConversation(ConversationSessionEntity(chat, "client", "HUMAN", null, null, null, null, false, clock - 3_600_000L, "legacy"))
        db.dao().enqueue(OutboxEntity("reply:old", chat, "Horário confirmado (velho)", "confirm:old|a:x"))
        clientSays("m1", "oi", 0)
        assertEquals("só o lembrete sai: a confirmação velha não está neste lote", listOf(reminder), sent())
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:old")?.state)
    }

    @Test fun `deliverIfCurrent lets a claimed confirmation through a HUMAN session but still blocks an ordinary reply`() = runBlocking {
        db.dao().saveConversation(ConversationSessionEntity(chat, "client", "HUMAN", null, null, null, null, false, clock, "bk"))
        val binding = requireNotNull(bindings.get(chat))
        var effects = 0
        suspend fun attempt(sending: String) =
            withContext(OutboxSend(sending)) { bindings.deliverIfCurrent(binding, { true }) { effects++; SendResult.Sent } }

        db.dao().enqueue(OutboxEntity("reply:c", chat, "Horário confirmado", "confirm:c|a:z", state = "UNCERTAIN", attempts = 1))
        db.dao().enqueue(OutboxEntity("reply:n", chat, "menu", "reply:n", state = "UNCERTAIN", attempts = 1))
        db.dao().enqueue(OutboxEntity("reply:p", chat, "Horário confirmado", "confirm:p|a:z"))
        assertEquals(SendResult.Sent, attempt("reply:c"))
        assertTrue("uma resposta comum segue barrada em HUMAN", attempt("reply:n") is SendResult.Unavailable)
        assertTrue("confirmação que não foi reivindicada não abre a porta", attempt("reply:p") is SendResult.Unavailable)
        assertEquals(1, effects)
        db.dao().saveConversation(ConversationSessionEntity(chat, "client", "HUMAN", null, null, null, null, true, clock, "bk"))
        assertTrue("sessão pausada pelo dono: nem a confirmação passa", attempt("reply:c") is SendResult.Unavailable)
    }
}
