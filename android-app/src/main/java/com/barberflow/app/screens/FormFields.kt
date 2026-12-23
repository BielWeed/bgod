package com.barberflow.app.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Como as telas rodam uma ação que grava: devolve o texto de resultado que o app mostra no topo.
 * É o `execute` do OperationalApp (fica ocupado, captura erro, nunca deixa a tela quebrar).
 */
internal typealias Execute = (suspend () -> String) -> Unit

/**
 * Leva a tela até o campo que recusou o envio, quando ele e a mensagem de erro não estão inteiros à vista. Rola até um ponto
 * calculado: `bringIntoView` para cima, dentro de uma folha, repassa a sobra da rolagem à folha, que sai da tela.
 */
internal class RolagemDeErro(private val scroll: ScrollState) {
    internal var area: LayoutCoordinates? = null
    internal val campos = mutableMapOf<String, LayoutCoordinates>()
    internal var pedido by mutableStateOf<Pair<String, Int>?>(null)
        private set

    /** Atende a cada toque, mesmo com o erro já aceso. */
    fun mostrar(campo: String) {
        pedido = campo to (pedido?.second ?: 0) + 1
    }

    internal suspend fun rolarAte(campo: String) {
        // A mensagem de erro aumenta o campo: mede depois que ela entrou no desenho e confere de novo ao chegar.
        repeat(2) {
            repeat(2) { withFrameNanos { } }
            val coordenadas = campos[campo]?.takeIf { it.isAttached } ?: return
            val y = area?.takeIf { it.isAttached }?.localPositionOf(coordenadas, Offset.Zero)?.y ?: return
            if (y >= 0f && y + coordenadas.size.height <= scroll.viewportSize) return
            scroll.animateScrollTo((scroll.value + y).toInt().coerceIn(0, scroll.maxValue))
        }
    }
}

@Composable
internal fun rememberRolagemDeErro(scroll: ScrollState): RolagemDeErro {
    val rolagem = remember(scroll) { RolagemDeErro(scroll) }
    val pedido = rolagem.pedido
    LaunchedEffect(rolagem, pedido) { pedido?.let { rolagem.rolarAte(it.first) } }
    return rolagem
}

/** Na coluna que rola, ANTES do `verticalScroll`. */
internal fun Modifier.areaDeErro(rolagem: RolagemDeErro): Modifier = onGloballyPositioned { rolagem.area = it }

internal fun Modifier.campoDeErro(rolagem: RolagemDeErro, campo: String): Modifier =
    onGloballyPositioned { rolagem.campos[campo] = it }

@Composable internal fun Field(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = change, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable internal fun Choice(label: String, items: List<Pair<String, String>>, selected: String, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = items.isNotEmpty()) { Text("$label: ${items.find { it.first == selected }?.second ?: "selecione"}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { item -> DropdownMenuItem(text = { Text(item.second) }, onClick = { change(item.first); open = false }) }
        }
    }
}
