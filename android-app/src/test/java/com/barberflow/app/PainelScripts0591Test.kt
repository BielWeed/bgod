package com.barberflow.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes estaticos OS-independentes da Fatia 3 da 0.5.91 (`fix-0591-painel-scripts`):
 * - `abrir-painel.sh` resolve `_ROOT` com `pwd -P`, remove checagens `-L` do MSYS2 e valida
 *   diretorios, `servir-painel-tcp.ps1` e `decisao.json` via PowerShell `GetAttributes` +
 *   `ReparsePoint` + `Directory`;
 * - `abrir-painel.sh` monitora se o processo do servidor permanece vivo antes de abrir o
 *   navegador e durante a espera por `decisao.json`, falhando rapido com codigo nao-zero;
 * - `servir-painel-tcp.ps1` remove pre-checks `File::Exists`, `Directory::Exists`, `Test-Path`
 *   e `Remove-Item`, usando `GetAttributes`, `ReparsePoint` e `File::Delete`.
 */
class PainelScripts0591Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val repoRoot: File =
        moduleDir.canonicalFile.parentFile ?: error("Nao foi possivel resolver a raiz do repositorio")

    private fun readRepoFile(relativePath: String): String =
        File(repoRoot, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `abrir painel sh resolves root with pwd -P and removes MSYS2 symlink flag checks`() {
        val sh = readRepoFile("scripts/painel/abrir-painel.sh")
        val rootLine = sh.lines().firstOrNull { it.startsWith("_ROOT=") }
            ?: error("linha _ROOT= nao encontrada em abrir-painel.sh")
        assertTrue(
            "_ROOT deve ser resolvido com pwd -P para eliminar symlinks e junctions",
            rootLine.contains("pwd -P"),
        )
        assertFalse(
            "abrir-painel.sh nao deve depender de -L do Git Bash (MSYS2) para detectar reparse points",
            Regex("""(?<!\w)-L\b""").containsMatchIn(sh),
        )
        assertFalse("abrir-painel.sh nao deve conter File::Exists", sh.contains("File]::Exists"))
        assertFalse("abrir-painel.sh nao deve conter Directory::Exists", sh.contains("Directory]::Exists"))
        assertFalse("abrir-painel.sh nao deve conter Test-Path", sh.contains("Test-Path"))
        assertFalse("abrir-painel.sh nao deve conter Remove-Item", sh.contains("Remove-Item"))
    }

    @Test
    fun `abrir painel sh checks server liveness before browser launch and during wait loop`() {
        val sh = readRepoFile("scripts/painel/abrir-painel.sh")
        val waitSection = sh.substringAfter("WAIT_EXIT=0")
        val fimDaEspera = "\n')\nwait \"\$!\" || WAIT_EXIT=\$?"
        assertTrue("a espera deve usar wait, para INT/TERM limparem na hora", waitSection.contains(fimDaEspera))
        val psWaitBlock = waitSection.substringBefore(fimDaEspera)

        assertFalse("bloco PowerShell de espera nao deve conter operador &&", psWaitBlock.contains(" && "))
        for (token in listOf(
            "function Assert-PanelDirs",
            "function Get-AttrsOrNull([string]\$path)",
            "function Test-ServerAlive([int]\$procId)",
            "function Read-DecisaoIfPresent([string]\$path)",
            "[System.Diagnostics.Process]::GetProcessById(\$procId)",
            "\$proc.HasExited",
            "catch [System.ArgumentException]",
            "catch [System.InvalidOperationException]",
            "catch [System.IO.FileNotFoundException]",
            "catch [System.IO.DirectoryNotFoundException]",
            "[System.IO.File]::GetAttributes",
            "[System.IO.FileAttributes]::ReparsePoint",
            "[System.IO.FileAttributes]::Directory",
            "Start-Process -FilePath \$env:BF_URL",
        )) {
            assertTrue("bloco de espera deve conter $token", psWaitBlock.contains(token))
        }

        val loopBody = psWaitBlock.substringAfter("for (\$tick = 0; \$tick -le \$maxTicks; \$tick++) {")
        val assertDirsIdx = loopBody.indexOf("Assert-PanelDirs")
        val firstReadIdx = loopBody.indexOf("Read-DecisaoIfPresent \$jsonPath")
        val aliveCheckIdx = loopBody.indexOf("if (-not (Test-ServerAlive \$serverPid))")
        val retryReadIdx = loopBody.indexOf("Read-DecisaoIfPresent \$jsonPath", startIndex = aliveCheckIdx)
        val exitDeadIdx = loopBody.indexOf("exit 2", startIndex = retryReadIdx)
        val browserIdx = loopBody.indexOf("Start-Process -FilePath \$env:BF_URL")
        assertTrue(
            "loop deve validar diretorios, ler decisao, checar servidor vivo com retry de decisao e so entao abrir o navegador",
            assertDirsIdx in 0 until firstReadIdx &&
                firstReadIdx < aliveCheckIdx &&
                aliveCheckIdx < retryReadIdx &&
                retryReadIdx < exitDeadIdx &&
                exitDeadIdx < browserIdx,
        )

        val exitHandling = waitSection.substringAfter("if [[ \"\$WAIT_EXIT\" -eq 0 ]]; then")
        assertTrue(
            "WAIT_EXIT=2 deve limpar SERVER_PID e sair com codigo nao-zero",
            exitHandling.contains("elif [[ \"\$WAIT_EXIT\" -eq 2 ]]; then") &&
                exitHandling.contains("SERVER_PID=\"\"") &&
                exitHandling.contains("exit 1"),
        )
    }

    @Test
    fun `servir painel tcp eliminates TOCTOU Exists Test-Path and Remove-Item checks`() {
        val src = readRepoFile("scripts/painel/servir-painel-tcp.ps1")
        assertFalse("servir-painel-tcp.ps1 nao deve conter operador &&", src.contains(" && "))
        assertFalse("servir-painel-tcp.ps1 nao deve conter File::Exists", src.contains("File]::Exists"))
        assertFalse("servir-painel-tcp.ps1 nao deve conter Directory::Exists", src.contains("Directory]::Exists"))
        assertFalse("servir-painel-tcp.ps1 nao deve conter Test-Path", src.contains("Test-Path"))
        assertFalse("servir-painel-tcp.ps1 nao deve conter Remove-Item", src.contains("Remove-Item"))

        val helper = src.substringAfter("function Get-AttributesOrNull([string]\$path) {")
            .substringBefore("\nfunction ")
        assertTrue(
            "Get-AttributesOrNull deve consultar GetAttributes diretamente e capturar ausencias",
            helper.contains("[System.IO.File]::GetAttributes(\$path)") &&
                helper.contains("catch [System.IO.FileNotFoundException]") &&
                helper.contains("catch [System.IO.DirectoryNotFoundException]") &&
                helper.contains("return \$null"),
        )

        val writeAtomic = src.substringAfter("function Write-AtomicFile(")
            .substringBefore("\n\$fullHtmlPath =")
        assertEquals(
            "Write-AtomicFile deve validar \$dir (inicial e pre-Move-Item), \$fullDest (inicial e pre-Move-Item), pai no finally e tmpPath no finally via Get-AttributesOrNull",
            6,
            Regex("""Get-AttributesOrNull """).findAll(writeAtomic).count(),
        )
        val moveIdx = writeAtomic.indexOf("Move-Item -LiteralPath \$tmpPath -Destination \$fullDest -Force -ErrorAction Stop")
        val resetCreatedIdx = writeAtomic.indexOf("\$tmpCreated = \$false", startIndex = moveIdx)
        val finallyDeleteIdx = writeAtomic.indexOf("[System.IO.File]::Delete(\$tmpPath)")
        assertTrue(
            "Write-AtomicFile deve limpar \$tmpCreated apos Move-Item e usar File::Delete no finally",
            moveIdx in 0 until resetCreatedIdx && resetCreatedIdx < finallyDeleteIdx,
        )

        val finallyBlock = writeAtomic.substringAfterLast("} finally {").substringBeforeLast("}")
        val parentGuardIdx = finallyBlock.indexOf("\$parentAttrs = Get-AttributesOrNull \$dir")
        val tmpGuardIdx = finallyBlock.indexOf("\$tmpAttrs = Get-AttributesOrNull \$tmpPath")
        val deleteIdx = finallyBlock.indexOf("[System.IO.File]::Delete(\$tmpPath)")
        assertTrue(
            "finally de Write-AtomicFile deve validar pasta pai e tmpPath contra ReparsePoint e Directory antes de File::Delete",
            parentGuardIdx in 0 until tmpGuardIdx && tmpGuardIdx < deleteIdx,
        )

        val htmlSection = src.substringAfter("\$fullHtmlPath = [System.IO.Path]::GetFullPath(\$HtmlPath)")
            .substringBefore("\$html = [System.IO.File]::ReadAllText")
        assertTrue(
            "validacao de HtmlPath deve usar Get-AttributesOrNull e checar ReparsePoint e Directory",
            htmlSection.contains("Get-AttributesOrNull \$fullHtmlPath") &&
                htmlSection.contains("[System.IO.FileAttributes]::ReparsePoint") &&
                htmlSection.contains("[System.IO.FileAttributes]::Directory"),
        )

        val gravaChave = src.substringAfter("function Grava-Chave([string]\$chave) {")
            .substringBefore("\nfunction ")
        assertTrue(
            "Grava-Chave deve validar EnvPath via Get-AttributesOrNull contra ReparsePoint e Directory",
            gravaChave.contains("Get-AttributesOrNull \$fullEnvPath") &&
                gravaChave.contains("[System.IO.FileAttributes]::ReparsePoint") &&
                gravaChave.contains("[System.IO.FileAttributes]::Directory"),
        )
    }
}
