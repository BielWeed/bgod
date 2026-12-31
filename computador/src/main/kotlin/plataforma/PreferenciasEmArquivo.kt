package plataforma

import android.content.SharedPreferences
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private const val TAG = "Preferencias"
private const val VERSAO = 1
private const val TENTATIVAS = 20
private const val ESPERA_ENTRE_TENTATIVAS_MS = 10L

/**
 * O `SharedPreferences` do computador: um arquivo por nome, trocado inteiro a cada gravação (temporário, `force`, troca
 * atômica). Como no Android, a memória muda primeiro e `commit` só devolve `true` se o disco aceitou; se não aceitou, o
 * arquivo anterior fica como estava e a próxima gravação leva tudo.
 *
 * No Windows, antivírus e indexador seguram um arquivo por instantes: cada leitura, abertura, gravação e troca insiste um
 * pouco antes de desistir.
 *
 * Arquivo estragado não é apagado: ganha uma cópia `.corrompido-N` e o robô abre PAUSADO. Arquivo que não se consegue LER
 * derruba a abertura, sem gravar nada por cima.
 *
 * Quem precisa saber de uma mudança se inscreve em [ouvir].
 */
internal class PreferenciasEmArquivo(private val arquivo: File) : SharedPreferences {
    private val temporario = File(arquivo.path + ".novo")
    private var fechado = false
    private val ouvintes = CopyOnWriteArrayList<() -> Unit>()

    @Volatile private var valores: Map<String, Any> = abrir()

    fun fechar() = synchronized(this) { fechado = true }

    /**
     * [aoGravar] roda depois de cada `commit` ou `apply`, tenha o disco aceitado ou não (a memória já mudou), no fio de quem
     * gravou e fora da trava. Devolve como parar de ouvir.
     */
    fun ouvir(aoGravar: () -> Unit): () -> Unit {
        ouvintes.add(aoGravar)
        return { ouvintes.remove(aoGravar) }
    }

    /** Ouvinte com defeito não transforma em erro uma gravação que já aconteceu. */
    private fun avisarOuvintes() = ouvintes.forEach { ouvinte ->
        try {
            ouvinte()
        } catch (erro: Exception) {
            Log.w(TAG, "ouvinte_falhou:${arquivo.name}:${erro.javaClass.simpleName}")
        }
    }

    private fun abrir(): Map<String, Any> {
        arquivo.parentFile.mkdirs()
        if (!arquivo.exists()) return emptyMap()
        val texto = insistindo { arquivo.readBytes() }.toString(Charsets.UTF_8)
        return try {
            ler(texto)
        } catch (erro: Exception) {
            // Sem a cópia não se segue: a exceção sobe e o arquivo estragado fica intocado.
            val copia = generateSequence(1) { it + 1 }.map { File("${arquivo.path}.corrompido-$it") }.first { !it.exists() }
            Files.copy(arquivo.toPath(), copia.toPath())
            Log.w(TAG, "arquivo_corrompido:${arquivo.name}:copia=${copia.name}:${erro.javaClass.simpleName}")
            mapOf<String, Any>("paused" to true).also { gravar(it) }
        }
    }

    private fun ler(texto: String): Map<String, Any> {
        val leitor = JSONTokener(texto)
        val raiz = leitor.nextValue() as JSONObject
        require(leitor.nextClean() == '\u0000') { "sobra no fim" }
        require(raiz.getInt("versao") == VERSAO) { "versao desconhecida" }
        val guardados = raiz.getJSONObject("valores")
        val lidos = HashMap<String, Any>()
        for (chave in guardados.keys()) {
            val par = guardados.getJSONArray(chave as String)
            require(par.length() == 2)
            lidos[chave] = when (par.getString(0)) {
                "b" -> par.getString(1).toBooleanStrict()
                "i" -> par.getString(1).toInt()
                "l" -> par.getString(1).toLong()
                "s" -> par.getString(1)
                "c" -> par.getJSONArray(1).let { lista -> (0 until lista.length()).map(lista::getString).toSet() }
                else -> error("tipo desconhecido")
            }
        }
        return lidos
    }

