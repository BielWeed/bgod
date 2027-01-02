package telas

import android.content.Context
import androidx.activity.compose.PilhaDeVoltar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import ativacao.AtivacaoNoComputador
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.data.AppDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import javax.swing.SwingUtilities
import plataforma.ouvirPedidoDeFechar

private const val OLHAR_A_PARADA_MS = 15_000L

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
    /** Nulo é a de exemplo: só a entrada de verdade (principal/AbrirBarber.kt) traz o robô. */
    instalacao: ControleDaInstalacao? = null,
    /** Nulo: o aviso do Windows e o piscar na barra de tarefas. */
    chamarADona: ((String) -> Unit)? = null,
    /** A MESMA que o robô recebe. Nulo: a janela abre sem a tela de Ativação. */
    ativacao: AtivacaoNoComputador? = null,
    // Nulo = a janela de escolher arquivo do Windows.
    arquivos: EscolhaDeArquivo? = null,
) {
    val escopo = rememberCoroutineScope()
    val fecharAgora by rememberUpdatedState(aoFechar)
    val controle = instalacao ?: remember { InstalacaoDeExemplo() }
    val copia = remember(db, context) { CopiaDeSeguranca(db, context, robo) }
    val fechamento = remember(estadoDeGravacao, controle, copia) {
        Fechamento(
            escopo,
            gravando = { estadoDeGravacao.inFlight.get() || controle.acoes.ocupado },
            fechar = { fecharAgora() },
            encerramento = controle::encerramento,
            semPrazo = { copia.restaurando },
        )
    }
    // O instalador e o desinstalador pedem para fechar: o mesmo caminho do X, sem dispensar o aviso de que não salvou.
    DisposableEffect(fechamento) {
        val pedido = ouvirPedidoDeFechar { SwingUtilities.invokeLater { fechamento.pedirDeFora() } }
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
        CaberNaTela(window)
        // Com a janela minimizada ninguém vê a tela: o robô que desiste ou se pausa chama a dona.
        val doWindows = remember { ChamadoDoWindows(window) }
        DisposableEffect(doWindows) { onDispose { doWindows.close() } }
        val aChamada: (String) -> Unit = chamarADona ?: doWindows::chamar
        val chamar by rememberUpdatedState(aChamada)
        LaunchedEffect(controle) {
            val parada = ChamadoDaParada()
            // Olha de novo mesmo sem mudança: "sem ver o WhatsApp" só vira chamado depois de um tempo.
            controle.estado.collectLatest { daInstalacao ->
                while (true) {
                    parada.ver(daInstalacao)?.let { chamar(it) }
                    delay(OLHAR_A_PARADA_MS)
                }
            }
        }
        val copias = remember(copia) { CopiasNaJanela(copia, arquivos ?: EscolhaNoWindows(window)) }
        AppNoComputador(
            db, context, pilha,
            minimizada = estado.isMinimized,
            estado = estadoDeGravacao,
            instalacao = controle,
            ativacao = ativacao,
            copias = copias,
        )
        AvisoDoFechamento(fechamento)
    }
}
