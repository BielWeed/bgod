package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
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
class MedirConversaTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val base = LocalDate.of(2026, 9, 15).atTime(10, 7).atZone(zone).toInstant().toEpochMilli()

    /** dias: dias da semana com expediente; fim: minuto final do expediente. "+N" no roteiro = passam N minutos. */
    private data class Roteiro(
        val nome: String,
        val profissionais: Int,
        val servicos: Int,
        val dias: List<Int>,
        val fim: Int,
        val falas: List<String>,
    )

    private val todos = (1..7).toList()
    private val roteiros = listOf(
        Roteiro("A. Marca escrevendo os nomes", 2, 4, todos, 1140, listOf("oi", "Carlos", "1", "cabelo", "2", "rafael", "2", "3", "sim")),
        Roteiro("B. Escreve errado e o robo pergunta", 2, 4, todos, 1140, listOf("oi", "Carlos", "1", "sombrancelha", "sim", "rafa", "1", "1", "2", "ok")),
        Roteiro("C. Pede o que nao existe", 2, 4, todos, 1140, listOf("oi", "Carlos", "1", "massagem", "quanto custa a sobrancelha", "não", "corte ou barba", "barba", "1")),
        Roteiro("D. Um ok nunca cancela nem remarca", 2, 4, todos, 1140,
            listOf("oi", "Carlos", "1", "barba", "1", "leo", "2", "3", "sim", "menu", "1", "quero cancelar meu corte", "1", "2", "ok", "1")),
        Roteiro("E. Tres buscas sem escolher", 2, 4, todos, 1140, listOf("oi", "Carlos", "1", "cabelo", "cabelo", "cabelo")),
        Roteiro("F. Respostas que nao sao um sim", 2, 4, todos, 1140, listOf("oi", "Carlos", "1", "sobrancelha", "leo", "1", "1", "pode ser", "sim, so muda o horario", "1")),
    )

    @Test
    fun `gera todas as conversas`() = runBlocking {
        val dir = File("build/conversas-estilos").apply { mkdirs() }
        val resumo = StringBuilder()
        for (soMenus in listOf(true)) for (estilo in ConversationStyles.presetIds) {
            val out = StringBuilder()
            for ((i, r) in roteiros.withIndex()) {
                val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
                try {
                    val dao = db.dao()
                    dao.saveSettings(BotSettingsEntity(paused = false, timezone = zone.id))
                    dao.saveConversationPreferences(ConversationPreferencesEntity(stylePresetId = estilo, menusOnly = soMenus))
                    dao.saveService(ServiceEntity("s1", "Corte", 30, 4000L))
                    dao.saveService(ServiceEntity("s2", "Barba", 20, 3000L))
                    dao.saveService(ServiceEntity("s3", "Corte + Barba", 50, 6000L))
                    dao.saveService(ServiceEntity("s4", "Sobrancelha", 15, 1500L))
                    for (p in 1..r.profissionais) {
                        dao.saveProfessional(ProfessionalEntity("p$p", if (p == 1) "Leo" else "Rafael"))
                        for (d in r.dias) dao.saveWorkingHours(WorkingHoursEntity("w$p-$d", "p$p", d, 540, r.fim))
                    }
                    val fake = FakeMessagingAdapter()
                    val chat = "wa:" + "%064x".format(i + 1)
                    var clock = base
                    var respostas = 0
                    var letras = 0
                    var confirmouEm = -1
                    out.append("\n## ").append(r.nome).append("\n")
                    for ((n, fala) in r.falas.withIndex()) {
                        if (fala.startsWith("+")) {
                            clock += fala.drop(1).toLong() * 60_000L
                            out.append("\n(passam ").append(fala.drop(1)).append(" min)\n")
                            continue
                        }
                        clock += 5_000L
                        val antes = fake.sent.size
                        OperationalMessageProcessor(db = db, adapter = fake, enabled = { true }, now = { clock }).process(
                            OperationalBatch(
                                identityHash = chat,
                                identitySource = OperationalIdentitySource.SHORTCUT,
                                displayLabel = "Contato Novo",
                                events = listOf(OperationalEvent("m-$estilo-$soMenus-$i-$n", fala, clock, own = false)),
                            ),
                        )
                        respostas++
                        val passo = dao.conversation(chat)?.step
                        out.append("\n>>> CLIENTE: ").append(fala).append("   [etapa: ").append(passo).append("]\n")
                        val novas = fake.sent.drop(antes)
                        if (novas.isEmpty()) out.append("(robo nao respondeu)\n")
                        novas.forEach { (_, corpo) -> out.append(corpo).append("\n"); letras += corpo.length }
                        if (passo == "COMPLETE") if (confirmouEm < 0) confirmouEm = respostas
                    }
                    check(fake.sent.isNotEmpty()) { "robo mudo em ${r.nome}" }
                    resumo.append(if (soMenus) "menus" else "hibrido").append(" | ").append(estilo).append(" | ").append(r.nome)
                        .append(" | mensagens do cliente ate confirmar: ").append(confirmouEm).append(" | letras do robo: ").append(letras).append("\n")
                } finally {
                    db.close()
                }
            }
            File(dir, "MEDIR-${if (soMenus) "menus" else "hibrido"}-$estilo.txt").writeText(out.toString())
        }
        File(dir, "MEDIR-RESUMO.txt").writeText(resumo.toString())
    }
}
