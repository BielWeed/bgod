import androidx.activity.compose.LocalPilhaDeVoltar
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.content.res.Configuration
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.screens.AgendaScreen
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.ClientesScreen
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.theme.BarberTheme
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** A tela do app SEM a casca do computador: é o que o celular monta, com o valor de fábrica da tela larga. */
@OptIn(ExperimentalTestApi::class)
private fun comoNoCelular(
    tela: @Composable (Bancada, AppData, ScreenHost) -> Unit,
    destinos: MutableList<Destination> = mutableListOf(),
    teste: ComposeUiTest.() -> Unit,
) {
    Bancada().use { bancada ->
        runDesktopComposeUiTest(width = 390, height = 800) {
            val dados = AppData(
                services = emptyList(), professionals = emptyList(), clients = listOf(ClientEntity("x", "Pessoa Inventada", "")),
                appointments = emptyList(), workingHours = emptyList(), timeBlocks = emptyList(), messagingBindings = emptyList(),
                botSettings = null, zone = ZoneId.of("America/Sao_Paulo"),
            )
            val host = ScreenHost(busy = false, execute = {}, navigate = { destinos.add(it) }, onOpenAppointment = {})
            setContent {
                ComCicloDeVida {
                    CompositionLocalProvider(
                        LocalContext provides bancada.context,
                        LocalPilhaDeVoltar provides bancada.pilha,
                        LocalConfiguration provides Configuration(390, 800),
                    ) {
                        BarberTheme { tela(bancada, dados, host) }
                    }
                }
            }
            teste()
        }
    }
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.noAlto(texto: String) {
    esperarTexto(texto)
    val caixa = onNodeWithText(texto).getBoundsInRoot()
    assertTrue(caixa.top < 110.dp, "$texto não está no alto: $caixa")
    // A área das telas vai de 216 (menu) a 1280, com 760 de largura no meio: o botão encosta na direita dela.
    assertTrue(caixa.right > 1050.dp, "$texto não está à direita: $caixa")
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.flutuandoEmbaixo(texto: String) {
    esperarTexto(texto)
    esperarTexto("Instalação")
    val caixa = onNodeWithText(texto).getBoundsInRoot()
    assertTrue(caixa.top > 650.dp, "$texto saiu de baixo no celular: $caixa")
}

@OptIn(ExperimentalTestApi::class)
class TelaLargaTest {
    @get:Rule val teto = Timeout.seconds(90)

    @Test
    fun `no computador a Instalacao so existe no menu`() = naCasca {
        for (aba in listOf("HOJE" to "Marcos Vieira", "AGENDA" to "Semana", "CLIENTES" to "André Souza", "BARBEARIA" to "Corte e barba")) {
            irPara(aba.first)
            esperarTexto(aba.second)
            assertEquals(1, quantos("Instalação"), "sobrou botão Instalação em ${aba.first}")
        }
    }

    @Test
    fun `Novo agendamento fica no alto a direita em Hoje e na Agenda`() = naCasca {
        noAlto("Novo agendamento")
        assertEquals(1, quantos("Novo agendamento"))
        irPara("AGENDA")
        esperarTexto("Semana")
        noAlto("Novo agendamento")
        assertEquals(1, quantos("Novo agendamento"))
    }

    @Test
    fun `Novo cliente fica no alto a direita e abre o cadastro`() = naCasca {
        irPara("CLIENTES")
        esperarTexto("André Souza")
        noAlto(ClientesTextos.BOTAO_NOVO_CLIENTE)
        assertEquals(1, quantos(ClientesTextos.BOTAO_NOVO_CLIENTE))
        onNodeWithText(ClientesTextos.BOTAO_NOVO_CLIENTE).performClick()
        esperarTexto(ClientesTextos.ADICIONAR_CLIENTE)
    }

    @Test
    fun `lista de clientes vazia no computador nao ganha um segundo botao no alto`() = naCasca(comExemplo = false) {
        irPara("CLIENTES")
        esperarTexto(ClientesTextos.VAZIO_TODOS_TITULO)
        assertEquals(0, quantos(ClientesTextos.BOTAO_NOVO_CLIENTE))
    }

    @Test
    fun `no celular Hoje continua com a pilula e o botao flutuando`() =
        comoNoCelular({ b, dados, host -> HojeScreen(b.db, dados, host) }) { flutuandoEmbaixo("Novo agendamento") }

    @Test
    fun `no celular a Agenda continua com a pilula e o botao flutuando`() =
        comoNoCelular({ b, dados, host -> AgendaScreen(b.db, dados, host) }) { flutuandoEmbaixo("Novo agendamento") }

    @Test
    fun `no celular Clientes continua com a pilula e o botao flutuando`() =
        comoNoCelular({ b, dados, host -> ClientesScreen(b.db, dados, host) }) { flutuandoEmbaixo(ClientesTextos.BOTAO_NOVO_CLIENTE) }

    @Test
    fun `no celular o Ligar da Hoje continua levando a Clientes`() {
        val destinos = mutableListOf<Destination>()
        comoNoCelular({ b, dados, host -> HojeScreen(b.db, dados, host) }, destinos) {
            esperarTexto("Robô desligado no WhatsApp")
            onNodeWithText("Robô desligado no WhatsApp").performClick()
            waitForIdle()
            assertEquals(listOf<Destination>(Destination.Tab(MainTab.CLIENTES)), destinos)
        }
    }

    @Test
    fun `no celular o dia livre continua mandando tocar`() =
        comoNoCelular({ b, dados, host -> HojeScreen(b.db, dados, host) }) {
            esperarTexto("Toque em Novo agendamento", parte = true)
            assertEquals(0, quantos("Clique", parte = true))
        }

    @Test
    fun `no celular a Barbearia continua mandando tocar`() =
        comoNoCelular({ b, dados, host -> BarbeariaScreen(b.db, dados, host) }) {
            esperarTexto("Toque em um profissional", parte = true)
            esperarTexto("Toque em + Adicionar", parte = true)
            assertEquals(0, quantos("Clique", parte = true))
        }

    @Test
    fun `no celular a Barbearia continua com a pilula`() =
        comoNoCelular({ b, dados, host -> BarbeariaScreen(b.db, dados, host) }) { esperarTexto("Instalação") }
}
