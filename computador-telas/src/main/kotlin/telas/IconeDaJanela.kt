// O ícone da janela, desenhado aqui: não há arquivo de imagem que possa faltar no pacote. Fica em telas/ porque a prova/ não
// vai no programa instalado.
package telas

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter

/** O quadrado verde com a tesoura, o mesmo do alto do menu. */
private class QuadradoComTesoura(private val tesoura: VectorPainter) : Painter() {
    override val intrinsicSize = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawRoundRect(Color(0xFF00695C), cornerRadius = CornerRadius(size.minDimension / 5))
        val lado = size.minDimension * 0.6f
        translate((size.width - lado) / 2, (size.height - lado) / 2) {
            with(tesoura) { draw(Size(lado, lado), colorFilter = ColorFilter.tint(Color.White)) }
        }
    }
}

@Composable
internal fun iconeDaJanela(): Painter {
    val tesoura = rememberVectorPainter(Icons.Outlined.ContentCut)
    return remember(tesoura) { QuadradoComTesoura(tesoura) }
}
