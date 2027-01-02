package ligacao

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/** Um acontecimento do contrato escrito no começo de `ponte-windows/Ponte.cs`. */
internal sealed interface DaPonte {
    data object Pronto : DaPonte
    data object SemPermissao : DaPonte
    data class Mensagem(
        val id: Int,
        val win: Long,
        val quando: Long,
        val de: String,
        val texto: String,
        val antiga: Boolean,
    ) : DaPonte
    data class Apareceu(val id: Int) : DaPonte
    data class Sumiu(val id: Int) : DaPonte
    /** Como terminou um pedido: `enviado`, `nao_enviado`, `incerto` ou `erro`. [apertou] = hora do aperto (0 sem aperto). */
    data class Resultado(val id: Int, val tipo: String, val motivo: String = "", val apertou: Long = 0) : DaPonte
    data class Ilegivel(val win: Long, val quando: Long) : DaPonte
    /** O texto pedido, já como vai no aviso, passa de 768 letras. Sai inteiro. */
    data class Longo(val letras: Int) : DaPonte
}

/**
 * A ponte como processo filho: uma linha de JSON por vez. Quem pede só põe a linha numa fila em memória; quem escreve na
 * ponte é outra linha de execução. Uma ponte travada nunca segura quem pede (e, com ele, a transação do banco).
 *
 * Nada do que passa aqui vai para arquivo ou registro: tem nome e texto de cliente.
 *
 * Batimento ([batimentoMs] maior que zero): a ponte não manda sinal de vida próprio, então pergunta-se por um `id` que não
 * existe (a ponte numera a partir de 1). Ela responde `erro` "id desconhecido" pelo mesmo laço que lê a tela e a lista, sem
 * fazer nada. Depois de [perdidos] perguntas seguidas sem nenhuma linha de volta, está travada: é encerrada, e o robô a
 * trata como caída. Conta perguntas, não relógio: o computador que dormiu não derruba a ponte ao acordar.
 */
internal class LigacaoComAPonte(comando: List<String>, batimentoMs: Long = 0, perdidos: Int = 4) {
    private val processo = ProcessBuilder(comando).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    private val pedidos = LinkedBlockingQueue<String>()
    @Volatile private var semResposta = 0

    /** Programa que sai sem [fechar] (robô que não acabou no prazo) não deixa a ponte para trás. */
    private val aoSair = Thread { processo.destroyForcibly() }.also { Runtime.getRuntime().addShutdownHook(it) }

    /** Fecha quando a ponte encerra a saída (parou ou caiu). */
    val chegaram = Channel<DaPonte>(Channel.UNLIMITED)

    init {
        thread(isDaemon = true, name = "ponte-le") {
            try {
                processo.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { linha ->
                    semResposta = 0
                    ler(linha)?.let { chegaram.trySend(it) }
                }
            } catch (_: IOException) {
            } finally {
                chegaram.close()
            }
        }
        thread(isDaemon = true, name = "ponte-escreve") {
            try {
                processo.outputStream.bufferedWriter(Charsets.UTF_8).use { saida ->
                    while (true) {
                        val linha = pedidos.take()
                        if (linha == FIM) break
                        saida.write(linha + "\n")
                        saida.flush()
                    }
                }
            } catch (_: IOException) {
                // Não dá mais para pedir nada: encerra a ponte, e o fim da saída dela avisa quem espera.
                processo.destroy()
            }
        }
        if (batimentoMs > 0) {
            thread(isDaemon = true, name = "ponte-batimento") {
                while (!processo.waitFor(batimentoMs, TimeUnit.MILLISECONDS)) {
                    if (semResposta >= perdidos) {
                        processo.destroyForcibly()
                        break
                    }
                    semResposta++
                    pedir(JSONObject().put("t", "ignorar").put("id", ID_QUE_NAO_EXISTE))
                }
            }
        }
    }

    fun responder(id: Int, texto: String) = pedir(JSONObject().put("t", "resp").put("id", id).put("texto", texto))
    fun ignorar(id: Int) = pedir(JSONObject().put("t", "ignorar").put("id", id))
    fun cancelar(id: Int) = pedir(JSONObject().put("t", "cancelar").put("id", id))

    private fun pedir(pedido: JSONObject) {
        pedidos.put(pedido.toString())
    }

    /** Fecha a entrada da ponte (ela para sozinha) e devolve o código de saída; travada, é encerrada. */
    fun fechar(): Int {
        pedidos.put(FIM)
        if (!processo.waitFor(ESPERA_PARA_PARAR_S, TimeUnit.SECONDS)) {
            processo.destroyForcibly().waitFor(ESPERA_PARA_PARAR_S, TimeUnit.SECONDS)
        }
        if (processo.isAlive) return -1
        try {
            Runtime.getRuntime().removeShutdownHook(aoSair)
        } catch (_: IllegalStateException) {
            // O programa já está saindo: o gancho está rodando.
        }
        return processo.exitValue()
    }

    /** Linha que não se entende é ignorada sem registro: a mensagem de erro do leitor de JSON traz o texto do cliente. */
    private fun ler(linha: String): DaPonte? = try {
        val o = JSONObject(linha)
        when (val tipo = o.getString("t")) {
            "pronto" -> DaPonte.Pronto
            "sem_permissao" -> DaPonte.SemPermissao
            // Sem o número do Windows ("win" 0) a mensagem ainda entra, como de ordem desconhecida: descartá-la aqui,
            // calado, deixaria o "1" seguinte marcar o horário de antes dela.
            "msg" -> DaPonte.Mensagem(
                o.getInt("id"), o.optLong("win"), o.getLong("quando"), o.getString("de"), o.getString("texto"), o.getBoolean("antiga"),
            )
            "apareceu" -> DaPonte.Apareceu(o.getInt("id"))
            "sumiu" -> DaPonte.Sumiu(o.getInt("id"))
            "enviado", "nao_enviado", "incerto", "erro" ->
                if (o.has("id")) DaPonte.Resultado(o.getInt("id"), tipo, o.optString("motivo"), o.optLong("apertou")) else null
            "ilegivel" -> DaPonte.Ilegivel(o.optLong("win"), o.optLong("quando"))
            "longo" -> DaPonte.Longo(o.getInt("letras"))
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private companion object {
        /** Nenhum pedido em JSON é vazio. */
        const val FIM = ""
        const val ID_QUE_NAO_EXISTE = 0
        const val ESPERA_PARA_PARAR_S = 5L
    }
}
