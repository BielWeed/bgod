package com.barberflow.app.instalacao

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Garante que `RoboGuiaScreen` e `FuncionamentoScreen` não façam IPC nem leitura sincronizada
 * de diagnóstico/JSONArray na composição inicial ou fora de `Dispatchers.IO`.
 */
class MainThreadDiagnosticsContractTest {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun readSource(relativePath: String): List<String> =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n").lines()

    private fun callsOutsideIo(
        lines: List<String>,
        token: String,
        ioMarkers: List<String>,
        maxLookback: Int = 8,
        ignore: (String) -> Boolean = { false },
    ): List<String> = lines.withIndex()
        .filter { (_, line) ->
            val trimmed = line.trimStart()
            line.contains(token) &&
                !trimmed.startsWith("import ") &&
                !trimmed.startsWith("//") &&
                !trimmed.startsWith("*") &&
                !ignore(trimmed)
        }
        .filter { (index, line) ->
            val inIoBlock = (maxOf(0, index - maxLookback)..index).any { candidate ->
                val candidateTrimmed = lines[candidate].trimStart()
                !candidateTrimmed.startsWith("internal suspend fun ") &&
                    ioMarkers.any { marker -> lines[candidate].contains(marker) }
            }
            !inIoBlock && ioMarkers.none { marker -> line.contains(marker) }
        }
        .map { (index, line) -> "${index + 1}: ${line.trim()}" }

    @Test
    fun `RoboGuiaScreen never runs listener, WhatsApp Business or alerts IPC in remember or outside IO reader`() {
        val lines = readSource("src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt")
        val ioMarkers = listOf("lerForaDaThreadPrincipal", "withContext(Dispatchers.IO)")

        assertEquals(
            "lerNotificacoesLiberadas fora de IO em RoboGuiaScreen.kt",
            emptyList<String>(),
            callsOutsideIo(lines, "lerNotificacoesLiberadas(", ioMarkers) {
                it.startsWith("private fun lerNotificacoesLiberadas(")
            },
        )
        assertEquals(
            "isWhatsAppBusinessInstalled fora de IO em RoboGuiaScreen.kt",
            emptyList<String>(),
            callsOutsideIo(lines, "isWhatsAppBusinessInstalled(", ioMarkers) {
                it.startsWith("internal fun isWhatsAppBusinessInstalled(") ||
                    it.startsWith("com.barberflow.app.messaging.isWhatsAppBusinessInstalled(")
            },
        )
        assertEquals(
            "RobotAlerts.areAlertsEnabled fora de IO em RoboGuiaScreen.kt",
            emptyList<String>(),
            callsOutsideIo(lines, "RobotAlerts.areAlertsEnabled(", ioMarkers),
        )
    }

    @Test
    fun `RoboGuiaScreen never runs AppStartup rebindListener outside IO block`() {
        val lines = readSource("src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt")
        assertEquals(
            "AppStartup.rebindListener fora de IO em RoboGuiaScreen.kt",
            emptyList<String>(),
            callsOutsideIo(lines, "AppStartup.rebindListener(", listOf("withContext(Dispatchers.IO)"), maxLookback = 0),
        )
    }

    @Test
    fun `FuncionamentoScreen initializes diagnostic and dismissed warnings neutrally and loads them off main thread`() {
        val lines = readSource("src/main/java/com/barberflow/app/instalacao/FuncionamentoScreen.kt")
        val text = lines.joinToString("\n")
        val ioMarkers = listOf("withContext(Dispatchers.IO)", "finishDespiteRotation")

        assertFalse(
            "FuncionamentoPanel não pode ler settings.lastDiagnostic na composição inicial",
            text.contains("mutableStateOf(settings.lastDiagnostic)"),
        )
        assertFalse(
            "FuncionamentoPanel não pode ler settings.lastDiagnosticAt na composição inicial",
            text.contains("mutableStateOf(settings.lastDiagnosticAt)"),
        )
        assertFalse(
            "FuncionamentoPanel não pode ler settings.dismissedConfirmationWarnings na composição inicial",
            text.contains("mutableStateOf<List<DismissedConfirmationWarning>>(settings.dismissedConfirmationWarnings)"),
        )
        assertEquals(
            "leituras de settings.lastDiagnostic fora de IO em FuncionamentoScreen.kt",
            emptyList<String>(),
            callsOutsideIo(lines, "settings.lastDiagnostic", ioMarkers, maxLookback = 16),
        )
        assertEquals(
            "leituras de settings.dismissedConfirmationWarnings fora de IO em FuncionamentoScreen.kt",
            emptyList<String>(),
            callsOutsideIo(lines, "settings.dismissedConfirmationWarnings", ioMarkers, maxLookback = 16),
        )
    }
}
