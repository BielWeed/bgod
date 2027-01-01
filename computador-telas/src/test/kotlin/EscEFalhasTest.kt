import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.barberflow.app.OperationalDataFlows
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.contatos.SEM_CONTATOS_TITULO
import com.barberflow.app.messaging.estadoDoRoboDesligado
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.DADOS_ILEGIVEIS

/** O mesmo caminho da janela: a tecla vai primeiro para o que está na tela; se ninguém usar, vai para o "voltar" da janela. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
private fun ComposeUiTest.apertarEsc(bancada: Bancada) {
    val cena = (this as SkikoComposeUiTest).scene
    runOnIdle {
        val desce = KeyEvent(Key.Escape, KeyEventType.KeyDown)
        if (!cena.sendKeyEvent(desce)) bancada.pilha.tecla(desce)
        cena.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
    }
    waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
class EscEFalhasTest {
    @get:Rule val teto = Timeout.seconds(90)

    private fun ComposeUiTest.abrirFichaDoBruno() {
        irPara("CLIENTES")
        esperarTexto("Bruno Lima")
        onNodeWithText("Bruno Lima").performClick()
        esperarTexto(ClientesTextos.BOTAO_EDITAR)
    }

    @Test
    fun `Esc fecha a ficha, depois volta para Hoje e em Hoje nao faz nada`() = naCasca { bancada ->
        abrirFichaDoBruno()
        apertarEsc(bancada)
        ate("a ficha fechar") { quantos(ClientesTextos.BOTAO_EDITAR) == 0 }
        onNodeWithTag("menu-CLIENTES").assertIsSelected()
        esperarTexto("André Souza")

        apertarEsc(bancada)
        esperarTexto("Marcos Vieira")
        onNodeWithTag("menu-HOJE").assertIsSelected()

        apertarEsc(bancada)
        onNodeWithTag("menu-HOJE").assertIsSelected()
    }

    @Test
    fun `Esc numa pergunta dentro da ficha volta um passo e nao bloqueia ninguem`() = naCasca { bancada ->
        abrirFichaDoBruno()
        onNode(hasText(ClientesTextos.BOTAO_BLOQUEAR)).performClick()
        ate("a pergunta de bloqueio abrir") { quantos(ClientesTextos.CANCELAR) > 0 }
        apertarEsc(bancada)
        ate("a pergunta fechar") { quantos(ClientesTextos.CANCELAR) == 0 }
        esperarTexto(ClientesTextos.BOTAO_EDITAR)
        assertFalse(runBlocking { bancada.db.dao().messagingBinding(idDaConversa("Bruno Lima"))!!.blocked })
    }

    @Test
    fun `Esc volta e leva embora o aviso de falha, como no celular`() = naCasca { bancada ->
        irPara("CLIENTES")
        bancada.quebrarGravacaoEm("messaging_bindings")
        // O cartão de quem pediu o barbeiro: a falha não abre folha, então o Esc já é o "voltar" da casca.
        tocar(hasText(ClientesTextos.BOTAO_DEVOLVER).and(hasContentDescription("Renato", substring = true)))
        esperarTexto(NAO_GRAVOU)
        apertarEsc(bancada)
        onNodeWithTag("menu-HOJE").assertIsSelected()
        assertEquals(0, quantos(NAO_GRAVOU))
    }

    @Test
    fun `Esc fecha a folha de cliente novo sem gravar`() = naCasca(comExemplo = false) { bancada ->
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.BOTAO_CADASTRAR_A_MAO)
        onNodeWithText(ClientesTextos.BOTAO_CADASTRAR_A_MAO).performClick()
        esperarTexto(ClientesTextos.ADICIONAR_CLIENTE)
        apertarEsc(bancada)
        ate("a folha fechar") { quantos(ClientesTextos.ADICIONAR_CLIENTE) == 0 }
        onNodeWithTag("menu-CLIENTES").assertIsSelected()
        assertEquals(0, runBlocking { bancada.db.dao().hasAnyBusinessData() })
    }

    /** Na tela larga o "Novo cliente" vive no alto da lista; a página de quem não tem cadastro não tem botão, e o Esc volta dela. */
    @Test
    fun `quem nao tem cadastro fica na pagina propria, sem Novo cliente, e o Esc volta`() = naCasca { bancada ->
        irPara("CLIENTES")
        esperarTexto("André Souza")
        esperarTexto(ClientesTextos.escreveramNoWhatsApp(3))
        assertEquals(0, quantos("Paulo Henrique"), "quem não é cliente está fora da lista de clientes")
        assertEquals(1, quantos(ClientesTextos.BOTAO_NOVO_CLIENTE))
        onNodeWithText(ClientesTextos.SEM_CADASTRO_TITULO).performClick()
        esperarTexto("Paulo Henrique")
        assertEquals(0, quantos(ClientesTextos.BOTAO_NOVO_CLIENTE))
        apertarEsc(bancada)
        esperarTexto("André Souza")
        assertEquals(0, quantos("Paulo Henrique"))
        onNodeWithTag("menu-CLIENTES").assertIsSelected()
    }

    @Test
    fun `Esc fecha o aviso dos contatos e continua em Clientes`() = naCasca { bancada ->
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.LINK_TRAZER_DOS_CONTATOS)
        onNodeWithText(ClientesTextos.LINK_TRAZER_DOS_CONTATOS).performClick()
        esperarTexto(SEM_CONTATOS_TITULO)
        apertarEsc(bancada)
        ate("o aviso fechar") { quantos(SEM_CONTATOS_TITULO) == 0 }
        onNodeWithTag("menu-CLIENTES").assertIsSelected()
    }

    @Test
    fun `dados ilegiveis dizem a verdade em vez de mostrar um dia livre`() {
        Bancada().use { bancada ->
            runDesktopComposeUiTest(width = 1280, height = 768) {
                var tentativas = 0
                val quebrados = OperationalDataFlows(
                    services = { flow { tentativas++; error("banco ilegível") } },
                    professionals = { emptyFlow() },
                    clients = { emptyFlow() },
                    appointments = { emptyFlow() },
                    workingHours = { emptyFlow() },
                    timeBlocks = { emptyFlow() },
                    messagingBindings = { emptyFlow() },
                    settings = { flowOf(null) },
                )
                setContent { ComCicloDeVida { AppNoComputador(bancada.db, bancada.context, bancada.pilha, quebrados, estado = bancada.gravacoes) } }
                esperarTexto(DADOS_ILEGIVEIS)
                assertEquals(0, quantos("Dia livre por enquanto"))
                val antes = tentativas
                onNodeWithText("Tentar de novo").performClick()
                ate("ler de novo") { tentativas > antes }
                esperarTexto(DADOS_ILEGIVEIS)
            }
        }
    }

    @Test
    fun `o estado do robo vem desligado com as contas do banco, e diz quando nao conseguiu contar`() {
        Bancada().use { bancada ->
            val agora = AGORA_DOS_DESENHOS.toInstant().toEpochMilli()
            val estado = runBlocking { estadoDoRoboDesligado(bancada.db, agora) }
            assertFalse(estado.isActive)
            assertTrue(estado.paused)
            assertEquals(2, estado.pausedConversations)
            assertEquals(1, estado.blockedConversations)
            assertTrue(estado.contagemConferida)
            bancada.db.close()
            val semBanco = runBlocking { estadoDoRoboDesligado(bancada.db, agora) }
            assertFalse(semBanco.contagemConferida)
            assertFalse(semBanco.isActive)
        }
    }
}
