package com.barberflow.app.agenda

import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.today.buildTodaySummary
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpochWindowPerf0581Test {
    private val clients = listOf(ClientEntity("c1", "João", "34999990000"))
    private val professionals = listOf(
        ProfessionalEntity("p1", "Carlos", active = true),
        ProfessionalEntity("p2", "Marcos", active = true),
    )
    private val services = listOf(ServiceEntity("s1", "Corte", durationMinutes = 30, priceCents = 4000L))

    private fun appt(
        id: String,
        start: Instant,
        minutes: Long = 30,
        profId: String = "p1",
        status: String = "CONFIRMED",
    ): AppointmentEntity = AppointmentEntity(
        id = id,
        clientId = "c1",
        professionalId = profId,
        serviceId = "s1",
        startsAtEpochMs = start.toEpochMilli(),
        endsAtEpochMs = start.plusSeconds(minutes * 60L).toEpochMilli(),
        status = status,
        priceCents = 4000L,
    )

    @Test(timeout = 30_000)
    fun buildTodaySummaryMatchesReferenceAcrossDst23h25hAndMidnight() {
        val zone = ZoneId.of("America/Sao_Paulo")
        // 2018-11-04: início do horário de verão no Brasil (dia de 23h).
        val springDate = LocalDate.of(2018, 11, 4)
        val springStart = springDate.atStartOfDay(zone).toInstant()
        val springEnd = springDate.plusDays(1).atStartOfDay(zone).toInstant()
        assertEquals(23L * 3600L, springEnd.epochSecond - springStart.epochSecond)

        val appointments = listOf(
            appt("before", springStart.minusSeconds(1)),
            appt("first", springStart),
            appt("last", springEnd.minusSeconds(1)),
            appt("after", springEnd),
            appt("cancelled", springStart.plusSeconds(3600), status = "CANCELLED"),
        )
        val summary = buildTodaySummary(
            appointments = appointments,
            services = services,
            clients = clients,
            professionals = professionals,
            today = springDate,
            now = LocalTime.of(0, 0),
            zone = zone,
        )
        assertEquals(listOf("first", "last", "cancelled"), summary.appointments.map { it.appointmentId })
        assertEquals(2, summary.totalAppointments)
        assertEquals(8000L, summary.expectedRevenueCents)
    }

    @Test(timeout = 30_000)
    fun buildTodaySummaryCoversHistoricalFallbackCrossingMidnightInStJohns() {
        val zone = ZoneId.of("America/St_Johns")
        // Em 2010-11-07 00:01 NDT (-02:30), o fall-back ocorre às 00:01 e volta para 2010-11-06 23:01 NST (-03:30).
        val targetDate = LocalDate.of(2010, 11, 6)
        val fallbackInstant = LocalDateTime.of(2010, 11, 6, 23, 30).atZone(zone).withLaterOffsetAtOverlap().toInstant()
        val before = targetDate.atStartOfDay(zone).toInstant().minusSeconds(60)
        val nextDay = LocalDate.of(2010, 11, 7).atTime(0, 30).atZone(zone).toInstant()

        val list = listOf(
            appt("before", before),
            appt("fallback", fallbackInstant),
            appt("next", nextDay),
        )
        val summary = buildTodaySummary(
            appointments = list,
            services = services,
            clients = clients,
            professionals = professionals,
            today = targetDate,
            now = LocalTime.of(12, 0),
            zone = zone,
        )
        assertEquals(listOf("fallback"), summary.appointments.map { it.appointmentId })

        val filtered = filterAgendaAppointments(
            appointments = list,
            clients = clients,
            professionals = professionals,
            services = services,
            selectedDate = targetDate,
            mode = AgendaViewMode.DAY,
            zone = zone,
            nowEpochMs = fallbackInstant.toEpochMilli() - 1000L,
        )
        assertEquals(listOf("fallback"), filtered.map { it.id })
    }

    @Test(timeout = 30_000)
    fun buildAgendaWeekStripMatchesReferenceAcrossDstAndProfessionalFilter() {
        val zone = ZoneId.of("America/Havana")
        val weekStart = LocalDate.of(2025, 11, 2) // fall-back 25h
        val dayStart = weekStart.atStartOfDay(zone).toInstant()
        val endDayStart = weekStart.plusDays(7).atStartOfDay(zone).toInstant()
        val appointments = listOf(
            appt("outside-before", dayStart.minusSeconds(1), profId = "p1"),
            appt("sun-p1", dayStart.plusSeconds(3600), profId = "p1"),
            appt("tue-p2", weekStart.plusDays(2).atTime(10, 0).atZone(zone).toInstant(), profId = "p2"),
            appt("wed-cancel", weekStart.plusDays(3).atTime(10, 0).atZone(zone).toInstant(), profId = "p1", status = "CANCELLED"),
            appt("outside-after", endDayStart, profId = "p1"),
        )
        val stripP1 = buildAgendaWeekStrip(weekStart, weekStart, weekStart, appointments, zone, professionalFilterId = "p1")
        assertEquals(listOf(true, false, false, false, false, false, false), stripP1.map { it.hasAppointments })

        val stripAll = buildAgendaWeekStrip(weekStart, weekStart, weekStart, appointments, zone, professionalFilterId = null)
        assertEquals(listOf(true, false, true, false, false, false, false), stripAll.map { it.hasAppointments })
    }

    @Test(timeout = 30_000)
    fun filterAgendaAppointmentsMatchesReferenceInDayAndWeekModesAcrossDst() {
        val zone = ZoneId.of("America/Havana")
        val selected = LocalDate.of(2025, 3, 9) // spring-forward 23h
        val now = selected.atTime(9, 0).atZone(zone).toInstant()
        val inDay = selected.atTime(10, 0).atZone(zone).toInstant()
        val nextWeek = selected.plusDays(7).atTime(10, 0).atZone(zone).toInstant()
        val appointments = listOf(
            appt("day-p1", inDay, profId = "p1"),
            appt("day-p2", inDay.plusSeconds(1800), profId = "p2"),
            appt("next-week", nextWeek, profId = "p1"),
        )
        val dayItems = filterAgendaAppointments(
            appointments, clients, professionals, services,
            selectedDate = selected,
            mode = AgendaViewMode.DAY,
            zone = zone,
            nowEpochMs = now.toEpochMilli(),
            professionalFilterId = "p1",
        )
        assertEquals(listOf("day-p1"), dayItems.map { it.id })
        assertTrue(dayItems.single().isNextUp)
    }

    @Test(timeout = 30_000)
    fun handlesEmptyAndLargeOutOfRangeLists() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val today = LocalDate.of(2026, 12, 28)
        val emptySummary = buildTodaySummary(emptyList(), services, clients, professionals, today, LocalTime.NOON, zone)
        assertEquals(0, emptySummary.totalAppointments)

        val base = today.minusDays(200).atStartOfDay(zone).toInstant()
        val bulk = (0 until 500).map { i -> appt("old-$i", base.plusSeconds(i * 3600L)) } +
            appt("today-1", today.atTime(14, 0).atZone(zone).toInstant())
        val summary = buildTodaySummary(bulk, services, clients, professionals, today, LocalTime.of(9, 0), zone)
        assertEquals(listOf("today-1"), summary.appointments.map { it.appointmentId })
    }
}
