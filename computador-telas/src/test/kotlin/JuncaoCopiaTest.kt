// A junção da cópia de segurança com o robô: parada que não se confirma não restaura, o Ligar fica preso durante a troca e
// volta depois, dê certo ou não. Nenhum teste daqui liga robô ou ponte.
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.barberflow.app.messaging.usarRobo
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import ligacao.Ativacao
import ligacao.Energia
import ligacao.EstadoDoMotor
import ligacao.Licenca
import ligacao.MotorDoRobo
import ligacao.ROBO_RESTAURANDO
import ligacao.RoboDaJanela
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.BOTAO_CANCELAR
import telas.BOTAO_RESTAURAR
import telas.BOTAO_RESTAURAR_COPIA
import telas.COPIA_TITULO
import telas.CopiaDeSeguranca
import telas.CopiasNaJanela
import telas.EscolhaDeArquivo
import telas.paraORobo
import telas.restaurarComORoboPreso

/** Só anota a ordem dos pedidos. [parou] é o que a parada responde. */
private class RoboQueAnota(private val parou: Boolean) : RoboDaJanela {
    val pedidos = CopyOnWriteArrayList<String>()
    override val estado = MutableStateFlow(EstadoDoMotor())

    override suspend fun pararEEsperar(): Boolean = parou.also { pedidos.add("parar") }
    override fun segurarOLigar(): AutoCloseable {
        pedidos.add("segurar")
        return AutoCloseable { pedidos.add("soltar") }
    }

    override suspend fun ligar(): String? = null
    override suspend fun desligar(): String? = null
    override fun pedirParaDesligar() = Unit
    override suspend fun tentarDeNovo(): String? = null
    override suspend fun naoDeixarDormir(): String? = null
    override suspend fun encerrar(): Boolean = true
}

/** Uma cópia de outra loja, em que o corte tem outro nome: restaurada, o nome muda. */
private fun comCopiaDeOutraLoja(teste: (File) -> Unit) {
    val usuario = Files.createTempDirectory("barberflow-juncao-copia-").toFile()
    try {
        val arquivo = File(usuario, "outra-loja.json")
        Bancada().use { origem ->
            runBlocking {
                origem.db.dao().saveService(origem.db.dao().service("corte")!!.copy(name = "Corte da loja nova"))
                assertTrue(CopiaDeSeguranca(origem.db, origem.context, SEM_ROBO).fazerCopia(arquivo).deuCerto)
            }
        }
        teste(arquivo)
    } finally {
        usuario.deleteRecursively()
    }
}

private fun Bancada.nomeDoCorte() = runBlocking { db.dao().service("corte")?.name }

private fun CopiaDeSeguranca.guardouAntes() =
    pastaDasCopias.listFiles().orEmpty().any { it.name.startsWith("antes-de-restaurar-") }

class JuncaoCopiaTest {
    @get:Rule val teto = Timeout.seconds(150)

    @Test
    fun `parada que devolve falso - a restauracao nao acontece e o Ligar volta`() = comCopiaDeOutraLoja { arquivo ->
        Bancada().use { bancada ->
            val robo = RoboQueAnota(parou = false)
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, paraORobo(robo))
            val antes = retrato(bancada.db)

            val resposta = runBlocking { restaurarComORoboPreso(copia, robo, arquivo) }

            assertFalse(resposta.deuCerto, resposta.mensagem)
            assertTrue(resposta.mensagem.startsWith("Não deu para parar o robô."), resposta.mensagem)
            assertEquals(antes, retrato(bancada.db))
            assertFalse(copia.guardouAntes(), "chegou à troca com o robô sem parar")
            assertEquals(listOf("segurar", "parar", "soltar"), robo.pedidos.toList())
        }
    }

    @Test
    fun `restauracao que falha devolve o Ligar, antes ou depois de parar o robo`() = comCopiaDeOutraLoja { arquivo ->
        Bancada().use { bancada ->
            val robo = RoboQueAnota(parou = true)
            val ruim = File(arquivo.parentFile, "ruim.json").apply { writeText("isto não é uma cópia") }
            val copia = CopiaDeSeguranca(bancada.db, bancada.context, paraORobo(robo), antesDeGravar = { error("queda") })

            assertFalse(runBlocking { restaurarComORoboPreso(copia, robo, ruim) }.deuCerto)
            assertEquals(listOf("segurar", "soltar"), robo.pedidos.toList())

            robo.pedidos.clear()
            assertFalse(runBlocking { restaurarComORoboPreso(copia, robo, arquivo) }.deuCerto)
            assertEquals(listOf("segurar", "parar", "soltar"), robo.pedidos.toList())
            assertEquals("Corte", bancada.nomeDoCorte())
        }
    }

    @Test
    fun `com o robo de verdade da janela, Ligar no meio da troca e recusado e depois volta a valer`() =
        comCopiaDeOutraLoja { arquivo ->
            Bancada().use { bancada ->
                // A recusa fixa impede que este teste ligue qualquer coisa: fora da restauração é ela que responde.
                val motor = MotorDoRobo(
                    bancada.db, bancada.context, null, Ativacao({ Licenca(true) }, { true }),
                    energia = object : Energia {
                        override fun manter() = false
                        override fun soltar() = Unit
                    },
                    recusa = "recusado neste teste",
                    pegarTrava = { AutoCloseable {} },
                )
                var noMeio: String? = null
                val copia = CopiaDeSeguranca(
                    bancada.db, bancada.context, paraORobo(motor),
                    antesDeGravar = { noMeio = runBlocking { motor.ligar() } },
                )

                val resposta = runBlocking { restaurarComORoboPreso(copia, motor, arquivo) }

                assertTrue(resposta.deuCerto, resposta.mensagem)
                assertEquals(ROBO_RESTAURANDO, noMeio)
                assertEquals("recusado neste teste", runBlocking { motor.ligar() })
                assertEquals("Corte da loja nova", bancada.nomeDoCorte())
                runBlocking { motor.encerrar() }
            }
        }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `o cartao da copia usa o robo desta janela`() = comCopiaDeOutraLoja { arquivo ->
        Bancada().use { bancada ->
            val robo = RoboQueAnota(parou = false)
            val escolha = object : EscolhaDeArquivo {
                override suspend fun ondeSalvar(nomeSugerido: String): File? = null
                override suspend fun qualAbrir(): File? = arquivo
            }
            val copias = CopiasNaJanela(CopiaDeSeguranca(bancada.db, bancada.context, paraORobo(robo)), escolha)
            usarRobo(bancada.context, robo).use {
                runDesktopComposeUiTest(width = 1280, height = 768) {
                    setContent {
                        ComCicloDeVida {
                            AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes, copias = copias)
                        }
                    }
                    irPara("INSTALACAO")
                    esperarTexto(COPIA_TITULO)
                    onNode(hasText(BOTAO_RESTAURAR_COPIA) and hasClickAction()).performScrollTo().performClick()
                    ate("a pergunta") { quantos(BOTAO_CANCELAR) > 0 }
                    onNode(hasText(BOTAO_RESTAURAR) and hasClickAction()).performScrollTo().performClick()
                    esperarTexto("Não deu para parar o robô.", parte = true)
                }
            }
            assertEquals(listOf("segurar", "parar", "soltar"), robo.pedidos.toList())
            assertEquals("Corte", bancada.nomeDoCorte())
        }
    }
}
