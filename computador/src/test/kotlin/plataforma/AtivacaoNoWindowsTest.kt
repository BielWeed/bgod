// O que só dá para provar no Windows. No pacote `plataforma` para o passo de windows-latest, que já roda `plataforma.*`,
// levar junto; no Linux cada um se declara pulado.
package plataforma

import ativacao.MachineGuidDoWindows
import ativacao.idDoComputador
import ativacao.ligadoHaQuantoTempoMs
import com.barberflow.app.activation.FileActivationStore
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class AtivacaoNoWindowsTest {
    private lateinit var pasta: File

    @Before
    fun soNoWindows() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        pasta = Files.createTempDirectory("bf-ativacao-win-").toFile()
    }

    @After
    fun apagar() {
        if (::pasta.isInitialized) pasta.deleteRecursively()
    }

    /** Só leitura, e o valor não é escrito em lugar nenhum. */
    @Test
    fun oIdentificadorDeVerdadeExisteENaoMuda() {
        val leitor = MachineGuidDoWindows()
        val primeiro = leitor.ler()
        assertNotNull(primeiro)
        assertEquals(primeiro, leitor.ler())
        assertNotNull(idDoComputador(primeiro))
    }

    @Test
    fun oRelogioDeLigadoEDoWindowsNaoDoPrograma() {
        val antes = ligadoHaQuantoTempoMs()
        assertTrue(ligadoHaQuantoTempoMs() >= antes)
        assertTrue(antes > ManagementFactory.getRuntimeMXBean().uptime)
    }

    @Test
    fun gravarInsisteQuandoOutroProgramaEstaComOArquivoAberto() {
        val arquivo = FileActivationStore(File(pasta, "activation.v1"))
        arquivo.write("primeiro")
        val aberto = File(pasta, "activation.v1").inputStream()
        val solta = thread {
            Thread.sleep(150)
            aberto.close()
        }
        try {
            arquivo.write("segundo")
        } finally {
            solta.join()
        }
        assertEquals("segundo", arquivo.read())
    }

    @Test
    fun lerInsisteQuandoOutroProgramaPrendeOArquivoSoParaEle() {
        val arquivo = FileActivationStore(File(pasta, "activation.v1"))
        arquivo.write("guardado")
        // Modo de compartilhamento zero: ninguém mais abre enquanto o identificador estiver aberto (como faz um antivírus).
        val preso = Kernel32.INSTANCE.CreateFile(
            File(pasta, "activation.v1").absolutePath,
            WinNT.GENERIC_READ,
            0,
            null,
            WinNT.OPEN_EXISTING,
            WinNT.FILE_ATTRIBUTE_NORMAL,
            null,
        )
        assertNotEquals(WinBase.INVALID_HANDLE_VALUE, preso)
        val solta = thread {
            Thread.sleep(150)
            Kernel32.INSTANCE.CloseHandle(preso)
        }
        try {
            assertEquals("guardado", arquivo.read())
        } finally {
            solta.join()
        }
    }
}
