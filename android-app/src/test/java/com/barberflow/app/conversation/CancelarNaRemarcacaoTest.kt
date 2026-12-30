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

/** No resumo da remarcação, "cancelar" não pode receber só "1 Confirmar": quem responde 1 querendo cancelar muda o horário. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CancelarNaRemarcacaoTest {
    private lateinit var db: AppDatabase
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private var event = 0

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
        for (text in listOf("cancelar", "Cancela", "quero cancelar meu corte", "não quero mais, pode cancelar", "desmarcar", "desisto")) {
            val result = result(text)
            val reply = requireNotNull(result.reply)
            assertTrue("$text: $reply", reply.startsWith("*Ainda não mudei o horário.*"))
            assertTrue("$text: $reply", reply.contains("Para cancelar o agendamento, responda *0* e, no menu principal, *2*."))
            assertTrue("$text: $reply", reply.contains("Para ficar com o novo horário:\n1️⃣ *Confirmar*\n2️⃣ *Corrigir*\n0️⃣ Menu principal"))
            assertFalse("$text: $reply", reply.contains("Não consegui"))
            assertTrue("$text continua contando contra robô", result.unrecognizedInput)
            assertEquals(text, "REVIEW", session().step)
            assertEquals(text, before, booking())
        }
    }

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

    @Test fun `other summaries and other words keep their reply`() = runBlocking {
        for (text in listOf("oi", "1", "1", "1", "2", "1")) send(text)
        assertFalse(send("cancelar").contains("Ainda não mudei"))
        for (text in listOf("1", "menu", "2", "1", "2")) send(text)
        val cancelSummary = send("cancelar")
        assertTrue(cancelSummary, cancelSummary.contains("*Confirmar cancelamento*") && !cancelSummary.contains("Ainda não mudei"))
        for (text in listOf("menu", "2", "1", "1", "3", "2")) send(text)
        for (text in listOf("remarcar", "banana")) assertFalse(text, send(text).contains("Ainda não mudei"))
    }
}
