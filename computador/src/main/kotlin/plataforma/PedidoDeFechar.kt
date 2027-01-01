// O pedido de fechar que o instalador e o desinstalador fazem ao programa aberto: um evento do Windows com nome.
// Nunca por taskkill: sem /F ele manda "fechar" também à janela invisível do lançador (o "Barber Flow.exe" pai), que
// então encerra o Java à força, no meio de uma gravação se houver, e mostra uma caixa de erro.
package plataforma

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** O mesmo nome está em instalador-windows/BarberFlow.iss (há teste). `Local` = só a sessão deste usuário. */
internal const val EVENTO_DE_FECHAR = "Local\\BarberFlowFechar"

private const val OLHAR_DE_NOVO_MS = 200

/**
 * Escuta o pedido e chama [aoPedir] uma vez, fora do fio da tela; quem chama faz o mesmo que o X. `close` para de escutar.
 * O evento fica sinalizado até o instalador desfazer, para todas as janelas abertas ouvirem. Fora do Windows não faz nada.
 */
internal fun ouvirPedidoDeFechar(nome: String = EVENTO_DE_FECHAR, aoPedir: () -> Unit): AutoCloseable {
    if (!System.getProperty("os.name").startsWith("Windows")) return AutoCloseable {}
    val windows = Kernel32.INSTANCE
    val evento = windows.CreateEvent(null, true, false, nome) ?: return AutoCloseable {}
    val parar = AtomicBoolean(false)
    val fio = thread(isDaemon = true, name = "pedido-de-fechar") {
        var pedido = false
        while (!parar.get()) {
            if (pedido) {
                Thread.sleep(OLHAR_DE_NOVO_MS.toLong())
            } else if (windows.WaitForSingleObject(evento, OLHAR_DE_NOVO_MS) == WinBase.WAIT_OBJECT_0) {
                pedido = true
                if (!parar.get()) aoPedir()
            }
        }
        windows.CloseHandle(evento)
    }
    return AutoCloseable {
        parar.set(true)
        fio.join(1_000)
    }
}
