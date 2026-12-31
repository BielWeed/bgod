// Mesmo pacote e nome das classes do Android que o motor usa, só com os membros usados: os arquivos do app compilam
// no computador sem mudar.
package android.content

import java.io.Closeable
import java.io.File
import plataforma.PreferenciasEmArquivo

/**
 * A pasta de dados do robô no computador. Um programa só por pasta: cada processo guarda os ajustes na própria memória, e
 * dois abertos na mesma pasta contariam as cotas em separado.
 */
class Context(pasta: File) : Closeable {
    private val pasta = pasta.canonicalFile
    private var fechado = false

    val applicationContext: Context get() = this

    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = synchronized(abertas) {
        check(!fechado) { "pasta de dados já fechada" }
        require(mode == MODE_PRIVATE)
        val arquivo = File(pasta, "$name.json")
        abertas.getOrPut(arquivo.path) { PreferenciasEmArquivo(arquivo) }
    }

    /** Fecha os ajustes desta pasta: quem ainda os segurar não grava mais nada por cima do que vier depois. */
    override fun close() = synchronized(abertas) {
        fechado = true
        val daPasta = abertas.keys.filter { File(it).parentFile == pasta }
        daPasta.forEach { abertas.remove(it)?.fechar() }
    }

    companion object {
        const val MODE_PRIVATE = 0

        /** Uma instância por arquivo no programa inteiro, como no Android. */
        private val abertas = HashMap<String, PreferenciasEmArquivo>()
    }
}
