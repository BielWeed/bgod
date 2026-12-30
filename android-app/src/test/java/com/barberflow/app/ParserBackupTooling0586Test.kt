package com.barberflow.app

import android.app.Notification
import android.app.Person
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.Step
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BookingStore
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.NotificationParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ParserBackupTooling0586Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private fun person(name: String? = null, key: String? = null, uri: String? = null): Person =
        Person.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun messagingNotification(
        user: Person,
        messages: List<Notification.MessagingStyle.Message>,
        shortcutId: String? = "chat-0586",
    ): Notification {
        val style = Notification.MessagingStyle(user).setGroupConversation(false)
        messages.forEach { style.addMessage(it) }
        return Notification.Builder(RuntimeEnvironment.getApplication(), "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcutId)
            .setStyle(style)
            .build()
    }

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    private suspend fun seedCoordinatorBase(db: AppDatabase) {
        db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "America/Sao_Paulo"))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 3500))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        // Segundo barbeiro, sem expediente: com um so o robo nao pergunta com quem agendar.
        db.dao().saveProfessional(ProfessionalEntity("barber2", "Pedro"))
        db.dao().saveClient(ClientEntity("client", "Maria", "", source = null, nameConfirmed = true))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
    }

    private suspend fun seedBackup(db: AppDatabase) {
        db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "America/Sao_Paulo"))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 3500))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        // Segundo barbeiro, sem expediente: com um so o robo nao pergunta com quem agendar.
        db.dao().saveProfessional(ProfessionalEntity("barber2", "Pedro"))
        db.dao().saveClient(ClientEntity("client", "Maria", ""))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
        db.dao().saveTimeBlock(TimeBlockEntity("block", "barber", 10_000L, 20_000L, "Almoço"))
        db.dao().insertAppointment(AppointmentEntity("booking", "client", "barber", "cut", 1_000L, 1_801_000L, "CONFIRMED"))
    }

    private suspend fun assertBackupRejectedPreservingData(db: AppDatabase, payload: String) {
        val before = JSONObject(LocalDataTransfer(db).exportJson()).apply { remove("exportedAt") }
        val failed = runCatching { LocalDataTransfer(db).restoreJson(payload) }.exceptionOrNull()
        assertNotNull("Backup inválido deveria ter sido recusado", failed)
        val after = JSONObject(LocalDataTransfer(db).exportJson()).apply { remove("exportedAt") }
        assertEquals(before.toString(), after.toString())
    }

    // ---------- 1. NotificationParser fail-closed ----------

    @Test
    fun `legacy notification parser rejects batch when earlier message has null person`() {
        val self = person(name = "Barbearia", key = "self-key")
        val client = person(name = "Carlos", key = "client-key")
        val notif = messagingNotification(
            user = self,
            messages = listOf(
                Notification.MessagingStyle.Message("Aviso sem remetente", 1_000L, null as Person?),
                Notification.MessagingStyle.Message("Quero agendar", 2_000L, client),
            ),
        )
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k-null-earlier", notif, 3_000L))
    }

    @Test
    fun `legacy notification parser accepts homonymous client when self only has uri and sender only has key`() {
        val self = person(name = "Barbearia Central", uri = "tel:+5511888888888")
        val sender = person(name = "Barbearia Central", key = "client-key")
        val notif = messagingNotification(
            user = self,
            messages = listOf(
                Notification.MessagingStyle.Message("Quero cortar", 1_000L, sender),
            ),
        )
        assertNotNull(NotificationParser.parse("com.whatsapp.w4b", "k-uri-vs-key", notif, 2_000L))
    }

    @Test
    fun `legacy notification parser rejects anonymous homonym with blank or oversized identity`() {
        val self = person(name = "Barbearia Central")
        val blankKeyHomonym = person(name = "Barbearia Central", key = "   ")
        val oversizedKeyHomonym = person(name = "Barbearia Central", key = "k".repeat(1025))
        val oversizedNameUriHomonym = person(name = "Barbearia Central", uri = "name:" + "a".repeat(1024))

        for (candidate in listOf(blankKeyHomonym, oversizedKeyHomonym, oversizedNameUriHomonym)) {
            val notif = messagingNotification(
                user = self,
                messages = listOf(Notification.MessagingStyle.Message("Oi", 1_000L, candidate)),
            )
            assertNull(NotificationParser.parse("com.whatsapp.w4b", "k-homonym", notif, 2_000L))
        }

        // Controle: remetente anônimo com nome diferente de self continua aceito.
        val distinctSender = person(name = "Carlos")
        val validNotif = messagingNotification(
            user = self,
            messages = listOf(Notification.MessagingStyle.Message("Oi", 1_000L, distinctSender)),
        )
        assertNotNull(NotificationParser.parse("com.whatsapp.w4b", "k-distinct", validNotif, 2_000L))
    }

    // ---------- 2. PersistentConversationCoordinator Step.REVIEW com fuso indisponível ----------

    @Test
    fun `confirm booking preserves review step when business timezone is unavailable`() = withDatabase { db ->
        seedCoordinatorBase(db)
        val coordinator = PersistentConversationCoordinator(db)
        coordinator.process("ev-1", "chat-tz", "client", "oi", now)
        coordinator.process("ev-2", "chat-tz", "client", "1", now) // agendar
        coordinator.process("ev-3", "chat-tz", "client", "1", now) // corte
        coordinator.process("ev-4", "chat-tz", "client", "1", now) // profissional
        coordinator.process("ev-5", "chat-tz", "client", "1", now) // hoje
        val review = coordinator.process("ev-6", "chat-tz", "client", "1", now) // horário
        assertEquals(Step.REVIEW, review.session.step)

        db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "Not/AZone"))
        val confirmed = coordinator.process("ev-7", "chat-tz", "client", "1", now)

        assertEquals(Step.REVIEW, confirmed.session.step)
        assertTrue(confirmed.reply.orEmpty().contains("Não consegui consultar os horários agora."))
        assertFalse(confirmed.reply.orEmpty().contains("já passou", ignoreCase = true))
        assertTrue(db.dao().appointments().first().isEmpty())
    }

    @Test
    fun `confirm reschedule preserves review step and original booking when timezone is unavailable`() = withDatabase { db ->
        seedCoordinatorBase(db)
        val originalStart = now + 60 * minute
        assertTrue(
            BookingStore(db).reserve(
                AppointmentEntity("orig", "client", "barber", "cut", originalStart, originalStart + 30 * minute, "CONFIRMED"),
            ),
        )
        val coordinator = PersistentConversationCoordinator(db)
        coordinator.process("rs-1", "chat-rs", "client", "agendamentos", now)
        coordinator.process("rs-2", "chat-rs", "client", "1", now)
        coordinator.process("rs-3", "chat-rs", "client", "1", now) // reagendar
        coordinator.process("rs-4", "chat-rs", "client", "1", now) // hoje
        val review = coordinator.process("rs-5", "chat-rs", "client", "1", now) // novo horário
        assertEquals(Step.REVIEW, review.session.step)

        db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "Not/AZone"))
        val confirmed = coordinator.process("rs-6", "chat-rs", "client", "1", now)

        assertEquals(Step.REVIEW, confirmed.session.step)
        assertTrue(confirmed.reply.orEmpty().contains("Não consegui consultar os horários agora."))
        assertFalse(confirmed.reply.orEmpty().contains("já passou", ignoreCase = true))
        assertEquals(originalStart, db.dao().appointment("orig")!!.startsAtEpochMs)
    }

    @Test
    fun `undelivered review prompt preserves review step when timezone is unavailable`() = withDatabase { db ->
        seedCoordinatorBase(db)
        val coordinator = PersistentConversationCoordinator(db, operational = true)
        coordinator.process("ud-1", "chat-ud", "client", "oi", now)
        coordinator.process("ud-2", "chat-ud", "client", "1", now)
        coordinator.process("ud-3", "chat-ud", "client", "1", now)
        coordinator.process("ud-4", "chat-ud", "client", "1", now)
        coordinator.process("ud-5", "chat-ud", "client", "1", now)
        val review = coordinator.process("ud-6", "chat-ud", "client", "1", now)
        assertEquals(Step.REVIEW, review.session.step)

        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = 'FAILED' WHERE conversationId = 'chat-ud'")
        db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "Not/AZone"))

        val next = coordinator.process(
            "ud-7",
            "chat-ud",
            "client",
            "oi",
            now,
            preservePendingPrompt = true,
        )
        assertEquals(Step.REVIEW, next.session.step)
        assertTrue(next.reply.orEmpty().contains("Não consegui consultar os horários agora."))
    }

    // ---------- 3. LocalDataTransfer intervalos de time_blocks e appointments ----------

    @Test
    fun `backup rejects empty inverted and negative intervals for time blocks and appointments`() = withDatabase { db ->
        seedBackup(db)
        val original = LocalDataTransfer(db).exportJson()

        val timeBlockMutations = listOf(
            Pair(10_000L, 10_000L), // vazio (end == start)
            Pair(10_000L, 9_999L),  // invertido (end < start)
            Pair(-1L, 10_000L),     // negativo
        )
        for ((start, end) in timeBlockMutations) {
            val mutated = JSONObject(original)
            val block = mutated.getJSONObject("tables").getJSONArray("time_blocks").getJSONObject(0)
            block.put("startsAtEpochMs", start)
            block.put("endsAtEpochMs", end)
            assertBackupRejectedPreservingData(db, mutated.toString())
        }

        val negativeAppointment = JSONObject(original)
        val appt = negativeAppointment.getJSONObject("tables").getJSONArray("appointments").getJSONObject(0)
        appt.put("startsAtEpochMs", -1L)
        appt.put("endsAtEpochMs", 1_000L)
        assertBackupRejectedPreservingData(db, negativeAppointment.toString())
    }

    @Test
    fun `backup accepts zero start lower boundary when end is strictly larger`() = withDatabase { db ->
        seedBackup(db)
        val json = JSONObject(LocalDataTransfer(db).exportJson())
        json.getJSONObject("tables").getJSONArray("time_blocks").getJSONObject(0)
            .put("startsAtEpochMs", 0L)
            .put("endsAtEpochMs", 1L)
        json.getJSONObject("tables").getJSONArray("appointments").getJSONObject(0)
            .put("startsAtEpochMs", 0L)
            .put("endsAtEpochMs", 1L)

        LocalDataTransfer(db).restoreJson(json.toString())

        val block = db.dao().timeBlocks().first().single()
        assertEquals(0L, block.startsAtEpochMs)
        assertEquals(1L, block.endsAtEpochMs)
        val appt = db.dao().appointments().first().single()
        assertEquals(0L, appt.startsAtEpochMs)
        assertEquals(1L, appt.endsAtEpochMs)
    }
}
