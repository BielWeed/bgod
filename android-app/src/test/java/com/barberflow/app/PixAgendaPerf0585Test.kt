package com.barberflow.app

import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.agenda.STATUS_CONFIRMED
import com.barberflow.app.agenda.buildAgendaWeekStrip
import com.barberflow.app.agenda.confirmedDatesInWeek
import com.barberflow.app.contatos.AndroidContatosFonte
import com.barberflow.app.contatos.ContatosProviderFalso
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.TETO_CONTATOS
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.mensagens.describePixKey
import com.barberflow.app.mensagens.isForeignPhoneKey
import com.barberflow.app.mensagens.isUnpayableSavedPhone
import com.barberflow.app.mensagens.mayBeMissing55
import com.barberflow.app.today.APPOINTMENT_STATUS_CANCELLED
import com.barberflow.app.today.APPOINTMENT_STATUS_CONFIRMED
import com.barberflow.app.today.buildTodayPresentation
import com.barberflow.app.today.buildTodaySummaryWithEntries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PixAgendaPerf0585Test {

    @Before
    fun setupContactsProvider() {
        ContatosProviderFalso.zerar()
        Robolectric.setupContentProvider(ContatosProviderFalso::class.java, ContactsContract.AUTHORITY)
    }

    private fun contactRow(
        id: Long,
        lookup: String,
        nome: String,
        numero: String,
    ): Map<String, Any?> = mapOf(
        Phone.CONTACT_ID to id,
        Phone.LOOKUP_KEY to lookup,
        Phone.DISPLAY_NAME_PRIMARY to nome,
        Phone.NUMBER to numero,
        Phone.NORMALIZED_NUMBER to null,
        Phone.TYPE to Phone.TYPE_MOBILE,
        Phone.LABEL to null,
    )

    @Test
    fun `pix key helpers ignore emails starting with plus or plus55`() {
        val emails = listOf(
            "+pix@barbearia.com",
            "+55+pix@barbearia.com",
            "+55@invalido",
            "+pix@barbearia.com\n",
            "\u200E+55pix@barbearia.com",
            "\u0085+34pix@barbearia.com",
        )
        for (email in emails) {
            assertFalse("isUnpayableSavedPhone deve ignorar email: $email", isUnpayableSavedPhone(email))
            assertFalse("mayBeMissing55 deve ignorar email: $email", mayBeMissing55(email))
            assertFalse("isForeignPhoneKey deve ignorar email: $email", isForeignPhoneKey(email))
            assertEquals("E-mail", describePixKey(email))
        }

        // Controles negativos: telefones reais continuam classificados corretamente.
        assertTrue(isUnpayableSavedPhone("+553432101234"))
        assertTrue(isUnpayableSavedPhone("+553499991234"))
        assertFalse(isUnpayableSavedPhone("+5534999991234"))

        assertTrue(mayBeMissing55("+34999991234"))
        assertFalse(mayBeMissing55("+351912345678"))
        assertFalse(mayBeMissing55("+5534999991234"))

        assertTrue(isForeignPhoneKey("+351912345678"))
        assertTrue(isForeignPhoneKey("+34999991234"))
        assertFalse(isForeignPhoneKey("+5534999991234"))
    }

    @Test(timeout = 30_000L)
    fun `contacts ceiling keeps non-contiguous contactNameKey homonyms across interleaved entry`() {
        val base = (0 until (TETO_CONTATOS - 1)).map { i ->
            contactRow(i.toLong(), "k-$i", "Contato %04d".format(i), "(34) 9%08d".format(i))
        }
        val maiuscula = contactRow(9001L, "k-o-mai", "\u00D8", "(34) 99000-9001")
        val intermediaria = contactRow(9002L, "k-o-a", "\u00D8a", "(34) 99000-9002")
        val minuscula = contactRow(9003L, "k-o-min", "\u00F8", "(34) 99000-9003")

        ContatosProviderFalso.linhas = (base + maiuscula + intermediaria + minuscula).reversed()
        val fonte = AndroidContatosFonte(ApplicationProvider.getApplicationContext<Context>().contentResolver)
        val lidos = runBlocking { fonte.ler() } as LeituraContatos.Lidos

        assertEquals(TETO_CONTATOS + 1, lidos.contatos.size)
        assertTrue(lidos.truncado)
        assertTrue(lidos.contatos.any { it.chave == "k-o-mai" })
        assertTrue(lidos.contatos.any { it.chave == "k-o-min" })
        assertTrue(lidos.contatos.none { it.chave == "k-o-a" })
    }

    @Test(timeout = 30_000L)
    fun `contacts ceiling drops unrelated homonyms strictly past ceiling`() {
        val base = (0 until TETO_CONTATOS).map { i ->
            contactRow(i.toLong(), "k-$i", "%04d".format(i), "(34) 9%08d".format(i))
        }
        val extra1 = contactRow(9010L, "k-z-1", "Zulmir", "(34) 99000-9010")
        val extra2 = contactRow(9011L, "k-z-2", "zulmir", "(34) 99000-9011")

        ContatosProviderFalso.linhas = (base + extra1 + extra2).reversed()
        val fonte = AndroidContatosFonte(ApplicationProvider.getApplicationContext<Context>().contentResolver)
        val lidos = runBlocking { fonte.ler() } as LeituraContatos.Lidos

        assertEquals(TETO_CONTATOS, lidos.contatos.size)
        assertTrue(lidos.truncado)
        assertTrue(lidos.contatos.none { it.chave == "k-z-1" || it.chave == "k-z-2" })
    }

    @Test
    fun `today summary tracks hasService and presentation uses activeEntries without losing price rules`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val today = LocalDate.of(2026, 12, 29)
        val nowMs = today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

        val corte = ServiceEntity("s-corte", "Corte", 30, 4000L)
        val cortesia = ServiceEntity("s-zero", "Avaliacao", 15, 0L)
        val client = ClientEntity("c-1", "Lucas", "34999990001")
        val pro = ProfessionalEntity("p-1", "Marcos")

        fun appt(id: String, serviceId: String, hour: Int, min: Int, status: String = APPOINTMENT_STATUS_CONFIRMED, price: Long = 0L): AppointmentEntity {
            val start = today.atTime(hour, min).atZone(zone).toInstant().toEpochMilli()
            return AppointmentEntity(id, client.id, pro.id, serviceId, start, start + 30 * 60_000L, status, priceCents = price)
        }

        val appointments = listOf(
            appt("a-past", corte.id, 8, 0),
            appt("a-cancelled", corte.id, 9, 15, status = APPOINTMENT_STATUS_CANCELLED),
            appt("a-next", corte.id, 9, 30),
            appt("a-zero-svc", cortesia.id, 10, 0, price = 0L),
            appt("a-orphan-price", "missing-1", 10, 30, price = 2500L),
            appt("a-orphan-zero", "missing-2", 11, 0, price = 0L),
        )

        val result = buildTodaySummaryWithEntries(
            appointments = appointments,
            services = listOf(corte, cortesia),
            clients = listOf(client),
            professionals = listOf(pro),
            today = today,
            now = LocalTime.of(9, 0),
            zone = zone,
            nowEpochMs = nowMs,
        )
        val byId = result.activeEntries.associateBy { it.appointment.id }
        assertTrue(byId.getValue("a-next").hasService)
        assertTrue(byId.getValue("a-zero-svc").hasService)
        assertFalse(byId.getValue("a-orphan-price").hasService)
        assertFalse(byId.getValue("a-orphan-zero").hasService)
        assertEquals(10500L, result.summary.expectedRevenueCents)

        val presentation = buildTodayPresentation(
            appointments = appointments,
            services = listOf(corte, cortesia),
            clients = listOf(client),
            professionals = listOf(pro),
            nowEpochMs = nowMs,
            zone = zone,
            maxUpcoming = 10,
        )
        assertEquals(5, presentation.totalAppointments)
        assertEquals(1, presentation.progress.pastCount)
        assertEquals("R$ 105", presentation.expectedRevenueLabel)

        val cards = presentation.upcoming.associateBy { it.appointmentId }
        assertTrue(cards.getValue("a-next").isNext)
        assertNull(cards.getValue("a-next").priceLabel)
        assertEquals("em 30 min", cards.getValue("a-next").countdownLabel)
        assertEquals("R$ 0", cards.getValue("a-zero-svc").priceLabel)
        assertEquals("R$ 25", cards.getValue("a-orphan-price").priceLabel)
        assertNull(cards.getValue("a-orphan-zero").priceLabel)
    }

    @Test
    fun `confirmedDatesInWeek matches buildAgendaWeekStrip and ignores cancelled or other professionals`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val weekStart = LocalDate.of(2026, 12, 28) // segunda
        val monMs = weekStart.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val tueMs = weekStart.plusDays(1).atTime(11, 0).atZone(zone).toInstant().toEpochMilli()
        val wedMs = weekStart.plusDays(2).atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val nextMonMs = weekStart.plusDays(7).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

        val appointments = listOf(
            AppointmentEntity("1", "c1", "p1", "s1", monMs, monMs + 1_800_000L, STATUS_CONFIRMED),
            AppointmentEntity("2", "c1", "p2", "s1", tueMs, tueMs + 1_800_000L, STATUS_CONFIRMED),
            AppointmentEntity("3", "c1", "p1", "s1", wedMs, wedMs + 1_800_000L, APPOINTMENT_STATUS_CANCELLED),
            AppointmentEntity("4", "c1", "p1", "s1", nextMonMs, nextMonMs + 1_800_000L, STATUS_CONFIRMED),
        )

        val allDates = confirmedDatesInWeek(weekStart, appointments, zone, professionalFilterId = null)
        assertEquals(setOf(weekStart, weekStart.plusDays(1)), allDates)

        val p1Dates = confirmedDatesInWeek(weekStart, appointments, zone, professionalFilterId = "p1")
        assertEquals(setOf(weekStart), p1Dates)

        val chipsFromSet = buildAgendaWeekStrip(weekStart, weekStart, weekStart, allDates)
        val chipsDirect = buildAgendaWeekStrip(weekStart, weekStart, weekStart, appointments, zone, null)
        assertEquals(chipsDirect, chipsFromSet)
    }

    @Test
    fun `today summary keeps DST repeated hour disambiguated with instant`() {
        val nyZone = ZoneId.of("America/New_York")
        val firstMs = Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()
        val secondMs = Instant.parse("2026-11-01T06:30:00Z").toEpochMilli()
        val corte = ServiceEntity("s-corte", "Corte", 30, 3500L)
        val client = ClientEntity("c-1", "Maria", "34999990002")
        val pro = ProfessionalEntity("p-1", "Joao")

        val appointments = listOf(
            AppointmentEntity("a-1", client.id, pro.id, corte.id, firstMs, firstMs + 1_800_000L, APPOINTMENT_STATUS_CONFIRMED),
            AppointmentEntity("a-2", client.id, pro.id, corte.id, secondMs, secondMs + 1_800_000L, APPOINTMENT_STATUS_CONFIRMED),
        )

        val presentation = buildTodayPresentation(
            appointments = appointments,
            services = listOf(corte),
            clients = listOf(client),
            professionals = listOf(pro),
            nowEpochMs = secondMs,
            zone = nyZone,
        )
        assertEquals(2, presentation.totalAppointments)
        assertEquals(1, presentation.progress.pastCount)
        assertEquals(listOf("a-2"), presentation.upcoming.map { it.appointmentId })
        assertTrue(presentation.upcoming.single().isNext)
        assertEquals("agora", presentation.upcoming.single().countdownLabel)
    }
}
