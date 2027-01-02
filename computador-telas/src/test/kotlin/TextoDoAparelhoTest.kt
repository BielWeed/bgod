// No computador quem as telas mandam "tocar" é mandado "clicar". O lado do celular está em TelaLargaTest.
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.barberflow.app.clientesconversas.ErroDaFolha
import com.barberflow.app.ui.shell.LocalTextoDoAparelho
import androidx.compose.ui.test.ExperimentalTestApi
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.messaging.CLIENT_LINKED_ELSEWHERE_MESSAGE
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.paraClique

@OptIn(ExperimentalTestApi::class)
class TextoDoAparelhoTest {
    @get:Rule val teto = Timeout.seconds(120)

    @Test
    fun `as frases de toque das telas viram frases de clique`() {
        for (frase in listOf(
            ClientesTextos.DESLIGAR_MENSAGEM,
            ClientesTextos.STATUS_NAO_CONFERIDO_TEXTO,
            ClientesTextos.STATUS_DUAS_TEXTO,
            ClientesTextos.bloqueadoSemDesfazerAviso("Pessoa Inventada"),
            CLIENT_LINKED_ELSEWHERE_MESSAGE,
        )) {
            val nova = paraClique(frase)
            assertFalse(Regex("\\b[Tt]oque\\b").containsMatchIn(nova), nova)
            assertEquals(frase, nova.replace("Clique ", "Toque ").replace("clique ", "toque "))
        }
    }

    @Test
    fun `nome de gente e outras palavras ficam como estao`() {
        assertEquals("Toque da Silva bloqueado.", paraClique("Toque da Silva bloqueado."))
        assertEquals("Um retoque em tudo", paraClique("Um retoque em tudo"))
        assertEquals("Ana Toque: clique em Novo", paraClique("Ana Toque: toque em Novo"))
        assertEquals("", paraClique(""))
    }

    /** O erro no pé das folhas também passa pela troca; no celular o texto do aparelho é o mesmo de sempre. */
    @Test
    fun `o erro da folha manda clicar no computador e continua tocar no celular`() = runDesktopComposeUiTest {
        setContent {
            ErroDaFolha("Não salvou. Toque em Salvar de novo.")
            CompositionLocalProvider(LocalTextoDoAparelho provides ::paraClique) { ErroDaFolha("Outro erro: toque em Voltar.") }
        }
        onNodeWithText("Não salvou. Toque em Salvar de novo.").assertExists()
        onNodeWithText("Outro erro: clique em Voltar.").assertExists()
    }

    @Test
    fun `dia livre e barbearia vazia mandam clicar`() = naCasca(comExemplo = false) {
        esperarTexto("Clique em Novo agendamento", parte = true)
        assertEquals(0, quantos("Toque", parte = true))
        irPara("BARBEARIA")
        esperarTexto("Nenhum serviço cadastrado ainda. Clique em + Adicionar para começar.")
        esperarTexto("Nenhum profissional cadastrado ainda. Clique em + Adicionar para começar.")
        esperarTexto("Clique em um profissional", parte = true)
        assertEquals(0, quantos("Toque", parte = true))
    }

    /** A faixa de resultado é a mesma do celular: a frase vem pronta da tela e é trocada na hora de mostrar. */
    @Test
    fun `a faixa de profissional salvo manda clicar`() = naCasca(comExemplo = false) {
        irPara("BARBEARIA")
        tocarTexto("+ Adicionar", indice = 1)
        preencher("Nome do profissional", "Pessoa Inventada")
        tocarTexto("Adicionar profissional")
        esperarTexto("Profissional salvo. Clique nele para configurar o expediente.")
        assertEquals(0, quantos("Toque", parte = true))
    }
}
