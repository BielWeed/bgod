package ligacao

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinError

/**
 * Um robô por computador: um objeto com nome, do Windows, que existe enquanto algum programa o segura e some sozinho
 * quando esse programa acaba, de qualquer jeito. Não depende do nome do executável nem da pasta de dados.
 * O `ligar.ps1` dos kits procura o mesmo nome antes de abrir: mudar aqui é mudar lá.
 */
internal object TravaDoComputador {
    private const val NOME = "Global\\BarberFlowRoboDoComputador"

    /** Nulo quando outro já segura, mesmo que seja de outro usuário do Windows. */
    fun pegar(): AutoCloseable? {
        // Fora do Windows (os testes do CI) não há ponte nem robô de verdade para disputar.
        if (!System.getProperty("os.name").startsWith("Windows")) return AutoCloseable {}
        val trava = Kernel32.INSTANCE.CreateMutex(null, false, NOME)
        val erro = Kernel32.INSTANCE.GetLastError()
        if (trava == null) {
            check(erro == WinError.ERROR_ACCESS_DENIED) { "o Windows não criou a trava do robô ($erro)" }
            return null
        }
        if (erro == WinError.ERROR_ALREADY_EXISTS) {
            Kernel32.INSTANCE.CloseHandle(trava)
            return null
        }
        return AutoCloseable { Kernel32.INSTANCE.CloseHandle(trava) }
    }
}
