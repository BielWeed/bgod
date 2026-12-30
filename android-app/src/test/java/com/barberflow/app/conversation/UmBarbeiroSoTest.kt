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
        send("voltar")
        send("voltar")
        assertTrue(send("oi").contains("Agendar horário"))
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

    @Test fun `without free days the number 3 shown in the message really calls the barber`() = runBlocking {
        for (day in 1..7) db.dao().deleteWorkingHours("leo-$day")
        send("oi")
        send("1")
        val none = send("1")
        assertTrue(none, none.contains("3️⃣ *Falar com atendente*"))
        send("3")
        assertEquals("HUMAN", step())
    }

    @Test fun `without bookings the number 1 shown in the message really starts the booking`() = runBlocking {
        send("oi")
        val empty = send("2")
        assertTrue(empty, empty.contains("Você ainda não tem próximos horários marcados."))
        assertTrue(empty, empty.contains("1️⃣ *Agendar horário*"))
        val services = send("1")
        assertTrue(services, services.contains("1️⃣ Corte"))
    }
}
