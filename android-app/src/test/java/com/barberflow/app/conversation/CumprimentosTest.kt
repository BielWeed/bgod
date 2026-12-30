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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Pedido do dono (30/12/2026): "opa" e "e aí" não são busca. O robô cumprimenta e repete a pergunta do passo, sem decidir nada. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CumprimentosTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0
    private val greetings = listOf("opa", "e aí", "oie", "bom dia", "tudo bem?", "Opa, tudo bem?", "valeu", "obrigado", "tá aí?")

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

    private suspend fun result(text: String) = PersistentConversationCoordinator(db).process("c-${event++}", "chat", "client", text, now)
    private suspend fun send(text: String): String = requireNotNull(result(text).reply) { "sem resposta para \"$text\"" }
    private suspend fun session() = requireNotNull(db.dao().conversation("chat"))
    private suspend fun menu() = MenuSnapshot.read(db.menus().get("chat"))
    private suspend fun bookings() = db.dao().appointments().first()

    /** Leva até o passo, manda cada cumprimento e confere a resposta, o passo, a lista e a agenda. */
    private suspend fun greetAt(path: List<String>, question: String) {
        path.forEach { send(it) }
        val before = session()
        val shown = menu()
        val agenda = bookings()
        for (text in greetings) {
            val result = result(text)
            val reply = requireNotNull(result.reply)
            assertTrue("$text: $reply", reply.startsWith(requireNotNull(smallTalkReply(text))))
            assertTrue("$text: $reply", reply.contains(question))
            for (wrong in listOf("Não encontrei", "Não consegui", "não entendi")) assertFalse("$text: $reply", reply.contains(wrong))
            assertTrue("$text continua contando contra robô", result.unrecognizedInput)
            val after = session()
            assertEquals(text, listOf(before.step, before.service, before.professional, before.date, before.time), listOf(after.step, after.service, after.professional, after.date, after.time))
            assertEquals(text, shown?.items, menu()?.items)
            assertEquals(text, agenda, bookings())
        }
    }

    @Test fun `main menu`() = runBlocking { greetAt(listOf("oi"), "Como podemos ajudar?\n\n1️⃣ *Agendar horário*") }
    @Test fun `services`() = runBlocking {
        greetAt(listOf("oi", "1"), "Escolha um serviço")
        send("1")
        assertEquals("o número da lista continua valendo", "PROFESSIONAL", session().step)
    }
    @Test fun `did you mean`() = runBlocking {
        greetAt(listOf("oi", "1", "sombrancelha"), "Você quis dizer *Sobrancelha*?")
        send("sim")
        assertEquals("brow", session().service)
    }
    @Test fun `barbers`() = runBlocking { greetAt(listOf("oi", "1", "1"), "Escolha um profissional") }
    @Test fun `days`() = runBlocking { greetAt(listOf("oi", "1", "1", "1"), "Qual dia fica melhor") }
    @Test fun `times`() = runBlocking { greetAt(listOf("oi", "1", "1", "1", "2"), "Escolha o melhor horário") }
    @Test fun `summary`() = runBlocking {
        greetAt(listOf("oi", "1", "1", "1", "2", "1"), "1️⃣ *Confirmar*")
        for (text in listOf("tudo certo", "opa, beleza", "valeu 👍")) {
            assertTrue(send(text).contains("1️⃣ *Confirmar*"))
            assertTrue("$text não confirma", bookings().isEmpty())
        }
        assertTrue(send("tudo certo").startsWith("1️⃣ *Confirmar*"))
        send("1")
        assertEquals("o 1 continua confirmando", 1, bookings().size)
    }
    @Test fun `appointments card and cancel summary`() = runBlocking {
        greetAt(listOf("oi", "1", "1", "1", "2", "1", "1", "menu", "2"), "Escolha um *número* da lista:")
        greetAt(listOf("1"), "para reagendar")
        greetAt(listOf("2"), "*Confirmar cancelamento*")
        assertEquals("CONFIRMED", bookings().single().status)
    }

    @Test fun `greeting is not a client name`() = runBlocking {
        db.dao().saveClient(ClientEntity("client", "Contato", "", nameConfirmed = false))
        send("oi")
        for (text in greetings) {
            val reply = send(text)
            assertTrue(reply, reply.startsWith(requireNotNull(smallTalkReply(text))) && reply.endsWith("qual é o seu *nome*?"))
            assertEquals("ASK_NAME", session().step)
        }
        assertTrue(send("Carlos").contains("Carlos"))
    }

    @Test fun `greeting with a request goes to the service and still asks`() = runBlocking {
        send("oi")
        val fromMenu = send("Opa, quero cortar o cabelo")
        assertTrue(fromMenu, fromMenu.startsWith("Encontrei estes serviços:") && fromMenu.contains("Corte + Barba"))
        assertNull(session().service)
        val one = send("bom dia, sobrancelha")
        assertTrue(one, one.startsWith("Você quis dizer *Sobrancelha*?"))
        assertNull(session().service)
        send("menu")
        assertTrue(send("sobrancelha").startsWith("Você quis dizer *Sobrancelha*?"))
        send("1")
        assertEquals("brow", session().service)
    }

    @Test fun `on the main menu cancel wins and refusal or unknown words search nothing`() = runBlocking {
        for (text in listOf("oi", "1", "1", "1", "2", "1", "1", "menu")) send(text)
        val cancel = send("quero cancelar meu corte")
        assertEquals(cancel, "APPOINTMENTS", menu()?.kind)
        assertEquals("CONFIRMED", bookings().single().status)
        send("menu")
        for (text in listOf("não quero cortar o cabelo", "massagem", "ok", "sim")) {
            val reply = send(text)
            assertTrue("$text: $reply", reply.startsWith("*Não consegui entender sua escolha.*"))
            assertEquals("MAIN", menu()?.kind)
        }
    }

    @Test fun `a service or barber with a similar name wins`() = runBlocking {
        db.dao().saveService(ServiceEntity("opa", "Opa", 30, 4000))
        db.dao().saveProfessional(ProfessionalEntity("salve", "Salve"))
        for (day in 1..7) db.dao().saveWorkingHours(WorkingHoursEntity("salve-$day", "salve", day, 540, 1080))
        send("oi")
        assertTrue(send("opa").startsWith("Você quis dizer *Opa*?"))
        send("0")
        send("1")
        send("opa")
        assertEquals("opa", session().service)
        send("salve")
        assertEquals("salve", session().professional)
    }
}
