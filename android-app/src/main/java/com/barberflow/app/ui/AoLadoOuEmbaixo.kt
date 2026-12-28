package com.barberflow.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/**
 * [principal] à esquerda e [lateral] à direita, centrados na altura, como uma Row em que o principal tem o peso. Quando o que
 * sobra ao lado obrigaria o principal a partir uma palavra (ou ficar mais estreito que [larguraMinima], em pixels), o
 * [lateral] desce para a linha de baixo. Cada um tem um nó raiz; o [lateral] pode não ter nenhum. [vao] separa os dois quando
 * ficam lado a lado; [recuoEmbaixo] alinha o [lateral] que desceu (negativo tira o respiro interno de um botão de texto).
 */
@Composable
internal fun AoLadoOuEmbaixo(
    principal: @Composable () -> Unit,
    lateral: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    larguraMinima: Int = 0,
    sempreAoLado: Boolean = false,
    vaoEmbaixo: Dp = 0.dp,
    vao: Dp = 0.dp,
    recuoEmbaixo: Dp = 0.dp,
    alinhamento: Alignment.Vertical = Alignment.CenterVertically,
) {
    Layout(contents = listOf(principal, lateral), modifier = modifier) { (principais, laterais), limites ->
        val solto = limites.copy(minWidth = 0, minHeight = 0)
        val meio = principais.first()
        val largura = limites.maxWidth
        val recuo = recuoEmbaixo.roundToPx()
        // O lateral que desce recuado não pode passar da borda direita: a largura dele já desconta o recuo.
        val maxLarguraLateral = if (largura == Constraints.Infinity) {
            Constraints.Infinity
        } else {
            (largura - recuo.coerceAtLeast(0)).coerceAtLeast(0)
        }
        val lado = laterais.firstOrNull()?.measure(solto.copy(maxWidth = maxLarguraLateral))
        val sobra = (largura - (lado?.let { it.width + vao.roundToPx() } ?: 0)).coerceAtLeast(0)
        if (lado == null || sempreAoLado || maxOf(meio.minIntrinsicWidth(Constraints.Infinity), larguraMinima) <= sobra) {
            val corpo = meio.measure(solto.copy(minWidth = sobra, maxWidth = sobra))
            val altura = maxOf(corpo.height, lado?.height ?: 0)
            layout(largura, altura) {
                corpo.placeRelative(0, alinhamento.align(corpo.height, altura))
                lado?.placeRelative(largura - lado.width, alinhamento.align(lado.height, altura))
            }
        } else {
            val corpo = meio.measure(solto.copy(minWidth = largura, maxWidth = largura))
            val espaco = vaoEmbaixo.roundToPx()
            val altura = (corpo.height + espaco + lado.height)
                .coerceIn(limites.minHeight, limites.maxHeight)
            layout(largura, altura) {
                corpo.placeRelative(0, 0)
                lado.placeRelative(recuo, corpo.height + espaco)
            }
        }
    }
}

@Composable
internal fun larguraMaiorPalavraPx(texto: String, estilo: TextStyle): Int {
    val palavras = texto.split(ESPACOS_RE).filter { it.isNotEmpty() }.distinct()
    if (palavras.isEmpty()) return 0
    val medidor = rememberTextMeasurer()
    val densidade = LocalDensity.current
    return palavras.maxOf { palavra ->
        val res = medidor.measure(
            text = palavra,
            style = estilo,
            softWrap = false,
            maxLines = 1,
            density = densidade,
        )
        val linha = if (res.lineCount > 0) res.getLineRight(0) - res.getLineLeft(0) else res.size.width.toFloat()
        ceil(maxOf(res.size.width.toFloat(), linha)).toInt()
    }
}

/**
 * Mantém [estiloBase] intacto sempre que todas as palavras de [texto] cabem em [larguraMaxPx].
 * Só reduz o tamanho da fonte (até [minSp]) quando uma palavra única (ex.: "Funcionamento" em 320 dp a 2x)
 * seria obrigada a quebrar no meio por ser mais larga que o próprio espaço disponível.
 */
