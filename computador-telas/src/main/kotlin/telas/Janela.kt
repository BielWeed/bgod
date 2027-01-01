package telas

import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.runtime.Composable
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
    // Sem valor de fábrica: quem abre a janela diz como se para o robô antes de uma restauração.
    robo: ParaORobo,
    estado: WindowState,
    titulo: String,
    aoFechar: () -> Unit,
    icone: Painter? = null,
    focavel: Boolean = true,
    aoAbrir: (ComposeWindow) -> Unit = {},
    estadoDeGravacao: OperationalExecutionState = remember { OperationalExecutionState() },
    // Nulo = a janela de escolher arquivo do Windows.
    arquivos: EscolhaDeArquivo? = null,
) {
    val escopo = rememberCoroutineScope()
    val fecharAgora by rememberUpdatedState(aoFechar)
    val copia = remember(db, context) { CopiaDeSeguranca(db, context, robo) }
    val fechamento = remember(estadoDeGravacao) {
        Fechamento(escopo, estadoDeGravacao.inFlight::get, { fecharAgora() }, semPrazo = { copia.restaurando })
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
        val copias = remember(copia) { CopiasNaJanela(copia, arquivos ?: EscolhaNoWindows(window)) }
        AppNoComputador(db, context, pilha, minimizada = estado.isMinimized, estado = estadoDeGravacao, copias = copias)
    }
}
