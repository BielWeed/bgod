// Mesmo pacote, nome e regra do AtomicFile do Android (11 em diante), só com os membros que a ativação usa: grava num
// provisório ao lado e troca de uma vez, para uma queda no meio não deixar o arquivo pela metade.
package android.util

import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AtomicFile(private val base: File) {
    private val novo = File(base.path + ".new")
    private val copiaAntiga = File(base.path + ".bak")

    fun openRead(): FileInputStream {
        if (copiaAntiga.exists()) trocar(copiaAntiga, base)
        // Provisório sobrando ao lado de um arquivo inteiro é gravação que não terminou.
        if (novo.exists() && base.exists()) novo.delete()
        return abrir()
    }

    /** Como na troca: outro programa pode estar com o arquivo preso só para ele por um instante. */
    private fun abrir(): FileInputStream {
        var vez = 1
        while (true) {
            try {
                return FileInputStream(base)
            } catch (erro: FileNotFoundException) {
                // Arquivo que não existe não aparece esperando.
                if (vez++ >= TENTATIVAS || !base.exists()) throw erro
                Thread.sleep(ESPERA_MS)
            }
        }
    }

    fun startWrite(): FileOutputStream {
        if (copiaAntiga.exists()) trocar(copiaAntiga, base)
        base.parentFile?.mkdirs()
        return FileOutputStream(novo)
    }

    fun finishWrite(stream: FileOutputStream) {
        stream.fd.sync()
        stream.close()
        trocar(novo, base)
    }

    fun failWrite(stream: FileOutputStream) {
        runCatching { stream.close() }
        novo.delete()
    }

    fun delete() {
        base.delete()
        novo.delete()
        copiaAntiga.delete()
    }

    /** No Windows a troca é recusada enquanto outro programa (antivírus, indexador) está com o arquivo aberto: insiste. */
    private fun trocar(de: File, para: File) {
        repeat(TENTATIVAS) { vez ->
            try {
                Files.move(de.toPath(), para.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (erro: IOException) {
                // Como no Android: quem gravou confere o que ficou no arquivo e acusa a falha.
                if (vez == TENTATIVAS - 1) Log.w("AtomicFile", "nao_trocou:${erro.javaClass.simpleName}")
                else Thread.sleep(ESPERA_MS)
            }
        }
    }

    private companion object {
        const val TENTATIVAS = 20
        const val ESPERA_MS = 25L
    }
}
