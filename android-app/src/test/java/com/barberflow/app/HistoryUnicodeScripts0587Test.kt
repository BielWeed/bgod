package com.barberflow.app

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.barbearia.clientPhoneErrorText
import com.barberflow.app.barbearia.filterClients
import com.barberflow.app.barbearia.formatPhone
import com.barberflow.app.barbearia.hasSearchTextLetter
import com.barberflow.app.barbearia.isValidClientPhone
import com.barberflow.app.clientesconversas.montarClientes
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AuditEventEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.history.buildHistoryScreenModel
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Testes da Fatia 4 da 0.5.87 (`fix-0587-history-unicode-scripts`):
 * - `BarberDao.auditEvents()` busca ate 101 linhas para diferenciar exatamente 100 de mais de 100;
 * - `buildHistoryScreenModel` mantem teto de 100 visiveis e so liga `hasMoreEvents` com 101 ou mais;
 * - `OperationsHistoryPanel.kt` envolve o `delay(` de auto-refresh em `Dispatchers.Main.immediate`;
 * - `hasSearchTextLetter` e seus chamadores usam code points UTF-16 (suportando letras suplementares);
 * - Contratos estaticos dos scripts PowerShell (leitura unica em `Grava-Chave` e reparse point quebrado),
 *   sem invocar `pwsh`/`powershell` nem depender de caminhos Windows no runner Linux.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HistoryUnicodeScripts0587Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val repoRoot: File =
        moduleDir.canonicalFile.parentFile ?: error("Nao foi possivel resolver a raiz do repositorio")

    private fun readModuleFile(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    private fun readRepoFile(relativePath: String): String =
        File(repoRoot, relativePath).readText().replace("\r\n", "\n")

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    // ---------- 1. auditEvents() LIMIT 101 e truncamento exato ----------

    @Test
    fun `auditEvents returns 100 for 100 rows and caps at 101 newest rows for 102 rows`() = withDatabase { db ->
        val baseTime = 1_700_000_000_000L
        db.withTransaction {
            for (index in 1..100) {
                db.dao().insertAuditEvent(
                    AuditEventEntity(
                        id = "audit-${index.toString().padStart(3, '0')}",
                        kind = "BOOKED",
                        appointmentId = null,
                        occurredAt = baseTime + index * 1_000L,
                    ),
                )
            }
        }
        val hundred = db.dao().auditEvents().first()
        assertEquals(100, hundred.size)
        val model100 = buildHistoryScreenModel(
            appointments = emptyList(),
            reminders = emptyList(),
            audit = hundred,
            clients = emptyList(),
            nowEpochMs = baseTime + 200_000L,
            zone = ZoneId.of("America/Sao_Paulo"),
        )
        assertEquals(100, model100.events.size)
        assertFalse(model100.hasMoreEvents)

        db.withTransaction {
            db.dao().insertAuditEvent(
                AuditEventEntity(
                    id = "audit-101",
                    kind = "BOOKED",
                    appointmentId = null,
                    occurredAt = baseTime + 101 * 1_000L,
                ),
            )
            db.dao().insertAuditEvent(
                AuditEventEntity(
                    id = "audit-102",
                    kind = "BOOKED",
                    appointmentId = null,
                    occurredAt = baseTime + 102 * 1_000L,
                ),
            )
        }
        val capped = db.dao().auditEvents().first()
        assertEquals(101, capped.size)
        assertEquals("audit-102", capped.first().id)
        assertEquals("audit-002", capped.last().id)

        val model101 = buildHistoryScreenModel(
            appointments = emptyList(),
            reminders = emptyList(),
            audit = capped,
            clients = emptyList(),
            nowEpochMs = baseTime + 200_000L,
            zone = ZoneId.of("America/Sao_Paulo"),
        )
        assertEquals(100, model101.events.size)
        assertEquals("audit-102", model101.events.first().id)
        assertEquals("audit-003", model101.events.last().id)
        assertTrue(model101.hasMoreEvents)
    }

    @Test
    fun `operations history panel wraps auto refresh delay in Dispatchers Main immediate`() {
        val src = readModuleFile("src/main/java/com/barberflow/app/OperationsHistoryPanel.kt")
        val bareDelays = src.lines().mapIndexedNotNull { idx, line ->
            val trimmed = line.trim()
            if (!trimmed.contains("delay(")) return@mapIndexedNotNull null
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@mapIndexedNotNull null
            if (trimmed.contains("withContext(Dispatchers.Main.immediate) { delay(")) return@mapIndexedNotNull null
            "${idx + 1}: $trimmed"
        }
        assertEquals("delay sem withContext(Dispatchers.Main.immediate)", emptyList<String>(), bareDelays)
    }

    // ---------- 2. hasSearchTextLetter e Unicode suplementar UTF-16 ----------

    @Test
    fun `hasSearchTextLetter detects BMP accented and supplementary UTF-16 letters`() {
        val mathBoldA = "\uD835\uDC00" // U+1D400 MATHEMATICAL BOLD CAPITAL A
        val mathBoldLowerA = "\uD835\uDC1A" // U+1D41A MATHEMATICAL BOLD SMALL A
        val grinningEmoji = "\uD83D\uDE00" // U+1F600 nao e letra
        val scissorsEmoji = "✂️"

        assertFalse(hasSearchTextLetter(""))
        assertFalse(hasSearchTextLetter("1234567890"))
        assertFalse(hasSearchTextLetter("+55 (34) 99999-8888"))
        assertFalse(hasSearchTextLetter("   \t\n  "))
        assertFalse(hasSearchTextLetter(grinningEmoji))
        assertFalse(hasSearchTextLetter(scissorsEmoji))
        assertFalse(hasSearchTextLetter("11999998888$grinningEmoji"))
        // Surrogates isolados nao devem lancar nem ser tratados como letra.
        assertFalse(hasSearchTextLetter("\uD835"))
        assertFalse(hasSearchTextLetter("\uDC00"))

        assertTrue(hasSearchTextLetter("a"))
        assertTrue(hasSearchTextLetter("João"))
        assertTrue(hasSearchTextLetter("11999Ç8888"))
        assertTrue(hasSearchTextLetter("É"))
        assertTrue(hasSearchTextLetter(mathBoldA))
        assertTrue(hasSearchTextLetter(mathBoldLowerA))
        assertTrue(hasSearchTextLetter("11999998888$mathBoldA"))
        assertTrue(hasSearchTextLetter("$grinningEmoji$mathBoldA"))
    }

    @Test
    fun `client phone helpers and search respect supplementary UTF-16 letters`() {
        val mathBoldA = "\uD835\uDC00" // U+1D400
        val grinningEmoji = "\uD83D\uDE00"
        val contaminatedPhone = "11999998888$mathBoldA"

        assertFalse(isValidClientPhone(contaminatedPhone))
        assertEquals(
            "Informe de 8 a 15 dígitos, sem letras, ou deixe em branco.",
            clientPhoneErrorText("+55 $mathBoldA"),
        )
        assertEquals(contaminatedPhone, formatPhone(contaminatedPhone))
        assertTrue(isValidClientPhone("11999998888$grinningEmoji"))

        val client = ClientEntity(id = "c1", name = "Carlos", phone = "(11) 99999-8888")
        // Busca apenas com digitos casa pelo telefone formatado.
        assertEquals(listOf(client), filterClients(listOf(client), "1199999"))
        // Busca com letra suplementar nao pode cair no modo "so digitos".
        assertTrue(filterClients(listOf(client), "1199999$mathBoldA").isEmpty())

        val binding = MessagingBindingEntity(
            conversationId = "conv-1",
            displayLabel = "(11) 99999-8888",
            clientId = null,
            paused = false,
            lastSeenAt = 1_000L,
        )
        val matched = montarClientes(
            clients = emptyList(),
            bindings = listOf(binding),
            sessions = emptyList(),
            appointments = emptyList(),
            now = 2_000L,
            zone = ZoneId.of("America/Sao_Paulo"),
            busca = "1199999",
        )
        assertEquals(1, matched.queEscreveram.size)

        val rejected = montarClientes(
            clients = emptyList(),
            bindings = listOf(binding),
            sessions = emptyList(),
            appointments = emptyList(),
            now = 2_000L,
            zone = ZoneId.of("America/Sao_Paulo"),
            busca = "1199999$mathBoldA",
        )
        assertTrue(rejected.queEscreveram.isEmpty())
    }

    // ---------- 3. Contratos estaticos dos scripts PowerShell (OS-independente) ----------

    @Test
    fun `panel scripts check reparse points directly without existence precheck`() {
        for (path in listOf("scripts/painel/servir-painel-tcp.ps1", "scripts/painel/servir-painel.ps1")) {
            val src = readRepoFile(path)
            val fnBody = src.substringAfter("function Assert-NotReparsePoint([string]\$path) {")
                .substringBefore("\nfunction ")
            assertFalse(
                "$path: Assert-NotReparsePoint nao pode depender de File::Exists/Directory::Exists antes de GetAttributes",
                fnBody.contains("File]::Exists") || fnBody.contains("Directory]::Exists"),
            )
            assertTrue(
                "$path: Assert-NotReparsePoint deve consultar File::GetAttributes diretamente",
                fnBody.contains("[System.IO.File]::GetAttributes(\$path)"),
            )
            assertTrue(
                "$path: Assert-NotReparsePoint deve validar FileAttributes::ReparsePoint",
                fnBody.contains("[System.IO.FileAttributes]::ReparsePoint"),
            )
            assertTrue(
                "$path: Assert-NotReparsePoint deve ignorar FileNotFoundException e DirectoryNotFoundException",
                fnBody.contains("catch [System.IO.FileNotFoundException]") &&
                    fnBody.contains("catch [System.IO.DirectoryNotFoundException]"),
            )
            val writeAtomic = src.substringAfter("function Write-AtomicFile(")
                .substringBefore("\nfunction ")
            if (path == "scripts/painel/servir-painel-tcp.ps1") {
                val getDirIdx = writeAtomic.indexOf("Get-AttributesOrNull \$dir")
                val reparseDirIdx = writeAtomic.indexOf("[System.IO.FileAttributes]::ReparsePoint", startIndex = getDirIdx)
                val isDirIdx = writeAtomic.indexOf("[System.IO.FileAttributes]::Directory", startIndex = reparseDirIdx)
                assertTrue(
                    "$path: Write-AtomicFile deve validar \$dir via Get-AttributesOrNull, ReparsePoint e Directory",
                    getDirIdx in 0 until reparseDirIdx && reparseDirIdx < isDirIdx,
                )
                assertFalse(
                    "$path: Write-AtomicFile nao deve usar File::Exists ou Directory::Exists",
                    writeAtomic.contains("File]::Exists") || writeAtomic.contains("Directory]::Exists"),
                )
            } else {
                val assertDirIdx = writeAtomic.indexOf("Assert-NotReparsePoint \$dir")
                val existsDirIdx = writeAtomic.indexOf("if ([System.IO.File]::Exists(\$dir)")
                assertTrue(
                    "$path: Write-AtomicFile deve validar Assert-NotReparsePoint \$dir antes de testar existencia",
                    assertDirIdx in 0 until existsDirIdx,
                )
            }
            assertFalse(
                "$path: script PowerShell 5.1 nao pode conter operador &&",
                src.contains(" && "),
            )
        }
    }

    @Test
    fun `grava chave reads env file once and derives lines from original content`() {
        val src = readRepoFile("scripts/painel/servir-painel-tcp.ps1")
        val fnBody = src.substringAfter("function Grava-Chave([string]\$chave) {")
            .substringBefore("\nfunction ")
        assertFalse(
            "Grava-Chave nao deve fazer File::Exists antes da leitura (TOCTOU)",
            fnBody.contains("[System.IO.File]::Exists(\$fullEnvPath)"),
        )
        assertFalse(
            "Grava-Chave nao deve rele o arquivo com ReadAllLines",
            fnBody.contains("ReadAllLines"),
        )
        assertEquals(
            "Grava-Chave deve ler o arquivo exatamente uma vez",
            1,
            Regex("ReadAllText\\(").findAll(fnBody).count(),
        )
        assertTrue(
            "Grava-Chave deve tratar FileNotFoundException e DirectoryNotFoundException",
            fnBody.contains("catch [System.IO.FileNotFoundException]") &&
                fnBody.contains("catch [System.IO.DirectoryNotFoundException]"),
        )
        assertTrue(
            "Grava-Chave deve separar linhas em memoria com StringReader",
            fnBody.contains("System.IO.StringReader(\$conteudoOriginal)"),
        )
    }
}
