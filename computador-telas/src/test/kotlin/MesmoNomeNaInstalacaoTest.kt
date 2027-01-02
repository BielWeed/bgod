// O aviso de mesmo nome na Instalação: sem nome de ninguém, e o "Já conferi" o tira.
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import ligacao.AvisoDeMesmoNome
import ligacao.EstadoDoMotor
import ligacao.RoboDaJanela
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador
import telas.InstalacaoDeVerdade

private const val NOME_REPETIDO = "Zulmira Teixeira"

private class RoboSemNada : RoboDaJanela {
    override val estado = MutableStateFlow(EstadoDoMotor())
    override suspend fun ligar(): String? = null
    override suspend fun desligar(): String? = null
    override suspend fun pararEEsperar(): Boolean = true
    override fun segurarOLigar(): AutoCloseable = AutoCloseable {}
    override fun pedirParaDesligar() = Unit
    override suspend fun tentarDeNovo(): String? = null
    override suspend fun naoDeixarDormir(): String? = null
    override suspend fun encerrar(): Boolean = true
}

@OptIn(ExperimentalTestApi::class)
class MesmoNomeNaInstalacaoTest {
    @get:Rule val teto = Timeout.seconds(120)

    private fun semear(bancada: Bancada, pares: Int) = runBlocking {
        for (i in 1..pares) {
            val nome = "$NOME_REPETIDO $i"
            bancada.db.dao().saveClient(ClientEntity("antigo$i", nome, "34999990000"))
            bancada.db.dao().saveClient(ClientEntity("novo$i", nome, "", source = "whatsapp", nameConfirmed = false))
            bancada.db.dao().saveMessagingBinding(
                MessagingBindingEntity(idDaConversa(nome), nome, "novo$i", paused = false, lastSeenAt = 1_000),
            )
        }
    }

    private fun naInstalacao(pares: Int, frase: String) {
        Bancada(comExemplo = false).use { bancada ->
            semear(bancada, pares)
            val controle = InstalacaoDeVerdade(RoboSemNada(), { true }, mesmoNome = AvisoDeMesmoNome(bancada.db, bancada.context))
            runDesktopComposeUiTest(width = 1280, height = 768) {
                setContent {
                    ComCicloDeVida {
                        AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes, instalacao = controle)
                    }
                }
                irPara("INSTALACAO")
                esperarTexto(frase)
                assertEquals(0, quantos("Zulmira", parte = true))
                onNodeWithText("Já conferi").performScrollTo().performClick()
                ate("o aviso sair") { quantos("mesmo nome", parte = true) == 0 }
            }
        }
    }

    @Test
    fun `um contato novo gera a frase no singular, sem nome, e o Ja conferi tira`() =
        naInstalacao(1, "Um contato novo tem o mesmo nome de um cliente já cadastrado. Confira em Clientes.")

    @Test
    fun `varios contatos novos viram uma frase so com a contagem`() =
        naInstalacao(2, "2 contatos novos têm o mesmo nome de clientes já cadastrados. Confira em Clientes.")
}