@Composable
internal fun ajustarEstiloParaNaoPartirPalavra(
    texto: String,
    estiloBase: TextStyle,
    larguraMaxPx: Int,
    minSp: Float = 12f,
): TextStyle {
    if (larguraMaxPx <= 0 || larguraMaxPx == Constraints.Infinity || !estiloBase.fontSize.isSp) {
        return estiloBase
    }
    val palavras = texto.split(ESPACOS_RE).filter { it.isNotEmpty() }.distinct()
    if (palavras.isEmpty()) return estiloBase
    val medidor = rememberTextMeasurer()
    val densidade = LocalDensity.current
    fun cabe(estilo: TextStyle): Boolean = palavras.all { palavra ->
        val res = medidor.measure(
            text = palavra,
            style = estilo,
            softWrap = false,
            maxLines = 1,
            density = densidade,
        )
        val linha = if (res.lineCount > 0) res.getLineRight(0) - res.getLineLeft(0) else res.size.width.toFloat()
        maxOf(res.size.width.toFloat(), linha) <= larguraMaxPx - 2f
    }
    if (cabe(estiloBase)) return estiloBase
    val baseSp = estiloBase.fontSize.value
    if (baseSp <= minSp) return estiloBase
    var sp = baseSp - 1f
    while (sp > minSp) {
        val candidato = escalarFonte(estiloBase, sp)
        if (cabe(candidato)) return candidato
        sp -= 1f
    }
    return escalarFonte(estiloBase, minSp)
}

private fun escalarFonte(base: TextStyle, alvoSp: Float): TextStyle {
    val altura = if (base.lineHeight.isSp && base.fontSize.isSp && base.fontSize.value > 0f) {
        (base.lineHeight.value * (alvoSp / base.fontSize.value)).sp
    } else {
        base.lineHeight
    }
    return base.copy(fontSize = alvoSp.sp, lineHeight = altura)
}

private val ESPACOS_RE = Regex("\\s+")

private fun palavrasDe(texto: String): List<String> =
    texto.split(' ', '\n', '\r', '\t').filter { it.isNotEmpty() }

/**
 * Reduz o tamanho da fonte de [estilo] só quando alguma palavra de [texto] não cabe inteira em [larguraPx],
 * conferindo a medição real com [medidor] após cada passo para compensar arredondamento de fonte.
 */
internal fun estiloSemPartirPalavra(
    texto: String,
    estilo: TextStyle,
    larguraPx: Int,
    medidor: TextMeasurer,
): TextStyle {
    if (larguraPx <= 0 || larguraPx == Constraints.Infinity || !estilo.fontSize.isSpecified) return estilo
    val palavras = palavrasDe(texto)
    if (palavras.isEmpty()) return estilo
    val limites = Constraints(maxWidth = larguraPx)
    fun cabe(candidato: TextStyle): Boolean =
        palavras.all {
            val medido = medidor.measure(it, candidato, constraints = limites)
            medido.lineCount <= 1 && !medido.didOverflowWidth && medido.size.width <= larguraPx
        }
    if (cabe(estilo)) return estilo
    val maiorPx = palavras.maxOf { medidor.measure(it, estilo, softWrap = false, maxLines = 1).size.width }
    if (maiorPx <= 0) return estilo
    fun escalaEstilo(fator: Float): TextStyle = estilo.copy(
        fontSize = estilo.fontSize * fator,
        lineHeight = if (estilo.lineHeight.isSpecified) estilo.lineHeight * fator else estilo.lineHeight,
    )
    var escala = ((larguraPx.toFloat() / maiorPx.toFloat()) * 0.98f).coerceIn(0.35f, 0.98f)
    var candidato = escalaEstilo(escala)
    var passos = 0
    while (passos++ < 12 && escala > 0.35f && !cabe(candidato)) {
        escala = (escala * 0.96f).coerceAtLeast(0.35f)
        candidato = escalaEstilo(escala)
    }
    return candidato
}
