import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalPilhaDeVoltar
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** A regra do "voltar": quem se registrou por último e está ligado atende. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class VoltarTest {
    @Test
    fun `sem ninguem registrado o voltar nao faz nada`() {
        assertFalse(PilhaDeVoltar().voltar())
    }

    @Test
    fun `atende o ultimo ligado, pula o desligado e esquece quem saiu da tela`() = runDesktopComposeUiTest {
        val pilha = PilhaDeVoltar()
        val atendidos = ArrayList<String>()
        var deDentroLigado by mutableStateOf(true)
        var deDentroNaTela by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalPilhaDeVoltar provides pilha) {
                BackHandler { atendidos += "fora" }
                if (deDentroNaTela) BackHandler(enabled = deDentroLigado) { atendidos += "dentro" }
            }
        }
        waitForIdle()
        runOnIdle { assertTrue(pilha.voltar()) }
        deDentroLigado = false
        waitForIdle()
        runOnIdle { pilha.voltar() }
        deDentroLigado = true
        deDentroNaTela = false
        waitForIdle()
        runOnIdle { pilha.voltar() }
        assertEquals(listOf("dentro", "fora", "fora"), atendidos)
    }

    @Test
    fun `so o Esc apertado volta`() = runDesktopComposeUiTest {
        val pilha = PilhaDeVoltar()
        var vezes = 0
        setContent { CompositionLocalProvider(LocalPilhaDeVoltar provides pilha) { BackHandler { vezes++ } } }
        waitForIdle()
        runOnIdle {
            assertFalse(pilha.tecla(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
            assertFalse(pilha.tecla(KeyEvent(Key.Escape, KeyEventType.KeyUp)))
            assertTrue(pilha.tecla(KeyEvent(Key.Escape, KeyEventType.KeyDown)))
        }
        assertEquals(1, vezes)
    }
}
