package telas

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.barberflow.app.ui.theme.BarberTheme
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Quanto o programa espera uma gravação (e depois o banco) antes de dizer que talvez não tenha salvado. */
internal const val ESPERA_MAXIMA_AO_FECHAR_MS = 10_000L

/** O robô tem os prazos dele (PrazosDoMotor); isto é só para a janela não ficar esperando um que não volta. */
private const val ESPERA_MAXIMA_PARA_ENCERRAR_MS = 45_000L

/**
 * Teto para a restauração, bem folgado. Passado ele a janela diz que a última alteração pode não ter sido salva, e o botão
 * fecha: nenhuma trava deixa o programa impossível de fechar. Cortar é seguro para os dados, porque a troca é uma transação
 * só: sem terminar, ficam os de antes, e o robô já estava pausado.
 */
internal const val ESPERA_MAXIMA_DA_RESTAURACAO_MS = 5 * 60_000L

private const val OLHAR_DE_NOVO_MS = 20L

internal const val SALVANDO_ANTES_DE_FECHAR = "Salvando antes de fechar…"
internal const val TALVEZ_NAO_SALVOU = "A última alteração pode não ter sido salva. Confira quando abrir o Barber de novo."
internal const val FECHAR_ASSIM_MESMO = "Fechar assim mesmo"

internal enum class SituacaoDoFechamento { ABERTA, SALVANDO, TALVEZ_NAO_SALVOU }

/**
 * O X da janela. Fechar a janela cancela o que as telas estão fazendo, e uma gravação cancelada no meio é desfeita: com
 * gravação em curso, restauração de cópia ([semPrazo]) ou algo a encerrar ([encerramento]), a janela fica com o aviso
 * "salvando" até acabar e só então chama [fechar]. Passado o prazo ([limiteMs]; restauração, mais [limiteSemPrazoMs]) ela
 * não fecha calada: diz que a última alteração pode não ter sido salva e espera o botão (ou outro clique no X). O segundo
 * clique no X durante a espera não faz nada. Chamado sempre no fio da tela.
 */
internal class Fechamento(
    private val escopo: CoroutineScope,
    private val gravando: () -> Boolean,
    private val fechar: () -> Unit,
    private val limiteMs: Long = ESPERA_MAXIMA_AO_FECHAR_MS,
    /** O que precisa parar antes de a janela sair (o robô); nulo: nada. Devolve falso quando não acabou. */
    private val encerramento: () -> (suspend () -> Boolean)? = { null },
    /** Restauração em curso: essa ganha o teto folgado. */
    private val semPrazo: () -> Boolean = { false },
    private val limiteSemPrazoMs: Long = ESPERA_MAXIMA_DA_RESTAURACAO_MS,
) {
    var situacao by mutableStateOf(SituacaoDoFechamento.ABERTA)
        private set
    private var fechou = false

    fun pedir() {
        if (situacao == SituacaoDoFechamento.SALVANDO) return
        if (situacao == SituacaoDoFechamento.TALVEZ_NAO_SALVOU) return fecharAssimMesmo()
        if (fechou) return
        val encerrar = encerramento()
        if (!gravando() && !semPrazo() && encerrar == null) return fecharAssimMesmo()
        situacao = SituacaoDoFechamento.SALVANDO
        escopo.launch {
            var gravou = terminou(limiteMs, gravando)
            // A restauração ganha o teto folgado. Ela roda dentro de uma gravação da tela: depois dela, a gravação termina.
            if (semPrazo()) {
                gravou = terminou(limiteSemPrazoMs, semPrazo) && terminou(limiteMs, gravando)
            }
            // Mesmo com a gravação presa o robô é encerrado: janela parada no aviso não pode continuar respondendo cliente.
            val parou = encerrar == null || encerrou(encerrar)
            if (gravou && parou) fecharAssimMesmo() else situacao = SituacaoDoFechamento.TALVEZ_NAO_SALVOU
        }
    }

    /**
     * O pedido do instalador: vale como o primeiro clique no X e só como ele. Nunca dispensa o aviso de que a última
     * alteração pode não ter sido salva, que é a pessoa quem confirma.
     */
    fun pedirDeFora() {
        if (situacao == SituacaoDoFechamento.ABERTA) pedir()
    }

    fun fecharAssimMesmo() {
        if (fechou) return
        fechou = true
        fechar()
    }

    private suspend fun terminou(limite: Long, emCurso: () -> Boolean): Boolean =
        withTimeoutOrNull(limite) { while (emCurso()) delay(OLHAR_DE_NOVO_MS) } != null

    private suspend fun encerrou(encerrar: suspend () -> Boolean): Boolean = try {
        withTimeoutOrNull(ESPERA_MAXIMA_PARA_ENCERRAR_MS) { encerrar() } == true
    } catch (cancelada: CancellationException) {
        throw cancelada
    } catch (_: Exception) {
        false
    }
}

/** Por cima das telas enquanto a janela não pode sair: ninguém começa outra alteração no meio. */
@Composable
internal fun AvisoDoFechamento(fechamento: Fechamento) {
    val situacao = fechamento.situacao
    if (situacao == SituacaoDoFechamento.ABERTA) return
    val salvando = situacao == SituacaoDoFechamento.SALVANDO
    BarberTheme {
        AlertDialog(
            onDismissRequest = {},
            text = { Text(if (salvando) SALVANDO_ANTES_DE_FECHAR else TALVEZ_NAO_SALVOU) },
            confirmButton = {
                if (!salvando) Button(onClick = fechamento::fecharAssimMesmo) { Text(FECHAR_ASSIM_MESMO) }
            },
        )
    }
}

/** Roda [fechar] sem deixar o programa preso nele. Falso quando passou de [limiteMs] ou quando [fechar] falhou. */
internal fun fecharComLimite(limiteMs: Long, fechar: () -> Unit): Boolean {
    val fechou = AtomicBoolean()
    val fio = thread(isDaemon = true, name = "fechar-o-banco") {
        try {
            fechar()
            fechou.set(true)
        } catch (erro: Exception) {
            System.err.println("Barber: o banco não fechou (${erro.javaClass.simpleName})")
        }
    }
    fio.join(limiteMs)
    return fechou.get()
}
