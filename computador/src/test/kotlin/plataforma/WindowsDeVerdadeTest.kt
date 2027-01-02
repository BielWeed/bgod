package plataforma

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * As ligações com o Windows de verdade. Fora da suíte normal (ver build.gradle.kts): uma grava no registro do usuário, numa
 * chave própria e apagada no fim, por isso só rodam na máquina descartável do CI, com -PwindowsDeVerdade.
 */
class WindowsDeVerdadeTest {
    @Test fun `grava, rele e apaga numa chave so do teste`() {
        val raiz = "Software\\BarberFlowTeste-${UUID.randomUUID()}"
        // Sem as chaves criadas: o primeiro "ligar" de um usuário novo não pode depender delas.
        val registro = RegistroDoWindows("$raiz\\Run", "$raiz\\Aprovados")
        try {
            val opcao = AbrirComOWindows(registro, File("C:\\Pasta com espaco\\Barber Flow.exe"))
            assertEquals(AoLigar.DESLIGADO, opcao.estado())
            assertEquals(AoLigar.DESLIGADO, opcao.desligar())
            assertEquals(AoLigar.LIGADO, opcao.ligar())
            assertEquals("\"C:\\Pasta com espaco\\Barber Flow.exe\"", registro.comando(NOME_NO_INICIO))
            assertEquals(AoLigar.DESLIGADO, opcao.desligar())
        } finally {
            for (chave in listOf("$raiz\\Run", "$raiz\\Aprovados", raiz)) {
                if (Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, chave)) {
                    Advapi32Util.registryDeleteKey(WinReg.HKEY_CURRENT_USER, chave)
                }
            }
        }
    }

    @Test fun `o pedido de fechar do instalador chega uma vez a quem escuta, e so enquanto escuta`() {
        val nome = "Local\\BarberFlowTeste-${UUID.randomUUID()}"
        val pedidos = AtomicInteger()
        val chegou = CountDownLatch(1)
        val ouvinte = ouvirPedidoDeFechar(nome) {
            pedidos.incrementAndGet()
            chegou.countDown()
        }
        val windows = Kernel32.INSTANCE
        // O mesmo que o instalador faz: abre o evento pelo nome e sinaliza.
        val evento = windows.OpenEvent(WinNT.EVENT_MODIFY_STATE, false, nome)
        assertNotNull(evento)
        try {
            Thread.sleep(500)
            assertEquals("sem pedido, nada", 0, pedidos.get())
            windows.SetEvent(evento)
            assertTrue(chegou.await(5, TimeUnit.SECONDS))
            Thread.sleep(500)
            assertEquals("o evento continua sinalizado e nao repete", 1, pedidos.get())
        } finally {
            windows.CloseHandle(evento)
            ouvinte.close()
        }
        assertNull("parou de escutar: o evento deixou de existir", windows.OpenEvent(WinNT.EVENT_MODIFY_STATE, false, nome))
    }

    @Test fun `o Windows responde sobre um pacote que existe e um que nao existe`() {
        assertEquals(false, pacoteInstalado("BarberFlow.NaoExiste_8wekyb3d8bbwe"))
        // Que pacote existe depende da máquina (o Windows Server do CI não tem a Store): pergunta ao próprio Windows.
        val umQueTem = ProcessBuilder("powershell.exe", "-NoProfile", "-Command", "(Get-AppxPackage | Select-Object -First 1).PackageFamilyName")
            .start().inputStream.bufferedReader().readText().trim()
        if (umQueTem.isEmpty()) {
            println("AVISO: esta maquina nao tem pacote nenhum; so o caso negativo foi provado")
        } else {
            assertEquals(umQueTem, true, pacoteInstalado(umQueTem))
        }
    }
}
