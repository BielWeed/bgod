// A janela pede 1280x800. Num notebook de 1366x768 sobra para baixo, e com o Windows a 125% ou 150% sobra muito: os
// botões de baixo e da direita ficariam fora da tela. Aqui ela é trazida para dentro do que a tela oferece.
package telas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window

/** [janela] dentro de [util]: nunca maior que ela nem com um pedaço para fora. Quem já cabe não muda. */
internal fun dentroDaTela(janela: Rectangle, util: Rectangle): Rectangle {
    val largura = minOf(janela.width, util.width)
    val altura = minOf(janela.height, util.height)
    return Rectangle(
        janela.x.coerceIn(util.x, util.x + util.width - largura),
        janela.y.coerceIn(util.y, util.y + util.height - altura),
        largura,
        altura,
    )
}

/** A tela em que a janela está, sem a barra de tarefas, nas mesmas unidades (já com a escala) da janela. */
private fun areaUtil(janela: Window): Rectangle {
    val tela = janela.graphicsConfiguration
    val margens = Toolkit.getDefaultToolkit().getScreenInsets(tela)
    val inteira = tela.bounds
    return Rectangle(
        inteira.x + margens.left,
        inteira.y + margens.top,
        inteira.width - margens.left - margens.right,
        inteira.height - margens.top - margens.bottom,
    )
}

/** Uma vez, ao abrir. Depois disso o tamanho é da pessoa. */
@Composable
internal fun CaberNaTela(janela: Window) {
    LaunchedEffect(janela) {
        // Depois do primeiro quadro: antes dele a janela ainda não tem o tamanho pedido.
        withFrameNanos {}
        val dentro = dentroDaTela(janela.bounds, areaUtil(janela))
        if (dentro != janela.bounds) janela.bounds = dentro
    }
}
