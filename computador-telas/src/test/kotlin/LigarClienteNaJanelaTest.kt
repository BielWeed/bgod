// Os dois caminhos da tela para ligar a conversa daqui a um cliente, com a pergunta antes. Só dados inventados.
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import ligacao.identidadeDoAviso
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

private const val CADASTRADA = "Joana Inventada"
private const val QUEM_ESCREVE = "Joaninha"
private const val PERGUNTA = "Ligar a este cliente?"
private val DO_CELULAR = "wa:" + "a".repeat(64)
private val AQUI = identidadeDoAviso(QUEM_ESCREVE)
private val AGORA = AGORA_DOS_DESENHOS.toInstant().toEpochMilli()

private fun semear(bancada: Bancada, doRobo: ClientEntity?) = runBlocking {
    val dao = bancada.db.dao()
    dao.saveClient(ClientEntity("joana", CADASTRADA, "+5511900000001"))
    doRobo?.let { dao.saveClient(it) }
    dao.saveMessagingBinding(MessagingBindingEntity(DO_CELULAR, CADASTRADA, "joana", paused = false, lastSeenAt = AGORA - 86_400_000))
    dao.saveMessagingBinding(MessagingBindingEntity(AQUI, QUEM_ESCREVE, doRobo?.id, paused = false, lastSeenAt = AGORA - 60_000))
}

private fun conversasDe(bancada: Bancada) = runBlocking { bancada.db.clientesDao().allMessagingBindings() }
    .associate { it.conversationId to it.clientId }

/** A lista ignora por 0,5 s o toque logo depois de uma página abrir (o segundo toque de um toque duplo). */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.passarATravaDoToque() {
    Thread.sleep(700)
    waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.escolherEConfirmar(bancada: Bancada) {
    ate("lista de clientes para escolher") {
        onAllNodes(hasText(CADASTRADA) and isSelectable()).fetchSemanticsNodes().isNotEmpty()
    }
    waitForIdle()
    val antes = conversasDe(bancada)
    onNode(hasText(CADASTRADA) and isSelectable()).performClick()
    onNode(hasText(ClientesTextos.CONFIRMAR) and hasClickAction()).performClick()

    esperarTexto(PERGUNTA)
    esperarTexto("passa a ver os horários de $CADASTRADA", parte = true)
    assertEquals(antes, conversasDe(bancada), "antes do sim nada muda")

    // A pergunta pode abrir antes de a leitura terminar de vez: o botão só vale quando habilita.
    val ligar = hasText("Ligar") and hasClickAction()
    ate("botão Ligar livre") { onAllNodes(ligar and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    onNode(ligar).performClick()
    ate("conversa ligada") { conversasDe(bancada) == mapOf(AQUI to "joana") }
}

class LigarClienteNaJanelaTest {
    @get:Rule val prazo: Timeout = Timeout.seconds(120)

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `É um cliente que já tenho pergunta antes e liga`() = naCasca(comExemplo = false) { bancada ->
        semear(bancada, doRobo = null)
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.SEM_CADASTRO_TITULO)
        onNodeWithText(ClientesTextos.SEM_CADASTRO_TITULO).performClick()
        esperarTexto(QUEM_ESCREVE)
        passarATravaDoToque()
        onNodeWithText(QUEM_ESCREVE).performClick()
        esperarTexto(ClientesTextos.BOTAO_JA_TENHO)
        onNodeWithText(ClientesTextos.BOTAO_JA_TENHO).performClick()

        escolherEConfirmar(bancada)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `Corrigir, É outro cliente, pergunta antes e liga`() = naCasca(comExemplo = false) { bancada ->
        semear(bancada, doRobo = ClientEntity("novo", QUEM_ESCREVE, "", source = "whatsapp"))
        irPara("CLIENTES")
        esperarTexto(QUEM_ESCREVE)
        passarATravaDoToque()
        onNodeWithText(QUEM_ESCREVE).performClick()
        val corrigir = "${ClientesTextos.CORRIGIR}: $QUEM_ESCREVE"
        ate("botão Corrigir") { onAllNodes(hasContentDescription(corrigir)).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onNodeWithContentDescription(corrigir).performClick()
        esperarTexto(ClientesTextos.OUTRO_CLIENTE)
        onNodeWithText(ClientesTextos.OUTRO_CLIENTE).performClick()

        escolherEConfirmar(bancada)
    }
}
