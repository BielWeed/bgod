package com.barberflow.app.instalacao

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Caca K4i (21/12/2026): a tela "Ligar o robo" tambem nao le SharedPreferences na thread principal, alem de `paused` (K3e).
 *
 * Antes, a cada 1,5 s do polling e a cada retomada ela lia `operationalEnabled` na thread principal, e a cada recomposicao chamava
 * `currentAlertsAction`, que le `RobotWatchState.permissionRequests` (cria o `RobotWatchState` e le o `SharedPreferences` toda vez).
 *
 * Decisao registrada (atualizada na 0.5.91): nem o primeiro quadro nem as leituras repetidas abrem SharedPreferences na thread
 * principal. A tela inicia a partir do snapshot em memoria do ViewModel (em rotacao) ou neutra (escondendo os cards ate `estadosLidos`)
 * e le `operationalEnabled`, `MessagingSettings` e `currentAlertsAction` em `Dispatchers.IO`.
 */
class CacaK4iTest {
    private val moduleDir: File = listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val screen: String =
        File(moduleDir, "src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt").readText().replace("\r\n", "\n")

    @Test fun `caca K4i - the generic reader runs the read off the calling thread and returns its value`() {
        val caller = Thread.currentThread()
        var readOn: Thread? = null
        val value = runBlocking {
            lerForaDaThreadPrincipal {
                readOn = Thread.currentThread()
                42
            }
        }
        assertEquals(42, value)
        assertNotEquals("a leitura nao pode rodar na thread de quem chama (a principal, na tela)", caller, readOn)
        assertEquals("o pool de IO", true, readOn?.name?.contains("DefaultDispatcher"))
        assertFalse(readOn === caller)
    }

    private val lines: List<String> = screen.lines()

    private fun readsOutsideTheMainThread(token: String): List<String> = lines.withIndex().filter { (_, line) ->
        line.contains(token) && !line.trimStart().startsWith("import ") && !line.trimStart().startsWith("//") && !line.trimStart().startsWith("*")
    }.filter { (index, line) ->
        val inIo = (maxOf(0, index - 8)..index).any { lines[it].contains("withContext(Dispatchers.IO)") }
        !(line.contains("remember(context)") || line.contains("lerForaDaThreadPrincipal") || inIo)
    }.map { it.value.trim() }

    @Test fun `caca K4i - every read of operationalEnabled and of the alerts action is the first frame, the IO reader or an IO block`() {
        assertEquals("leituras de operationalEnabled na thread principal", emptyList<String>(), readsOutsideTheMainThread("settings.operationalEnabled"))
        assertEquals("leituras do pedido de permissao na thread principal", emptyList<String>(), readsOutsideTheMainThread("currentAlertsAction("))
        assertEquals("ninguem le o RobotWatchState direto na tela", 0, Regex("""RobotWatchState\(""").findAll(screen).count())
    }

    @Test fun `caca K4i - the polling and the resume still refresh the states through the IO reader`() {
        assertTrue(
            "as leituras repetidas passam pelo leitor fora da thread principal",
            screen.contains("lerForaDaThreadPrincipal { settings.operationalEnabled to currentAlertsAction(context, avisosAgora) }"),
        )
        // Sem leitura sincrona na composicao: inicia neutro e carrega em IO junto com os demais estados (0.5.91).
        assertFalse(
            "currentAlertsAction nao deve ser lido na composicao inicial",
            screen.contains("mutableStateOf(currentAlertsAction(context, avisosLigados))"),
        )
        assertFalse(
            "MessagingSettings nao deve ser aberto na composicao inicial",
            screen.contains("val settings = remember(context) { MessagingSettings(context) }"),
        )
        assertTrue(
            "acaoAvisos reaproveita snapshot em memoria do ViewModel ou inicia neutro antes do snapshot inicial de IO",
            screen.contains("var acaoAvisos by remember(context) { mutableStateOf(vm.ultimaAcaoAvisos ?: AlertsAction.NONE) }"),
        )
        assertTrue(
            "settings e instanciado fora da thread principal",
            screen.contains("val settings = lerForaDaThreadPrincipal { MessagingSettings(context) }"),
        )
        assertTrue("a retomada atualiza os estados", screen.contains("scope.launch { atualizarEstados() }"))
        val polling = screen.substringAfter("repeatOnLifecycle(Lifecycle.State.RESUMED)").substringBefore("delay(POLL_INTERVAL_MS)")
        assertTrue("o polling atualiza os estados", polling.contains("atualizarEstados()"))
    }
}
