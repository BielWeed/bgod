import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.contatos.OrigemCliente
import com.barberflow.app.contatos.encodeOrigem
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ROBO_NAO_LIGA_AQUI
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import telas.BLOQUEADOS_VAZIO_NO_COMPUTADOR
import telas.NOME_REPETIDO_NO_COMPUTADOR
import telas.RECONHECE_NO_COMPUTADOR
import telas.VAZIO_COM_SEM_CADASTRO_NO_COMPUTADOR
import telas.VAZIO_NO_COMPUTADOR
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

@OptIn(ExperimentalTestApi::class)
class CascaTest {
    @get:Rule val teto = Timeout.seconds(90)

    @Test
    fun `Hoje mostra o dia do banco de exemplo e diz que o robo esta desligado`() = naCasca {
        esperarTexto("Marcos Vieira")
        esperarTexto("R$ 425", parte = true)
        esperarTexto("2 já passaram · 6 pela frente")
        esperarTexto("Robô desligado no WhatsApp")
        esperarTexto("2 conversas precisam de você")
        esperarTexto("QUARTA, 6 DE JANEIRO")
        onNodeWithTag("menu-HOJE").assertIsSelected()
    }

    @Test
    fun `Clientes lista quem esta no banco`() = naCasca {
        irPara("CLIENTES")
        esperarTexto("André Souza")
        esperarTexto("Trazido dos contatos")
        esperarTexto(ClientesTextos.ROBO_DESLIGADO)
        esperarTexto("12 CADASTRADOS")
        onNodeWithTag("menu-CLIENTES").assertIsSelected()
    }

    @Test
    fun `o menu navega ate a Instalacao e volta`() = naCasca {
        irPara("INSTALACAO")
        esperarTexto("3 passos rápidos.")
        onNodeWithTag("menu-INSTALACAO").assertIsSelected()
        assertEquals(0, quantos("Marcos Vieira"), "Hoje continuou atrás da Instalação")
        irPara("HOJE")
        esperarTexto("Marcos Vieira")
        assertEquals(0, quantos("3 passos rápidos."))
    }

    @Test
    fun `um horario tocado na Hoje abre a folha de remarcar e cancelar`() = naCasca {
        esperarTexto("Marcos Vieira")
        onNodeWithText("Marcos Vieira").performClick()
        esperarTexto("Cancelar agendamento")
        esperarTexto("Remarcar horário")
    }

    @Test
    fun `a busca filtra e a ficha abre`() = naCasca {
        irPara("CLIENTES")
        esperarTexto("André Souza")
        onNode(hasSetTextAction()).performTextInput("bruno")
        ate("André saiu da lista") { quantos("André Souza") == 0 }
        onNodeWithText("Bruno Lima").performClick()
        esperarTexto(ClientesTextos.BOTAO_DEVOLVER)
        esperarTexto(ClientesTextos.BOTAO_EDITAR)
    }

    @Test
    fun `Devolver ao robo na ficha grava no banco`() = naCasca { bancada ->
        fun bruno() = runBlocking { bancada.db.dao().messagingBindings().first().single { it.clientId == "bruno" } }
        assertTrue(bruno().paused)
        irPara("CLIENTES")
        esperarTexto("Bruno Lima")
        onNodeWithText("Bruno Lima").performClick()
        esperarTexto(ClientesTextos.BOTAO_DEVOLVER)
        // Há outro "Devolver ao robô" atrás da folha (o cartão de quem pediu o barbeiro); o da ficha não leva o nome.
        onNode(hasText(ClientesTextos.BOTAO_DEVOLVER).and(hasContentDescription("Renato", substring = true).not())).performClick()
        ate("conversa devolvida no banco") { !bruno().paused }
    }

    @Test
    fun `o cartao de conversas abre Clientes no filtro Com voce`() = naCasca {
        esperarTexto("Conversas esperando você")
        onNodeWithText("Conversas esperando você").performClick()
        esperarTexto("Bruno Lima")
        ate("filtro Com você sem os outros") { quantos("André Souza") == 0 }
        onNodeWithTag("menu-CLIENTES").assertIsSelected()
    }

    @Test
    fun `o computador nao oferece trazer nem bloquear dos contatos`() = naCasca {
        irPara("CLIENTES")
        esperarTexto("André Souza")
        assertEquals(0, quantos(ClientesTextos.LINK_TRAZER_DOS_CONTATOS))
        onNodeWithContentDescription(ClientesTextos.FILTRO_BLOQUEADOS, substring = true).performClick()
        esperarTexto(ClientesTextos.BLOQUEADOS_LEGENDA)
        esperarTexto("Rodrigo Alves")
        assertEquals(0, quantos(ClientesTextos.LINK_BLOQUEAR_DOS_CONTATOS))
    }