    private fun escrever(mapa: Map<String, Any>): String {
        val guardados = JSONObject()
        for ((chave, valor) in mapa) {
            val par = when (valor) {
                is Boolean -> JSONArray().put("b").put(valor.toString())
                is Int -> JSONArray().put("i").put(valor.toString())
                is Long -> JSONArray().put("l").put(valor.toString())
                is String -> JSONArray().put("s").put(valor)
                is Set<*> -> JSONArray().put("c").put(JSONArray(valor.toList()))
                else -> error("tipo sem suporte")
            }
            guardados.put(chave, par)
        }
        return JSONObject().put("versao", VERSAO).put("valores", guardados).toString()
    }

    private fun gravar(mapa: Map<String, Any>): Boolean = try {
        val conteudo = escrever(mapa).toByteArray(Charsets.UTF_8)
        insistindo {
            FileOutputStream(temporario).use { saida ->
                saida.write(conteudo)
                saida.channel.force(true)
            }
        }
        insistindo { Files.move(temporario.toPath(), arquivo.toPath(), ATOMIC_MOVE, REPLACE_EXISTING) }
        true
    } catch (erro: IOException) {
        Log.w(TAG, "gravacao_falhou:${arquivo.name}:${erro.javaClass.simpleName}")
        false
    } catch (erro: SecurityException) {
        Log.w(TAG, "gravacao_falhou:${arquivo.name}:${erro.javaClass.simpleName}")
        false
    }

    /** Arquivo preso aparece como `FileNotFoundException`, `FileSystemException` ou "acesso negado": todos `IOException`. */
    private fun <T> insistindo(acao: () -> T): T {
        var tentativa = 1
        while (true) {
            try {
                return acao()
            } catch (preso: IOException) {
                if (tentativa++ >= TENTATIVAS) throw preso
                Thread.sleep(ESPERA_ENTRE_TENTATIVAS_MS)
            }
        }
    }

    override val all: Map<String, *> get() = HashMap(valores)
    override fun getString(key: String, defValue: String?): String? = valores[key] as String? ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = valores[key] as Set<String>? ?: defValues
    override fun getInt(key: String, defValue: Int): Int = valores[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long): Long = valores[key] as Long? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = valores[key] as Boolean? ?: defValue
    override fun contains(key: String): Boolean = valores.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Edicao()

    private inner class Edicao : SharedPreferences.Editor {
        /** `null` = remover. */
        private val mudancas = LinkedHashMap<String, Any?>()
        private var limpar = false

        private fun mudar(key: String, value: Any?): SharedPreferences.Editor = synchronized(this) {
            mudancas[key] = value
            this
        }

        override fun putString(key: String, value: String?) = mudar(key, value)
        override fun putStringSet(key: String, values: Set<String>?) = mudar(key, values?.toSet())
        override fun putInt(key: String, value: Int) = mudar(key, value)
        override fun putLong(key: String, value: Long) = mudar(key, value)
        override fun putBoolean(key: String, value: Boolean) = mudar(key, value)
        override fun remove(key: String) = mudar(key, null)
        override fun clear(): SharedPreferences.Editor = synchronized(this) {
            limpar = true
            this
        }

        override fun commit(): Boolean {
            val gravou = synchronized(this@PreferenciasEmArquivo) {
                if (fechado) return false
                val proximo = HashMap(valores)
                synchronized(this) {
                    // Como no Android: o `clear` vale antes de tudo o que o mesmo editor pôs.
                    if (limpar) proximo.clear()
                    for ((chave, valor) in mudancas) if (valor == null) proximo.remove(chave) else proximo[chave] = valor
                    limpar = false
                    mudancas.clear()
                }
                valores = proximo
                gravar(proximo)
            }
            avisarOuvintes()
            return gravou
        }

        /** Aqui grava na hora (o Android grava depois): o que o `apply` mudou não se perde se o programa fechar. */
        override fun apply() {
            commit()
        }
    }
}
