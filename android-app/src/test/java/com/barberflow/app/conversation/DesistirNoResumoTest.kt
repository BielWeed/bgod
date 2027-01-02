package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BookingStore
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

/** Nos resumos, quem quer desistir não pode ver só "1 Confirmar": o robô diz que nada foi feito, como sair e o que o 1 faz. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DesistirNoResumoTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0
    private val givingUp = listOf("desisto", "deixa pra lá", "Deixa para lá!", "não vou mais poder ir", "não vou poder", "nao vou conseguir ir", "não quero mais", "não")

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = false))
        dao.saveClient(ClientEntity("client", "Maria", ""))
        dao.saveService(ServiceEntity("cut", "Corte", 30, 4000))
        dao.saveProfessional(ProfessionalEntity("leo", "Leo Martins"))
        dao.saveProfessional(ProfessionalEntity("rafa", "Rafael"))
        for (day in 1..7) for (id in listOf("leo", "rafa")) dao.saveWorkingHours(WorkingHoursEntity("$id-$day", id, day, 540, 1080))
    }

    @After fun cleanup() { db.close() }

    private suspend fun result(text: String) = PersistentConversationCoordinator(db).process("c-${event++}", "chat", "client", text, now)
    private suspend fun send(text: String): String = requireNotNull(result(text).reply) { "sem resposta para \"$text\"" }
    private suspend fun session() = requireNotNull(db.dao().conversation("chat"))
    private suspend fun booking() = db.dao().appointments().first().single()

    private suspend fun openRescheduleSummary() {
        for (text in listOf("oi", "1", "1", "1", "2", "1", "1", "menu", "2", "1", "1", "3")) send(text)
        val summary = send("2")
        assertTrue(summary, summary.contains("*Novo horário:*") && summary.contains("1️⃣ *Confirmar*"))
        assertEquals("REVIEW", session().step)
    }

    @Test fun `cancel on the reschedule summary says nothing changed and shows how to cancel`() = runBlocking {
        openRescheduleSummary()
        val before = booking()
        for (text in listOf("cancelar", "Cancela", "quero cancelar meu corte", "não quero mais, pode cancelar", "desmarcar") + givingUp) {
            val result = result(text)
            val reply = requireNotNull(result.reply)
            assertTrue("$text: $reply", reply.startsWith("*Ainda não mudei o horário.*"))
            assertTrue("$text: $reply", reply.contains("Para deixar como estava, responda *0*.\n"))
            assertTrue("$text: $reply", reply.contains("Para cancelar o agendamento, responda *0* e, no menu principal, *2*."))
            assertTrue("$text: $reply", reply.contains("Para ficar com o novo horário:\n1️⃣ *Confirmar*\n2️⃣ *Corrigir*\n0️⃣ Menu principal"))
            assertFalse("$text: $reply", reply.contains("Não consegui"))
            assertTrue("$text continua contando contra robô", result.unrecognizedInput)
            assertEquals(text, "REVIEW", session().step)
            assertEquals(text, before, booking())
        }
    }

    private suspend fun openCancelSummary() {
        for (text in listOf("oi", "1", "1", "1", "2", "1", "1", "menu", "2", "1")) send(text)
        assertTrue(send("2").contains("1️⃣ *Confirmar cancelamento*"))
        assertEquals("REVIEW", session().step)
    }

    private suspend fun assertSaysItChanged(text: String, open: suspend () -> Unit) {
        open()
        assertTrue(BookingStore(db).cancel(booking().id))
        val result = result(text)
        val reply = requireNotNull(result.reply)
        assertTrue("$text: $reply", reply.contains("Esse agendamento mudou ou não está disponível."))
        assertFalse("$text: $reply", reply.contains("onfirmar"))
        assertTrue("$text conta contra robô", result.unrecognizedInput)
        assertEquals("CANCELLED", booking().status)
    }

    @Test fun `booking the owner already cancelled - giving up on the new time`() = runBlocking { assertSaysItChanged("cancelar") { openRescheduleSummary() } }

    @Test fun `booking the owner already cancelled - any text on the new time`() = runBlocking { assertSaysItChanged("surgiu um imprevisto") { openRescheduleSummary() } }

    @Test fun `booking the owner already cancelled - asking to cancel`() = runBlocking { assertSaysItChanged("cancelar") { openCancelSummary() } }

    @Test fun `booking the owner already cancelled - thanks on the cancel summary`() = runBlocking { assertSaysItChanged("valeu") { openCancelSummary() } }

    private suspend fun assertMovedByTheOwner(open: suspend () -> Unit) {
        open()
        db.openHelper.writableDatabase.execSQL("UPDATE appointments SET startsAtEpochMs=startsAtEpochMs+3600000, endsAtEpochMs=endsAtEpochMs+3600000")
        val moved = booking()
        val reply = send("surgiu um imprevisto")
        assertTrue(reply, reply.contains("Esse agendamento mudou ou não está disponível.\n\n1️⃣ *Agendar horário*"))
        for (text in listOf("azul", "verde")) assertTrue("$text conta contra robô", result(text).unrecognizedInput)
        val list = send("2")
        assertTrue(list, list.contains("Seus próximos horários"))
        assertEquals("nada mudou", moved, booking())
    }

    @Test fun `booking the owner moved - new time summary goes to the menu and keeps counting`() = runBlocking { assertMovedByTheOwner { openRescheduleSummary() } }

    @Test fun `booking the owner moved - cancel summary goes to the menu and keeps counting`() = runBlocking { assertMovedByTheOwner { openCancelSummary() } }

    /** Segue ao pé da letra o caminho que a resposta ensina: 0, 2, o horário, Cancelar, Confirmar. */
    @Test fun `the path in the reply really cancels the original time`() = runBlocking {
        openRescheduleSummary()
        val before = booking()
        send("cancelar")
        val main = send("0")
        assertTrue(main, main.contains("2️⃣ *Consultar ou alterar agendamento*"))
        val list = send("2")
        assertTrue(list, list.contains("Seus próximos horários"))
        val card = send("1")
        assertTrue(card, card.contains("2️⃣ *Cancelar*"))
        val question = send("2")
        assertTrue(question, question.contains("1️⃣ *Confirmar cancelamento*"))
        assertEquals("nada muda antes da confirmação", before, booking())
        send("1")
        assertEquals("CANCELLED", booking().status)
        assertEquals(before.startsAtEpochMs, booking().startsAtEpochMs)
    }

    @Test fun `one still confirms the new time after the notice`() = runBlocking {
        openRescheduleSummary()
        val before = booking()
        send("cancelar")
        send("1")
        assertEquals("CONFIRMED", booking().status)
        assertTrue(booking().startsAtEpochMs != before.startsAtEpochMs)
    }

    private val bookingChoices = "Para marcar este horário:\n1️⃣ *Confirmar*\n2️⃣ *Corrigir*\n0️⃣ Menu principal"
    private suspend fun openNewSummary() {
        for (text in listOf("oi", "1", "1", "1", "2", "1")) send(text)
        assertEquals("REVIEW", session().step)
    }

    @Test fun `giving up on a new booking says nothing was booked and how to leave`() = runBlocking {
        openNewSummary()
        for (text in listOf("cancelar", "quero cancelar", "não quero mais, pode cancelar") + givingUp) {
            val result = result(text)
            val reply = requireNotNull(result.reply)
            assertEquals(text, "*Ainda não marquei este horário.*\n\nPara desistir, responda *0*.\n\n$bookingChoices", reply)
            assertTrue("$text continua contando contra robô", result.unrecognizedInput)
            assertEquals(text, "REVIEW", session().step)
            assertTrue(text, db.dao().appointments().first().isEmpty())
        }
        val main = send("0")
        assertTrue(main, main.contains("1️⃣ *Agendar horário*"))
        assertTrue("sair não marca nada", db.dao().appointments().first().isEmpty())
    }

    @Test fun `one still books after the notice`() = runBlocking {
        openNewSummary()
        send("cancelar")
        send("1")
        assertEquals("CONFIRMED", booking().status)
    }

    @Test fun `with another time already booked the notice also shows how to cancel that one`() = runBlocking {
        for (text in listOf("oi", "1", "1", "1", "2", "1", "1", "menu", "1", "1", "1", "3", "1")) send(text)
        assertEquals("REVIEW", session().step)
        val before = booking()
        val reply = send("cancelar")
        assertTrue(reply, reply.contains("Para desistir, responda *0*.\nPara cancelar um horário que já estava marcado, responda *0* e, no menu principal, *2*.\n\n$bookingChoices"))
        assertEquals(before, booking())
        send("0")
        assertTrue(send("2").contains("Seus próximos horários"))
    }

    @Test fun `unknown words also learn that nothing was done yet`() = runBlocking {
        openNewSummary()
        val unknown = send("banana")
        assertTrue(unknown, unknown.startsWith("*Não consegui entender sua escolha.*") && unknown.contains("*Ainda não marquei este horário.*") && unknown.endsWith(bookingChoices))
        send("menu")
        openRescheduleSummary()
        val before = booking()
        for (text in listOf("remarcar", "sim", "banana")) {
            val reply = send(text)
            assertTrue("$text: $reply", reply.startsWith("*Não consegui entender sua escolha.*") && reply.contains("*Ainda não mudei o horário.*") && reply.contains("Para ficar com o novo horário:\n1️⃣"))
            assertEquals(text, before, booking())
        }
    }

    @Test fun `the cancel summary keeps its own question`() = runBlocking {
        for (text in listOf("oi", "1", "1", "1", "2", "1", "1", "menu", "2", "1", "2")) send(text)
        for (text in listOf("cancelar", "deixa pra lá", "banana")) {
            val reply = send(text)
            assertTrue(reply, reply.endsWith("1️⃣ *Confirmar cancelamento*\n2️⃣ *Voltar ao menu*") && !reply.contains("Ainda não"))
            assertEquals("CONFIRMED", booking().status)
        }
    }

    @Test fun `only giving up counts as giving up`() {
        for (text in listOf("sim", "1", "2", "0", "ok", "confirmar", "pode marcar", "banana", "opa", "valeu", "Leo", "corte e barba", "vou sim")) assertFalse(text, givesUp(text))
    }
}
