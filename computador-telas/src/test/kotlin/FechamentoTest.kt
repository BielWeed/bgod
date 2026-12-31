// Fechar a janela no meio de uma gravação: ela termina antes de o banco fechar, e nada fica preso para sempre.
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.room.withTransaction
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.ui.operationalExecute
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.Fechamento
import telas.fecharComLimite

@OptIn(ExperimentalTestApi::class)
class FechamentoTest {
    @get:Rule val teto = Timeout.seconds(90)

    @Test
    fun `sem gravacao o X fecha na hora, e o segundo clique nao fecha de novo`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val fechou = AtomicInteger()
        val fechamento = Fechamento(escopo, { false }, { fechou.incrementAndGet() })
        fechamento.pedir()
        assertEquals(1, fechou.get())
        fechamento.pedir()
        assertEquals(1, fechou.get())
        escopo.cancel()
    }

    /**
     * A gravação roda no escopo "da janela", que fechar cancela (como a janela saindo). Sem a espera, a transação cancelada
     * no meio é desfeita e o cliente não chega ao disco.
     */
    @Test
    fun `com gravacao em curso o X espera ela terminar e o que foi gravado esta no disco`() {
        Bancada(comExemplo = false).use { bancada ->
            val janela = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val quemFecha = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val estado = OperationalExecutionState()
            val execute = operationalExecute(
                scope = janela,
                onBusyChange = estado::onBusyChange,
                onFeedback = { _, _ -> },
                inFlight = estado.inFlight,
            )
            val escreveu = CompletableDeferred<Unit>()
            val solta = CompletableDeferred<Unit>()
            execute {
                bancada.db.withTransaction {
                    bancada.db.dao().saveClient(ClientEntity("cliente", "Cliente Inventado", ""))
                    escreveu.complete(Unit)
                    solta.await()
                }
                "gravado"
            }
            val fechou = AtomicInteger()
            val fechamento = Fechamento(quemFecha, estado.inFlight::get, { janela.cancel(); fechou.incrementAndGet() })
            runBlocking {
                withTimeout(10_000) { escreveu.await() }
                fechamento.pedir()
                fechamento.pedir()
                delay(300)
                assertEquals(0, fechou.get(), "fechou no meio da gravação")
                solta.complete(Unit)
                withTimeout(10_000) { while (fechou.get() == 0) delay(10) }
                delay(100)
            }
            assertEquals(1, fechou.get())
            assertFalse(estado.inFlight.get())
            assertEquals(1, bancada.doDisco { it.dao().clients().first().size })
            quemFecha.cancel()
        }
    }

    @Test
    fun `gravacao que nunca termina nao segura a janela para sempre`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val fechou = CountDownLatch(1)
        Fechamento(escopo, { true }, { fechou.countDown() }, limiteMs = 200).pedir()
        assertEquals(1L, fechou.count, "fechou antes do limite")
        assertTrue(fechou.await(5, TimeUnit.SECONDS))
        escopo.cancel()
    }

    @Test
    fun `fechar que nao volta e largado, e fechar rapido nao`() {
        assertTrue(fecharComLimite(5_000) {})
        val nunca = CountDownLatch(1)
        assertFalse(fecharComLimite(200) { nunca.await() })
        nunca.countDown()
    }

    /** O X olha o estado que a janela entrega às telas: se as gravações usassem outro, ele nunca as veria. */
    @Test
    fun `as gravacoes das telas aparecem no estado que a janela entregou`() {
        Bancada(comExemplo = false).use { bancada ->
            val estado = OperationalExecutionState()
            val solta = CompletableDeferred<Unit>()
            val preso = CompletableDeferred<Unit>()
            var outro: Job? = null
            try {
                runDesktopComposeUiTest(width = 1280, height = 768) {
                    setContent {
                        ComCicloDeVida { AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = estado) }
                    }
                    irPara("CLIENTES")
                    esperarTexto(ClientesTextos.BOTAO_CADASTRAR_A_MAO)
                    onNodeWithText(ClientesTextos.BOTAO_CADASTRAR_A_MAO).performClick()
                    esperarTexto(ClientesTextos.ADICIONAR_CLIENTE)
                    onNode(hasSetTextAction().and(hasText(ClientesTextos.CAMPO_NOME))).performTextInput("Pessoa Inventada")
                    // Depois de as telas lerem (o Room precisa da escrita para ligar os avisos de mudança), segura a única
                    // escrita do banco: a gravação da tela fica esperando a vez dela.
                    outro = CoroutineScope(Dispatchers.IO).launch {
                        bancada.db.withTransaction {
                            preso.complete(Unit)
                            solta.await()
                        }
                    }
                    runBlocking { withTimeout(10_000) { preso.await() } }
                    assertFalse(estado.inFlight.get())
                    onNodeWithText(ClientesTextos.ADICIONAR_CLIENTE).performClick()
                    ate("a gravação aparecer no estado") { estado.inFlight.get() }
                    solta.complete(Unit)
                    ate("a gravação terminar") { !estado.inFlight.get() }
                }
            } finally {
                solta.complete(Unit)
                runBlocking { outro?.join() }
            }
            assertEquals(1, bancada.doDisco { it.dao().clients().first().size })
        }
    }
}
