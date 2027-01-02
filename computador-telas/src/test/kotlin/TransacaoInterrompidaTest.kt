// O programa que sai, é morto ou fecha o banco no meio de uma transação: o que fica no disco é tudo ou nada. Banco de
// verdade em pasta temporária, num programa à parte.
import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.fecharComLimite

/** Bem mais do que o SQLite guarda só na memória: parte da transação já está no arquivo antes de ela terminar. */
private const val NO_MEIO = 3_000
private val NOME_GRANDE = "Inventado ".repeat(200)

/** O programa à parte: grava um cliente, abre uma transação com muitos e faz o que o [modo] manda, ainda dentro dela. */
object ParaNoMeio {
    @JvmStatic fun main(args: Array<String>) {
        val db = AppDatabase.open(File(args[0]))
        val modo = args[1]
        runBlocking {
            db.dao().saveClient(ClientEntity("antes", "Cliente Inventado", ""))
            val dentro = CompletableDeferred<Unit>()
            val solta = CompletableDeferred<Unit>()
            val gravacao = launch(Dispatchers.IO) {
                db.withTransaction {
                    repeat(NO_MEIO) { db.dao().saveClient(ClientEntity("meio$it", NOME_GRANDE, "")) }
                    dentro.complete(Unit)
                    solta.await()
                }
            }
            dentro.await()
            val registro = File(args[0] + "-wal")
            println("wal=${registro.length()}")
            when (modo) {
                "terminar" -> {
                    solta.complete(Unit)
                    gravacao.join()
                }
                "sair" -> exitProcess(0)
                "morrer" -> Runtime.getRuntime().halt(0)
                "ser morto" -> {
                    println("dentro")
                    System.out.flush()
                    Thread.sleep(60_000)
                }
                // O que a entrada de verdade faz: fecha o banco com prazo e sai, com a gravação ainda presa.
                "fechar e sair" -> {
                    println("fechou=${fecharComLimite(2_000) { db.close() }}")
                    exitProcess(0)
                }
                // Fecha o banco e só depois a transação tenta terminar.
                "fechar e terminar" -> {
                    val fio = thread(isDaemon = true) { db.close() }
                    fio.join(1_000)
                    println("fechou antes de terminar=${!fio.isAlive}")
                    solta.complete(Unit)
                    gravacao.join()
                    fio.join(10_000)
                }
            }
        }
        System.out.flush()
        exitProcess(0)
    }
}

class TransacaoInterrompidaTest {
    @get:Rule val teto = Timeout.seconds(150)

    /** Roda o programa à parte e devolve quantos clientes da transação ficaram no disco. */
    private fun ficaram(modo: String): Int {
        val casa = Files.createTempDirectory("barberflow-meio-").toFile()
        val banco = File(casa, "barber-flow.db")
        val programa = ProcessBuilder(
            System.getProperty("java.home") + "/bin/java", "-Xmx160m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
            "-cp", System.getProperty("barberflow.classpath") ?: System.getProperty("java.class.path"), "ParaNoMeio", banco.path, modo,
        ).redirectErrorStream(true).start()
        val saida = mutableListOf<String>()
        val le = thread(isDaemon = true) { programa.inputStream.bufferedReader().forEachLine { saida.add(it) } }
        try {
            if (modo == "ser morto") {
                val limite = System.nanoTime() + 60_000_000_000L
                while ("dentro" !in saida.toList() && programa.isAlive && System.nanoTime() < limite) Thread.sleep(50)
                assertTrue("dentro" in saida.toList(), "não chegou ao meio da transação: $saida")
                programa.destroyForcibly()
            }
            assertTrue(programa.waitFor(60, TimeUnit.SECONDS), "o programa à parte não saiu: $saida")
            le.join(5_000)
        } finally {
            programa.destroyForcibly()
        }
        assertTrue(saida.any { it.startsWith("wal=") && it.substringAfter('=').toLong() > 1_000_000 }, "$saida")
        val db = AppDatabase.open(banco)
        val ids = try {
            runBlocking { db.dao().clients().first().map { it.id } }
        } finally {
            db.close()
        }
        casa.deleteRecursively()
        assertTrue("antes" in ids, "perdeu o que já estava gravado ($modo): $saida")
        val meio = ids.count { it.startsWith("meio") }
        println("transação interrompida - $modo: ficaram $meio de $NO_MEIO; ${saida.filter { it.startsWith("fechou") }}")
        return meio
    }

    @Test
    fun `transacao que termina fica inteira`() = assertEquals(NO_MEIO, ficaram("terminar"))

    @Test
    fun `sair no meio da transacao nao grava nada dela`() = assertEquals(0, ficaram("sair"))

    @Test
    fun `parar de repente no meio da transacao nao grava nada dela`() = assertEquals(0, ficaram("morrer"))

    @Test
    fun `ser morto no meio da transacao nao grava nada dela`() = assertEquals(0, ficaram("ser morto"))

    @Test
    fun `fechar o banco com a gravacao presa e sair nao grava nada dela`() = assertEquals(0, ficaram("fechar e sair"))

    @Test
    fun `fechar o banco antes de a transacao terminar da tudo ou nada`() {
        val meio = ficaram("fechar e terminar")
        assertTrue(meio == 0 || meio == NO_MEIO, "ficou pela metade: $meio de $NO_MEIO")
    }
}
