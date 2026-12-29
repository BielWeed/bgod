package com.barberflow.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes estaticos OS-independentes da Fatia 1 da 0.5.88 (`fix-0588-ci-scripts-docs`):
 * - `gradle.properties` permanece em `-Xmx2g` e apenas o step combinado do job `play` no CI sobe para `-Xmx4g`;
 * - `servir-painel-tcp.ps1` e `servir-painel.ps1` validam o diretorio pai antes de `ReadAllText`
 *   (HTML e `.env`) e usam `[System.IO.File]::SetAccessControl` no ramo PS 5.1 de `Set-OwnerOnlyAcl`;
 * - `abrir-painel.sh` valida `ReparsePoint` via `[System.IO.File]::GetAttributes` sem pre-check `Exists`
 *   para `$_ROOT`, `scripts/`, `scripts/painel/`, `.env` e `decisao.json`;
 * - `inventario-funcoes.md` reflete `LIMIT 101` e truncamento `>100` em `auditEvents()`.
 */
class CiScriptsDocs0588Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val repoRoot: File =
        moduleDir.canonicalFile.parentFile ?: error("Nao foi possivel resolver a raiz do repositorio")

    private fun readRepoFile(relativePath: String): String =
        File(repoRoot, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `gradle properties stays at 2g while ci play step overrides heap to 4g`() {
        val gradleProps = readRepoFile("gradle.properties")
        assertTrue(
            "gradle.properties deve permanecer em -Xmx2g para o ambiente local",
            gradleProps.lines().any { it.trim() == "org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8" },
        )

        val ci = readRepoFile(".github/workflows/ci.yml")
        val playStart = ci.indexOf("\n  play:\n")
        assertTrue("job play: nao encontrado em ci.yml", playStart >= 0)
        val afterPlay = ci.substring(playStart + 1)
        val nextJob = Regex("""\n  [A-Za-z0-9_-]+:\n""").find(afterPlay.substringAfter("\n"))
        val playBlock = if (nextJob == null) afterPlay else afterPlay.substring(0, afterPlay.indexOf('\n') + 1 + nextJob.range.first)

        val buildStepStart = playBlock.indexOf("- name: Play build, distribution tests and lint")
        assertTrue("step Play build, distribution tests and lint nao encontrado", buildStepStart >= 0)
        val buildStep = playBlock.substring(buildStepStart).substringBefore("\n      - name:")

        assertTrue(
            "step combinado do job play deve passar TEST_GRUPO: comum",
            buildStep.contains("TEST_GRUPO: comum"),
        )
        assertTrue(
            "step combinado do job play deve manter -Pdistribuicao=play",
            buildStep.contains("-Pdistribuicao=play"),
        )
        assertTrue(
            "step combinado do job play deve sobrescrever org.gradle.jvmargs para 4g com UTF-8",
            buildStep.contains("-Dorg.gradle.jvmargs=\"-Xmx4g -Dfile.encoding=UTF-8\""),
        )
        assertTrue(
            "step combinado do job play deve rodar testDebugUnitTest, lintDebug e assembleDebug",
            buildStep.contains(":android-app:testDebugUnitTest") &&
                buildStep.contains(":android-app:lintDebug") &&
                buildStep.contains(":android-app:assembleDebug"),
        )
    }

    @Test
    fun `panel ps1 scripts use File SetAccessControl on PS 5 and check parent dir before ReadAllText`() {
        for (path in listOf("scripts/painel/servir-painel-tcp.ps1", "scripts/painel/servir-painel.ps1")) {
            val src = readRepoFile(path)
            assertFalse("$path nao deve conter operador && (incompativel com PS 5.1)", src.contains(" && "))

            val setAclFn = src.substringAfter("function Set-OwnerOnlyAcl([string]\$filePath) {")
                .substringBefore("\nfunction ")
            assertTrue(
                "$path: Set-OwnerOnlyAcl deve validar Assert-NotReparsePoint \$filePath",
                setAclFn.contains("Assert-NotReparsePoint \$filePath"),
            )
            assertTrue(
                "$path: Set-OwnerOnlyAcl deve manter FileSystemAclExtensions no ramo PS 6+",
                setAclFn.contains("[System.IO.FileSystemAclExtensions]::SetAccessControl("),
            )
            assertFalse(
                "$path: Set-OwnerOnlyAcl nao deve usar Set-Acl no ramo PS 5.1",
                setAclFn.contains("Set-Acl"),
            )
            val elseBranch = setAclFn.substringAfter("} else {")
            assertTrue(
                "$path: Set-OwnerOnlyAcl deve usar [System.IO.File]::SetAccessControl no ramo PS 5.1",
                elseBranch.contains("[System.IO.File]::SetAccessControl(\$filePath, \$acl)"),
            )

            val htmlReadIdx = src.indexOf("[System.IO.File]::ReadAllText(\$fullHtmlPath, \$utf8)")
            val htmlParentCheckIdx = src.indexOf("Assert-NotReparsePoint \$htmlDir")
            val htmlGetDirIdx = src.indexOf("\$htmlDir = [System.IO.Path]::GetDirectoryName(\$fullHtmlPath)")
            val htmlFileCheckIdx = src.indexOf("Assert-NotReparsePoint \$fullHtmlPath")
            assertTrue(
                "$path: deve resolver \$htmlDir e validar Assert-NotReparsePoint \$htmlDir antes do arquivo e de ReadAllText",
                htmlGetDirIdx in 0 until htmlParentCheckIdx &&
                    htmlParentCheckIdx < htmlFileCheckIdx &&
                    htmlFileCheckIdx < htmlReadIdx,
            )
        }

        val tcp = readRepoFile("scripts/painel/servir-painel-tcp.ps1")
        val gravaChave = tcp.substringAfter("function Grava-Chave([string]\$chave) {")
            .substringBefore("\nfunction ")
        val envGetDirIdx = gravaChave.indexOf("\$envDir = [System.IO.Path]::GetDirectoryName(\$fullEnvPath)")
        val envParentCheckIdx = gravaChave.indexOf("Assert-NotReparsePoint \$envDir")
        val envFileCheckIdx = gravaChave.indexOf("Assert-NotReparsePoint \$fullEnvPath")
        val envReadIdx = gravaChave.indexOf("[System.IO.File]::ReadAllText(\$fullEnvPath, \$utf8)")
        assertTrue(
            "Grava-Chave deve resolver \$envDir e validar Assert-NotReparsePoint \$envDir antes do arquivo e de ReadAllText",
            envGetDirIdx in 0 until envParentCheckIdx &&
                envParentCheckIdx < envFileCheckIdx &&
                envFileCheckIdx < envReadIdx,
        )
    }

    @Test
    fun `abrir painel sh validates reparse points via GetAttributes without Exists precheck`() {
        val sh = readRepoFile("scripts/painel/abrir-painel.sh")
        val launchSection = sh.substringAfter("PS1W=").substringBefore("sleep 2")

        assertTrue(
            "abrir-painel.sh deve exportar caminhos Windows de root, scripts e scripts/painel",
            sh.contains("ROOTW=\"\$(cygpath -w \"\$_ROOT\")\"") &&
                sh.contains("SCRIPTSW=\"\$(cygpath -w \"\$_ROOT/scripts\")\"") &&
                sh.contains("PAINEL_DIRW=\"\$(cygpath -w \"\$_ROOT/scripts/painel\")\""),
        )
        assertTrue(
            "abrir-painel.sh deve repassar BF_ROOT, BF_SCRIPTS, BF_PAINEL_DIR, BF_ENV e BF_JSON ao PowerShell",
            launchSection.contains("BF_ROOT=\"\$ROOTW\"") &&
                launchSection.contains("BF_SCRIPTS=\"\$SCRIPTSW\"") &&
                launchSection.contains("BF_PAINEL_DIR=\"\$PAINEL_DIRW\"") &&
                launchSection.contains("BF_ENV=\"\$ENVW\"") &&
                launchSection.contains("BF_JSON=\"\$JSONW\""),
        )

        val psCmd = launchSection.substringAfter("PS_CMD=").substringBefore("\nif ! SERVER_PID=")
        assertFalse(
            "PS_CMD nao deve fazer pre-check File::Exists ou Directory::Exists antes de GetAttributes",
            psCmd.contains("File]::Exists") || psCmd.contains("Directory]::Exists"),
        )
        assertFalse(
            "PS_CMD nao deve conter operador && (incompativel com PS 5.1)",
            psCmd.contains(" && "),
        )
        for (requiredToken in listOf(
            "\$env:BF_ROOT",
            "\$env:BF_SCRIPTS",
            "\$env:BF_PAINEL_DIR",
            "\$env:PAINEL_CHECK_ADB",
            "\$env:PAINEL_CHECK_DIR",
            "\$env:BF_ENV",
            "\$env:BF_JSON",
            "\$env:BF_PS1",
            "[System.IO.File]::GetAttributes",
            "[System.IO.FileAttributes]::ReparsePoint",
            "[System.IO.FileAttributes]::Directory",
            "catch [System.IO.FileNotFoundException]",
            "catch [System.IO.DirectoryNotFoundException]",
        )) {
            assertTrue("PS_CMD deve conter $requiredToken", psCmd.contains(requiredToken))
        }
        assertEquals(
            "PS_CMD deve rejeitar caminhos vazios nos tres blocos (diretorios, arquivos opcionais e script)",
            3,
            Regex("IsNullOrEmpty").findAll(psCmd).count(),
        )
    }

    @Test
    fun `inventario funcoes matches auditEvents LIMIT 101 and strictly above 100 truncation`() {
        val dao = readRepoFile("android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt")
        assertTrue(
            "AppDatabase.kt deve manter LIMIT 101 em auditEvents()",
            dao.contains("SELECT * FROM local_audit_events ORDER BY occurredAt DESC,id LIMIT 101"),
        )

        val doc = readRepoFile("docs/design/2026-12-redesenho/inventario-funcoes.md")
        val auditLines = doc.lines().filter { it.contains("BarberDao.auditEvents()") }
        assertEquals("deve haver exatamente uma linha para BarberDao.auditEvents()", 1, auditLines.size)
        val line = auditLines.single()
        assertTrue("inventario-funcoes.md deve indicar LIMIT 101", line.contains("LIMIT 101"))
        assertTrue("inventario-funcoes.md deve indicar truncamento acima de 100", line.contains(">100:"))
        assertFalse("inventario-funcoes.md nao deve mais dizer LIMIT 100", line.contains("LIMIT 100"))
        assertFalse("inventario-funcoes.md nao deve mais dizer ≥100", line.contains("≥100"))
    }
}
