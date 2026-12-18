package com.barberflow.app.messaging

import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** numero digitado do menu que ESTA na tela, com o menu reconstruido ainda na fila. */
class MenuRebuildRaceTest : BarberWaitingTestBase() {
    @Test fun `added service - number typed from the menu on screen keeps the service the client saw`() = runBlocking {
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500))
        clientSays("r1", "oi", 0)
        clientSays("r2", "1", 1)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Barba"))
        db.dao().saveService(ServiceEntity("acab", "Acabamento", 10, 1000))
        t = clock + 2 * 60_000L
        proc().process(batch(event("r3", "barba", t - 1), event("r4", "1", t)))
        val session = db.dao().conversation(chat)
        assertEquals("o cliente viu 1 = Barba", "beard", session?.service)
    }

    @Test fun `deactivated service - number typed from the menu on screen is never silently remapped`() = runBlocking {
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500))
        clientSays("d1", "oi", 0)
        clientSays("d2", "1", 1)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Barba"))
        val before = sent().size
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500, active = false))
        t = clock + 2 * 60_000L
        proc().process(batch(event("d3", "barba", t - 1), event("d4", "1", t)))
        val session = db.dao().conversation(chat)
        assertNull("o 1 da tela velha nao escolhe nada", session?.service)
        assertEquals("SERVICE", session?.step)
        assertEquals("uma resposta so", before + 1, sent().size)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Corte"))
        assertFalse(sent().last(), sent().last().contains("Barba"))
        clientSays("d5", "1", 3)
        assertEquals("depois de ver a lista nova, o 1 vale", "cut", db.dao().conversation(chat)?.service)
    }

    @Test fun `taken time - burst after invalid input does not remap 1 to the new slot`() = runBlocking {
        clientSays("t1", "oi", 0)
        clientSays("t2", "1", 1)
        clientSays("t3", "1", 2)
        clientSays("t4", "1", 3)
        clientSays("t5", "1", 4)
        assertEquals("TIME", db.dao().conversation(chat)?.step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ 09:30"))
        assertTrue(sent().last(), sent().last().contains("2️⃣ 10:00"))

        db.dao().saveClient(ClientEntity("other", "Outro Cliente", ""))
        db.dao().insertAppointment(
            AppointmentEntity("taken-0930", "other", "barber", "cut", clock + 30 * 60_000L, clock + 60 * 60_000L, "CONFIRMED"),
        )
        val before = sent().size
        t = clock + 5 * 60_000L
        proc().process(batch(event("t6", "abc", t - 1), event("t7", "1", t)))

        val session = db.dao().conversation(chat)
        assertEquals("TIME", session?.step)
        assertNull("o 1 da tela velha nao escolhe 10:00", session?.time)
        assertEquals("uma resposta so", before + 1, sent().size)
        assertTrue(sent().last(), sent().last().contains("1️⃣ 10:00"))
        assertFalse(sent().last(), sent().last().contains("09:30"))
        assertEquals("SENT", db.dao().outboxMessage("reply:t6")?.state)
    }

    @Test fun `taken time - 1 stays blocked while reprint is pending and selects first item of new list after sent`() = runBlocking {
        clientSays("s1", "oi", 0)
        clientSays("s2", "1", 1)
        clientSays("s3", "1", 2)
        clientSays("s4", "1", 3)
        clientSays("s5", "1", 4)
        assertEquals("TIME", db.dao().conversation(chat)?.step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ 09:30"))
        assertTrue(sent().last(), sent().last().contains("2️⃣ 10:00"))

        db.dao().saveClient(ClientEntity("other", "Outro Cliente", ""))
        db.dao().insertAppointment(
            AppointmentEntity("taken-0930-sent", "other", "barber", "cut", clock + 30 * 60_000L, clock + 60 * 60_000L, "CONFIRMED"),
        )
        val before = sent().size
        var snapshotValid = true
        t = clock + 5 * 60_000L
        val evInvalid = event("s6", "abc", t)
        assertNull(
            proc(
                pacing = ReplyPacing { snapshotValid = false },
                snapshotCurrent = { snapshotValid },
            ).process(batch(evInvalid)),
        )
        assertEquals("PENDING", db.dao().outboxMessage("reply:s6")?.state)
        assertEquals(before, sent().size)

        t = clock + 5 * 60_000L + 1_000L
        val evBlocked = event("s7", "1", t)
        snapshotValid = true
        assertNull(
            proc(
                pacing = ReplyPacing { snapshotValid = false },
                snapshotCurrent = { snapshotValid },
            ).process(batch(evInvalid, evBlocked)),
        )
        assertEquals("TIME", db.dao().conversation(chat)?.step)
        assertNull("enquanto a nova lista esta PENDING, 1 nao escolhe 10:00", db.dao().conversation(chat)?.time)
        assertEquals("PENDING", db.dao().outboxMessage("reply:s6")?.state)
        assertEquals(before, sent().size)

        assertEquals(SendResult.Sent, proc().process(batch(evInvalid, evBlocked)))
        assertEquals("SENT", db.dao().outboxMessage("reply:s6")?.state)
        assertEquals(before + 1, sent().size)
        assertTrue(sent().last(), sent().last().contains("1️⃣ 10:00"))
        assertFalse(sent().last(), sent().last().contains("09:30"))

        clientSays("s8", "1", 6)
        val session = db.dao().conversation(chat)
        assertEquals("REVIEW", session?.step)
        assertEquals("depois de ver a lista nova, o 1 vale", "10:00", session?.time)
        assertTrue(sent().last(), sent().last().contains("*Hora:* 10:00"))
    }

    @Test fun `date without hours - burst after invalid input does not remap 1 to next day until reprint is sent`() = runBlocking {
        db.dao().saveWorkingHours(WorkingHoursEntity("thu", "barber", 4, 9 * 60, 18 * 60))
        clientSays("dt1", "oi", 0)
        clientSays("dt2", "1", 1)
        clientSays("dt3", "1", 2)
        clientSays("dt4", "1", 3)
        assertEquals("DATE", db.dao().conversation(chat)?.step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Hoje 16/09"))
        assertTrue(sent().last(), sent().last().contains("2️⃣ Amanhã 17/09"))

        db.dao().saveTimeBlock(TimeBlockEntity("blk-wed", "barber", clock, clock + 9 * 3_600_000L, "Lotado"))
        val before = sent().size
        t = clock + 4 * 60_000L
        proc().process(batch(event("dt5", "abc", t - 1), event("dt6", "1", t)))

        val session = db.dao().conversation(chat)
        assertEquals("DATE", session?.step)
        assertNull("o 1 da tela velha nao escolhe amanha", session?.date)
        assertEquals("uma resposta so", before + 1, sent().size)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Amanhã 17/09"))
        assertFalse(sent().last(), sent().last().contains("16/09"))

        clientSays("dt7", "1", 5)
        val afterSent = db.dao().conversation(chat)
        assertEquals("TIME", afterSent?.step)
        assertEquals("depois de ver a lista nova, o 1 vale", "2026-09-17", afterSent?.date)
    }

    @Test fun `date without hours - fallback from empty day blocks burst 1 until rebuilt date menu is sent`() = runBlocking {
        db.dao().saveWorkingHours(WorkingHoursEntity("thu", "barber", 4, 9 * 60, 18 * 60))
        clientSays("df1", "oi", 0)
        clientSays("df2", "1", 1)
        clientSays("df3", "1", 2)
        clientSays("df4", "1", 3)
        assertEquals("DATE", db.dao().conversation(chat)?.step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Hoje 16/09"))
        assertTrue(sent().last(), sent().last().contains("2️⃣ Amanhã 17/09"))

        db.dao().saveTimeBlock(TimeBlockEntity("blk-wed-fallback", "barber", clock, clock + 9 * 3_600_000L, "Lotado"))
        val before = sent().size
        t = clock + 4 * 60_000L
        proc().process(batch(event("df5", "1", t - 1), event("df6", "1", t)))

        val session = db.dao().conversation(chat)
        assertEquals("DATE", session?.step)
        assertNull("fallback para DATE bloqueia o segundo 1 do lote", session?.date)
        assertEquals("uma resposta so", before + 1, sent().size)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Amanhã 17/09"))
        assertFalse(sent().last(), sent().last().contains("16/09"))

        clientSays("df7", "1", 5)
        val afterSent = db.dao().conversation(chat)
        assertEquals("TIME", afterSent?.step)
        assertEquals("depois de ver a lista nova, o 1 vale", "2026-09-17", afterSent?.date)
    }

    @Test fun `regression - advancing DATE to TIME in a burst still works without reprint`() = runBlocking {
        clientSays("b1", "oi", 0)
        clientSays("b2", "1", 1)
        clientSays("b3", "1", 2)
        clientSays("b4", "1", 3)
        assertEquals("DATE", db.dao().conversation(chat)?.step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Hoje 16/09"))

        val before = sent().size
        t = clock + 4 * 60_000L
        proc().process(batch(event("b5", "1", t - 1), event("b6", "1", t)))

        val session = db.dao().conversation(chat)
        assertEquals("REVIEW", session?.step)
        assertEquals("2026-09-16", session?.date)
        assertEquals("09:30", session?.time)
        assertEquals("so a resposta final sai no lote", before + 1, sent().size)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:b5")?.state)
        assertEquals("SENT", db.dao().outboxMessage("reply:b6")?.state)
        assertTrue(sent().last(), sent().last().contains("*Hora:* 09:30"))
    }
}
