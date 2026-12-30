package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Barbearia de um barbeiro so: o robo nao pergunta com quem agendar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UmBarbeiroSoTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = false))
        dao.saveClient(ClientEntity("client", "Maria", ""))
        dao.saveService(ServiceEntity("cut", "Corte", 30, 4000))
        dao.saveProfessional(ProfessionalEntity("leo", "Leo"))
        for (day in 1..7) dao.saveWorkingHours(WorkingHoursEntity("leo-$day", "leo", day, 540, 1080))
    }

    @After fun cleanup() { db.close() }

    private suspend fun send(text: String): String =
        requireNotNull(PersistentConversationCoordinator(db).process("um-${event++}", "chat", "client", text, now).reply)

    private suspend fun step() = db.dao().conversation("chat")?.step

    @Test fun `with a single barber the service leads straight to the days and the booking gets that barber`() = runBlocking {
        send("oi")
        send("1")
        val days = send("1")
        assertEquals("DATE", step())
        assertFalse(days, days.contains("Com quem"))
        assertFalse(days, days.contains("Qualquer disponível"))
        assertTrue(days, days.contains("Amanhã 17/09"))
        send("2")
        val review = send("1")
        assertEquals("REVIEW", step())
        assertTrue("a revisao mostra com quem e: $review", review.contains("Leo"))
        send("1")
        assertEquals("COMPLETE", step())
        val bookings = db.dao().appointments().first()
        assertEquals("leo", bookings.single().professionalId)
    }

    @Test fun `going back from the days with a single barber shows the services and does not loop`() = runBlocking {
        send("oi")
        send("1")
        send("1")
        val services = send("voltar")
        assertEquals("SERVICE", step())
        assertTrue(services, services.contains("1️⃣ Corte"))
        send("1")
        assertEquals("DATE", step())
        assertTrue(send("voltar").contains("1️⃣ Corte"))
        assertEquals("SERVICE", step())
        val main = send("voltar")
        assertTrue(main, main.contains("1️⃣ *Agendar horário*"))
        assertEquals("MAIN", db.menus().get("chat")?.kind)
    }

    @Test fun `going back from the days after the service was removed shows only what is still offered`() = runBlocking {
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500))
        for (text in listOf("oi", "1", "2")) send(text)
        assertEquals("cut", db.dao().conversation("chat")?.service)
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 4000, active = false))
        val services = send("voltar")
        assertEquals("SERVICE", step())
        assertTrue(services, services.contains("1️⃣ Barba"))
        assertFalse(services, services.contains("️⃣ Corte"))
    }

    @Test fun `the number of the back option on the days leads to the services`() = runBlocking {
        send("oi")
        send("1")
        val days = send("1")
        val back = requireNotNull(Regex("(\\d+)\\D{0,3} ?Voltar").find(days)) { days }.groupValues[1]
        val services = send(back)
        assertEquals("SERVICE", step())
        assertTrue(services, services.contains("1️⃣ Corte"))
    }

    @Test fun `with two active barbers the robot still asks and a paused barber does not count`() = runBlocking {
        db.dao().saveProfessional(ProfessionalEntity("rafa", "Rafa"))
        send("oi")
        send("1")
        val asked = send("1")
        assertEquals("PROFESSIONAL", step())
        assertTrue(asked, asked.contains("2️⃣ Rafa"))

        db.dao().saveProfessional(ProfessionalEntity("rafa", "Rafa", active = false))
        send("menu")
        send("1")
        send("1")
        assertEquals("DATE", step())
    }

    @Test fun `single barber without free days says so and leaves a way out`() = runBlocking {
        db.dao().saveProfessional(ProfessionalEntity("leo", "Leo", active = false))
        db.dao().saveProfessional(ProfessionalEntity("novo", "Novo"))
        send("oi")
        send("1")
        val none = send("1")
        assertTrue(none, none.contains("Nenhum dia disponível nos próximos 7 dias."))
        assertTrue(send("menu").contains("Agendar horário"))
    }

    private suspend fun result(text: String) =
        PersistentConversationCoordinator(db).process("um-${event++}", "chat", "client", text, now)

    private suspend fun reachNoFreeDays(): String {
        for (day in 1..7) db.dao().deleteWorkingHours("leo-$day")
        send("oi")
        send("1")
        return send("1")
    }

    @Test fun `without free days the numbers shown in the message work`() = runBlocking {
        val none = reachNoFreeDays()
        assertTrue(none, none.contains("2️⃣ *Consultar ou alterar agendamento*"))
        assertTrue(none, none.contains("3️⃣ *Falar com atendente*"))
        assertFalse(none, none.contains("1️⃣"))
        val list = send("2")
        assertTrue(list, list.contains("Você ainda não tem próximos horários marcados."))
        send("menu")
        send("1")
        send("1")
        // No simulador o robo se cala ao passar para o barbeiro: so o estado prova.
        result("3")
        assertEquals("HUMAN", step())
    }

    @Test fun `without free days a number not shown or a polite word opens the main menu and is not an error`() = runBlocking {
        for (text in listOf("1", "ok", "obrigado", "oi", "0")) {
            db.dao().deleteConversation("chat")
            db.menus().delete("chat")
            reachNoFreeDays()
            val next = result(text)
            assertFalse("$text nao conta como erro", next.unrecognizedInput)
            assertTrue("$text: ${next.reply}", requireNotNull(next.reply).contains("1️⃣ *Agendar horário*"))
        }
    }

    @Test fun `without bookings only the number shown starts the booking`() = runBlocking {
        for (text in listOf("2", "3", "ok")) {
            db.dao().deleteConversation("chat")
            db.menus().delete("chat")
            send("oi")
            val empty = send("2")
            assertTrue(empty, empty.contains("Você ainda não tem próximos horários marcados."))
            assertTrue(empty, empty.contains("1️⃣ *Agendar horário*"))
            val next = result(text)
            assertFalse("$text nao conta como erro", next.unrecognizedInput)
            assertEquals("$text nao chama o barbeiro", "SERVICE", step())
            assertEquals("$text nao comeca a marcar", "MAIN", db.menus().get("chat")?.kind)
            assertTrue("$text: ${next.reply}", requireNotNull(next.reply).contains("1️⃣ *Agendar horário*"))
        }
        send("menu")
        send("2")
        val services = send("1")
        assertTrue(services, services.contains("1️⃣ Corte"))
    }

    @Test fun `without services the message also offers a way out that works`() = runBlocking {
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 4000, active = false))
        send("oi")
        val none = send("1")
        assertTrue(none, none.contains("Nenhum serviço disponível no momento."))
        assertTrue(none, none.contains("3️⃣ *Falar com atendente*"))
        result("3")
        assertEquals("HUMAN", step())
    }

    @Test fun `without barbers the message also offers a way out that works`() = runBlocking {
        db.dao().saveProfessional(ProfessionalEntity("leo", "Leo", active = false))
        send("oi")
        send("1")
        val none = send("1")
        assertTrue(none, none.contains("Nenhum profissional disponível no momento."))
        assertTrue(none, none.contains("3️⃣ *Falar com atendente*"))
        result("3")
        assertEquals("HUMAN", step())
    }

    @Test fun `correcting at the review with a single barber goes back to the times and still books once`() = runBlocking {
        for (text in listOf("oi", "1", "1", "2", "1")) send(text)
        assertEquals("REVIEW", step())
        send("2")
        assertEquals("TIME", step())
        send("2")
        send("1")
        assertEquals("COMPLETE", step())
        assertEquals("leo", db.dao().appointments().first().single().professionalId)
    }

    @Test fun `rescheduling with a single barber keeps the same booking and barber`() = runBlocking {
        for (text in listOf("oi", "1", "1", "2", "1", "1")) send(text)
        val before = db.dao().appointments().first().single()
        for (text in listOf("menu", "2", "1", "1")) send(text)
        assertEquals("DATE", step())
        for (text in listOf("3", "1", "1")) send(text)
        assertEquals("COMPLETE", step())
        val booking = db.dao().appointments().first().single()
        assertEquals("leo", booking.professionalId)
        assertEquals("CONFIRMED", booking.status)
        assertEquals("o mesmo agendamento muda de dia", before.id, booking.id)
        assertTrue("o dia novo e depois do antigo", booking.startsAtEpochMs > before.startsAtEpochMs)
    }

    @Test fun `rescheduling without free days keeps the booking and the number shown lists it`() = runBlocking {
        for (text in listOf("oi", "1", "1", "2", "1", "1")) send(text)
        val before = db.dao().appointments().first().single()
        for (day in 1..7) db.dao().deleteWorkingHours("leo-$day")
        for (text in listOf("menu", "2", "1")) send(text)
        val none = send("1")
        assertTrue(none, none.contains("Nenhum dia disponível nos próximos 7 dias."))
        val list = send("2")
        assertTrue(list, list.contains("1️⃣ Corte"))
        assertEquals("nada mudou na agenda", before, db.dao().appointments().first().single())
    }

    @Test fun `a colleague added in the middle keeps the chosen barber and back shows both`() = runBlocking {
        for (text in listOf("oi", "1", "1")) send(text)
        db.dao().saveProfessional(ProfessionalEntity("rafa", "Rafa"))
        val both = send("voltar")
        assertEquals("PROFESSIONAL", step())
        assertTrue(both, both.contains("1️⃣ Leo"))
        assertTrue(both, both.contains("2️⃣ Rafa"))
        for (text in listOf("1", "2", "1", "1")) send(text)
        assertEquals("COMPLETE", step())
        assertEquals("leo", db.dao().appointments().first().single().professionalId)
    }

    @Test fun `a booking list saved before the weekday existed still accepts its number`() = runBlocking {
        for (text in listOf("oi", "1", "1", "2", "1", "1", "menu", "2")) send(text)
        val saved = requireNotNull(MenuSnapshot.read(db.menus().get("chat")))
        val old = saved.items.map { it.copy(label = it.label.replace("quinta, ", "")) }
        assertTrue("o rotulo antigo era outro", old != saved.items)
        db.menus().save(saved.copy(items = old).entity("chat", now))
        val card = send("1")
        assertTrue(card, card.contains("1️⃣ *Reagendar*"))
        assertTrue(card, card.contains("quinta, 17/09/2026"))
    }
}
