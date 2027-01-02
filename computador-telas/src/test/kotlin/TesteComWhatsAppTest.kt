// A janela da versão de teste: diz o tempo todo para quem o robô responde, pede o nome antes de ligar e ensina a deixar os
// avisos ligados. Nenhum teste daqui liga robô ou ponte.
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import ligacao.EstadoDoMotor
import ligacao.RoboDaJanela
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AJUDA_DO_CONTATO
import telas.AVISOS_LIGADOS_PASSOS
import telas.AVISOS_LIGADOS_TITULO
import telas.AppNoComputador
import telas.BOTAO_LIGAR
import telas.CAMPO_DO_CONTATO
import telas.FAIXA_SEM_CONTATO
import telas.InstalacaoDeVerdade
import telas.DESLIGADO_APOS_ATUALIZAR
import telas.faixaComContato
import telas.respondendoSo

private class RoboDoTeste(inicial: EstadoDoMotor) : RoboDaJanela {
    override val estado = MutableStateFlow(inicial)
    val pedidos = CopyOnWriteArrayList<String>()
    override suspend fun ligar(): String? = anotar("ligar")
    override suspend fun ligarSo(contato: String): String? = anotar("ligar só $contato")
    override suspend fun desligar(): String? = anotar("desligar")
    override suspend fun pararEEsperar(): Boolean = true
    override fun segurarOLigar(): AutoCloseable = AutoCloseable {}
    override fun pedirParaDesligar() = Unit
    override suspend fun tentarDeNovo(): String? = anotar("tentar")
    override suspend fun naoDeixarDormir(): String? = null
    override suspend fun encerrar(): Boolean = true

    private fun anotar(pedido: String): String? {
        pedidos.add(pedido)
        return null
    }
}

private val DE_TESTE = TUDO_POR_FAZER.copy(soUmContato = true)

@OptIn(ExperimentalTestApi::class)
class TesteComWhatsAppTest {
    @get:Rule val teto = Timeout.seconds(150)

    private fun ligar() = hasText(BOTAO_LIGAR).and(hasClickAction())

    @Test
    fun `a faixa diz em todas as telas que e teste e para quem responde`() {
        val robo = RoboDoTeste(EstadoDoMotor(soUmContato = true))
        val instalacao = InstalacaoDeVerdade(robo, { true })
        Bancada().use { bancada ->
            runDesktopComposeUiTest(width = 1280, height = 768) {
                setContent {
                    ComCicloDeVida {
                        AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes, instalacao = instalacao)
                    }
                }
                esperarTexto(FAIXA_SEM_CONTATO)
                irPara("CLIENTES")
                esperarTexto(FAIXA_SEM_CONTATO)
                robo.estado.value = EstadoDoMotor(pedido = true, respondendo = true, soUmContato = true, contato = "Teste Robo")
                for (item in listOf("AGENDA", "BARBEARIA", "INSTALACAO", "HOJE")) {
                    irPara(item)
                    esperarTexto(faixaComContato("Teste Robo"))
                }
                assertEquals(0, quantos(FAIXA_SEM_CONTATO))
            }
        }
    }

    @Test
    fun `o cartao de desligado depois de atualizar aparece em todas as telas e some ao ligar`() {
        val robo = RoboDoTeste(EstadoDoMotor(desligadoPelaTroca = true))
        val instalacao = InstalacaoDeVerdade(robo, { true })
        Bancada().use { bancada ->
            runDesktopComposeUiTest(width = 1280, height = 768) {
                setContent {
                    ComCicloDeVida {
                        AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes, instalacao = instalacao)
                    }
                }
                for (item in listOf("HOJE", "CLIENTES", "INSTALACAO")) {
                    irPara(item)
                    esperarTexto(DESLIGADO_APOS_ATUALIZAR)
                }
                robo.estado.value = EstadoDoMotor(pedido = true, respondendo = true)
                ate("o cartão sair") { quantos(DESLIGADO_APOS_ATUALIZAR) == 0 }
            }
        }
    }

    @Test
    fun `fora da versao de teste nao ha faixa nem campo de contato`() {
        val instalacao = InstalacaoDeVerdade(RoboDoTeste(EstadoDoMotor()), { true })
        comInstalacao(instalacao) {
            // O título da tela tem o mesmo texto e vem antes do estado: espera o botão.
            ate("o botão de ligar") { onAllNodes(ligar()).fetchSemanticsNodes().size == 1 }
            assertEquals(0, quantos("VERSÃO DE TESTE", parte = true))
            assertEquals(0, quantos(CAMPO_DO_CONTATO))
        }
    }

    @Test
    fun `sem nome o botao de ligar nao responde, e o nome escrito vai com o pedido`() {
        val controle = ControleDeTeste(DE_TESTE)
        comInstalacao(controle) {
            esperarTexto(AJUDA_DO_CONTATO)
            onNode(ligar()).performScrollTo().assertIsNotEnabled()
            preencher(CAMPO_DO_CONTATO, "   ")
            onNode(ligar()).performScrollTo().assertIsNotEnabled()
            preencher(CAMPO_DO_CONTATO, "Teste Robo")
            onNode(ligar()).performScrollTo().assertIsEnabled()
            tocar(ligar())
            ate("o pedido de ligar") { controle.pedidos.isNotEmpty() }
            assertEquals(listOf("ligar só Teste Robo"), controle.pedidos.toList())
        }
    }

    @Test
    fun `o nome guardado ja vem no campo`() {
        val controle = ControleDeTeste(DE_TESTE.copy(contato = "Teste Robo"))
        comInstalacao(controle) {
            esperarTexto("Teste Robo")
            tocar(ligar())
            ate("o pedido de ligar") { controle.pedidos.isNotEmpty() }
            assertEquals(listOf("ligar só Teste Robo"), controle.pedidos.toList())
        }
    }

    @Test
    fun `ligado, mostra para quem responde e nao deixa trocar o nome`() {
        val controle = ControleDeTeste(DE_TESTE.copy(roboLigado = true, contato = "Teste Robo"))
        comInstalacao(controle) {
            esperarTexto(respondendoSo("Teste Robo"))
            assertEquals(0, onAllNodes(hasSetTextAction().and(hasText(CAMPO_DO_CONTATO))).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun `a Instalacao de verdade leva o nome ao robo`() {
        val robo = RoboDoTeste(EstadoDoMotor(soUmContato = true))
        runBlocking { InstalacaoDeVerdade(robo, { true }).ligarSo("Teste Robo") }
        assertEquals(listOf("ligar só Teste Robo"), robo.pedidos.toList())
    }

    @Test
    fun `o passo do WhatsApp ensina a deixar os avisos ligados`() = naCasca {
        irPara("INSTALACAO")
        esperarTexto(AVISOS_LIGADOS_TITULO)
        for (passo in AVISOS_LIGADOS_PASSOS) assertEquals(1, quantos(passo), passo)
    }
}
