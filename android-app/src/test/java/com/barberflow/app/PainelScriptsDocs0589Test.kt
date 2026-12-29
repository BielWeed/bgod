package com.barberflow.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes estaticos OS-independentes da Fatia 4 da 0.5.89 (`fix-0589-painel-scripts-docs`):
 * - `abrir-painel.sh` valida `$_ROOT`, `$_ROOT/scripts` e `$_ROOT/scripts/painel` quanto a
 *   `ReparsePoint`/diretorio antes de criar `.adb` e `.adb/painel`;
 * - `abrir-painel.sh` usa `[System.IO.File]::GetAttributes` diretamente (capturando
 *   `FileNotFoundException` e `DirectoryNotFoundException`), sem pre-check `File::Exists` ou
 *   `Directory::Exists` e sem `Remove-Item`;
 * - `cleanup()` e o `finally` de escrita parcial protegem contra `ReparsePoint` nos diretorios
 *   pais e em `painel.html` antes de `[System.IO.File]::Delete`;
 * - `inventario-funcoes.md` alinha as mensagens vazias e de truncamento de lembretes e auditoria
 *   com `OperationsHistoryPanel.kt`.
 */
class PainelScriptsDocs0589Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val repoRoot: File =
        moduleDir.canonicalFile.parentFile ?: error("Nao foi possivel resolver a raiz do repositorio")

    private fun readRepoFile(relativePath: String): String =
        File(repoRoot, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `abrir painel sh validates root scripts and painel dirs before CreateDirectory`() {
        val sh = readRepoFile("scripts/painel/abrir-painel.sh")
        val prepStart = sh.indexOf("BF_ROOT=\"\$ROOTW\" BF_SCRIPTS=\"\$SCRIPTSW\" BF_PAINEL_DIR=\"\$PAINEL_DIRW\" PAINEL_CHECK_ADB=\"\$ADB_DIRW\" PAINEL_CHECK_DIR=\"\$DIRW\"")
        assertTrue("bloco de preparacao de diretorios nao encontrado", prepStart >= 0)

        val preamble = sh.substring(0, prepStart)
        assertTrue(
            "ROOTW, SCRIPTSW e PAINEL_DIRW devem ser resolvidos antes do bloco de preparacao",
            preamble.contains("ROOTW=\"\$(cygpath -w \"\$_ROOT\")\"") &&
                preamble.contains("SCRIPTSW=\"\$(cygpath -w \"\$_ROOT/scripts\")\"") &&
                preamble.contains("PAINEL_DIRW=\"\$(cygpath -w \"\$_ROOT/scripts/painel\")\""),
        )

        val prepBlock = sh.substring(prepStart).substringBefore("if command -v openssl")
        val baseLoopIdx = prepBlock.indexOf("foreach (\$raw in @(\$env:BF_ROOT, \$env:BF_SCRIPTS, \$env:BF_PAINEL_DIR))")
        val baseAttrsIdx = prepBlock.indexOf("[System.IO.File]::GetAttributes(\$d)")
        val baseReparseIdx = prepBlock.indexOf("[System.IO.FileAttributes]::ReparsePoint", startIndex = baseAttrsIdx)
        val baseDirIdx = prepBlock.indexOf("[System.IO.FileAttributes]::Directory", startIndex = baseReparseIdx)
        val createDirIdx = prepBlock.indexOf("[System.IO.Directory]::CreateDirectory(\$p)")
        assertTrue(
            "BF_ROOT, BF_SCRIPTS e BF_PAINEL_DIR devem ser validados quanto a ReparsePoint e Directory antes de CreateDirectory",
            baseLoopIdx in 0 until baseAttrsIdx &&
                baseAttrsIdx < baseReparseIdx &&
                baseReparseIdx < baseDirIdx &&
                baseDirIdx < createDirIdx,
        )
    }

    @Test
    fun `abrir painel sh avoids Exists prechecks and Remove Item across all powershell blocks`() {
        val sh = readRepoFile("scripts/painel/abrir-painel.sh")
        assertFalse(
            "abrir-painel.sh nao deve fazer pre-check File::Exists antes de GetAttributes",
            sh.contains("File]::Exists"),
        )
        assertFalse(
            "abrir-painel.sh nao deve fazer pre-check Directory::Exists antes de GetAttributes",
            sh.contains("Directory]::Exists"),
        )
        assertFalse(
            "abrir-painel.sh nao deve remover arquivo temporario via Remove-Item sem validar ReparsePoint",
            sh.contains("Remove-Item"),
        )

        val prepBlock = sh.substringAfter("PAINEL_CHECK_ADB=\"\$ADB_DIRW\" PAINEL_CHECK_DIR=\"\$DIRW\" \"\$PS\"")
            .substringBefore("if command -v openssl")
        assertEquals(
            "bloco de preparacao deve usar GetAttributes diretamente com catch FileNotFoundException em .adb/.adb/painel e decisao.json/painel.html",
            2,
            Regex("catch \\[System\\.IO\\.FileNotFoundException\\]").findAll(prepBlock).count(),
        )
        assertEquals(
            "bloco de preparacao deve capturar DirectoryNotFoundException em .adb/.adb/painel e decisao.json/painel.html",
            2,
            Regex("catch \\[System\\.IO\\.DirectoryNotFoundException\\]").findAll(prepBlock).count(),
        )
        assertFalse("bloco de preparacao nao deve conter operador &&", prepBlock.contains(" && "))

        val cleanupBlock = sh.substringAfter("cleanup() {").substringBefore("trap cleanup EXIT")
        val cleanupDelSection = cleanupBlock.substringAfter("BF_ROOT=\"\$ROOTW\"")
        val cleanupDirsIdx = cleanupDelSection.indexOf("foreach (\$raw in @(\$env:BF_ROOT, \$env:BF_SCRIPTS, \$env:BF_PAINEL_DIR, \$env:PAINEL_CHECK_ADB, \$env:PAINEL_CHECK_DIR))")
        val cleanupHtmlIdx = cleanupDelSection.indexOf("[System.IO.File]::GetAttributes(\$p)")
        val cleanupDeleteIdx = cleanupDelSection.indexOf("[System.IO.File]::Delete(\$p)")
        assertTrue(
            "cleanup() deve validar diretorios pais e painel.html via GetAttributes antes de Delete",
            cleanupDirsIdx in 0 until cleanupHtmlIdx && cleanupHtmlIdx < cleanupDeleteIdx,
        )
        assertEquals(
            "cleanup() deve capturar FileNotFoundException nos diretorios e em painel.html",
            2,
            Regex("catch \\[System\\.IO\\.FileNotFoundException\\]").findAll(cleanupDelSection).count(),
        )
        assertEquals(
            "cleanup() deve capturar DirectoryNotFoundException nos diretorios e em painel.html",
            2,
            Regex("catch \\[System\\.IO\\.DirectoryNotFoundException\\]").findAll(cleanupDelSection).count(),
        )
        assertFalse("bloco PowerShell de cleanup() nao deve conter operador &&", cleanupDelSection.contains(" && "))
    }

    @Test
    fun `abrir painel sh write block validates base dirs and guards partial delete`() {
        val sh = readRepoFile("scripts/painel/abrir-painel.sh")
        val writeBlock = sh.substringAfter("} | BF_ROOT=\"\$ROOTW\" BF_SCRIPTS=\"\$SCRIPTSW\" BF_PAINEL_DIR=\"\$PAINEL_DIRW\"")
            .substringBefore("# Servidor apenas em loopback")

        assertTrue(
            "bloco de gravacao deve validar os 5 diretorios via GetAttributes",
            writeBlock.contains("foreach (\$raw in @(\$env:BF_ROOT, \$env:BF_SCRIPTS, \$env:BF_PAINEL_DIR, \$env:PAINEL_CHECK_ADB, \$env:PAINEL_CHECK_DIR))"),
        )
        assertTrue(
            "bloco de gravacao deve rejeitar PAINEL_HTMLW vazio",
            writeBlock.contains("if ([string]::IsNullOrEmpty(\$env:PAINEL_HTMLW))"),
        )
        assertEquals(
            "bloco de gravacao deve capturar FileNotFoundException nos diretorios e em painel.html",
            2,
            Regex("catch \\[System\\.IO\\.FileNotFoundException\\]").findAll(writeBlock).count(),
        )
        assertEquals(
            "bloco de gravacao deve capturar DirectoryNotFoundException nos diretorios e em painel.html",
            2,
            Regex("catch \\[System\\.IO\\.DirectoryNotFoundException\\]").findAll(writeBlock).count(),
        )

        val htmlAttrsIdx = writeBlock.indexOf("\$attrs = [System.IO.File]::GetAttributes(\$p)")
        val htmlReparseIdx = writeBlock.indexOf("painel.html nao pode ser reparse point.")
        val htmlExistsIdx = writeBlock.indexOf("painel.html ja existe.")
        val createNewIdx = writeBlock.indexOf("[System.IO.FileMode]::CreateNew")
        assertTrue(
            "bloco de gravacao deve checar ReparsePoint em painel.html antes de acusar existencia e antes de CreateNew",
            htmlAttrsIdx in 0 until htmlReparseIdx &&
                htmlReparseIdx < htmlExistsIdx &&
                htmlExistsIdx < createNewIdx,
        )

        val partialCleanup = writeBlock.substringAfter("if (-not \$written)")
        val guardDirsIdx = partialCleanup.indexOf("foreach (\$raw in @(\$env:BF_ROOT, \$env:BF_SCRIPTS, \$env:BF_PAINEL_DIR, \$env:PAINEL_CHECK_ADB, \$env:PAINEL_CHECK_DIR))")
        val guardFileIdx = partialCleanup.indexOf("[System.IO.File]::GetAttributes(\$p)")
        val guardReparseIdx = partialCleanup.indexOf("[System.IO.FileAttributes]::ReparsePoint", startIndex = guardFileIdx)
        val guardDeleteIdx = partialCleanup.indexOf("[System.IO.File]::Delete(\$p)")
        assertTrue(
            "limpeza de escrita parcial deve validar diretorios e ReparsePoint de painel.html antes de Delete",
            guardDirsIdx in 0 until guardFileIdx &&
                guardFileIdx < guardReparseIdx &&
                guardReparseIdx < guardDeleteIdx,
        )
        assertFalse("bloco de gravacao nao deve conter operador &&", writeBlock.contains(" && "))
    }

    @Test
    fun `inventario funcoes matches OperationsHistoryPanel empty and truncation texts`() {
        val panel = readRepoFile("android-app/src/main/java/com/barberflow/app/OperationsHistoryPanel.kt")
        val remindersEmpty = "Nenhum lembrete agora."
        val remindersTruncated = "Mostrando os 100 primeiros lembretes. Para ver todos, exporte em Instalação › Cópia de segurança."
        val auditEmpty = "Nenhum registro ainda."
        val auditTruncated = "Mostrando os 100 registros mais recentes."

        for (literal in listOf(remindersEmpty, remindersTruncated, auditEmpty, auditTruncated)) {
            assertTrue("OperationsHistoryPanel.kt deve conter string real: $literal", panel.contains("\"$literal\""))
        }

        val doc = readRepoFile("docs/design/2026-12-redesenho/inventario-funcoes.md")
        val reminderLines = doc.lines().filter { it.contains("BarberDao.displayReminders()") }
        assertEquals("deve haver exatamente uma linha para BarberDao.displayReminders()", 1, reminderLines.size)
        val reminderLine = reminderLines.single()
        assertTrue("linha de lembretes deve manter LIMIT 101", reminderLine.contains("LIMIT 101"))
        assertTrue("linha de lembretes deve manter >100:", reminderLine.contains(">100:"))
        assertTrue("linha de lembretes deve citar texto vazio real", reminderLine.contains("\"$remindersEmpty\""))
        assertTrue("linha de lembretes deve citar texto de truncamento real", reminderLine.contains("\"$remindersTruncated\""))
        assertFalse(
            "linha de lembretes nao deve manter texto antigo de vazio",
            reminderLine.contains("Nenhum lembrete registrado."),
        )
        assertFalse(
            "linha de lembretes nao deve manter texto antigo de truncamento",
            reminderLine.contains("Mostrando 100 lembretes, com pendentes primeiro. Exportação completa disponível no Painel."),
        )

        val auditLines = doc.lines().filter { it.contains("BarberDao.auditEvents()") }
        assertEquals("deve haver exatamente uma linha para BarberDao.auditEvents()", 1, auditLines.size)
        val auditLine = auditLines.single()
        assertTrue("linha de auditoria deve manter LIMIT 101", auditLine.contains("LIMIT 101"))
        assertTrue("linha de auditoria deve manter >100:", auditLine.contains(">100:"))
        assertTrue("linha de auditoria deve citar texto vazio real", auditLine.contains("\"$auditEmpty\""))
        assertTrue("linha de auditoria deve citar texto de truncamento real", auditLine.contains("\"$auditTruncated\""))
        assertFalse(
            "linha de auditoria nao deve manter texto antigo de vazio",
            auditLine.contains("Nenhuma operação registrada ainda."),
        )
        assertFalse(
            "linha de auditoria nao deve manter texto antigo de truncamento",
            auditLine.contains("Histórico mostra até 100 operações mais recentes. Exporte no Painel para consultar todos os registros."),
        )
    }
}
