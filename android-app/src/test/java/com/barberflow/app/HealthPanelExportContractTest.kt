package com.barberflow.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Garante que a exportação do diagnóstico em `HealthPanel`:
 * 1. gere o JSON antes de abrir `openOutputStream(uri, "wt")` (não trunca o arquivo se a serialização falhar);
 * 2. execute abertura e escrita em `withContext(Dispatchers.IO + NonCancellable)` (sobrevive à rotação).
 */
class HealthPanelExportContractTest {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun exportBlock(): String {
        val source = File(moduleDir, "src/main/java/com/barberflow/app/HealthPanel.kt")
            .readText()
            .replace("\r\n", "\n")
        val startMarker = "rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("
        val endMarker = "snapshot = report"
        val start = source.indexOf(startMarker)
        assertTrue("bloco de exportação não encontrado em HealthPanel.kt", start >= 0)
        val end = source.indexOf(endMarker, startIndex = start)
        assertTrue("marcador de fim da exportação não encontrado em HealthPanel.kt", end > start)
        return source.substring(start, end)
    }

    @Test
    fun `HealthPanel serializes report json before opening output stream with truncate mode`() {
        val block = exportBlock()
        val toJsonIndex = block.indexOf("report.toJson()")
        val openStreamIndex = block.indexOf("""openOutputStream(uri, "wt")""")
        assertTrue("report.toJson() ausente no bloco de exportação", toJsonIndex >= 0)
        assertTrue("""openOutputStream(uri, "wt") ausente no bloco de exportação""", openStreamIndex >= 0)
        assertTrue(
            "report.toJson() precisa rodar antes de openOutputStream(uri, \"wt\") para evitar truncar arquivo em erro",
            toJsonIndex < openStreamIndex,
        )
    }

    @Test
    fun `HealthPanel writes diagnostic export inside IO with NonCancellable`() {
        val block = exportBlock()
        val nonCancellableIndex = block.indexOf("withContext(Dispatchers.IO + NonCancellable)")
        val openStreamIndex = block.indexOf("""openOutputStream(uri, "wt")""")
        assertTrue(
            "escrita do diagnóstico precisa rodar em withContext(Dispatchers.IO + NonCancellable)",
            nonCancellableIndex >= 0 && nonCancellableIndex < openStreamIndex,
        )
    }
}
