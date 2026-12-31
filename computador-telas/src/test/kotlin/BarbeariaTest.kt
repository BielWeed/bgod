import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import com.barberflow.app.agenda.permitirEncaixe
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

@OptIn(ExperimentalTestApi::class)
class BarbeariaTest {
    @get:Rule val teto = Timeout.seconds(90)

    private fun Bancada.servicos() = doDisco { it.dao().services().first() }
    private fun Bancada.profissionais() = doDisco { it.dao().professionals().first() }
    private fun Bancada.jornadas() = doDisco { it.dao().workingHours().first() }

    @Test
    fun `Barbearia abre com os servicos e a equipe do banco`() = naCasca {
        irPara("BARBEARIA")
        esperarTexto("Corte e barba")
        esperarTexto("Léo")
        esperarTexto("Rafa")
        assertEquals(0, quantos("Em construção"))
    }

    @Test
    fun `servico novo gravado continua la depois de reabrir o banco`() = naCasca(comExemplo = false) { bancada ->
        irPara("BARBEARIA")
        tocarTexto("+ Adicionar")
        preencher("Nome do serviço", "Corte inventado")
        preencher("Duração em minutos", "45")
        preencher("Preço em reais", "42,50")
        tocarTexto("Adicionar serviço")
        esperarTexto("Serviço salvo.")
        val gravado = bancada.servicos().single()
        assertEquals("Corte inventado", gravado.name)
        assertEquals(45, gravado.durationMinutes)
        assertEquals(4_250L, gravado.priceCents)
    }

    @Test
    fun `preco trocado fica gravado e os horarios ja marcados guardam o antigo`() = naCasca { bancada ->
        irPara("BARBEARIA")
        tocarTexto("Corte e barba")
        preencher("Preço em reais", "80,00")
        tocarTexto("Salvar serviço")
        ate("preço gravado") { bancada.servicos().single { it.id == "corte-barba" }.priceCents == 8_000L }
        val marcados = bancada.doDisco { it.dao().appointments().first() }.filter { it.serviceId == "corte-barba" }
        assertTrue(marcados.isNotEmpty() && marcados.all { it.priceCents == 7_000L }, "$marcados")
    }

    @Test
    fun `profissional novo e o expediente dele ficam gravados`() = naCasca(comExemplo = false) { bancada ->
        irPara("BARBEARIA")
        tocarTexto("+ Adicionar", indice = 1)
        preencher("Nome do profissional", "Pessoa Inventada")
        tocarTexto("Adicionar profissional")
        esperarTexto("Profissional salvo", parte = true)
        assertEquals("Pessoa Inventada", bancada.profissionais().single().name)

        tocarTexto("Pessoa Inventada")
        tocar(hasContentDescription("Quarta-feira"))
        tocarTexto("Salvar jornada")
        esperarTexto("Jornada salva", parte = true)
        val jornada = bancada.jornadas().single()
        assertEquals(bancada.profissionais().single().id, jornada.professionalId)
        assertEquals(3, jornada.dayOfWeek)
        assertEquals(9 * 60 to 18 * 60, jornada.startMinute to jornada.endMinute)
    }

    @Test
    fun `servico que nao gravou nao aparece como salvo`() = naCasca(comExemplo = false) { bancada ->
        irPara("BARBEARIA")
        tocarTexto("+ Adicionar")
        preencher("Nome do serviço", "Corte inventado")
        bancada.quebrarGravacaoEm("services")
        tocarTexto("Adicionar serviço")
        esperarTexto(NAO_GRAVOU)
        assertEquals(0, quantos("Serviço salvo."))
        // A folha continua aberta, com o que foi digitado.
        assertEquals(1, quantos("Adicionar serviço"))
        assertTrue(bancada.servicos().isEmpty())
    }

    @Test
    fun `preco que nao gravou continua o antigo e a tela diz que falhou`() = naCasca { bancada ->
        irPara("BARBEARIA")
        tocarTexto("Corte e barba")
        preencher("Preço em reais", "80,00")
        bancada.quebrarGravacaoEm("services")
        tocarTexto("Salvar serviço")
        esperarTexto(NAO_GRAVOU)
        assertEquals(0, quantos("Serviço salvo."))
        assertEquals(7_000L, bancada.servicos().single { it.id == "corte-barba" }.priceCents)
    }

    @Test
    fun `expediente que nao gravou nao aparece como salvo`() = naCasca(comExemplo = false) { bancada ->
        irPara("BARBEARIA")
        tocarTexto("+ Adicionar", indice = 1)
        preencher("Nome do profissional", "Pessoa Inventada")
        tocarTexto("Adicionar profissional")
        esperarTexto("Profissional salvo", parte = true)
        tocarTexto("Pessoa Inventada")
        tocar(hasContentDescription("Quarta-feira"))
        bancada.quebrarGravacaoEm("working_hours")
        tocarTexto("Salvar jornada")
        esperarTexto(NAO_GRAVOU)
        assertEquals(0, quantos("Jornada salva", parte = true))
        assertTrue(bancada.jornadas().isEmpty())
    }

    @Test
    fun `desligar o encaixe fica gravado no arquivo de ajustes`() = naCasca { bancada ->
        irPara("BARBEARIA")
        esperarTexto("Permitir encaixe")
        onNodeWithText("Permitir encaixe").assertIsOn()
        tocar(hasText("Permitir encaixe"))
        val arquivo = File(bancada.pasta, "barber_flow_agenda.json")
        ate("ajuste gravado") { arquivo.exists() && arquivo.readText().contains("false") }
        onNodeWithText("Permitir encaixe").assertIsOff()
        // Reabrir: um programa novo lê do arquivo.
        bancada.context.close()
        android.content.Context(bancada.pasta).use { assertEquals(false, permitirEncaixe(it)) }
    }

    @Test
    fun `encaixe que o disco nao aceitou continua ligado na tela`() = naCasca { bancada ->
        // Uma pasta no lugar do arquivo temporário: toda gravação de ajustes falha.
        assertTrue(File(bancada.pasta, "barber_flow_agenda.json.novo").mkdirs())
        irPara("BARBEARIA")
        esperarTexto("Permitir encaixe")
        val ciclos = com.barberflow.app.agenda.encaixeWriteCyclesForTest.get()
        tocar(hasText("Permitir encaixe"))
        ate("a tentativa terminar") { com.barberflow.app.agenda.encaixeWriteCyclesForTest.get() > ciclos }
        onNodeWithText("Permitir encaixe").assertIsOn()
        assertTrue(!File(bancada.pasta, "barber_flow_agenda.json").exists())
    }
}
