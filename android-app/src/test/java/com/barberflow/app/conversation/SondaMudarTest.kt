package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SondaMudarTest {
    @Test
    fun sonda() = runBlocking {
        val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
        val out = StringBuilder()
        var n = 0
        for (phrase in listOf("quero mudar o horário do meu corte", "quero trocar o horário do meu corte", "quero mudar meu horário", "trocar horário", "dá pra mudar pra mais tarde?", "quero remarcar meu corte")) {
            for (first in listOf(true, false)) {
                val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
                db.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "America/Sao_Paulo"))
                db.dao().saveService(ServiceEntity("cut", "Corte", 30, 3500))
                db.dao().saveService(ServiceEntity("beard", "Barba", 30, 2500))
                db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
                db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 540, 1080))
                db.dao().saveClient(ClientEntity("client", "Maria", "", source = "whatsapp", nameConfirmed = true))
                BookingStore(db).reserve(AppointmentEntity("mine", "client", "barber", "cut", now + 3_600_000, now + 5_400_000, "CONFIRMED"))
                val c = PersistentConversationCoordinator(db)
                if (!first) c.process("p${n++}", "chat", "client", "oi", now)
                val r = c.process("p${n++}", "chat", "client", phrase, now)
                out.append("### ").append(if (first) "1a mensagem" else "depois do menu").append(" | ").append(phrase).append(" | ").append(db.menus().get("chat")?.kind).append("\n").append(r.reply).append("\n")
                db.close()
            }
        }
        println("SONDA\n$out")
    }
}
