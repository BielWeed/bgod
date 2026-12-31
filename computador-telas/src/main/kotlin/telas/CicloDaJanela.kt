package telas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * O ciclo de vida que as telas enxergam. O da janela do Compose só fica em RESUMED enquanto ela tem o foco; o barbeiro deixa a
 * janela à vista e digita no WhatsApp, e os relógios da Hoje, da Agenda e de Clientes parariam. Aqui: à vista é RESUMED, com
 * foco ou sem; minimizada é parada, como o aplicativo fora da tela no celular.
 */
@Composable
internal fun CicloDaJanela(minimizada: Boolean, conteudo: @Composable () -> Unit) {
    val dono = remember { DonoDoCiclo() }
    val estado = if (minimizada) Lifecycle.State.CREATED else Lifecycle.State.RESUMED
    SideEffect { dono.registro.currentState = estado }
    DisposableEffect(dono) { onDispose { dono.registro.currentState = Lifecycle.State.DESTROYED } }
    CompositionLocalProvider(LocalLifecycleOwner provides dono, content = conteudo)
}

private class DonoDoCiclo : LifecycleOwner {
    val registro = LifecycleRegistry.createUnsafe(this)
    override val lifecycle: Lifecycle get() = registro
}
