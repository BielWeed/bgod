package ligacao

import androidx.room.useReaderConnection
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/**
 * Ponta a ponta no Windows: o programa de verdade, a `ponte.exe` e os avisos de mentira. MOSTRA AVISOS NA TELA, por isso
 * só roda quando pedido: `BARBER_PONTE_REAL` = pasta `ponte-windows/saida` (montada com `montar.ps1`).
 * O nome vigiado é o do PowerShell, que é quem mostra os avisos de mentira: nunca o WhatsApp.
 */
class ProvaComAPonteDeVerdadeTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(180)

    private class Resposta(val quem: String, val texto: String, val chegouEm: Long)

    @Test fun `conversa do oi ao horario marcado pela ponte de verdade`() {
        val saida = System.getenv("BARBER_PONTE_REAL")
        assumeTrue("só com BARBER_PONTE_REAL", saida != null)
        val dados = pasta.newFolder("dados")
        val db = AppDatabase.open(File(dados, "barber-flow.db"))
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
            db.dao().saveService(ServiceEntity("corte", "Corte", 30, 3500))
            db.dao().saveProfessional(ProfessionalEntity("joao", "João"))
            for (dia in 1..7) db.dao().saveWorkingHours(WorkingHoursEntity("dia$dia", "joao", dia, 0, 24 * 60 - 1))
        }
        val registro = pasta.newFile("programa.txt")
        val programa = ProcessBuilder(
            javaDoTeste(
                "ligacao.PrincipalKt", "--dados", dados.path, "--app", "Windows PowerShell", "--ligar",
                "--ponte", File(saida, "ponte.exe").path,
            ),
        ).redirectErrorStream(true).redirectOutput(registro).start()
        try {
            Thread.sleep(8_000)
            assertTrue("o programa parou:\n" + registro.readText(), programa.isAlive)
            val conversa = listOf("oi", "Maria Silva", "1", "1", "1", "1", "1")
            val esperado = listOf("nome", "Agendar", "Corte", "/", ":", "Corte", "confirmad")
            val tempos = mutableListOf<Long>()
            conversa.forEachIndexed { i, mensagem ->
                val resposta = avisos(saida!!, listOf("Ensaio Barber|$mensagem")).single()
                assertTrue("passo $i: ${resposta.texto}", resposta.texto.contains(esperado[i], ignoreCase = true))
                // Uma pessoa leva mais que a folga depois do aperto para ler e responder.
                Thread.sleep(1_500)
                tempos += resposta.chegouEm - quandoDaUltima(db, 1).single()
            }
            println("Do aviso à resposta, uma pessoa (ms): $tempos")
            assertEquals("CONFIRMED", runBlocking { db.dao().appointments().first() }.single().status)

            val duas = avisos(saida!!, listOf("Ensaio Barber A|oi", "Ensaio Barber B|oi"))
            assertEquals(setOf("Ensaio Barber A", "Ensaio Barber B"), duas.map { it.quem }.toSet())
            Thread.sleep(300)
            val quando = quandoDaUltima(db, 2).sorted()
            println("Dois clientes juntos, do aviso à resposta (ms): ${duas.mapIndexed { i, r -> r.chegouEm - quando[i] }}")
            println("Avisos ao dono: " + registro.readLines().filter { it.startsWith("AVISO AO DONO") })
        } finally {
            programa.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
            db.close()
        }
    }

    /** Cliente não salvo: o título do aviso é o número (inventado). */
    @Test fun `aviso com um numero no titulo vai do recebimento a prova da resposta`() {
        val saida = System.getenv("BARBER_PONTE_REAL")
        assumeTrue("só com BARBER_PONTE_REAL", saida != null)
        val dados = pasta.newFolder("dados")
        val db = AppDatabase.open(File(dados, "barber-flow.db"))
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
            db.dao().saveService(ServiceEntity("corte", "Corte", 30, 3500))
            db.dao().saveProfessional(ProfessionalEntity("joao", "João"))
            for (dia in 1..7) db.dao().saveWorkingHours(WorkingHoursEntity("dia$dia", "joao", dia, 0, 24 * 60 - 1))
        }
        val registro = pasta.newFile("programa.txt")
        val programa = ProcessBuilder(
            javaDoTeste(
                "ligacao.PrincipalKt", "--dados", dados.path, "--app", "Windows PowerShell", "--ligar",
                "--ponte", File(saida, "ponte.exe").path,
            ),
        ).redirectErrorStream(true).redirectOutput(registro).start()
        try {
            Thread.sleep(8_000)
            assertTrue("o programa parou:\n" + registro.readText(), programa.isAlive)
            val resposta = avisos(saida!!, listOf("+55 34 99999-0000|oi")).single()
            assertEquals("+55 34 99999-0000", resposta.quem)
            assertTrue(resposta.texto, resposta.texto.contains("nome", ignoreCase = true))
            val provas = File(dados, "provas.txt")
            val fim = System.currentTimeMillis() + 15_000
            while (!(provas.isFile && provas.readText().isNotBlank())) {
                assertTrue("a prova não chegou", System.currentTimeMillis() < fim)
                Thread.sleep(50)
            }
            Thread.sleep(500)
            val linha = runBlocking { db.dao().outboxMessages() }.single()
            println("REGISTRO ponte de verdade, titulo numerico: prova='${provas.readText().trim()}' linha=${linha.state}")
            assertEquals("SENT", linha.state)
            assertTrue(Regex("\\d+ enviado").matches(provas.readText().trim()))
        } finally {
            programa.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
            db.close()
        }
    }

    /** Mostra os avisos e espera a resposta de cada um. A hora do aviso vem do banco (o `quando` que o Windows deu). */
    private fun avisos(saida: String, avisos: List<String>): List<Resposta> {
        val processo = ProcessBuilder(listOf(File(saida, "avisos-de-mentira.exe").path, "15000", "0") + avisos).start()
        try {
            val entrada = processo.inputStream.bufferedReader(Charsets.UTF_8)
            return avisos.map {
                val linha = JSONObject(entrada.readLine() ?: throw AssertionError("aviso sem resposta: $it"))
                Resposta(linha.getString("quem"), linha.getString("resposta"), System.currentTimeMillis())
            }
        } finally {
            processo.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
        }
    }

    private fun quandoDaUltima(db: AppDatabase, quantas: Int): List<Long> = runBlocking {
        db.useReaderConnection { conexao ->
            conexao.usePrepared("SELECT eventKey FROM inbound_events WHERE eventKey LIKE 'pc:%' ORDER BY rowid DESC LIMIT $quantas") {
                buildList { while (it.step()) add(it.getText(0).substringAfter('|').toLong()) }
            }
        }
    }
}
