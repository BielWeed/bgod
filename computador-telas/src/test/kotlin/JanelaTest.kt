import androidx.activity.compose.PilhaDeVoltar
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.launchApplication
import androidx.lifecycle.Lifecycle
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.screens.hojeNowEpochMs
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.event.KeyEvent
import java.awt.event.WindowEvent
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import ligacao.MotivoDoProblema
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.JanelaDoBarberFlow
import telas.O_ROBO_PAROU
import telas.ProblemaDoRobo
import telas.ParaORobo

private fun componentes(raiz: Container): Sequence<Component> =
    raiz.components.asSequence().flatMap { sequenceOf(it) + if (it is Container) componentes(it) else emptySequence() }

private fun esperar(oque: String, condicao: () -> Boolean) {
    val limite = System.nanoTime() + 15_000_000_000L
    while (!condicao()) {
        if (System.nanoTime() > limite) throw AssertionError("não aconteceu em 15 s: $oque")
        Thread.sleep(20)
    }
}

@OptIn(ExperimentalTestApi::class)
class JanelaTest {
    @get:Rule val teto = Timeout.seconds(90)

    /**
     * A janela DE VERDADE, sem foco: o Esc que ela recebe chega ao "voltar" das telas, e o relógio da Hoje anda (a janela do
     * Compose fica em STARTED sem foco, e as telas só leem a hora em RESUMED).
     */
    @Test
    fun `janela sem foco - o Esc chega as telas e o relogio anda`() {
        assumeFalse("sem tela neste computador", GraphicsEnvironment.isHeadless())
        Bancada().use { bancada ->
            val leituras = AtomicInteger()
            val instante = AGORA_DOS_DESENHOS.toInstant().toEpochMilli()
            hojeNowEpochMs = { leituras.incrementAndGet(); instante }
            var voltas = 0
            // O primeiro da pilha só atende quando nenhuma tela tem para onde voltar (a Hoje, aberta de cara).
            bancada.pilha.entrar(PilhaDeVoltar.Entrada().apply { ligada = true; voltar = { voltas++ } })
            var janela: ComposeWindow? = null
            val programa = CoroutineScope(Dispatchers.Swing).launchApplication {
                JanelaDoBarberFlow(
                    bancada.db, bancada.context, bancada.pilha,
                    robo = ParaORobo { true },
                    estado = WindowState(size = DpSize(1280.dp, 800.dp)),
                    titulo = "Barber Flow (teste)",
                    aoFechar = ::exitApplication,
                    focavel = false,
                    aoAbrir = { janela = it },
                )
            }
            try {
                esperar("a janela abrir") { janela?.isShowing == true }
                // Uma leitura é a do primeiro quadro; a segunda só vem de quem está em RESUMED.
                esperar("o relógio andar sem foco") { leituras.get() >= 2 }
                assertEquals(false, janela!!.isFocused)
                SwingUtilities.invokeAndWait {
                    val alvo = componentes(janela!!).first { it.keyListeners.isNotEmpty() }
                    val esc = KeyEvent(alvo, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED)
                    alvo.keyListeners.forEach { it.keyPressed(esc) }
                }
                esperar("o Esc chegar") { voltas > 0 }
                assertEquals(1, voltas)
            } finally {
                runBlocking { programa.cancelAndJoin() }
            }
        }
    }

