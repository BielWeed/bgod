// O cartão de cópia na Instalação, com uma janela de escolher arquivo de mentira.
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.BOTAO_CANCELAR
import telas.BOTAO_FAZER_COPIA
import telas.BOTAO_RESTAURAR
import telas.BOTAO_RESTAURAR_COPIA
import telas.COPIA_TITULO
import telas.CopiaDeSeguranca
import telas.CopiasNaJanela
import telas.EscolhaDeArquivo
import telas.Fechamento
import telas.SituacaoDoFechamento

private class EscolhaDeMentira(var salvar: File? = null, var abrir: File? = null) : EscolhaDeArquivo {
    val pedidos = CopyOnWriteArrayList<String>()

    override suspend fun ondeSalvar(nomeSugerido: String): File? {
        pedidos.add("salvar $nomeSugerido")
        return salvar
    }

    override suspend fun qualAbrir(): File? {
        pedidos.add("abrir")
        return abrir
    }
}

@OptIn(ExperimentalTestApi::class)
private fun comCartao(teste: ComposeUiTest.(Bancada, EscolhaDeMentira, File) -> Unit) {
    val usuario = Files.createTempDirectory("barberflow-usuario-").toFile()
    try {
        Bancada().use { bancada ->
            val escolha = EscolhaDeMentira()
            val copias = CopiasNaJanela(CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO), escolha)
            runDesktopComposeUiTest(width = 1280, height = 768) {
                setContent {
                    ComCicloDeVida {
                        AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes, copias = copias)
                    }
                }
                irPara("INSTALACAO")
                esperarTexto(COPIA_TITULO)
                teste(bancada, escolha, usuario)
            }
        }
    } finally {
        usuario.deleteRecursively()
    }
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.clicar(rotulo: String) {
    ate("botão $rotulo livre") { quantos(rotulo) > 0 }
    onNode(hasText(rotulo) and hasClickAction()).performScrollTo().performClick()
    waitForIdle()
}

class CartaoDaCopiaTest {
    @get:Rule val prazo: Timeout = Timeout.seconds(120)

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `fazer cópia grava onde a pessoa escolheu e diz o lugar`() = comCartao { bancada, escolha, usuario ->
        // Abrir o programa já faz a cópia do dia.
        ate("cópia do dia") {
            File(bancada.pasta, "copias").listFiles().orEmpty().any { it.name.startsWith("automatica-") && it.name.endsWith(".json") }
        }
        escolha.salvar = File(usuario, "minha.json")
        clicar(BOTAO_FAZER_COPIA)
        esperarTexto("Cópia guardada em:", parte = true)
        assertEquals(listOf("salvar barber-flow-dados.json"), escolha.pedidos.toList())
        assertTrue(File(usuario, "minha.json").readText().startsWith("""{"application":"Barber Flow""""))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `desistir na janela do Windows não faz nada`() = comCartao { bancada, escolha, usuario ->
        clicar(BOTAO_FAZER_COPIA)
        clicar(BOTAO_RESTAURAR_COPIA)
        ate("duas escolhas") { escolha.pedidos.size == 2 }
        assertEquals(0, quantos("Cópia guardada em:", parte = true))
        assertEquals(0, quantos(BOTAO_CANCELAR))
        assertEquals(emptyList<String>(), usuario.list().orEmpty().toList())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `arquivo que não serve diz o motivo sem perguntar nada`() = comCartao { _, escolha, usuario ->
        escolha.abrir = File(usuario, "outro.json").apply { writeText("""{"application":"Lava em Dia"}""") }
        clicar(BOTAO_RESTAURAR_COPIA)
        esperarTexto("Arquivo não é uma cópia do Barber Flow. Nada foi alterado.")
        assertEquals(0, quantos(BOTAO_CANCELAR))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `restaurar pergunta antes, troca os dados e as telas releem`() = comCartao { bancada, escolha, usuario ->
        val arquivo = File(usuario, "loja.json")
        Bancada().use { origem ->
            runBlocking {
                origem.db.dao().saveService(origem.db.dao().service("corte")!!.copy(name = "Corte da loja nova"))
                assertTrue(CopiaDeSeguranca(origem.db, origem.context, SEM_ROBO).fazerCopia(arquivo).deuCerto)
            }
        }
        // A tela já mostrou o nome antigo: é ela que precisa reler depois.
        irPara("BARBEARIA")
        esperarTexto("Corte e barba", parte = true)
        assertEquals(0, quantos("Corte da loja nova", parte = true))
        irPara("INSTALACAO")
        escolha.abrir = arquivo

        clicar(BOTAO_RESTAURAR_COPIA)
        esperarTexto("O robô fica desligado e não volta sozinho.", parte = true)
        clicar(BOTAO_CANCELAR)
        assertEquals(0, quantos("O robô fica desligado e não volta sozinho.", parte = true))
        assertEquals("Corte", runBlocking { bancada.db.dao().service("corte")?.name })

        clicar(BOTAO_RESTAURAR_COPIA)
        clicar(BOTAO_RESTAURAR)
        esperarTexto("Cópia restaurada.", parte = true)
        assertEquals("Corte da loja nova", runBlocking { bancada.db.dao().service("corte")?.name })
        irPara("BARBEARIA")
        esperarTexto("Corte da loja nova", parte = true)
    }

    @Test
    fun `o X espera a restauração mesmo passando do prazo`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val restaurando = AtomicBoolean(true)
        val fechou = AtomicInteger()
        // A restauração roda dentro de uma gravação da tela: as duas acabam juntas.
        val fechamento =
            Fechamento(escopo, restaurando::get, { fechou.incrementAndGet() }, limiteMs = 100, semPrazo = restaurando::get)
        fechamento.pedir()
        Thread.sleep(700)
        assertEquals(0, fechou.get(), "cortou a restauração")
        restaurando.set(false)
        val limite = System.nanoTime() + 5_000_000_000L
        while (fechou.get() == 0 && System.nanoTime() < limite) Thread.sleep(20)
        assertEquals(1, fechou.get())
        escopo.cancel()
    }

    @Test
    fun `nem uma restauração travada deixa o programa sem fechar`() {
        val escopo = CoroutineScope(Dispatchers.Default)
        val fechou = AtomicInteger()
        val fechamento =
            Fechamento(escopo, { true }, { fechou.incrementAndGet() }, limiteMs = 100, semPrazo = { true }, limiteSemPrazoMs = 300)
        fechamento.pedir()
        val limite = System.nanoTime() + 5_000_000_000L
        while (fechamento.situacao != SituacaoDoFechamento.TALVEZ_NAO_SALVOU && System.nanoTime() < limite) Thread.sleep(20)
        assertEquals(SituacaoDoFechamento.TALVEZ_NAO_SALVOU, fechamento.situacao)
        assertEquals(0, fechou.get(), "fechou calado")
        fechamento.fecharAssimMesmo()
        assertEquals(1, fechou.get())
        escopo.cancel()
    }
}
