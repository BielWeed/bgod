package ligacao

import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Não deixar o computador dormir sozinho. Não mexe no plano de energia e vale só enquanto este programa vive. */
internal interface Energia {
    /** Falso quando o sistema não aceitou. */
    fun manter(): Boolean
    fun soltar()
}

private const val ES_CONTINUOUS = 0x80000000.toInt()
private const val ES_SYSTEM_REQUIRED = 0x00000001

/**
 * `SetThreadExecutionState`: o pedido é da linha de execução que o fez e some com ela, por isso há uma só, que vive o
 * programa inteiro. Não segura a tampa fechada nem o "Suspender" do menu.
 */
internal class EnergiaDoWindows(private val chamar: (Int) -> Int = ::noWindows) : Energia {
    private val fio = Executors.newSingleThreadExecutor { Thread(it, "manter-acordado").apply { isDaemon = true } }

    override fun manter(): Boolean = pedir(ES_CONTINUOUS or ES_SYSTEM_REQUIRED)

    override fun soltar() {
        pedir(ES_CONTINUOUS)
    }

    private fun pedir(estado: Int): Boolean = try {
        fio.submit(Callable { chamar(estado) != 0 }).get()
    } catch (_: Exception) {
        false
    }

}

/** A única função do kernel32 que falta na JNA de prateleira. */
internal interface KernelDaEnergia : StdCallLibrary {
    fun SetThreadExecutionState(esFlags: Int): Int
}

private fun noWindows(estado: Int): Int =
    if (System.getProperty("os.name").startsWith("Windows")) {
        Native.load("kernel32", KernelDaEnergia::class.java).SetThreadExecutionState(estado)
    } else {
        0
    }