    @Test
    fun `sem ninguem bloqueado o computador tambem nao oferece os contatos`() = naCasca(comExemplo = false) { bancada ->
        runBlocking { bancada.db.dao().saveClient(ClientEntity("c1", "Pessoa Inventada", "", null)) }
        irPara("CLIENTES")
        esperarTexto("Pessoa Inventada")
        onNodeWithContentDescription(ClientesTextos.FILTRO_BLOQUEADOS, substring = true).performClick()
        esperarTexto(ClientesTextos.VAZIO_BLOQUEADOS_TITULO)
        esperarTexto(BLOQUEADOS_VAZIO_NO_COMPUTADOR)
        assertEquals(0, quantos(ClientesTextos.LINK_BLOQUEAR_DOS_CONTATOS))
    }

    @Test
    fun `a ficha de quem veio dos contatos nao promete reler a agenda`() = naCasca {
        irPara("CLIENTES")
        esperarTexto("André Souza")
        onNodeWithText("André Souza").performClick()
        esperarTexto(RECONHECE_NO_COMPUTADOR)
        esperarTexto(NOME_REPETIDO_NO_COMPUTADOR)
        assertEquals(0, quantos(ClientesTextos.DICA_VARIOS_COM_ESTE_NOME))
        assertEquals(0, quantos(ClientesTextos.RECONHECE_PELO_NOME))
        assertEquals(0, quantos(ClientesTextos.DICA_NOME_REPETIDO))
    }

    /** No computador a conversa é achada só pelo nome: com homônimo, esperar a mensagem e bloquear pegaria os dois. */
    @Test
    fun `com homonimo a ficha avisa que bloquear pegaria todas`() = naCasca(comExemplo = false) { bancada ->
        val origem = encodeOrigem(OrigemCliente.Contatos("Nome Igual"))
        runBlocking {
            bancada.db.dao().saveClient(ClientEntity("c1", "Pessoa Um", "", origem))
            bancada.db.dao().saveClient(ClientEntity("c2", "Pessoa Dois", "", origem))
        }
        irPara("CLIENTES")
        esperarTexto("Pessoa Um")
        onNodeWithText("Pessoa Um").performClick()
        esperarTexto(ClientesTextos.DICA_VARIOS_COM_ESTE_NOME)
        assertEquals(0, quantos(NOME_REPETIDO_NO_COMPUTADOR))
    }

    @Test
    fun `lista vazia no computador aponta a copia do celular e o cadastro a mao`() = naCasca(comExemplo = false) {
        irPara("CLIENTES")
        esperarTexto(VAZIO_NO_COMPUTADOR)
        esperarTexto(ClientesTextos.BOTAO_CADASTRAR_A_MAO)
        assertEquals(0, quantos(ClientesTextos.VAZIO_TODOS_TEXTO))
        assertEquals(0, quantos(ClientesTextos.LINK_TRAZER_DOS_CONTATOS))
    }

    @Test
    fun `lista vazia com gente sem cadastro tambem nao fala em contatos`() = naCasca(comExemplo = false) { bancada ->
        runBlocking {
            bancada.db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = idDaConversa("Pessoa Inventada"), displayLabel = "Pessoa Inventada", clientId = null,
                    paused = false, lastSeenAt = AGORA_DOS_DESENHOS.toInstant().toEpochMilli(),
                ),
            )
        }
        irPara("CLIENTES")
        esperarTexto(VAZIO_COM_SEM_CADASTRO_NO_COMPUTADOR)
        assertEquals(0, quantos(ClientesTextos.VAZIO_TODOS_TEXTO_COM_SEM_CADASTRO))
        assertEquals(0, quantos(ClientesTextos.LINK_TRAZER_DOS_CONTATOS))
    }

    @Test
    fun `a chave do robo diz que ainda nao liga e continua desligada`() = naCasca {
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.ROBO_DESLIGADO)
        onNodeWithContentDescription(ClientesTextos.DESCRICAO_CHAVE).assertIsOff().performClick()
        esperarTexto(ROBO_NAO_LIGA_AQUI)
        onNodeWithContentDescription(ClientesTextos.DESCRICAO_CHAVE).assertIsOff()
    }

    @Test
    fun `banco vazio - Hoje diz dia livre e Clientes diz que nao ha ninguem`() = naCasca(comExemplo = false) {
        esperarTexto("Dia livre por enquanto")
        assertEquals(0, quantos("Conversas esperando você"))
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.VAZIO_TODOS_TITULO)
    }

    @Test
    fun `cadastrar um cliente a mao grava no banco`() = naCasca(comExemplo = false) { bancada ->
        fun clientes() = runBlocking { bancada.db.dao().clients().first() }
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.BOTAO_CADASTRAR_A_MAO)
        onNodeWithText(ClientesTextos.BOTAO_CADASTRAR_A_MAO).performClick()
        esperarTexto(ClientesTextos.ADICIONAR_CLIENTE)
        onNode(hasSetTextAction().and(hasText(ClientesTextos.CAMPO_NOME))).performTextInput("Pessoa Inventada")
        onNodeWithText(ClientesTextos.ADICIONAR_CLIENTE).performClick()
        ate("cliente gravado") { clientes().any { it.name == "Pessoa Inventada" } }
        esperarTexto("Pessoa Inventada")
        assertEquals(1, clientes().size)
    }
}
