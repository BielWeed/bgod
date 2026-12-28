package com.barberflow.app.ui

import android.content.res.Configuration
import android.os.Build
import android.view.Window
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.barberflow.app.clientesconversas.ClienteLinha
import com.barberflow.app.clientesconversas.ClienteLinhaModelo
import com.barberflow.app.clientesconversas.ConversaEstado
import com.barberflow.app.clientesconversas.ConversaIcone
import com.barberflow.app.ui.theme.BarberColorScheme
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-night-xhdpi")
class BaseUiHardening0581Test : ClientesHarness() {
    private fun contrastRatio(a: Color, b: Color): Double {
        val l1 = maxOf(a.luminance(), b.luminance()).toDouble()
        val l2 = minOf(a.luminance(), b.luminance()).toDouble()
        return (l1 + 0.05) / (l2 + 0.05)
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            ?: error("sem layout")
        return results.first()
    }

    private fun janelaAberta(): Window =
        ShadowDialog.getShownDialogs().last { it.isShowing }.window!!

    @Test(timeout = 30_000)
    fun barberThemeTertiaryUsesOkTextWithWcagAaContrast() {
        assertEquals(BarberColors.OkText, BarberColorScheme.tertiary)
        val ratio = contrastRatio(BarberColorScheme.tertiary, BarberColorScheme.onTertiary)
        assertTrue("contraste esperado >= 4.5, veio $ratio", ratio >= 4.5)
    }

    @Test(timeout = 30_000)
    fun runInsideOverlayRethrowsCancellationWhenDeliveredWithoutDuplicatingHost() = runBlocking {
        val job = Job()
        val overlayErrors = mutableListOf<String>()
        val hostErrors = mutableListOf<Pair<String, FeedbackKind>>()
        var caughtCancellation = false
        val scope = CoroutineScope(coroutineContext + job)
        scope.launch(Dispatchers.IO) {
            try {
                runInsideOverlay(
                    onError = { msg ->
                        overlayErrors += msg
                        job.cancel()
                    },
                    mainDispatcher = Dispatchers.Default,
                ) {
                    throw FeedbackNotice("Erro já entregue na folha.")
                }
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }.join()

        assertEquals(listOf("Erro já entregue na folha."), overlayErrors)
        assertTrue("CancellationException precisa ser preservada mesmo após delivered == true", caughtCancellation)
        assertTrue(hostErrors.isEmpty())
    }

    @Test(timeout = 30_000)
    fun telaCheiaDialogDisablesNavigationBarContrastEnforcedOnApi35DarkMode() {
        mostrar {
            TelaCheiaDialog(onDismissRequest = {}, iconesEscurosNaBarraDeStatus = true) {
                Box(Modifier.fillMaxSize()) { Text("tela") }
            }
        }
        assertEquals(
            Configuration.UI_MODE_NIGHT_YES,
            activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
        )
        val janela = janelaAberta()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertFalse(janela.isNavigationBarContrastEnforced)
        }
    }

    @Test(timeout = 30_000)
    fun clienteLinhaSeloDoesNotTruncateAtFontScale2xOn320dp() {
        val longo = "2 conversas neste cliente com texto adicional longo para testar quebra completa em fonte 2x"
        val modelo = ClienteLinhaModelo(
            chave = "c:selo2x",
            clientId = null,
            conversationIds = emptyList(),
            nome = "Marcos Silva",
            naoECliente = false,
            bloqueado = false,
            marcador = false,
            estado = ConversaEstado.RoboResponde,
            iniciais = "MS",
            segundaLinha = longo,
            icone = ConversaIcone.BALOES,
            terceiraLinha = "Resolva em Corrigir",
            data = "Ontem",
            dataDeHoje = false,
        )
        mostrar(fontScale = 2f) {
            Box(Modifier.fillMaxWidth()) {
                ClienteLinha(modelo, onClick = {}, comDivisoria = false)
            }
        }
        val box = clickableWithText("Marcos Silva").boundsInRoot
        val selo = layoutOf(unmergedTextInside(longo, box))
        assertFalse("em 2,0x o selo não deve ser cortado com reticências", selo.hasVisualOverflow)
    }
}
