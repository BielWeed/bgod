package ligacao

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException

/**
 * Um programa por pasta de dados: dois cobrariam as cotas em separado. O mesmo arquivo que o robô de linha de comando
 * trava ([executar], em Principal.kt): mudar o nome aqui é mudar lá.
 */
internal object TravaDaPasta {
    private const val ARQUIVO = "barberflow.lock"

    /** Nulo quando outro programa (ou este mesmo) já a segura. */
    fun pegar(pasta: File): AutoCloseable? {
        pasta.mkdirs()
        val arquivo = RandomAccessFile(File(pasta, ARQUIVO), "rw")
        val trava = try {
            arquivo.channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
        if (trava == null) {
            arquivo.close()
            return null
        }
        return AutoCloseable { arquivo.close() }
    }
}
