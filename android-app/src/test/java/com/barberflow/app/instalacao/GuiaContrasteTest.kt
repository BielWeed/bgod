package com.barberflow.app.instalacao

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class GuiaContrasteTest {
    private fun linearChannel(channel: Float): Double =
        if (channel <= 0.03928f) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    private fun luminance(color: Color): Double =
        0.2126 * linearChannel(color.red) +
            0.7152 * linearChannel(color.green) +
            0.0722 * linearChannel(color.blue)

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    @Test
    fun `future step title and body meet WCAG AA 4_5 to 1 against card background`() {
        val titleRatio = contrastRatio(GuiaFutureTitleColor, GuiaCardFutureBackground)
        val bodyRatio = contrastRatio(GuiaFutureBodyColor, GuiaCardFutureBackground)
        assertTrue("GuiaFutureTitleColor precisa >= 4.5:1; veio $titleRatio", titleRatio >= 4.5)
        assertTrue("GuiaFutureBodyColor precisa >= 4.5:1; veio $bodyRatio", bodyRatio >= 4.5)
    }

    @Test
    fun `future circle border meets WCAG 3_0 to 1 against future card and white`() {
        val onFuture = contrastRatio(GuiaFutureCircleBorder, GuiaCardFutureBackground)
        val onWhite = contrastRatio(GuiaFutureCircleBorder, Color.White)
        assertTrue("GuiaFutureCircleBorder sobre futuro precisa >= 3.0:1; veio $onFuture", onFuture >= 3.0)
        assertTrue("GuiaFutureCircleBorder sobre branco precisa >= 3.0:1; veio $onWhite", onWhite >= 3.0)
    }
}
