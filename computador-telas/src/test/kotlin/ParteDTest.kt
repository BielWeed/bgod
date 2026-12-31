import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.barberflow.app.OperationalDataFlows
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.messaging.ROBO_DESLIGADO_NA_FICHA
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.DADOS_ILEGIVEIS

/** A casca com as leituras do banco, trocando as que o teste quiser. */
@OptIn(ExperimentalTestApi::class)
private fun comLeituras(
    trocar: (OperationalDataFlows) -> OperationalDataFlows,
    teste: ComposeUiTest.() -> Unit,
) {
    Bancada().use { bancada ->
        runDesktopComposeUiTest(width = 1280, height = 768) {
            val fluxos = trocar(OperationalDataFlows.from(bancada.db))
            setContent { ComCicloDeVida { AppNoComputador(bancada.db, bancada.context, bancada.pilha, fluxos, estado = bancada.gravacoes) } }
            teste()
        }
    }
}

private fun <T> quebrada(): () -> Flow<T> = { flow { error("leitura ilegível") } }

private fun OperationalDataFlows.sem(qual: String) = OperationalDataFlows(
    services = if (qual == "servicos") quebrada() else services,
    professionals = if (qual == "profissionais") quebrada() else professionals,
    clients = if (qual == "clientes") quebrada() else clients,
    appointments = if (qual == "horarios") quebrada() else appointments,
    workingHours = if (qual == "jornadas") quebrada() else workingHours,
    timeBlocks = if (qual == "bloqueios") quebrada() else timeBlocks,
    messagingBindings = if (qual == "vinculos") quebrada() else messagingBindings,
    settings = if (qual == "ajustes") quebrada() else settings,
    conversations = conversations,
)

@OptIn(ExperimentalTestApi::class)
class ParteDTest {
    @get:Rule val teto = Timeout.seconds(120)

    @Test
    fun `qualquer leitura principal que falhe diz que nao deu para ler`() {
        for (qual in listOf("servicos", "profissionais", "clientes", "horarios", "jornadas", "bloqueios", "vinculos", "ajustes")) {
            comLeituras({ it.sem(qual) }) {
                ate("aviso de falha quando $qual não lê") { quantos(DADOS_ILEGIVEIS) == 1 }
                assertEquals(0, quantos("Dia livre por enquanto"), qual)
                assertEquals(0, quantos("Marcos Vieira"), qual)
            }
        }
    }

    @Test
    fun `leitura que falha com a folha de remarcar aberta tira a folha de cima do aviso`() {
        val cair = CompletableDeferred<Unit>()
        comLeituras({ real ->
            OperationalDataFlows(
                real.services, real.professionals, real.clients, real.appointments, real.workingHours,
                {
                    flow {
                        emit(emptyList())
                        cair.await()
                        error("leitura ilegível")
                    }
                },
                real.messagingBindings, real.settings, real.conversations,
            )
        }) {
            esperarTexto("Marcos Vieira")
            onNodeWithText("Marcos Vieira").performClick()
            esperarTexto("Cancelar agendamento")
            cair.complete(Unit)
            esperarTexto(DADOS_ILEGIVEIS)
            ate("a folha sair") { quantos("Cancelar agendamento") == 0 }
        }
    }

    @Test
    fun `Tentar de novo nas conversas mantem o aviso ate a leitura nova responder`() {
        val tentativas = AtomicInteger()
        comLeituras({ real ->
            OperationalDataFlows(
                real.services, real.professionals, real.clients, real.appointments, real.workingHours, real.timeBlocks,
                real.messagingBindings, real.settings,
                conversations = {
                    when (tentativas.incrementAndGet()) {
                        1 -> flow { error("conversas ilegíveis") }
                        // A segunda nunca responde.
                        2 -> flow<List<ConversationSessionEntity>> { awaitCancellation() }
                        else -> flowOf(emptyList())
                    }
                },
            )
        }) {
            irPara("CLIENTES")
            esperarTexto(ClientesTextos.ERRO_TITULO)
            onNodeWithText(ClientesTextos.ERRO_TENTAR_DE_NOVO).performClick()
            ate("a segunda leitura começar") { tentativas.get() == 2 }
            // Passa do tempo mínimo do "Tentando…": como nada respondeu, o aviso e o "Tentando…" ficam.
            Thread.sleep(900)
            waitForIdle()
            assertEquals(1, quantos(ClientesTextos.ERRO_TITULO))
            assertEquals(1, quantos(ClientesTextos.ERRO_TENTANDO))
            // Tocar de novo enquanto tenta não dispara outra leitura.
            onNodeWithText(ClientesTextos.ERRO_TENTANDO).performClick()
            waitForIdle()
            assertEquals(2, tentativas.get())
        }
    }

    @Test
    fun `com o robo desligado a ficha nao manda ligar onde o computador nao liga`() = naCasca {
        irPara("CLIENTES")
        esperarTexto("Bruno Lima")
        onNodeWithText("Bruno Lima").performClick()
        esperarTexto(ROBO_DESLIGADO_NA_FICHA)
        assertEquals(0, quantos(ClientesTextos.STATUS_DESLIGADO_TEXTO))
    }
}
