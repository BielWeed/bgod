package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ConversationEngineTest {
    private val engine = ConversationEngine()
    @Test fun `happy path emits booking command once`() {
        var state = engine.handle(Session(), "oi").session
        state = engine.handle(state, "Corte").session
        state = engine.handle(state, "qualquer").session
        state = engine.handle(state, "20/09").session
        state = engine.handle(state, "14:30").session
        val result = engine.handle(state, "confirmar")
        assertEquals(Step.CONFIRMING, result.session.step)
        assertTrue(result.command is Command.ConfirmBooking)
        assertNull(engine.handle(result.session, "confirmar").command)
    }
    @Test fun `invalid date preserves state`() { assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "amanhã").session.step) }
    @Test fun `human handoff suspends automation`() { assertEquals(Step.HUMAN, engine.handle(Session(), "atendente").session.step) }
    @Test fun `paused session never advances`() { assertEquals(Step.START, engine.handle(Session(paused=true), "oi").session.step) }
    @Test fun `back after completed action does not offer to edit a committed operation`() {
        ConversationMode.entries.forEach { mode ->
            val session = Session(step = Step.COMPLETE, mode = mode, targetAppointmentId = "booked")
            val result = engine.handle(session, "voltar")
            val complete = engine.handle(session, "obrigado")
            assertEquals(session, result.session)
            assertNull(result.command)
            assertEquals("complete", result.messageKey)
            assertEquals(complete, result)
            assertTrue(result.reply.contains("já foi concluída"))
            assertTrue(result.reply.contains("*menu*"))
            assertTrue(result.reply.contains("*agendamentos*"))
        }
    }
    @Test fun `messages after completed action are not marked as unrecognized input`() {
        val session = Session(step = Step.COMPLETE, mode = ConversationMode.BOOK, targetAppointmentId = "booked")
        for (thanks in listOf("Obrigado", "Valeu", "👍")) {
            val result = engine.handle(session, thanks)
            assertEquals(Step.COMPLETE, result.session.step)
            assertFalse("Agradecimento após conclusão não deve contar como entrada inválida: $thanks", result.unrecognizedInput)
        }
    }
    @Test fun `back from review to time clears selected time in booking and reschedule modes`() {
        val bookingReview = Session(
            step = Step.REVIEW,
            service = "cut",
            professional = "barber",
            date = "2026-09-16",
            time = "09:30",
            mode = ConversationMode.BOOK,
        )
        val bookingTime = engine.handle(bookingReview, "voltar").session
        assertEquals(Step.TIME, bookingTime.step)
        assertEquals("cut", bookingTime.service)
        assertEquals("barber", bookingTime.professional)
        assertEquals("2026-09-16", bookingTime.date)
        assertNull(bookingTime.time)

        val bookingDate = engine.handle(bookingTime, "voltar").session
        assertEquals(Step.DATE, bookingDate.step)
        assertEquals("cut", bookingDate.service)
        assertEquals("barber", bookingDate.professional)
        assertNull(bookingDate.date)
        assertNull(bookingDate.time)

        val rescheduleReview = Session(
            step = Step.REVIEW,
            service = "cut",
            professional = "barber",
            date = "2026-09-16",
            time = "09:30",
            mode = ConversationMode.RESCHEDULE,
            targetAppointmentId = "bk-1",
        )
        val rescheduleTime = engine.handle(rescheduleReview, "voltar").session
        assertEquals(Step.TIME, rescheduleTime.step)
        assertEquals("cut", rescheduleTime.service)
        assertEquals("barber", rescheduleTime.professional)
        assertEquals("2026-09-16", rescheduleTime.date)
        assertNull(rescheduleTime.time)
        assertEquals(ConversationMode.RESCHEDULE, rescheduleTime.mode)
        assertEquals("bk-1", rescheduleTime.targetAppointmentId)

        val rescheduleDate = engine.handle(rescheduleTime, "voltar").session
        assertEquals(Step.DATE, rescheduleDate.step)
        assertEquals("cut", rescheduleDate.service)
        assertEquals("barber", rescheduleDate.professional)
        assertNull(rescheduleDate.date)
        assertNull(rescheduleDate.time)
        assertEquals(ConversationMode.RESCHEDULE, rescheduleDate.mode)
        assertEquals("bk-1", rescheduleDate.targetAppointmentId)
    }
    @Test fun `date step accepts DD_MM and DD_MM_AAAA and strictly rejects invalid leap days`() {
        val currentYear = java.time.LocalDate.now().year
        val expectedLeapDayStep = if (java.time.Year.isLeap(currentYear.toLong())) Step.TIME else Step.DATE

        assertEquals(Step.TIME, engine.handle(Session(Step.DATE), "20/09").session.step)
        assertEquals(Step.TIME, engine.handle(Session(Step.DATE), "20/09/2026").session.step)
        assertEquals("20/09/2026", engine.handle(Session(Step.DATE), "20/09/2026").session.date)
        assertEquals(Step.TIME, engine.handle(Session(Step.DATE), "29/02/2024").session.step)
        assertEquals(Step.TIME, engine.handle(Session(Step.DATE), "29/02/2000").session.step)

        assertEquals(expectedLeapDayStep, engine.handle(Session(Step.DATE), "29/02").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "29/02/2026").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "29/02/2100").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "29/02/0000").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "31/04/2026").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "31/04").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "20/09/26").session.step)
        assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "1/9/2026").session.step)
    }
    @Test fun `parseStrictDate advances DD_MM without year to next year when earlier than store today`() {
        for (day in 28..31) {
            val today = LocalDate.of(2026, 12, day)
            assertEquals(LocalDate.of(2027, 1, 2), parseStrictDate("02/01", today.year, today))
            assertEquals(LocalDate.of(2026, 12, 31), parseStrictDate("31/12", today.year, today))
            assertEquals(LocalDate.of(2026, 12, day), parseStrictDate("%02d/12".format(day), today.year, today))
            assertEquals(LocalDate.of(2026, 1, 2), parseStrictDate("02/01/2026", today.year, today))
            assertNull(parseStrictDate("29/02", today.year, today))
            assertNull(parseStrictDate("31/04", today.year, today))
        }
        assertEquals(LocalDate.of(2028, 2, 29), parseStrictDate("29/02", 2028, LocalDate.of(2028, 2, 1)))
        assertEquals(LocalDate.of(2028, 2, 29), parseStrictDate("29/02", 2027, LocalDate.of(2027, 12, 30)))
        assertNull(parseStrictDate("29/02", 2028, LocalDate.of(2028, 3, 1)))
        assertEquals(LocalDate.of(2028, 2, 29), parseStrictDate("29/02", 2028, today = null))

        val yearEndEngine = ConversationEngine(referenceYear = 2026, referenceDate = LocalDate.of(2026, 12, 30))
        assertEquals(Step.TIME, yearEndEngine.handle(Session(Step.DATE), "02/01").session.step)
        val preLeapEngine = ConversationEngine(referenceYear = 2027, referenceDate = LocalDate.of(2027, 12, 30))
        assertEquals(Step.TIME, preLeapEngine.handle(Session(Step.DATE), "29/02").session.step)
        val postLeapEngine = ConversationEngine(referenceYear = 2028, referenceDate = LocalDate.of(2028, 3, 1))
        assertEquals(Step.DATE, postLeapEngine.handle(Session(Step.DATE), "29/02").session.step)
    }
}
