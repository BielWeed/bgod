package telas

import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Quanto o programa espera uma gravação (e depois o banco) antes de fechar assim mesmo. */
internal const val ESPERA_MAXIMA_AO_FECHAR_MS = 10_000L

/**
 * Teto para a restauração, bem folgado: nenhuma trava pode deixar o programa impossível de fechar. Cortar é seguro para os
 * dados, porque a troca é uma transação só: sem terminar, ficam os de antes, e o robô já estava pausado.
 */
internal const val ESPERA_MAXIMA_DA_RESTAURACAO_MS = 5 * 60_000L

private const val OLHAR_DE_NOVO_MS = 20L

/**
 * O X da janela. Fechar a janela cancela o que as telas estão fazendo, e uma gravação cancelada no meio é desfeita: com
 * gravação em curso, espera ela terminar (no máximo [limiteMs]; restauração, mais [limiteSemPrazoMs]) e só então chama
 * [fechar]. O segundo clique no X, durante a espera, não faz nada. Chamado sempre no fio da tela.
 */
internal class Fechamento(
    private val escopo: CoroutineScope,
    private val gravando: () -> Boolean,
    private val fechar: () -> Unit,
    private val limiteMs: Long = ESPERA_MAXIMA_AO_FECHAR_MS,
    /** Restauração em curso: essa ganha o teto folgado. */
    private val semPrazo: () -> Boolean = { false },
    private val limiteSemPrazoMs: Long = ESPERA_MAXIMA_DA_RESTAURACAO_MS,
) {
    private var pedido = false

    fun pedir() {
        if (pedido) return
        pedido = true
        if (!gravando()) return fechar()
        escopo.launch {
            withTimeoutOrNull(limiteMs) { while (gravando()) delay(OLHAR_DE_NOVO_MS) }
            withTimeoutOrNull(limiteSemPrazoMs) { while (semPrazo()) delay(OLHAR_DE_NOVO_MS) }
            fechar()
        }
    }
}

/** Roda [fechar] sem deixar o programa preso nele: passado [limiteMs], desiste e devolve falso. */
internal fun fecharComLimite(limiteMs: Long, fechar: () -> Unit): Boolean {
    val fio = thread(isDaemon = true, name = "fechar-o-banco") { fechar() }
    fio.join(limiteMs)
    return !fio.isAlive
}
