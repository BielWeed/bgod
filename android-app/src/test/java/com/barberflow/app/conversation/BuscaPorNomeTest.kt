package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Regra do dono (29/12/2026): procurar serviço e barbeiro é flexível; dia, hora, remarcar e cancelar continuam exatos. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BuscaPorNomeTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = false))
        dao.saveClient(ClientEntity("client", "Maria", ""))
        dao.saveService(ServiceEntity("cut", "Corte", 30, 4000))
        dao.saveService(ServiceEntity("combo", "Corte + Barba", 60, 6000))
        dao.saveService(ServiceEntity("brow", "Sobrancelha", 15, 1500))
        dao.saveProfessional(ProfessionalEntity("leo", "Leo Martins"))
        dao.saveProfessional(ProfessionalEntity("rafa", "Rafael"))
        for (day in 1..7) for (id in listOf("leo", "rafa")) dao.saveWorkingHours(WorkingHoursEntity("$id-$day", id, day, 540, 1080))
    }

    @After fun cleanup() { db.close() }

    private suspend fun result(text: String) = PersistentConversationCoordinator(db).process("b-${event++}", "chat", "client", text, now)
    private suspend fun send(text: String): String = requireNotNull(result(text).reply) { "sem resposta para \"$text\"" }
    private suspend fun step() = db.dao().conversation("chat")?.step
    private suspend fun session() = requireNotNull(db.dao().conversation("chat"))
    private suspend fun bookings() = db.dao().appointments().first()
    private suspend fun toReview() { for (text in listOf("oi", "1", "sobrancelha", "rafael", "2", "1")) send(text) }

    @Test fun `the lists invite to write the name and the literal name works like the number`() = runBlocking {
        send("oi")
        val services = send("1")
        assertTrue(services, services.contains("Responda com o *número* ou escreva o nome do serviço."))
        val professionals = send("Sobrancelha")
        assertEquals("PROFESSIONAL", step())
        assertEquals("brow", session().service)
        assertTrue(professionals, professionals.contains("Responda com o *número* ou escreva o nome do profissional."))
        send("rafael")
        assertEquals("DATE", step())
        assertEquals("rafa", session().professional)
    }

    @Test fun `a related word lists everything and the number follows the short list`() = runBlocking {
        for (text in listOf("oi", "1")) send(text)
        val found = result("cabelo")
        assertTrue("busca com varios conta no freio de 3", found.unrecognizedInput)
        val list = found.reply!!
        assertTrue(list, list.startsWith("Encontrei estes serviços:\n\n1️⃣ Corte — R$ 40 · 30 min\n2️⃣ Corte + Barba — R$ 60 · 60 min\n\n"))
        assertTrue(list, list.endsWith("Responda com o *número* do serviço.\n3️⃣ Ver todos os serviços\n0️⃣ Menu principal"))
        assertNull(session().service)
        assertFalse(result("2").unrecognizedInput)
        assertEquals("combo", session().service)
    }

    @Test fun `see all brings the whole list back with its own numbers`() = runBlocking {
        for (text in listOf("oi", "1", "corte")) send(text)
        val all = send("3")
        assertEquals("SERVICE", step())
        assertTrue(all, all.contains("3️⃣ Sobrancelha"))
        send("3")
        assertEquals("brow", session().service)
    }

    @Test fun `one similar name asks and only a clear yes or the number accepts it`() = runBlocking {
        for (text in listOf("oi", "1")) send(text)
        val question = send("sombrancelha")
        assertEquals("Você quis dizer *Sobrancelha*?\n\n1️⃣ Sim\n2️⃣ Ver todos os serviços\n0️⃣ Menu principal", question)
        assertNull(session().service)
        send("sim")
        assertEquals("brow", session().service)
        assertEquals("PROFESSIONAL", step())
        assertTrue(send("leo").startsWith("Você quis dizer *Leo Martins*?"))
        assertNull(session().professional)
        send("1")
        assertEquals("leo", session().professional)
    }

    @Test fun `no and unclear answers to the question never choose`() = runBlocking {
        for (answer in listOf("não", "Não!", "2", "simm", "acho que sim", "sim?", "pode ser")) {
            for (text in listOf("menu", "1", "sombrancelha")) send(text)
            val reply = send(answer)
            assertEquals(answer, "SERVICE", step())
            assertNull(answer, session().service)
            assertTrue("$answer: $reply", reply.contains("1️⃣ Corte —"))
            assertTrue("$answer: $reply", reply.contains("3️⃣ Sobrancelha"))
        }
    }

    @Test fun `seeing all professionals from a search does not go back to the services`() = runBlocking {
        for (text in listOf("oi", "1", "1", "leo")) send(text)
        val all = send("2")
        assertEquals("PROFESSIONAL", step())
        assertTrue(all, all.contains("1️⃣ Leo Martins\n2️⃣ Rafael\n3️⃣ Qualquer disponível"))
        assertEquals("cut", session().service)
        send("2")
        assertEquals("rafa", session().professional)
    }

    @Test fun `a question about the price asks before choosing`() = runBlocking {
        for (text in listOf("oi", "1")) send(text)
        assertTrue(send("quanto custa a sobrancelha").startsWith("Você quis dizer *Sobrancelha*?"))
        assertNull(session().service)
    }

    @Test fun `a service name in the professional list is not taken for a nickname`() = runBlocking {
        db.dao().saveProfessional(ProfessionalEntity("cora", "Corália"))
        for (text in listOf("oi", "1", "sobrancelha")) send(text)
        assertTrue(send("cora").startsWith("Você quis dizer *Corália*?"))
        db.dao().saveProfessional(ProfessionalEntity("barb", "Bárbara"))
        for (text in listOf("menu", "1", "sobrancelha")) send(text)
        assertTrue(send("barba").startsWith("Não encontrei esse profissional."))
    }

    @Test fun `nothing similar says so and shows the list and counts as not understood`() = runBlocking {
        for (text in listOf("oi", "1")) send(text)
        val none = result("massagem")
        assertTrue(none.unrecognizedInput)
        assertTrue(none.reply!!, none.reply!!.startsWith("Não encontrei esse serviço.\n\nEscolha um serviço pelo *número* ou escreva o nome:\n\n1️⃣ Corte"))
        send("1")
        assertTrue(send("astrogildo").startsWith("Não encontrei esse profissional."))
    }

    @Test fun `a searched service that changed is not chosen in silence`() = runBlocking {
        for (text in listOf("oi", "1", "sombrancelha")) send(text)
        db.dao().saveService(ServiceEntity("brow", "Sobrancelha", 15, 9900))
        val reply = send("sim")
        assertNull(session().service)
        assertTrue(reply, reply.contains("R$ 99"))
    }

    @Test fun `the literal name of a service whose price changed is not chosen in silence`() = runBlocking {
        for (text in listOf("oi", "1")) send(text)
        db.dao().saveService(ServiceEntity("brow", "Sobrancelha", 15, 9900))
        val reply = send("sobrancelha")
        assertNull(session().service)
        assertTrue(reply, reply.contains("R$ 99"))
    }

    @Test fun `many results are paged and keep the search`() = runBlocking {
        for (i in 10..29) db.dao().saveService(ServiceEntity("s$i", "Luzes $i", 30, 1000))
        for (text in listOf("oi", "1")) send(text)
        val first = send("luzes")
        assertTrue(first, first.contains("9️⃣ Ver mais"))
        val second = send("9")
        assertFalse(second, second.contains("Corte"))
        val shown = requireNotNull(MenuSnapshot.read(db.menus().get("chat")))
        assertEquals(1, shown.page)
        send("1")
        assertEquals(shown.items.first().id, session().service)
    }

    @Test fun `cancel and reschedule words open the bookings and cancel nothing`() = runBlocking {
        val start = now + 24 * 60 * 60_000L
        db.dao().insertAppointment(AppointmentEntity("mine", "client", "leo", "cut", start, start + 30 * 60_000L, "CONFIRMED"))
        for (path in listOf(listOf("menu", "1"), listOf("menu", "1", "1"))) {
            for (word in listOf("cancelar", "quero remarcar")) {
                for (text in path) send(text)
                assertTrue(word, send(word).contains("1️⃣ Corte com Leo Martins"))
                assertEquals("APPOINTMENTS", db.menus().get("chat")?.kind)
                assertEquals("CONFIRMED", db.dao().appointment("mine")?.status)
            }
        }
    }

    private suspend fun bookCut() {
        val start = now + 24 * 60 * 60_000L
        db.dao().insertAppointment(AppointmentEntity("mine", "client", "leo", "cut", start, start + 30 * 60_000L, "CONFIRMED"))
    }

    private suspend fun assertOpensMyBookings(text: String, reply: String?) {
        assertTrue("$text: $reply", reply.orEmpty().contains("1️⃣ Corte com Leo Martins"))
        assertEquals(text, "APPOINTMENTS", db.menus().get("chat")?.kind)
        assertEquals("nada muda só por pedir", listOf("mine"), bookings().filter { it.status == "CONFIRMED" }.map { it.id })
    }

    @Test fun `asking to change the time of my cut opens my bookings and never books another`() = runBlocking {
        bookCut()
        val asks = listOf("quero mudar o horário do meu corte", "trocar meu corte pra sexta", "quero mudar meu horário", "passar meu corte pra amanhã", "quero adiar meu corte")
        for (path in listOf(listOf("menu"), listOf("menu", "1"), listOf("menu", "1", "1"))) for (ask in asks) {
            for (text in path) send(text)
            assertOpensMyBookings("$path $ask", send(ask))
        }
        send("1")
        assertEquals("ACTION", db.menus().get("chat")?.kind)
        send("1")
        assertEquals("DATE", step())
        assertEquals("mine", session().targetAppointmentId)
        assertEquals(1, bookings().size)
    }

    @Test fun `asking to change the time works as the first message and after a long silence`() = runBlocking {
        bookCut()
        assertOpensMyBookings("primeira", send("quero mudar o horário do meu corte"))
    }

    @Test fun `saying why he cannot come still opens my bookings`() = runBlocking {
        bookCut()
        assertOpensMyBookings("primeira", send("não vou poder ir preciso remarcar"))
        for (path in listOf(listOf("menu"), listOf("menu", "1"), listOf("menu", "1", "1"))) {
            for (ask in listOf("não vou poder ir preciso remarcar", "preciso remarcar porque não vou poder ir")) {
                for (text in path) send(text)
                assertOpensMyBookings("$path $ask", send(ask))
            }
        }
    }

    @Test fun `asking to cancel opens my bookings as the first message`() = runBlocking {
        bookCut()
        assertOpensMyBookings("primeira", send("quero cancelar meu horário"))
    }

    @Test fun `saying why he cannot come opens my bookings to cancel and still needs every confirmation`() = runBlocking {
        bookCut()
        val ask = "não vou poder ir, quero cancelar"
        assertOpensMyBookings("primeira", send(ask))
        for (path in listOf(listOf("menu"), listOf("menu", "1"), listOf("menu", "1", "1"))) {
            for (text in path) send(text)
            assertOpensMyBookings("$path", send(ask))
        }
        assertEquals("CONFIRMED", db.dao().appointment("mine")?.status)
        for ((text, status) in listOf("1" to "CONFIRMED", "2" to "CONFIRMED", "1" to "CANCELLED")) {
            send(text)
            assertEquals(text, status, db.dao().appointment("mine")?.status)
        }
    }

    @Test fun `asking to cancel opens my bookings after a long silence and cancels nothing`() = runBlocking {
        send("oi")
        bookCut()
        val later = now + 60 * 60_000L
        val robot = PersistentConversationCoordinator(db)
        suspend fun inBurst(id: String, text: String) = robot.process(id, "chat", "client", text, later, preservePendingPrompt = true)
        assertOpensMyBookings("depois do silêncio", inBurst("later-1", "preciso desmarcar").reply)
        inBurst("later-2", "1")
        assertEquals("o 1 não viu a lista", "APPOINTMENTS", db.menus().get("chat")?.kind)
        assertEquals("CONFIRMED", db.dao().appointment("mine")?.status)
    }

    @Test fun `asking to cancel works right after booking and still needs every confirmation`() = runBlocking {
        toReview()
        send("1")
        assertEquals("COMPLETE", step())
        val reply = send("cancelar")
        assertTrue(reply, reply.contains("1️⃣ Sobrancelha com Rafael"))
        assertEquals("APPOINTMENTS", db.menus().get("chat")?.kind)
        assertEquals("CONFIRMED", bookings().single().status)
        for ((text, status) in listOf("1" to "CONFIRMED", "2" to "CONFIRMED", "1" to "CANCELLED")) {
            send(text)
            assertEquals(text, status, bookings().single().status)
        }
    }

    @Test fun `asking to cancel as the first message without bookings, or refusing to, still shows the menu`() = runBlocking {
        send("quero cancelar meu horário")
        assertEquals("MAIN", db.menus().get("chat")?.kind)
        toReview()
        send("1")
        assertEquals("COMPLETE", step())
        send("não quero cancelar")
        assertFalse(db.menus().get("chat")?.kind == "APPOINTMENTS")
    }

    @Test fun `asking to change the time works after a long silence and a number in the same burst picks nothing`() = runBlocking {
        send("oi")
        bookCut()
        val later = now + 60 * 60_000L
        // Uma instância só, como no lote de verdade: é ela que sabe quais respostas ainda não saíram.
        val robot = PersistentConversationCoordinator(db)
        suspend fun inBurst(id: String, text: String) = robot.process(id, "chat", "client", text, later, preservePendingPrompt = true)
        assertOpensMyBookings("depois do silêncio", inBurst("later-1", "quero mudar o horário do meu corte").reply)
        inBurst("later-2", "1")
        assertEquals("o 1 não viu a lista", "APPOINTMENTS", db.menus().get("chat")?.kind)
    }

    @Test fun `asking to change the time works right after booking`() = runBlocking {
        toReview()
        send("1")
        assertEquals("COMPLETE", step())
        val reply = send("quero mudar o horário da minha sobrancelha")
        assertTrue(reply, reply.contains("1️⃣ Sobrancelha com Rafael"))
        assertEquals("APPOINTMENTS", db.menus().get("chat")?.kind)
        assertEquals(1, bookings().size)
    }

    @Test fun `without bookings the same words never leave the search or a booking in progress`() = runBlocking {
        for (text in listOf("menu", "1")) send(text)
        send("quero mudar o horário do meu corte")
        assertEquals("SERVICES", db.menus().get("chat")?.kind)
        for (text in listOf("menu", "1", "1")) send(text)
        for (text in listOf("quero trocar meu corte", "quero mudar meu horário", "muda pra 2")) {
            send(text)
            assertEquals(text, "PROFESSIONAL", step())
            assertEquals(text, "cut", session().service)
        }
        send("menu")
        db.dao().saveService(ServiceEntity("groom", "Dia do noivo", 60, 9000))
        for (text in listOf("quero mudar meu cabelo", "quero mudar pro dia do noivo")) {
            send("menu")
            val reply = send(text)
            assertFalse(reply, reply.contains("próximos horários"))
        }
    }

    @Test fun `without bookings the first message still gets the greeting and the menu`() = runBlocking {
        val menu = send("oi")
        send("menu")
        db.dao().deleteConversation("chat")
        assertEquals(menu, send("quero mudar o horário do meu corte"))
        assertEquals("MAIN", db.menus().get("chat")?.kind)
        assertTrue(send("quero mudar o horário do meu corte").contains("Você ainda não tem próximos horários marcados."))
        assertEquals("MAIN", db.menus().get("chat")?.kind)
    }

    @Test fun `changing the cut for a beard keeps searching services`() = runBlocking {
        bookCut()
        send("oi")
        val reply = send("quero trocar o corte por barba")
        assertTrue(reply, reply.contains("Corte + Barba"))
        assertEquals("SERVICES", db.menus().get("chat")?.kind)
    }

    @Test fun `a clear yes confirms the new booking`() = runBlocking {
        for (word in listOf("ok", "👍")) {
            toReview()
            assertEquals("REVIEW", step())
            send(word)
            assertEquals(word, "COMPLETE", step())
            send("menu")
        }
        assertEquals(2, bookings().size)
    }

    @Test fun `anything less than a clear yes never confirms the booking`() = runBlocking {
        toReview()
        for (word in listOf("simm", "pode ser", "acho que sim", "ok, mas mais tarde", "sim, só muda o horário", "não confirma", "sim?", "sobrancelha")) {
            val reply = send(word)
            assertEquals(word, "REVIEW", step())
            assertTrue("$word: $reply", reply.contains("1️⃣ *Confirmar*"))
        }
        assertTrue(bookings().isEmpty())
    }

    @Test fun `yes never cancels nor reschedules`() = runBlocking {
        val start = now + 24 * 60 * 60_000L
        val mine = AppointmentEntity("mine", "client", "leo", "cut", start, start + 30 * 60_000L, "CONFIRMED")
        db.dao().insertAppointment(mine)
        for (path in listOf(listOf("menu", "2", "1", "2"), listOf("menu", "2", "1", "1", "3", "1"))) {
            for (text in path) send(text)
            assertEquals("REVIEW", step())
            for (word in listOf("ok", "sim", "confirmar", "pode confirmar", "👍")) {
                send(word)
                assertEquals("$path $word", "REVIEW", step())
                assertEquals("$path $word", mine, db.dao().appointment("mine"))
            }
        }
    }

    @Test fun `day time and booking card never accept names nor yes`() = runBlocking {
        for (text in listOf("oi", "1", "sobrancelha", "rafael")) send(text)
        for (word in listOf("amanha", "hoje", "ok", "rafael")) { send(word); assertEquals(word, "DATE", step()) }
        send("2")
        for (word in listOf("9h", "09:00", "ok", "corte")) { send(word); assertEquals(word, "TIME", step()) }
        for (text in listOf("1", "1", "menu", "2", "1")) send(text)
        for (word in listOf("cancela", "ok", "corte")) { send(word); assertEquals(word, "ACTION", db.menus().get("chat")?.kind) }
        assertEquals("CONFIRMED", bookings().single().status)
    }

    @Test fun `the shortcut to book respects the limit of two bookings`() = runBlocking {
        db.dao().saveClient(ClientEntity("client", "Maria", "", source = "whatsapp"))
        for (text in listOf("oi", "2")) send(text)
        assertEquals("NO_APPOINTMENTS", db.menus().get("chat")?.kind)
        for (day in 1L..2L) {
            val start = now + day * 24 * 60 * 60_000L
            db.dao().insertAppointment(AppointmentEntity("b$day", "client", "leo", "cut", start, start + 30 * 60_000L, "CONFIRMED"))
        }
        val reply = send("1")
        assertTrue(reply, reply.contains("2 horários"))
        assertFalse(reply, reply.contains("Sobrancelha"))
        assertEquals(2, bookings().size)
    }
}
