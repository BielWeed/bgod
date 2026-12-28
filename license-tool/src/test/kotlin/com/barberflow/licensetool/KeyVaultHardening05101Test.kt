package com.barberflow.licensetool

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.time.Instant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeyVaultHardening05101Test {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val fixedNow: Instant = Instant.parse("2026-12-28T04:00:00Z")

    @Test(timeout = 30_000)
    fun vault_recordNeutralizesUnicodeLineBreaksAndControlChars() {
        val dir = File(tempFolder.root, "cofre-ctrl-unicode")
        val vault = KeyVault(dir)

        vault.record(
            deviceCode = "COD-1",
            licenseId = "lic-1",
            token = "tok.1.sig",
            cliente = "Um\u0085Dois\u2028Tres\u2029Quatro\u000BCinco\u000CSeis",
            emitidoEm = fixedNow,
        )
        vault.record(
            deviceCode = "COD-2",
            licenseId = "lic-2",
            token = "tok.2.sig",
            cliente = "A\u0000B\u0007C\u001FD\u007FE\u009BF",
            emitidoEm = fixedNow,
        )
        vault.record(
            deviceCode = "\u0000=CMD",
            licenseId = "lic-3",
            token = "tok.3.sig",
            cliente = "Normal",
            emitidoEm = fixedNow,
        )
        vault.record(
            deviceCode = "\u0085=CMD",
            licenseId = "lic-4",
            token = "tok.4.sig",
            cliente = "Normal",
            emitidoEm = fixedNow,
        )
        vault.record(
            deviceCode = "\u2028=CMD",
            licenseId = "lic-5",
            token = "tok.5.sig",
            cliente = "Normal",
            emitidoEm = fixedNow,
        )
        vault.record(
            deviceCode = "\u2029=CMD",
            licenseId = "lic-6",
            token = "tok.6.sig",
            cliente = "Normal",
            emitidoEm = fixedNow,
        )
        vault.record(
            deviceCode = "\t=CMD",
            licenseId = "lic-7",
            token = "tok.7.sig",
            cliente = "Normal",
            emitidoEm = fixedNow,
        )

        val register = File(dir, KeyVault.REGISTER_FILE)
        val raw = register.readText(Charsets.UTF_8)
        for (forbidden in charArrayOf('\u0000', '\u0007', '\u000B', '\u000C', '\u001F', '\u007F', '\u0085', '\u009B', '\u2028', '\u2029')) {
            assertFalse("caractere U+%04X não pode sobreviver no CSV".format(forbidden.code), raw.contains(forbidden))
        }

        val rows = readCsv(register)
        assertEquals("cabeçalho + 7 registros, uma linha física cada", 8, rows.size)
        for (row in rows) assertEquals(7, row.size)
        assertEquals("Um Dois Tres Quatro Cinco Seis", rows[1][1])
        assertEquals("ABCDEF", rows[2][1])
        assertEquals("'=CMD", rows[3][2])
        assertEquals("' =CMD", rows[4][2])
        assertEquals("' =CMD", rows[5][2])
        assertEquals("' =CMD", rows[6][2])
        assertEquals("'\t=CMD", rows[7][2])
    }

    @Test(timeout = 30_000)
    fun vault_recordNeutralizesFormulaInjectionAfterUnicodeSpacesBomAndInvisibleMarks() {
        val dir = File(tempFolder.root, "cofre-formula-unicode")
        val vault = KeyVault(dir)

        vault.record("\u00A0=CMD", "lic-1", "tok.1.sig", cliente = "\u00A0=CMD|'/C calc'!A0", emitidoEm = fixedNow)
        vault.record("\u2007+1+1", "lic-2", "tok.2.sig", cliente = "\u2007+1+1", emitidoEm = fixedNow)
        vault.record("\u202F-2+3", "lic-3", "tok.3.sig", cliente = "\u202F-2+3", emitidoEm = fixedNow)
        vault.record("\u00A0COD-4", "lic-4", "tok.4.sig", cliente = "\uFEFF=1+1", emitidoEm = fixedNow)
        vault.record("COD-5", "lic-5", "tok.5.sig", cliente = "\u200B@SUM(1,2)", emitidoEm = fixedNow)
        vault.record("COD-6", "lic-6", "tok.6.sig", cliente = "\u200E\u2060\u00A0=1\"2", emitidoEm = fixedNow)
        vault.record(" \u00A0\uFEFF\u200B=CMD", "lic-7", "tok.7.sig", cliente = " \u00A0\uFEFF\u200B=CMD", emitidoEm = fixedNow)
        vault.record("   =CMD", "lic-8", "tok.8.sig", cliente = "\u00A0Maria", emitidoEm = fixedNow)

        val register = File(dir, KeyVault.REGISTER_FILE)
        val raw = register.readText(Charsets.UTF_8)
        assertTrue(raw.contains(",\"'\u200B@SUM(1,2)\","))
        assertTrue(raw.contains(",\"'\u200E\u2060\u00A0=1\"\"2\","))

        val rows = readCsv(register)
        assertEquals(9, rows.size)
        for (row in rows) assertEquals(7, row.size)
        assertEquals("'=CMD|'/C calc'!A0", rows[1][1])
        assertEquals("'\u00A0=CMD", rows[1][2])
        assertEquals("'+1+1", rows[2][1])
        assertEquals("'\u2007+1+1", rows[2][2])
        assertEquals("'-2+3", rows[3][1])
        assertEquals("'\u202F-2+3", rows[3][2])
        assertEquals("'\uFEFF=1+1", rows[4][1])
        assertEquals("\u00A0COD-4", rows[4][2])
        assertEquals("'\u200B@SUM(1,2)", rows[5][1])
        assertEquals("'\u200E\u2060\u00A0=1\"2", rows[6][1])
        assertEquals("'\uFEFF\u200B=CMD", rows[7][1])
        assertEquals("' \u00A0\uFEFF\u200B=CMD", rows[7][2])
        assertEquals("'   =CMD", rows[8][2])
        assertEquals("Maria", rows[8][1])
    }

    @Test(timeout = 30_000)
    fun vaultFileSecurityAndPublisher_writeAndSyncPersistExactBytesWithoutLeftoverTemp() {
        val secDir = File(tempFolder.root, "sec-fsync").apply { mkdirs() }
        val nonEmptyPath = File(secDir, "chave.bin").toPath()
        val payload = byteArrayOf(1, 2, 3, 4, 5, 42, 127)
        VaultFileSecurity.writeRestrictedNewFile(nonEmptyPath, payload)
        assertArrayEquals(payload, Files.readAllBytes(nonEmptyPath))
        assertThrows(FileAlreadyExistsException::class.java) {
            VaultFileSecurity.writeRestrictedNewFile(nonEmptyPath, byteArrayOf(9))
        }
        assertArrayEquals(payload, Files.readAllBytes(nonEmptyPath))

        val emptyPath = File(secDir, "vazio.bin").toPath()
        VaultFileSecurity.writeRestrictedNewFile(emptyPath, ByteArray(0))
        assertEquals(0L, Files.size(emptyPath))

        val vaultDir = File(tempFolder.root, "upd-fsync")
        val updateVault = UpdateKeyVault(vaultDir)
        val publicBase64 = updateVault.create()
        val releaseDir = File(tempFolder.root, "release-fsync").apply { mkdirs() }
        val apk = File(releaseDir, "android-app-release.apk").apply {
            writeBytes("fake-apk-05101".toByteArray(Charsets.UTF_8))
        }
        val metadata = File(releaseDir, "output-metadata.json").apply {
            writeText(
                """{"applicationId":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","elements":[{"outputFile":"android-app-release.apk","versionCode":105,"versionName":"0.5.81"}]}""",
                Charsets.UTF_8,
            )
        }
        val outManifest = File(releaseDir, "manifest.json")

        val published = UpdateManifestPublisher(updateVault, clock = { fixedNow }).publish(
            UpdateManifestRequest(
                apkFile = apk,
                metadataFile = metadata,
                downloadUrl = "https://updates.example.test/barber-0.5.81.apk",
                outputFile = outManifest,
                firstPublication = true,
            ),
        )

        assertTrue(outManifest.isFile)
        val verified = UpdateManifestValidator.verifyEnvelope(
            envelope = outManifest.readText(Charsets.UTF_8),
            expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
            publicKeyBase64 = publicBase64,
            nowMs = fixedNow.toEpochMilli(),
        )
        assertEquals(published.payload, verified)
        val leftovers = releaseDir.listFiles { _, name -> name.startsWith("manifest-") && name.endsWith(".tmp") }
        assertEquals("nenhum temporário de manifesto pode sobrar", 0, leftovers?.size ?: 0)
    }

    private fun readCsv(file: File): List<List<String>> {
        val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ',' -> { row.add(cell.toString()); cell.clear() }
                !quoted && ch == '\n' -> { row.add(cell.toString()); cell.clear(); rows.add(row); row = mutableListOf() }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        return rows
    }
}
