package ligacao

import java.io.Closeable
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import org.json.JSONObject

/**
 * Ponte de mentira: um programa de verdade, iniciado como a `ponte.exe`, que repassa a entrada e a saída padrão para o
 * teste por um soquete local. O teste decide cada linha do contrato que a "ponte" diz.
 */
object PonteFalsa {
    @JvmStatic fun main(args: Array<String>) {
        val soquete = Socket(InetAddress.getLoopbackAddress(), args[0].toInt())
        val paraOTeste = soquete.getOutputStream().writer(Charsets.UTF_8)
        paraOTeste.write("APP " + args.drop(1).joinToString(" ") + "\n")
        paraOTeste.flush()
        thread(isDaemon = true) {
            System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { paraOTeste.write(it + "\n"); paraOTeste.flush() }
            exitProcess(0)
        }
        val saida = FileOutputStream(FileDescriptor.out)
        soquete.getInputStream().bufferedReader(Charsets.UTF_8).forEachLine {
            if (it.startsWith("SAIR ")) exitProcess(it.substring(5).toInt())
            saida.write((it + "\n").toByteArray(Charsets.UTF_8))
            saida.flush()
        }
        exitProcess(0)
    }
}

/** O java que roda o teste, com o classpath do teste (o Gradle informa em `barberflow.classpath`). */
fun javaDoTeste(classe: String, vararg args: String): List<String> = listOf(
    System.getProperty("java.home") + "/bin/java", "-Xmx96m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
    "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-cp", System.getProperty("barberflow.classpath"), classe, *args,
)

/** O lado do teste: cada ponte que o robô inicia vira uma [Conexao]. */
class ServidorDaPonte : Closeable {
    private val soquete = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val abertas = mutableListOf<Conexao>()

    fun comando(): List<String> = javaDoTeste("ligacao.PonteFalsa", soquete.localPort.toString())

    fun aceitar(prazoMs: Int = 30_000): Conexao {
        soquete.soTimeout = prazoMs
        return Conexao(soquete.accept()).also(abertas::add)
    }

    fun ninguemLigaEm(ms: Int): Boolean = try {
        aceitar(ms)
        false
    } catch (_: SocketTimeoutException) {
        true
    }

    override fun close() {
        abertas.forEach(Conexao::close)
        soquete.close()
    }
}

class Conexao(private val soquete: Socket) : Closeable {
    private val entrada = soquete.getInputStream().bufferedReader(Charsets.UTF_8)
    private val saida = soquete.getOutputStream().writer(Charsets.UTF_8)
    val app: String = entrada.readLine().removePrefix("APP ")
    private val chegaram = LinkedBlockingQueue<JSONObject>()
    private val guardados = mutableListOf<JSONObject>()

    /** Todo pedido que o robô fez, na ordem. */
    val historico = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())

    init {
        thread(isDaemon = true) {
            runCatching {
                entrada.forEachLine {
                    val pedido = JSONObject(it)
                    historico.add(pedido)
                    chegaram.put(pedido)
                }
            }
        }
    }

    fun manda(vararg pares: Pair<String, Any>) {
        val linha = JSONObject()
        for ((chave, valor) in pares) linha.put(chave, valor)
        saida.write(linha.toString() + "\n")
        saida.flush()
    }

    fun sair(codigo: Int) {
        saida.write("SAIR $codigo\n")
        saida.flush()
    }

    /** O próximo pedido do robô sobre [id] que seja de um dos [tipos]. Nulo se não vier no prazo. */
    fun talvez(id: Int, vararg tipos: String, prazoMs: Long = 15_000): JSONObject? {
        val fim = System.currentTimeMillis() + prazoMs
        while (true) {
            val indice = guardados.indexOfFirst { it.getInt("id") == id && it.getString("t") in tipos }
            if (indice >= 0) return guardados.removeAt(indice)
            val falta = fim - System.currentTimeMillis()
            if (falta <= 0) return null
            guardados.add(chegaram.poll(falta, TimeUnit.MILLISECONDS) ?: return null)
        }
    }

    fun espera(id: Int, vararg tipos: String): JSONObject =
        talvez(id, *tipos) ?: throw AssertionError("o robô não mandou ${tipos.toList()} do id $id; mandou ${resumo()}")

    /** Tipos e ids, sem o texto: é o que pode aparecer na saída de um teste. */
    fun resumo(): List<String> = synchronized(historico) { historico.map { it.getString("t") + " " + it.getInt("id") } }

    override fun close() {
        runCatching { soquete.close() }
    }
}

/** Uma ponte travada: está viva e nunca lê o que o robô pede. */
object PonteSurda {
    @JvmStatic fun main(args: Array<String>) = Thread.sleep(60_000)
}
