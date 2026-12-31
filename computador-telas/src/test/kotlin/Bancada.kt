import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.barbeariaNowEpochMs
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.screens.hojeNowEpochMs
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import prova.semearBancoDeExemplo
import telas.AppNoComputador

/** Quarta, 6 de janeiro de 2027, 09:40: o instante dos desenhos. */
val AGORA_DOS_DESENHOS: ZonedDateTime = ZonedDateTime.of(2027, 1, 6, 9, 40, 0, 0, ZoneId.of("America/Sao_Paulo"))

/**
 * Para os testes que MARCAM horário: uma quarta bem no futuro. Quem recusa horário passado são as telas, pelo relógio da
 * bancada; `BookingStore.eligible` não olha relógio nenhum. A folga só afasta o horário marcado do relógio de verdade.
 */
val AGORA_DE_QUEM_GRAVA: ZonedDateTime = ZonedDateTime.of(2031, 3, 5, 9, 40, 0, 0, ZoneId.of("America/Sao_Paulo"))

/** Pasta temporária nova, banco (com ou sem o exemplo) e relógio parado em [quando]. */
class Bancada(comExemplo: Boolean = true, quando: ZonedDateTime = AGORA_DOS_DESENHOS) : AutoCloseable {
    val pasta: File = Files.createTempDirectory("barberflow-teste-").toFile()
    val context = Context(pasta)
    val db = AppDatabase.open(File(pasta, "barber-flow.db"))
    val pilha = PilhaDeVoltar()
    /** Onde as telas desta bancada contam as gravações. */
    internal val gravacoes = OperationalExecutionState()
    private val hojeAntes = hojeNowEpochMs
    private val clientesAntes = clientesNowEpochMs
    private val agendaAntes = agendaNowEpochMs
    private val barbeariaAntes = barbeariaNowEpochMs

    init {
        val agora = quando.toInstant().toEpochMilli()
        hojeNowEpochMs = { agora }
        clientesNowEpochMs = { agora }
        agendaNowEpochMs = { agora }
        barbeariaNowEpochMs = { agora }
        if (comExemplo) runBlocking { semearBancoDeExemplo(db, quando) }
    }

    override fun close() {
        hojeNowEpochMs = hojeAntes
        clientesNowEpochMs = clientesAntes
        agendaNowEpochMs = agendaAntes
        barbeariaNowEpochMs = barbeariaAntes
        db.close()
        context.close()
        pasta.deleteRecursively()
    }
}

/** O identificador que o banco de exemplo dá à conversa com este rótulo. */
fun idDaConversa(rotulo: String): String =
    "wa:" + MessageDigest.getInstance("SHA-256").digest(rotulo.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * A janela de verdade fornece o ciclo de vida; o teste de composição não tem janela, então fornece um parado em [estado]
 * (STARTED é a janela do Compose sem foco).
 */
@Composable
fun ComCicloDeVida(estado: Lifecycle.State = Lifecycle.State.RESUMED, conteudo: @Composable () -> Unit) {
    val dono = remember {
        object : LifecycleOwner {
            private val registro = LifecycleRegistry.createUnsafe(this).apply { currentState = estado }
            override val lifecycle: Lifecycle get() = registro
        }
    }
    CompositionLocalProvider(LocalLifecycleOwner provides dono, content = conteudo)
}

/** A casca inteira numa área de 1280 x 768 (a janela de 1280 x 800 sem a barra de título). */
@OptIn(ExperimentalTestApi::class)
fun naCasca(comExemplo: Boolean = true, quando: ZonedDateTime = AGORA_DOS_DESENHOS, teste: ComposeUiTest.(Bancada) -> Unit) {
    Bancada(comExemplo, quando).use { bancada ->
        runDesktopComposeUiTest(width = 1280, height = 768) {
            setContent { ComCicloDeVida { AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes) } }
            teste(bancada)
        }
    }
}

/**
 * Espera com relógio de verdade. O `waitUntil` do Compose 1.7 no computador conta o tempo do relógio de teste, que não anda com a
 * tela parada: quando a condição nunca vale ele gira para sempre em vez de falhar.
 */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.ate(oque: String, condicao: () -> Boolean) {
    val limite = System.nanoTime() + 10_000_000_000L
    while (!condicao()) {
        if (System.nanoTime() > limite) throw AssertionError("não aconteceu em 10 s: $oque")
        Thread.sleep(20)
        waitForIdle()
    }
}

@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.esperarTexto(texto: String, parte: Boolean = false) {
    ate("aparecer \"$texto\"") { onAllNodesWithText(texto, substring = parte).fetchSemanticsNodes().isNotEmpty() }
    // Folha que ainda está subindo já tem o texto na árvore, mas o toque cairia fora dela.
    waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.quantos(texto: String, parte: Boolean = false): Int = onAllNodesWithText(texto, substring = parte).fetchSemanticsNodes().size

@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.irPara(item: String) {
    ate("menu $item") { onAllNodesWithTag("menu-$item").fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("menu-$item").performClick()
    waitForIdle()
}
