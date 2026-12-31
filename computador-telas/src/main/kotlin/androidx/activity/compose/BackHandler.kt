// O "voltar" do Android no computador é a tecla Esc. Mesmo pacote e nome do androidx.activity, para as telas não mudarem.
// Vale a regra de lá: quem se registrou por último e está ligado atende.
package androidx.activity.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

class PilhaDeVoltar {
    internal class Entrada {
        var ligada = false
        var voltar: () -> Unit = {}
    }

    private val entradas = ArrayList<Entrada>()

    internal fun entrar(entrada: Entrada) { entradas.add(entrada) }

    internal fun sair(entrada: Entrada) { entradas.remove(entrada) }

    /** Atende um "voltar". Falso: não havia para onde voltar. */
    fun voltar(): Boolean {
        val atende = entradas.lastOrNull { it.ligada } ?: return false
        atende.voltar()
        return true
    }

    /** Para o `onKeyEvent` da janela: só o Esc, na descida da tecla. */
    fun tecla(evento: KeyEvent): Boolean = evento.key == Key.Escape && evento.type == KeyEventType.KeyDown && voltar()
}

val LocalPilhaDeVoltar = staticCompositionLocalOf<PilhaDeVoltar> { error("LocalPilhaDeVoltar sem valor") }

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val pilha = LocalPilhaDeVoltar.current
    val atual = rememberUpdatedState(onBack)
    val entrada = remember { PilhaDeVoltar.Entrada() }
    SideEffect { entrada.ligada = enabled }
    DisposableEffect(pilha) {
        entrada.voltar = { atual.value() }
        pilha.entrar(entrada)
        onDispose { pilha.sair(entrada) }
    }
}
