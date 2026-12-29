package com.barberflow.licensetool

import com.barberflow.licensing.DeviceCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LicenseToolHardening0586Test {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val fixedNow: Instant = Instant.parse("2026-12-29T16:00:00Z")
    private val deviceId: UUID = UUID.fromString("20000000-0000-4000-8000-000000000586")
    private val deviceCode: String = DeviceCode.format(deviceId)
    private val releaseUrl = "https://updates.example.test/barber-0.5.86.apk"

    private fun runCliCapture(vararg args: String): Triple<Int, String, String> {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = runCli(
            args = arrayOf(*args),
            out = PrintStream(out, true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
            clock = { fixedNow },
        )
        return Triple(code, out.toString(Charsets.UTF_8), err.toString(Charsets.UTF_8))
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun tryCreateSymbolicLink(link: Path, target: Path): Boolean = try {
        Files.createSymbolicLink(link, target)
        true
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: FileSystemException) {
        false
    }

    private fun createNtfsJunction(junction: Path, target: Path) {
        val process = ProcessBuilder("cmd", "/c", "mklink", "/J", junction.toString(), target.toString())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        val exit = process.waitFor()
        assertEquals("mklink /J falhou ($junction -> $target): $output", 0, exit)
    }

    @Test
    fun updateKeyVaultCreate_preservesCleanupFailureAsSuppressedWhenPublicKeyAlreadyExists() {
        val dir = File(tempFolder.root, "update-suppressed").apply { mkdirs() }
        val vault = UpdateKeyVault(dir) { _, _ ->
            val pk8 = File(dir, UpdateKeyVault.PRIVATE_KEY_FILE)
            assertTrue(pk8.delete())
            assertTrue(pk8.mkdir())
            File(pk8, "trava.txt").writeText("nao-apagar-pasta-nao-vazia", Charsets.UTF_8)
            throw FileAlreadyExistsException(UpdateKeyVault.PUBLIC_KEY_FILE)
        }

        val error = assertThrows(IllegalStateException::class.java) {
            vault.create()
        }
        assertTrue(error.message.orEmpty().contains("Já existe uma chave de atualização"))
        assertTrue(
            "falha ao apagar pk8 deveria estar em suppressed",
            error.suppressed.isNotEmpty(),
        )
    }

    @Test
    fun cli_diasRejectsNonStrictAsciiDigitsInGenerateAndUpdateManifest() {
        val vaultDir = File(tempFolder.root, "cofre-dias")
        KeyVault(vaultDir).create("kid-0586")
        UpdateKeyVault(vaultDir).create()

        val releaseDir = File(tempFolder.root, "release-dias").apply { mkdirs() }
        val apk = File(releaseDir, "android-app-release.apk").apply {
            writeBytes("fake-apk-0586".toByteArray(Charsets.UTF_8))
        }
        val metadata = File(releaseDir, "output-metadata.json").apply {
            writeText(
                """{"applicationId":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","elements":[{"outputFile":"android-app-release.apk","versionCode":586,"versionName":"0.5.86"}]}""",
                Charsets.UTF_8,
            )
        }
        val outManifest = File(tempFolder.root, "manifest.json")

        val badValues = listOf("+7", "07", " 7", "7 ", "0", "-1", "\u0667", "abc")
        for (bad in badValues) {
            val (genCode, _, genErr) = runCliCapture(
                "gerar",
                deviceCode,
                "--teste",
                "--dias", bad,
                "--pasta", vaultDir.absolutePath,
            )
            assertEquals("gerar deveria rejeitar --dias '$bad'", 1, genCode)
            assertTrue(genErr.contains("Valor inválido para --dias"))

            val (manCode, _, manErr) = runCliCapture(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", metadata.absolutePath,
                "--url", releaseUrl,
                "--primeira",
                "--dias", bad,
                "--saida", outManifest.absolutePath,
                "--pasta", vaultDir.absolutePath,
            )
            assertEquals("atualizacao-manifesto deveria rejeitar --dias '$bad'", 1, manCode)
            assertTrue(manErr.contains("Valor inválido para --dias"))
        }

        val (okCode, _, okErr) = runCliCapture(
            "gerar",
            deviceCode,
            "--teste",
            "--dias", "7",
            "--pasta", vaultDir.absolutePath,
        )
        assertEquals("gerar deveria aceitar --dias 7: $okErr", 0, okCode)
    }

    @Test
    fun vaultFileSecurity_noFollowRefusesDirectoryOversizedAndSymlink() {
        val dir = File(tempFolder.root, "dir-regular").apply { mkdirs() }
        assertTrue(VaultFileSecurity.openRegularFileNoFollow(dir.toPath(), 1024L) is RegularFileOpenResult.NotRegular)

        val largeFile = File(tempFolder.root, "grande.bin").apply { writeBytes(ByteArray(11)) }
        assertTrue(VaultFileSecurity.readRegularFileBytesNoFollow(largeFile.toPath(), 10L) is RegularFileReadResult.TooLarge)

        val exactFile = File(tempFolder.root, "exato.bin").apply { writeBytes(ByteArray(10) { 7 }) }
        val readOk = VaultFileSecurity.readRegularFileBytesNoFollow(exactFile.toPath(), 10L)
        assertTrue(readOk is RegularFileReadResult.Ok)
        assertEquals(10, (readOk as RegularFileReadResult.Ok).bytes.size)

        val symlink = tempFolder.root.toPath().resolve("link-arquivo.bin")
        Assume.assumeTrue("Ambiente não permite criar symlink", tryCreateSymbolicLink(symlink, exactFile.toPath()))
        try {
            assertTrue(VaultFileSecurity.openRegularFileNoFollow(symlink, 1024L) is RegularFileOpenResult.SymbolicLink)
            assertTrue(VaultFileSecurity.readRegularFileBytesNoFollow(symlink, 1024L) is RegularFileReadResult.SymbolicLink)
        } finally {
            Files.deleteIfExists(symlink)
        }
    }

    @Test
    fun vaultsAndCsvReader_refuseSymlinksWithoutLeakingTargetPath() {
        val realVaultDir = File(tempFolder.root, "real-vault").apply { mkdirs() }
        val realVault = KeyVault(realVaultDir)
        realVault.create("kid-real")
        val realUpdateVault = UpdateKeyVault(realVaultDir)
        realUpdateVault.create()

        val targetDirName = "pasta-alvo-do-teste"
        val targetFile = File(tempFolder.root, targetDirName).apply { writeText("conteudo", Charsets.UTF_8) }

        val symlinkVaultDir = File(tempFolder.root, "link-vault").apply { mkdirs() }
        val linkKid = symlinkVaultDir.toPath().resolve(KeyVault.KID_FILE)
        val linkPk8 = symlinkVaultDir.toPath().resolve(KeyVault.PRIVATE_KEY_FILE)
        val linkUpdatePk8 = symlinkVaultDir.toPath().resolve(UpdateKeyVault.PRIVATE_KEY_FILE)
        val linkUpdatePub = symlinkVaultDir.toPath().resolve(UpdateKeyVault.PUBLIC_KEY_FILE)
        val linkCsv = symlinkVaultDir.toPath().resolve(KeyVault.REGISTER_FILE)

        Assume.assumeTrue("Ambiente não permite criar symlink", tryCreateSymbolicLink(linkKid, realVaultDir.toPath().resolve(KeyVault.KID_FILE)))
        try {
            assertTrue(tryCreateSymbolicLink(linkPk8, realVaultDir.toPath().resolve(KeyVault.PRIVATE_KEY_FILE)))
            assertTrue(tryCreateSymbolicLink(linkUpdatePk8, targetFile.toPath()))
            assertTrue(tryCreateSymbolicLink(linkUpdatePub, targetFile.toPath()))
            assertTrue(tryCreateSymbolicLink(linkCsv, targetFile.toPath()))

            val keyVaultErr = assertThrows(IllegalStateException::class.java) {
                KeyVault(symlinkVaultDir).load()
            }
            assertTrue(keyVaultErr.message.orEmpty().contains("link simbólico"))
            assertFalse(keyVaultErr.message.orEmpty().contains(targetDirName))

            val updatePrivErr = assertThrows(IllegalStateException::class.java) {
                UpdateKeyVault(symlinkVaultDir).loadPrivateKey()
            }
            assertTrue(updatePrivErr.message.orEmpty().contains("link simbólico"))
            assertFalse(updatePrivErr.message.orEmpty().contains(targetDirName))

            val realPriv = realUpdateVault.loadPrivateKey()
            val updatePubErr = assertThrows(IllegalStateException::class.java) {
                UpdateKeyVault(symlinkVaultDir).loadPublicKey(realPriv)
            }
            assertTrue(updatePubErr.message.orEmpty().contains("link simbólico"))
            assertFalse(updatePubErr.message.orEmpty().contains(targetDirName))

            val scan = RegisterCsvReader.scanTokens(linkCsv, failOnLongLine = true, failOnOversizedToken = true) {}
            assertTrue(scan is RegisterCsvReader.ScanOutcome.Unreadable)

            val recordErr = assertThrows(IllegalStateException::class.java) {
                KeyVault(symlinkVaultDir).record(deviceCode, "lic-1", "tok-1")
            }
            assertTrue(recordErr.message.orEmpty().contains("link simbólico"))
            assertFalse(recordErr.message.orEmpty().contains(targetDirName))
        } finally {
            for (p in listOf(linkKid, linkPk8, linkUpdatePk8, linkUpdatePub, linkCsv)) {
                Files.deleteIfExists(p)
            }
        }
    }

    @Test
    fun windowsJunction_isRefusedByRecordAndOpenRegularFileNoFollow() {
        Assume.assumeTrue(isWindows())
        val targetDir = File(tempFolder.root, "junction-alvo-0586").apply { mkdirs() }
        val vaultDir = File(tempFolder.root, "vault-junction").apply { mkdirs() }
        val junctionPath = vaultDir.toPath().resolve(KeyVault.REGISTER_FILE)
        createNtfsJunction(junctionPath, targetDir.toPath())
        try {
            assertTrue(Files.exists(junctionPath, LinkOption.NOFOLLOW_LINKS))
            assertTrue(VaultFileSecurity.openRegularFileNoFollow(junctionPath, 1024L) is RegularFileOpenResult.NotRegular)
            val err = assertThrows(FileSystemException::class.java) {
                KeyVault(vaultDir).record(deviceCode, "lic-j", "tok-j")
            }
            assertFalse(err.message.orEmpty().contains("junction-alvo-0586"))
        } finally {
            Files.deleteIfExists(junctionPath)
        }
    }

    @Test
    fun updateManifestPublisher_refusesSymlinkApkAndMetadata() {
        val vaultDir = File(tempFolder.root, "vault-pub")
        UpdateKeyVault(vaultDir).create()
        val publisher = UpdateManifestPublisher(UpdateKeyVault(vaultDir)) { fixedNow }

        val releaseDir = File(tempFolder.root, "release-pub").apply { mkdirs() }
        val realApk = File(releaseDir, "real.apk").apply { writeBytes("apk-real".toByteArray(Charsets.UTF_8)) }
        val realMeta = File(releaseDir, "real-meta.json").apply {
            writeText(
                """{"applicationId":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","elements":[{"outputFile":"android-app-release.apk","versionCode":586,"versionName":"0.5.86"}]}""",
                Charsets.UTF_8,
            )
        }
        val linkApk = releaseDir.toPath().resolve("android-app-release.apk")
        val linkMeta = releaseDir.toPath().resolve("output-metadata.json")
        Assume.assumeTrue("Ambiente não permite criar symlink", tryCreateSymbolicLink(linkApk, realApk.toPath()))
        try {
            assertTrue(tryCreateSymbolicLink(linkMeta, realMeta.toPath()))
            assertThrows(IllegalArgumentException::class.java) {
                publisher.computeFileSha256(linkApk.toFile())
            }
            assertThrows(IllegalArgumentException::class.java) {
                publisher.readOutputMetadata(linkMeta.toFile(), realApk)
            }
            assertThrows(IllegalArgumentException::class.java) {
                publisher.readOutputMetadata(realMeta, linkApk.toFile())
            }
        } finally {
            Files.deleteIfExists(linkApk)
            Files.deleteIfExists(linkMeta)
        }
    }
}
