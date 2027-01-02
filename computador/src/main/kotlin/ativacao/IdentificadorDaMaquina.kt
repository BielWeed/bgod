package ativacao

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg

/** O que distingue este computador dos outros. `null` = não deu para ler. */
fun interface IdentificadorDaMaquina {
    fun ler(): String?
}

/**
 * O `MachineGuid` que o Windows cria quando é instalado (só leitura, sem precisar de administrador). Continua o mesmo
 * depois de reiniciar, de atualizar o Windows ou o programa. Formatar e reinstalar o Windows cria outro: o código do
 * computador muda e o dono precisa de um código de ativação novo. Cópias do mesmo disco sem `sysprep` têm o mesmo valor.
 */
class MachineGuidDoWindows : IdentificadorDaMaquina {
    override fun ler(): String? = try {
        Advapi32Util.registryGetStringValue(
            WinReg.HKEY_LOCAL_MACHINE,
            "SOFTWARE\\Microsoft\\Cryptography",
            "MachineGuid",
            // Sem isto, um Java de 32 bits leria o ramo WOW6432Node, que não tem o valor.
            WinNT.KEY_WOW64_64KEY,
        )
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        // Fora do Windows (testes no Linux) não há a biblioteca.
        null
    }
}

/**
 * Milissegundos desde que o Windows ligou, contando o tempo dormindo (o que o `elapsedRealtime` é no celular). Não muda
 * quando alguém ajusta o relógio; a ativação usa para confirmar um salto grande da data.
 */
internal fun ligadoHaQuantoTempoMs(): Long = try {
    Kernel32.INSTANCE.GetTickCount64()
} catch (_: LinkageError) {
    System.nanoTime() / 1_000_000
}
