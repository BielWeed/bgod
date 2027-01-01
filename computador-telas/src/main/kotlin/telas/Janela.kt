package telas

import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.data.AppDatabase
import javax.swing.SwingUtilities
import plataforma.ouvirPedidoDeFechar

/**
 * A janela do programa, com as três ligações que só existem nela: o Esc vira o "voltar" das telas, minimizar para os relógios
 * e o X espera a gravação em curso ([Fechamento]). O teste abre ESTA função. [focavel] e [aoAbrir] existem para ele: uma
 * janela que nunca ganha o foco.
 */
@Composable
internal fun JanelaDoBarberFlow(
    db: AppDatabase,
    context: Context,
    pilha: PilhaDeVoltar,
    estado: WindowState,
    titulo: String,
    aoFechar: () -> Unit,
    icone: Painter? = null,
    focavel: Boolean = true,
    aoAbrir: (ComposeWindow) -> Unit = {},
    estadoDeGravacao: OperationalExecutionState = remember { OperationalExecutionState() },
) {
    val escopo = rememberCoroutineScope()
    val fecharAgora by rememberUpdatedState(aoFechar)
    val fechamento = remember(estadoDeGravacao) { Fechamento(escopo, estadoDeGravacao.inFlight::get, { fecharAgora() }) }
    // O instalador e o desinstalador pedem para fechar: o mesmo caminho do X.
    DisposableEffect(fechamento) {
        val pedido = ouvirPedidoDeFechar { SwingUtilities.invokeLater { fechamento.pedir() } }
        onDispose { pedido.close() }
    }
    Window(
        onCloseRequest = fechamento::pedir,
        state = estado,
        title = titulo,
        icon = icone,
        focusable = focavel,
        onKeyEvent = pilha::tecla,
    ) {
        aoAbrir(window)
        AppNoComputador(db, context, pilha, minimizada = estado.isMinimized, estado = estadoDeGravacao)
    }
}
