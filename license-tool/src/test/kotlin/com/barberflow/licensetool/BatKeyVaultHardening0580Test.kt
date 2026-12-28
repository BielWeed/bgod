package com.barberflow.licensetool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Cobertura das proteções de CSV (`KeyVault.csvCell`), fsync em `UpdateManifestPublisher`
 * e endurecimento do `Gerar-Codigo-de-Ativacao.bat` (0.5.80).
 */
class BatKeyVaultHardening0580Test {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun vault(): KeyVault = KeyVault(File(tempFolder.root, "cofre-${System.nanoTime()}"))

    @Test
    fun csvCell_neutralizesFormulaPrefixesIncludingAfterUnicodeWhitespaceAndFormatMarks() {
        val kv = vault()
        val prefixes = listOf(
            "",
            " ",
            "\u00A0", // NBSP
            "\u180E", // Mongolian vowel separator
            "\u2007", // figure space
            "\u202F", // narrow NBSP
            "\u2800", // braille blank
            "\u3164", // hangul filler
            "\uFEFF", // BOM
            "\uFFA0", // halfwidth hangul filler
            "\u200B", // zero width space (FORMAT)
            "\u2060", // word joiner (FORMAT)
            "\u202E", // bidi RLO (FORMAT)
        )
        for (prefix in prefixes) {
            for (trigger in listOf('=', '+', '-', '@', '\t', '\r')) {
                val input = "${prefix}${trigger}cmd|' /C calc'!A0"
                val cell = kv.csvCell(input)
                assertTrue(
                    "prefixo U+${if (prefix.isEmpty()) "NONE" else "%04X".format(prefix[0].code)} + '$trigger' deveria começar com apóstrofo: <$cell>",
                    cell.startsWith("'") || cell.startsWith("\"'"),
                )
            }
        }
    }

    @Test
    fun csvCell_normalizesUnicodeLineBreaksAndStripsControlsWhilePreservingTab() {
        val kv = vault()
        assertEquals("a b c d e f g", kv.csvCell("a\r\nb\rc\nd\u000Be\u000Cf\u0085g"))
        assertEquals("linha1 linha2 linha3", kv.csvCell("linha1\u2028linha2\u2029linha3"))
        assertEquals("ok\tsep", kv.csvCell("ok\u0000\u0007\u001F\u007F\u0080\u009F\tsep"))
    }

    @Test
    fun csvCell_preservesRegularValuesAndQuotesCommasAndQuotes() {
        val kv = vault()
        assertEquals("Barbearia do João", kv.csvCell("Barbearia do João"))
        assertEquals("\"Silva, Centro\"", kv.csvCell("Silva, Centro"))
        assertEquals("\"Zé \"\"Tesoura\"\"\"", kv.csvCell("Zé \"Tesoura\""))
        assertEquals("\"'=SOMA(A1,B1)\"", kv.csvCell("=SOMA(A1,B1)"))
    }

    @Test
    fun updateManifestPublisher_forcesTempFileBeforeAtomicMove() {
        val sourceFile = locateFromRepo("license-tool/src/main/kotlin/com/barberflow/licensetool/UpdateManifestPublisher.kt")
        val source = sourceFile.readText(Charsets.UTF_8).replace("\r\n", "\n")
        val openIndex = source.indexOf("FileChannel.open(")
        val forceIndex = source.indexOf("ch.force(true)")
        val moveIndex = source.indexOf("Files.move(tempPath, targetPath")
        assertTrue("FileChannel.open ausente em UpdateManifestPublisher.kt", openIndex >= 0)
        assertTrue("ch.force(true) ausente em UpdateManifestPublisher.kt", forceIndex > openIndex)
        assertTrue("Files.move deve ocorrer depois de ch.force(true)", moveIndex > forceIndex)
    }

    @Test
    fun bat_watchesOnlySrcMainCleansToolLibAndUsesBarberFlowBranding() {
        val batFile = locateFromRepo("Gerar-Codigo-de-Ativacao.bat")
        val bytes = batFile.readBytes()
        assertTrue("script vazio", bytes.isNotEmpty())
        assertTrue("somente ASCII", bytes.all { it.toInt() in 0..127 })
        val text = String(bytes, Charsets.US_ASCII)
        assertFalse("nenhum LF solto", Regex("(?<!\r)\n").containsMatchIn(text))
        assertFalse("nenhum CR solto", Regex("\r(?!\n)").containsMatchIn(text))
        assertTrue(text.contains("setlocal EnableExtensions DisableDelayedExpansion"))
        assertTrue("monitora license-tool\\src\\main", text.contains("'license-tool\\src\\main'"))
        assertTrue("monitora licensing-core\\src\\main", text.contains("'licensing-core\\src\\main'"))
        assertFalse("não monitora src inteiro (evita rebuild por src\\test)", text.contains("'license-tool\\src'"))
        assertFalse("não monitora src inteiro (evita rebuild por src\\test)", text.contains("'licensing-core\\src'"))
        assertTrue("reconstroi se faltar licensing-core.jar", text.contains("if not exist \"%REPO_TOOL%\\lib\\licensing-core.jar\" goto :tool_rebuild"))
        assertTrue("compara timestamps por jar", text.contains("BF_TOOL_JAR") && text.contains("BF_CORE_JAR"))
        assertTrue("copia para staging antes de trocar", text.contains("xcopy \"%REPO_TOOL%\" \"%TOOL_STAGE%\""))
        assertFalse("não apaga %TOOL_LIB% antes de xcopy", text.contains("rmdir /s /q \"%TOOL_LIB%\""))
        assertTrue("restaura instalação anterior em erro", text.contains(":tool_restore_old"))
        assertTrue("compara license-tool.jar", text.contains("fc /b \"%REPO_TOOL%\\lib\\license-tool.jar\""))
        assertTrue("compara licensing-core.jar", text.contains("fc /b \"%REPO_TOOL%\\lib\\licensing-core.jar\""))
        assertFalse("sem marca Salão em Dia", text.contains("SalaoEmDia", ignoreCase = true))
        assertFalse("sem marca salao-em-dia", text.contains("salao-em-dia", ignoreCase = true))
        assertFalse("sem marca salao-app", text.contains("salao-app", ignoreCase = true))
    }

    private fun locateFromRepo(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$relativePath não encontrado a partir de ${System.getProperty("user.dir")}")
    }
}
