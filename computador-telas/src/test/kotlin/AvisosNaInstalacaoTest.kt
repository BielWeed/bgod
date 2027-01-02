// O teste dos avisos na tela Instalação: sem a prova a tela não diz que funciona. Nenhum teste daqui chama ponte ou Windows.
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollTo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import ligacao.EstadoDoMotor
import ligacao.MotivoDoProblema
import ligacao.Parada
import ligacao.RoboDaJanela
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import plataforma.AvisosDoWindows
import plataforma.RespostaDosAvisos
import telas.AVISOS_FUNCIONANDO
import telas.AVISOS_LIGADOS_PASSOS
import telas.AVISOS_NAO_CHEGARAM
import telas.AVISOS_NAO_TESTADOS
import telas.AVISOS_SEM_PERMISSAO
import telas.AVISOS_TESTANDO
import telas.BOTAO_ABRIR_AJUSTES
import telas.BOTAO_TESTAR_AVISOS
import telas.ConferenciaDosAvisos
import telas.DEIXE_O_WHATSAPP_MINIMIZADO
import telas.InstalacaoDeVerdade
import telas.PASSOS_DA_PERMISSAO
import telas.PASSOS_SEM_CHEGAR
import telas.SEM_PROVA_DOS_AVISOS
import telas.SituacaoDosAvisos

/** O Windows de mentira: dá as respostas na ordem (a última se repete) e conta o que lhe pediram. */
private class WindowsDeMentira(vararg respostas: RespostaDosAvisos) : AvisosDoWindows {
    private val fila = respostas.toMutableList()
    val testes = AtomicInteger()
    val consultas = AtomicInteger()
    @Volatile var liberaNaConsulta = Int.MAX_VALUE
    @Volatile var segurar: CountDownLatch? = null

    override fun testar(): RespostaDosAvisos {
        testes.incrementAndGet()
        segurar?.await(10, TimeUnit.SECONDS)
        return synchronized(fila) { if (fila.size > 1) fila.removeAt(0) else fila.first() }
    }

    override fun permitido(): Boolean = consultas.incrementAndGet() >= liberaNaConsulta

    override fun abrirAjustes(): Boolean = true
}

private class RoboParado(inicial: EstadoDoMotor = EstadoDoMotor()) : RoboDaJanela {
    override val estado = MutableStateFlow(inicial)
    override suspend fun ligar(): String? = null
    override suspend fun desligar(): String? = null
    override suspend fun pararEEsperar(): Boolean = true
    override fun segurarOLigar(): AutoCloseable = AutoCloseable {}
    override fun pedirParaDesligar() = Unit
    override suspend fun tentarDeNovo(): String? = null
    override suspend fun naoDeixarDormir(): String? = null
    override suspend fun encerrar(): Boolean = true
}

private fun ConferenciaDosAvisos.esperar(qual: SituacaoDosAvisos) {
    runBlocking { withTimeout(10_000) { situacao.first { it == qual } } }
}

private fun conferencia(windows: AvisosDoWindows, vezes: Int = 40) = ConferenciaDosAvisos(windows, intervaloMs = 5, vezes = vezes)

private fun comAvisos(situacao: SituacaoDosAvisos) = TUDO_POR_FAZER.copy(avisosDoWindows = situacao)

private fun botao(rotulo: String) = hasText(rotulo).and(hasClickAction())

@OptIn(ExperimentalTestApi::class)
class AvisosNaInstalacaoTest {
    @get:Rule val teto = Timeout.seconds(150)

    // ---------- a conferência ----------

    @Test
    fun `comeca sem prova, e so o teste que volta certo diz que funciona`() {
        val windows = WindowsDeMentira(RespostaDosAvisos.FUNCIONANDO)
        val c = conferencia(windows)
        assertEquals(SituacaoDosAvisos.NAO_TESTADOS, c.situacao.value)
        assertEquals(0, windows.testes.get())
        c.testar()
        c.esperar(SituacaoDosAvisos.FUNCIONANDO)
        assertEquals(0, windows.consultas.get())
    }

    @Test
    fun `sem permissao olha de novo sozinho e, ligada, testa outra vez`() {
        val windows = WindowsDeMentira(RespostaDosAvisos.SEM_PERMISSAO, RespostaDosAvisos.FUNCIONANDO)
        windows.liberaNaConsulta = 3
        val c = conferencia(windows)
        c.testar()
        c.esperar(SituacaoDosAvisos.FUNCIONANDO)
        assertEquals(2, windows.testes.get())
        assertEquals(3, windows.consultas.get())
    }

    @Test
    fun `o olhar sozinho tem limite e nao manda aviso sem permissao`() {
        val windows = WindowsDeMentira(RespostaDosAvisos.SEM_PERMISSAO)
        val c = conferencia(windows, vezes = 4)
        c.testar()
        c.esperar(SituacaoDosAvisos.FALTA_PERMISSAO)
        val fim = System.currentTimeMillis() + 10_000
        while (windows.consultas.get() < 4 && System.currentTimeMillis() < fim) Thread.sleep(5)
        Thread.sleep(200)
        assertEquals(4, windows.consultas.get())
        assertEquals(1, windows.testes.get())
        assertEquals(SituacaoDosAvisos.FALTA_PERMISSAO, c.situacao.value)
    }

    @Test
    fun `clicar de novo durante o teste nao manda outro aviso`() {
        val windows = WindowsDeMentira(RespostaDosAvisos.NAO_CHEGOU)
        val solta = CountDownLatch(1)
        windows.segurar = solta
        val c = conferencia(windows)
        c.testar()
        assertEquals(SituacaoDosAvisos.TESTANDO, c.situacao.value)
        c.testar()
        solta.countDown()
        c.esperar(SituacaoDosAvisos.NAO_CHEGOU)
        assertEquals(1, windows.testes.get())
    }

