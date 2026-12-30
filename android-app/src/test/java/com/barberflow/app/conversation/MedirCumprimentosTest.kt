package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** So mede: nao vai para o aplicativo nem para o ramo da versao. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MedirCumprimentosTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val base = LocalDate.of(2026, 9, 15).atTime(10, 7).atZone(zone).toInstant().toEpochMilli()

    private val pontos = listOf(
        "PRIMEIRA MENSAGEM" to emptyList(),
        "PERGUNTA DO NOME" to listOf("oi"),
        "MENU PRINCIPAL" to listOf("oi", "Carlos"),
        "LISTA DE SERVICOS" to listOf("oi", "Carlos", "1"),
        "VOCE QUIS DIZER" to listOf("oi", "Carlos", "1", "sombrancelha"),
        "LISTA DE BARBEIROS" to listOf("oi", "Carlos", "1", "1"),
        "DIAS" to listOf("oi", "Carlos", "1", "1", "1"),
        "HORARIOS" to listOf("oi", "Carlos", "1", "1", "1", "2"),
        "RESUMO" to listOf("oi", "Carlos", "1", "1", "1", "2", "3"),
        "DEPOIS DE MARCAR" to listOf("oi", "Carlos", "1", "1", "1", "2", "3", "1"),
        "MEUS AGENDAMENTOS" to listOf("oi", "Carlos", "1", "1", "1", "2", "3", "1", "menu", "2"),
        "CARTAO DO AGENDAMENTO" to listOf("oi", "Carlos", "1", "1", "1", "2", "3", "1", "menu", "2", "1"),
        "RESUMO DO CANCELAMENTO" to listOf("oi", "Carlos", "1", "1", "1", "2", "3", "1", "menu", "2", "1", "2"),
    )
    private val frases = listOf(
        listOf("opa"), listOf("e aí"), listOf("oie"), listOf("bom dia"), listOf("tudo bem?"), listOf("Opa, tudo bem?"), listOf("valeu"),
        listOf("obrigado"), listOf("tá aí?"), listOf("👍"), listOf("Opa, quero cortar o cabelo"), listOf("bom dia, quero marcar com o Rafael"),
        listOf("massagem"), listOf("opa", "e aí", "tudo bem?", "1"), listOf("bom dia", "bom dia", "bom dia", "bom dia", "bom dia", "bom dia", "bom dia"),
    )

    @Test
    fun `mede os cumprimentos em cada ponto`() = runBlocking {
        val out = StringBuilder()
        var caso = 0
        for ((ponto, preparo) in pontos) {
            out.append("\n\n######## ").append(ponto).append("\n")
            for (frase in frases) {
                caso++
                val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
                try {
                    val dao = db.dao()
                    dao.saveSettings(BotSettingsEntity(paused = false, timezone = zone.id))
                    dao.saveService(ServiceEntity("s1", "Corte", 30, 4000L))
                    dao.saveService(ServiceEntity("s2", "Barba", 20, 3000L))
                    dao.saveService(ServiceEntity("s3", "Corte + Barba", 50, 6000L))
                    dao.saveService(ServiceEntity("s4", "Sobrancelha", 15, 1500L))
                    for (p in 1..2) {
                        dao.saveProfessional(ProfessionalEntity("p$p", if (p == 1) "Leo" else "Rafael"))
                        for (d in 1..7) dao.saveWorkingHours(WorkingHoursEntity("w$p-$d", "p$p", d, 540, 1140))
                    }
                    val fake = FakeMessagingAdapter()
                    val chat = "wa:" + "%064x".format(caso)
                    var clock = base
                    val falas = preparo + frase
                    for ((n, fala) in falas.withIndex()) {
                        clock += 20_000L
                        val antes = fake.sent.size
                        OperationalMessageProcessor(db = db, adapter = fake, enabled = { true }, now = { clock }).process(
                            OperationalBatch(
                                identityHash = chat,
                                identitySource = OperationalIdentitySource.SHORTCUT,
                                displayLabel = "Contato Novo",
                                events = listOf(OperationalEvent("m-$caso-$n", fala, clock, own = false)),
                            ),
                        )
                        if (n < preparo.size) continue
                        val sessao = dao.conversation(chat)
                        val estados = dao.appointments().first().joinToString(",") { it.status }
                        val novas = fake.sent.drop(antes).joinToString(" ¶¶ ") { it.second.replace("\n", " | ") }
                        out.append("[").append(fala).append("] passo=").append(sessao?.step).append(" agenda=").append(estados)
                            .append(" => ").append(novas.ifEmpty { "(CALADO)" }.take(330)).append("\n")
                    }
                    if (frase.size > 1) out.append("--\n")
                } finally {
                    db.close()
                }
            }
        }
        File("build/conversas-estilos").apply { mkdirs() }.resolve("CUMPRIMENTOS.txt").writeText(out.toString())
    }
}