    /** A janela DE VERDADE minimizando: é o `WindowState` que para os relógios, e restaurar os religa. */
    @Test
    fun `minimizar a janela para o relogio e restaurar religa`() {
        assumeFalse("sem tela neste computador", GraphicsEnvironment.isHeadless())
        Bancada().use { bancada ->
            val leituras = AtomicInteger()
            // Um segundo antes de o minuto virar: à vista, a Hoje relê a cada segundo.
            val instante = AGORA_DOS_DESENHOS.toInstant().toEpochMilli() + 59_000L
            hojeNowEpochMs = { leituras.incrementAndGet(); instante }
            val estado = WindowState(size = DpSize(1280.dp, 800.dp))
            var janela: ComposeWindow? = null
            val programa = CoroutineScope(Dispatchers.Swing).launchApplication {
                JanelaDoBarberFlow(
                    bancada.db, bancada.context, bancada.pilha,
                    robo = ParaORobo { true },
                    estado = estado,
                    titulo = "Barber Flow (teste)",
                    aoFechar = ::exitApplication,
                    focavel = false,
                    aoAbrir = { janela = it },
                )
            }
            try {
                esperar("a janela abrir") { janela?.isShowing == true }
                esperar("o relógio andar") { leituras.get() >= 2 }
                SwingUtilities.invokeAndWait { estado.isMinimized = true }
                // Tempo de a parada chegar ao relógio; depois, mais de duas voltas dele sem leitura nenhuma.
                Thread.sleep(1_500)
                val parado = leituras.get()
                Thread.sleep(2_500)
                assertEquals(parado, leituras.get(), "o relógio continuou com a janela minimizada")
                SwingUtilities.invokeAndWait { estado.isMinimized = false }
                esperar("o relógio voltar") { leituras.get() > parado }
            } finally {
                runBlocking { programa.cancelAndJoin() }
            }
        }
    }

    /** O X DE VERDADE: com gravação em curso a janela espera, e o segundo clique não fecha duas vezes. */
    @Test
    fun `o X da janela espera a gravacao em curso e fecha uma vez so`() {
        assumeFalse("sem tela neste computador", GraphicsEnvironment.isHeadless())
        Bancada().use { bancada ->
            val estado = OperationalExecutionState()
            val fechou = AtomicInteger()
            var janela: ComposeWindow? = null
            val programa = CoroutineScope(Dispatchers.Swing).launchApplication {
                JanelaDoBarberFlow(
                    bancada.db, bancada.context, bancada.pilha,
                    robo = ParaORobo { true },
                    estado = WindowState(size = DpSize(1280.dp, 800.dp)),
                    titulo = "Barber Flow (teste)",
                    aoFechar = { fechou.incrementAndGet() },
                    focavel = false,
                    aoAbrir = { janela = it },
                    estadoDeGravacao = estado,
                )
            }
            fun clicarNoX() = SwingUtilities.invokeAndWait {
                janela!!.dispatchEvent(WindowEvent(janela!!, WindowEvent.WINDOW_CLOSING))
            }
            try {
                esperar("a janela abrir") { janela?.isShowing == true }
                estado.inFlight.set(true)
                clicarNoX()
                clicarNoX()
                Thread.sleep(500)
                assertEquals(0, fechou.get(), "fechou com gravação em curso")
                estado.inFlight.set(false)
                esperar("a janela pedir para fechar") { fechou.get() == 1 }
                clicarNoX()
                Thread.sleep(200)
                assertEquals(1, fechou.get())
            } finally {
                runBlocking { programa.cancelAndJoin() }
            }
        }
    }