    @Test
    fun `ponte que estoura vira nao deu, e nunca funcionando`() {
        val c = conferencia(object : AvisosDoWindows {
            override fun testar(): RespostaDosAvisos = error("ponte quebrada")
            override fun permitido(): Boolean = false
            override fun abrirAjustes(): Boolean = false
        })
        c.testar()
        c.esperar(SituacaoDosAvisos.NAO_DEU)
    }

    // ---------- o controle de verdade ----------

    @Test
    fun `a Instalacao de verdade leva a situacao para a tela, e perder a permissao derruba a prova`() = runBlocking {
        val robo = RoboParado()
        val tela = InstalacaoDeVerdade(robo, { true }, conferencia = conferencia(WindowsDeMentira(RespostaDosAvisos.FUNCIONANDO)))
        withTimeout(10_000) {
            assertEquals(SituacaoDosAvisos.NAO_TESTADOS, tela.estado.first().avisosDoWindows)
            assertNull(tela.testarAvisos())
            tela.estado.first { it.avisosDoWindows == SituacaoDosAvisos.FUNCIONANDO }
            robo.estado.value = EstadoDoMotor(pedido = true, parada = Parada(MotivoDoProblema.SEM_PERMISSAO, 0))
            assertEquals(SituacaoDosAvisos.NAO_TESTADOS, tela.estado.first { it.problema != null }.avisosDoWindows)
        }
        assertNull(InstalacaoDeVerdade(RoboParado(), { true }).estado.first().avisosDoWindows)
    }

    /** Os menus têm outro nome no Windows 10; só com o nome do 11 a pessoa não acha o que ligar. */
    @Test
    fun `os caminhos das Configuracoes dizem tambem os nomes do Windows 10`() {
        val ligados = AVISOS_LIGADOS_PASSOS.joinToString(" ")
        for (nome in listOf("Notificações e ações", "Assistente de foco", "no Windows 10, “Privacidade”")) {
            assertTrue(ligados.contains(nome), nome)
        }
        assertTrue(PASSOS_SEM_CHEGAR.first().contains("Notificações e ações"))
    }

    // ---------- a tela ----------

    @Test
    fun `sem prova a tela nao diz que funciona, nem no passo de ligar`() {
        val controle = ControleDeTeste(comAvisos(SituacaoDosAvisos.NAO_TESTADOS))
        comInstalacao(controle) {
            esperarTexto(AVISOS_NAO_TESTADOS)
            assertEquals(0, quantos(AVISOS_FUNCIONANDO))
            assertEquals(1, quantos(SEM_PROVA_DOS_AVISOS))
            tocar(botao(BOTAO_TESTAR_AVISOS))
            ate("o pedido") { controle.pedidos.isNotEmpty() }
            assertEquals(listOf("testar avisos"), controle.pedidos.toList())
        }
    }

    @Test
    fun `com a prova a tela diz que funciona`() {
        comInstalacao(ControleDeTeste(comAvisos(SituacaoDosAvisos.FUNCIONANDO))) {
            esperarTexto(AVISOS_FUNCIONANDO)
            assertEquals(0, quantos(SEM_PROVA_DOS_AVISOS))
            assertEquals(0, quantos(AVISOS_NAO_TESTADOS))
        }
    }

    @Test
    fun `sem permissao mostra os passos e o botao que abre as configuracoes`() {
        val controle = ControleDeTeste(comAvisos(SituacaoDosAvisos.FALTA_PERMISSAO))
        comInstalacao(controle) {
            esperarTexto(AVISOS_SEM_PERMISSAO)
            for (passo in PASSOS_DA_PERMISSAO) assertEquals(1, quantos(passo), passo)
            assertEquals(0, quantos(AVISOS_FUNCIONANDO))
            tocar(botao(BOTAO_ABRIR_AJUSTES))
            ate("o pedido") { controle.pedidos.isNotEmpty() }
            assertEquals(listOf("abrir ajustes"), controle.pedidos.toList())
        }
    }

    @Test
    fun `aviso que nao voltou mostra o que fazer`() {
        comInstalacao(ControleDeTeste(comAvisos(SituacaoDosAvisos.NAO_CHEGOU))) {
            esperarTexto(AVISOS_NAO_CHEGARAM)
            for (passo in PASSOS_SEM_CHEGAR) assertEquals(1, quantos(passo), passo)
            assertEquals(0, quantos(AVISOS_FUNCIONANDO))
        }
    }

    @Test
    fun `durante o teste o botao nao responde`() {
        comInstalacao(ControleDeTeste(comAvisos(SituacaoDosAvisos.TESTANDO))) {
            esperarTexto(AVISOS_TESTANDO)
            onNode(hasText(BOTAO_TESTAR_AVISOS).and(hasClickAction())).performScrollTo().assertIsNotEnabled()
        }
    }

    @Test
    fun `junto do Ligar, e com o robo ligado, a tela manda deixar o WhatsApp minimizado`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER)
        comInstalacao(controle) {
            esperarTexto(DEIXE_O_WHATSAPP_MINIMIZADO)
            controle.estado.value = TUDO_POR_FAZER.copy(roboLigado = true)
            waitForIdle()
            assertEquals(1, quantos(DEIXE_O_WHATSAPP_MINIMIZADO))
            // Sem teste de avisos (a janela de exemplo) não há botão nem cobrança.
            assertEquals(0, quantos(BOTAO_TESTAR_AVISOS))
            assertEquals(0, quantos(SEM_PROVA_DOS_AVISOS))
        }
    }
}