    /** O pedido da Instalação (ligar, desligar) em curso também segura o X: a janela não o corta no meio. */
    @Test
    fun `o X da janela espera a acao da Instalacao em curso`() {
        assumeFalse("sem tela neste computador", GraphicsEnvironment.isHeadless())
        Bancada().use { bancada ->
            val controle = ControleDeTeste(TUDO_POR_FAZER)
            val solta = CompletableDeferred<Unit>()
            val fechou = AtomicInteger()
            var janela: ComposeWindow? = null
            val programa = CoroutineScope(Dispatchers.Swing).launchApplication {
                JanelaDoBarberFlow(
                    bancada.db, bancada.context, bancada.pilha,
                    robo = ParaORobo { true },
                    estado = WindowState(size = DpSize(1280.dp, 800.dp)),
                    titulo = "Barber Flow (teste)",
                    aoFechar = { fechou.incrementAndGet() },
                    focavel = false,
                    aoAbrir = { janela = it },
                    instalacao = controle,
                )
            }
            try {
                esperar("a janela abrir") { janela?.isShowing == true }
                controle.acoes.fazer {
                    solta.await()
                    null
                }
                SwingUtilities.invokeAndWait { janela!!.dispatchEvent(WindowEvent(janela!!, WindowEvent.WINDOW_CLOSING)) }
                Thread.sleep(500)
                assertEquals(0, fechou.get(), "fechou com o pedido da Instalação no meio")
                solta.complete(Unit)
                esperar("a janela pedir para fechar") { fechou.get() == 1 }
            } finally {
                solta.complete(Unit)
                runBlocking { programa.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `minimizada, o robo que se pausa chama a dona uma vez`() {
        assumeFalse("sem tela neste computador", GraphicsEnvironment.isHeadless())
        Bancada().use { bancada ->
            val controle = ControleDeTeste(TUDO_POR_FAZER)
            val chamadas = CopyOnWriteArrayList<String>()
            var janela: ComposeWindow? = null
            val estado = WindowState(size = DpSize(1280.dp, 800.dp))
            val programa = CoroutineScope(Dispatchers.Swing).launchApplication {
                JanelaDoBarberFlow(
                    bancada.db, bancada.context, bancada.pilha,
                    robo = ParaORobo { true },
                    estado = estado,
                    titulo = "Barber Flow (teste)",
                    aoFechar = {},
                    focavel = false,
                    aoAbrir = { janela = it },
                    instalacao = controle,
                    chamarADona = { chamadas.add(it) },
                )
            }
            try {
                esperar("a janela abrir") { janela?.isShowing == true }
                SwingUtilities.invokeAndWait { estado.isMinimized = true }
                Thread.sleep(1_000)
                val pausado = ProblemaDoRobo("09:12", MotivoDoProblema.PAUSOU_SOZINHO)
                controle.estado.value = TUDO_POR_FAZER.copy(problema = pausado)
                esperar("o chamado") { chamadas.size == 1 }
                controle.estado.value = TUDO_POR_FAZER.copy(problema = pausado.copy(desistiu = true))
                Thread.sleep(500)
                assertEquals(listOf(O_ROBO_PAROU), chamadas.toList())
            } finally {
                runBlocking { programa.cancelAndJoin() }
            }
        }
    }

    /** O mês no alto da Agenda vem do relógio: o primeiro quadro lê janeiro e quem está à vista relê em seguida (fevereiro). */
    private fun diaDaAgenda(minimizada: Boolean, esperado: String, naoEsperado: String) {
        Bancada().use { bancada ->
            val leituras = AtomicInteger()
            val antes = AGORA_DOS_DESENHOS.with(LocalTime.of(9, 40))
            agendaNowEpochMs = {
                (if (leituras.incrementAndGet() == 1) antes else antes.plusMonths(1)).toInstant().toEpochMilli()
            }
            runDesktopComposeUiTest(width = 1280, height = 768) {
                // ComCicloDeVida aqui é a janela sem foco (STARTED).
                setContent {
                    ComCicloDeVida(Lifecycle.State.STARTED) {
                        AppNoComputador(
                            bancada.db, bancada.context, bancada.pilha, minimizada = minimizada, estado = bancada.gravacoes,
                        )
                    }
                }
                irPara("AGENDA")
                esperarTexto(esperado, parte = true)
                Thread.sleep(200)
                waitForIdle()
                assertEquals(0, quantos(naoEsperado, parte = true))
                assertTrue(if (minimizada) leituras.get() == 1 else leituras.get() >= 2, "leituras: ${leituras.get()}")
            }
        }
    }

    @Test
    fun `a Agenda a vista e sem foco segue o relogio`() = diaDaAgenda(false, "FEVEREIRO", "JANEIRO")

    @Test
    fun `a Agenda minimizada fica parada`() = diaDaAgenda(true, "JANEIRO", "FEVEREIRO")
}
