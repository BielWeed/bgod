package com.barberflow.licensetool

import com.barberflow.licensing.DeviceCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Testes complementares de borda para [RegisterCsvReader], [PaidRegisterReader],
 * [TrialRegisterReader], [UpdateManifestValidator], [UpdateManifestPublisher] e [runCli].
 */
class LicenseToolCsvAndManifestSecurityTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val fixedNow: Instant = Instant.parse("2026-12-28T15:00:00Z")
    private val deviceId: UUID = UUID.fromString("10000000-0000-4000-8000-000000000581")
    private val deviceCode: String = DeviceCode.format(deviceId)
    private val releaseUrl = "https://github.com/BielWeed/bgod/releases/download/v0.5.81/android-app-release.apk"

    private fun createIssuer(name: String): ActivationIssuer {
        val dir = File(tempFolder.root, name)
        val vault = KeyVault(dir)
        vault.create("bf-sec-0581")
        val (kid, privateKey) = vault.load()
        return ActivationIssuer(kid = kid, privateKey = privateKey, clock = { fixedNow })
    }

    private fun writeAgpMetadata(
        file: File,
        versionCode: Int,
        versionName: String,
        applicationId: String = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
    ): File {
        file.writeText(
            """{"applicationId":"$applicationId","elements":[{"outputFile":"android-app-release.apk","versionCode":$versionCode,"versionName":"$versionName"}]}""",
            Charsets.UTF_8,
        )
        return file
    }

    private fun runCliCapture(vararg args: String, clock: () -> Instant = { fixedNow }): Triple<Int, String, String> {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = runCli(
            args = arrayOf(*args),
            out = PrintStream(out, true, Charsets.UTF_8),
            err = PrintStream(err, true, Charsets.UTF_8),
            clock = clock,
        )
        return Triple(code, out.toString(Charsets.UTF_8), err.toString(Charsets.UTF_8))
    }

    @Test
    fun readers_ignoreForgedTokensInClienteColumnAcrossDelimitersAndEncodings() {
        val issuer = createIssuer("cofre-forjado")
        val forgedTrial = issuer.issueTrial(deviceId, days = 7).token
        val forgedPaid = issuer.issuePaid(deviceId, months = 6).token
        val forgedPermanent = issuer.issuePermanent(deviceId).token

        val csvUtf8 = (
            "\uFEFF${KeyVault.CSV_HEADER}\r\n" +
                "2026-12-28T12:00:00Z,\"$forgedTrial\",$deviceCode,lic-1,tok.1.sig,permanente,\r\n" +
                "2026-12-28T12:01:00Z,\"$forgedPaid\",$deviceCode,lic-2,tok.2.sig,permanente,\r\n" +
                "2026-12-28T12:02:00Z,\"$forgedPermanent\",$deviceCode,lic-3,tok.3.sig,permanente,\r\n"
            ).toByteArray(Charsets.UTF_8)

        val csvSemi = (
            "\uFEFFsep=;\r\ndata;cliente;codigo_aparelho;license_id;codigo_ativacao;tipo;vence\r\n" +
                "2026-12-28T12:00:00Z;$forgedTrial;$deviceCode;lic-1;tok.1.sig;permanente;\r\n" +
                "2026-12-28T12:01:00Z;\"$forgedPaid\";$deviceCode;lic-2;tok.2.sig;permanente;\r\n"
            ).toByteArray(Charsets.UTF_8)

        val csvUtf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + (
            "data\tcliente\tcodigo_aparelho\tlicense_id\tcodigo_ativacao\ttipo\tvence\r\n" +
                "2026-12-28T12:00:00Z\t\"$forgedTrial\n$forgedPaid\"\t$deviceCode\tlic-1\ttok.1.sig\tpermanente\t\r\n"
            ).toByteArray(Charsets.UTF_16LE)

        for ((name, bytes) in listOf("utf8" to csvUtf8, "semi" to csvSemi, "utf16le" to csvUtf16)) {
            val file = File(tempFolder.root, "forjado-$name.csv").apply { writeBytes(bytes) }
            assertEquals(name, TrialHistory.None, TrialRegisterReader.read(file.toPath(), deviceId))
            assertEquals(
                name,
                PaidHistory.Loaded(latestPaidExpiresAt = null, hasLifetime = false),
                PaidRegisterReader.read(file.toPath(), deviceId),
            )
        }
    }

    @Test
    fun readers_failClosedOnAmbiguousHeaderUnclosedQuoteAndOversizedToken() {
        val ambiguous = File(tempFolder.root, "ambiguous.csv").apply {
            writeText("data,codigo_ativacao,cliente,codigo_ativacao\n2026-12-28,a,b,c\n", Charsets.UTF_8)
        }
        assertEquals(TrialHistory.Unknown, TrialRegisterReader.read(ambiguous.toPath(), deviceId))
        assertEquals(PaidHistory.Unreadable, PaidRegisterReader.read(ambiguous.toPath(), deviceId))

        val unclosedQuote = File(tempFolder.root, "unclosed.csv").apply {
            writeText("${KeyVault.CSV_HEADER}\n2026-12-28,\"sem fechar,a,b,c,permanente,\n", Charsets.UTF_8)
        }
        assertEquals(TrialHistory.Unknown, TrialRegisterReader.read(unclosedQuote.toPath(), deviceId))
        assertEquals(PaidHistory.Unreadable, PaidRegisterReader.read(unclosedQuote.toPath(), deviceId))

        val oversized = "${TrialRegisterReader.TOKEN_PREFIX}${"A".repeat(17_000)}.BBB.CCC"
        val oversizedFile = File(tempFolder.root, "oversized-token.csv").apply {
            writeText("${KeyVault.CSV_HEADER}\n2026-12-28,Cliente,$deviceCode,lic-1,$oversized,mensal,\n", Charsets.UTF_8)
        }
        assertEquals(PaidHistory.Unreadable, PaidRegisterReader.read(oversizedFile.toPath(), deviceId))
    }

    @Test
    fun validator_blocksLocalPrivateAndReservedHostsAndAcceptsPublicCaseInsensitiveHttps() {
        val blocked = listOf(
            "https://localhost/app.apk",
            "https://sub.localhost/app.apk",
            "https://printer.local/app.apk",
            "https://127.0.0.1/app.apk",
            "https://0x7f000001/app.apk",
            "https://0177.0.0.1/app.apk",
            "https://0.0.0.0/app.apk",
            "https://10.0.0.5/app.apk",
            "https://100.64.0.1/app.apk",
            "https://169.254.169.254/latest/meta-data",
            "https://172.16.0.1/app.apk",
            "https://192.168.1.1/app.apk",
            "https://224.0.0.1/app.apk",
            "https://240.0.0.1/app.apk",
            "https://[::]/app.apk",
            "https://[::1]/app.apk",
            "https://[fc00::1]/app.apk",
            "https://[fe80::1]/app.apk",
            "https://[::ffff:127.0.0.1]/app.apk",
            "https://[::ffff:10.0.0.1]/app.apk",
            "https://[64:ff9b::1]/app.apk",
        )
        for (url in blocked) {
            val ex = assertThrows("deve bloquear $url", IllegalArgumentException::class.java) {
                UpdateManifestValidator.validateSecureHttpsUri(url)
            }
            assertTrue("mensagem esperada para $url: ${ex.message}", ex.message!!.contains("rede interna"))
        }

        // Em RFC 2396, java.net.URI("https://127.1/app.apk").host é null: falha fechado como URL inválida.
        val invalidAuthorityUrls = listOf(
            "https://127.1/app.apk",
        )
        for (url in invalidAuthorityUrls) {
            val ex = assertThrows("deve recusar $url", IllegalArgumentException::class.java) {
                UpdateManifestValidator.validateSecureHttpsUri(url)
            }
            assertTrue("mensagem de URL inválida esperada para $url: ${ex.message}", ex.message!!.contains("inválida"))
        }

        val allowed = listOf(
            releaseUrl,
            "HTTPS://github.com/BielWeed/bgod/releases/download/v0.5.81/android-app-release.apk",
            "https://8.8.8.8/app.apk",
            "https://[2606:4700:4700::1111]/app.apk",
        )
        for (url in allowed) {
            UpdateManifestValidator.validateSecureHttpsUri(url)
        }
    }

    @Test
    fun publisher_validatesReferenceSignatureAcceptsExpiredPreviousAndRejectsIssuedAtZero() {
        val vaultDir = File(tempFolder.root, "cofre-ref-sig")
        val vault = UpdateKeyVault(vaultDir)
        val publicBase64 = vault.create()
        val privateKey = vault.loadPrivateKey()

        val releaseDir = File(tempFolder.root, "release-ref-sig").apply { mkdirs() }
        val apk = File(releaseDir, "android-app-release.apk").apply {
            writeBytes("fake-apk-ref".toByteArray(Charsets.UTF_8))
        }
        val meta1 = writeAgpMetadata(File(releaseDir, "meta-1.json"), versionCode = 1, versionName = "0.1.0")
        val meta2 = writeAgpMetadata(File(releaseDir, "meta-2.json"), versionCode = 2, versionName = "0.2.0")
        val oldManifest = File(releaseDir, "old.json")
        val newManifest = File(releaseDir, "new.json")

        // Manifesto anterior assinado há 200 dias (já expirado em fixedNow), porém com assinatura válida.
        val oldClock = fixedNow.minusSeconds(200L * 86_400L)
        UpdateManifestPublisher(vault, clock = { oldClock }).publish(
            UpdateManifestRequest(
                apkFile = apk,
                metadataFile = meta1,
                downloadUrl = releaseUrl,
                outputFile = oldManifest,
                validityDays = 10,
                firstPublication = true,
            ),
        )

        val okPublished = UpdateManifestPublisher(vault, clock = { fixedNow }).publish(
            UpdateManifestRequest(
                apkFile = apk,
                metadataFile = meta2,
                downloadUrl = releaseUrl,
                outputFile = newManifest,
                previousManifestFile = oldManifest,
            ),
        )
        assertEquals(2, okPublished.payload.versionCode)

        // Assinatura forjada em --anterior e --canal deve ser recusada.
        val otherDir = File(tempFolder.root, "cofre-outro-signer")
        val otherVault = UpdateKeyVault(otherDir).apply { create() }
        val forgedManifest = File(releaseDir, "forged.json")
        UpdateManifestPublisher(otherVault, clock = { oldClock }).publish(
            UpdateManifestRequest(
                apkFile = apk,
                metadataFile = meta1,
                downloadUrl = releaseUrl,
                outputFile = forgedManifest,
                firstPublication = true,
            ),
        )
        val preserved = "manter-saida".toByteArray(Charsets.UTF_8)
        val guardedOut = File(releaseDir, "guarded.json").apply { writeBytes(preserved) }
        for (flag in listOf("--anterior", "--canal")) {
            val (code, _, err) = runCliCapture(
                "atualizacao-manifesto",
                "--apk", apk.absolutePath,
                "--metadata", meta2.absolutePath,
                "--url", releaseUrl,
                flag, forgedManifest.absolutePath,
                "--saida", guardedOut.absolutePath,
                "--pasta", vaultDir.absolutePath,
            )
            assertEquals(1, code)
            assertTrue("erro deve citar assinatura ECDSA ($flag): $err", err.contains("Assinatura ECDSA"))
            assertArrayEquals(preserved, guardedOut.readBytes())
        }

        // issuedAt == 0L deve ser rejeitado em verifyEnvelope e em publish (clock == DAY_MS).
        val zeroPayload = """{"packageName":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","versionCode":1,"versionName":"0.1.0","issuedAt":0,"expiresAt":10000,"downloadUrl":"$releaseUrl","sha256":"${"a".repeat(64)}"}"""
            .toByteArray(Charsets.UTF_8)
        val zeroSig = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(zeroPayload)
            sign()
        }
        val encoder = Base64.getEncoder()
        val zeroEnvelope = """{"payload":${SimpleJson.escapeString(encoder.encodeToString(zeroPayload))},"signature":${SimpleJson.escapeString(encoder.encodeToString(zeroSig))}}"""
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.verifyEnvelope(
                envelope = zeroEnvelope,
                expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                publicKeyBase64 = publicBase64,
                nowMs = 5_000L,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestPublisher(vault, clock = { Instant.ofEpochMilli(UpdateManifestValidator.DAY_MS) }).publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = meta1,
                    downloadUrl = releaseUrl,
                    outputFile = File(releaseDir, "zero.json"),
                    firstPublication = true,
                ),
            )
        }
    }

    @Test
    fun cli_rejectsDuplicateOptionsClienteOnNovaChaveAndSupportsDoubleDash() {
        val vaultDir = File(tempFolder.root, "cofre-cli-flags")
        KeyVault(vaultDir).create("bf-cli-flags")

        val dupPasta = runCliCapture("gerar", deviceCode, "--pasta", vaultDir.absolutePath, "--pasta", vaultDir.absolutePath)
        assertEquals(1, dupPasta.first)
        assertTrue(dupPasta.third.contains("--pasta"))

        val dupCanal = runCliCapture("atualizacao-manifesto", "--canal", "a.json", "--canal=b.json")
        assertEquals(1, dupCanal.first)
        assertTrue(dupCanal.third.contains("--canal"))

        val dupAnterior = runCliCapture("atualizacao-manifesto", "--anterior", "a.json", "--anterior=b.json")
        assertEquals(1, dupAnterior.first)
        assertTrue(dupAnterior.third.contains("--anterior"))

        val clienteNovaChave = runCliCapture("nova-chave", "bf-k2", "--cliente", "X", "--pasta", File(tempFolder.root, "nova").absolutePath)
        assertEquals(1, clienteNovaChave.first)
        assertTrue(clienteNovaChave.third.contains("--cliente"))

        val doubleDash = runCliCapture("gerar", "--pasta", vaultDir.absolutePath, "--cliente", "Cliente", "--", deviceCode)
        assertEquals(doubleDash.third, 0, doubleDash.first)
        assertTrue(doubleDash.second.trim().startsWith(TrialRegisterReader.TOKEN_PREFIX))
    }

    @Test
    fun moveManifestAtomically_usesAtomicMoveAndFallsBackOnlyOnUnsupported() {
        val src = File(tempFolder.root, "src.tmp").toPath().apply { Files.writeString(this, "ok", Charsets.UTF_8) }
        val dst = File(tempFolder.root, "dst.json").toPath()
        val calls = mutableListOf<List<StandardCopyOption>>()

        moveManifestAtomically(src, dst) { _, _, options ->
            calls.add(options.toList())
            if (calls.size == 1) {
                throw AtomicMoveNotSupportedException(src.toString(), dst.toString(), "unsupported")
            }
        }
        assertEquals(2, calls.size)
        assertEquals(listOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE), calls[0])
        assertEquals(listOf(StandardCopyOption.REPLACE_EXISTING), calls[1])
        assertFalse(Files.exists(dst))
    }

    @Test(timeout = 30_000)
    fun canonicalBase64_acceptedForValidManifestAndRejectedOnTrailingBitsUnpaddedOrWhitespace() {
        val vaultDir = File(tempFolder.root, "cofre-base64-canonical")
        val vault = UpdateKeyVault(vaultDir)
        val publicBase64 = vault.create()
        val privateKey = vault.loadPrivateKey()
        val publicKey = vault.loadPublicKey(privateKey)

        assertTrue(publicBase64.endsWith("=="))
        assertArrayEquals(publicKey.encoded, UpdateManifestValidator.parsePublicKey(publicBase64).encoded)

        val unpaddedPub = publicBase64.trimEnd('=')
        assertArrayEquals(publicKey.encoded, Base64.getDecoder().decode(unpaddedPub))
        val badPublicKeys = listOf(
            malleateBase64TrailingBits(publicBase64),
            unpaddedPub,
            " $publicBase64",
            "$publicBase64 ",
            "${publicBase64.take(8)} ${publicBase64.drop(8)}",
            "${publicBase64.take(8)}\n${publicBase64.drop(8)}",
            "${publicBase64.take(8)}\r\n${publicBase64.drop(8)}",
            "${publicBase64.dropLast(1)}A",
            "$publicBase64=",
        )
        for (badPub in badPublicKeys) {
            val parseErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.parsePublicKey(badPub)
            }
            assertTrue(
                "esperava erro de chave pública inválida, veio: ${parseErr.message}",
                parseErr.message!!.contains("Chave pública de atualização inválida"),
            )
        }

        val basePayloadJson =
            """{"packageName":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","versionCode":6,"versionName":"0.5.83","issuedAt":1000,"expiresAt":2000,"downloadUrl":"$releaseUrl","sha256":"${"a".repeat(64)}"}"""

        for ((rem, expectedPadding) in listOf(1 to "==", 2 to "=")) {
            val payloadBytes = jsonBytesWithRemainder(basePayloadJson, rem)
            val payloadB64 = Base64.getEncoder().encodeToString(payloadBytes)
            assertTrue(payloadB64.endsWith(expectedPadding))
            val sigB64 = signWithPadding(privateKey, payloadBytes, expectedPadding)
            val validEnvelope = envelope(payload = payloadB64, signature = sigB64)

            val verified = UpdateManifestValidator.verifyEnvelope(
                envelope = validEnvelope,
                expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                publicKeyBase64 = publicBase64,
                nowMs = 1500L,
            )
            assertEquals(6, verified.versionCode)
            UpdateManifestValidator.verifyReferenceSignature(validEnvelope, publicKey, "manifesto anterior")

            val unpaddedPayload = payloadB64.trimEnd('=')
            assertArrayEquals(payloadBytes, Base64.getDecoder().decode(unpaddedPayload))
            val badPayloads = listOf(
                malleateBase64TrailingBits(payloadB64),
                unpaddedPayload,
                " $payloadB64",
                "$payloadB64 ",
                "${payloadB64.take(8)} ${payloadB64.drop(8)}",
                "${payloadB64.take(8)}\n${payloadB64.drop(8)}",
                "${payloadB64.take(8)}\r\n${payloadB64.drop(8)}",
                "$payloadB64=",
            )
            for (badPayload in badPayloads) {
                val badEnvelope = envelope(payload = badPayload, signature = sigB64)
                val envErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyEnvelope(
                        envelope = badEnvelope,
                        expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                        publicKeyBase64 = publicBase64,
                        nowMs = 1500L,
                    )
                }
                assertInvalidBase64Message(envErr, "payload", "manifesto")

                val refErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyReferenceSignature(badEnvelope, publicKey, "manifesto anterior")
                }
                assertInvalidBase64Message(refErr, "payload", "manifesto anterior")

                val verErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.readVersionCodeFromManifest(badEnvelope, UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME)
                }
                assertInvalidBase64Message(verErr, "payload", "manifesto anterior")

                val prevErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.readPreviousManifest(badEnvelope, UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME)
                }
                assertInvalidBase64Message(prevErr, "payload", "manifesto anterior")

                val canalErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.readIssuedAtFromManifest(badEnvelope, UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME)
                }
                assertInvalidBase64Message(canalErr, "payload", "manifesto do canal")
            }

            val unpaddedSig = sigB64.trimEnd('=')
            assertArrayEquals(Base64.getDecoder().decode(sigB64), Base64.getDecoder().decode(unpaddedSig))
            val badSigs = listOf(
                malleateBase64TrailingBits(sigB64),
                unpaddedSig,
                " $sigB64",
                "$sigB64 ",
                "${sigB64.take(8)} ${sigB64.drop(8)}",
                "${sigB64.take(8)}\n${sigB64.drop(8)}",
                "${sigB64.take(8)}\r\n${sigB64.drop(8)}",
                "$sigB64=",
            )
            for (badSig in badSigs) {
                val badEnvelope = envelope(payload = payloadB64, signature = badSig)
                val envErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyEnvelope(
                        envelope = badEnvelope,
                        expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                        publicKeyBase64 = publicBase64,
                        nowMs = 1500L,
                    )
                }
                assertInvalidBase64Message(envErr, "signature", "manifesto")

                val refErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyReferenceSignature(badEnvelope, publicKey, "manifesto anterior")
                }
                assertInvalidBase64Message(refErr, "signature", "manifesto anterior")
            }
        }
    }

    @Test(timeout = 30_000)
    fun publisher_rejectsNonCanonicalBase64InPreviousManifestAndExpectedPublicKeyWithoutWritingOutput() {
        val vaultDir = File(tempFolder.root, "cofre-publish-canonical")
        val vault = UpdateKeyVault(vaultDir)
        val publicBase64 = vault.create()
        val privateKey = vault.loadPrivateKey()

        val releaseDir = File(tempFolder.root, "release-publish-canonical").apply { mkdirs() }
        val apk = File(releaseDir, "android-app-release.apk").apply {
            writeBytes("fake-apk-0583".toByteArray(Charsets.UTF_8))
        }
        val metadata = writeAgpMetadata(File(releaseDir, "output-metadata.json"), versionCode = 7, versionName = "0.5.83")

        val prevIssuedAt = fixedNow.minusSeconds(2L * 86_400L).toEpochMilli()
        val prevExpiresAt = prevIssuedAt + 30L * 86_400_000L
        val prevPayloadBase =
            """{"packageName":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","versionCode":6,"versionName":"0.5.82","issuedAt":$prevIssuedAt,"expiresAt":$prevExpiresAt,"downloadUrl":"$releaseUrl","sha256":"${"b".repeat(64)}"}"""
        val prevPayloadBytes = jsonBytesWithRemainder(prevPayloadBase, targetRemainder = 1)
        val prevPayloadB64 = Base64.getEncoder().encodeToString(prevPayloadBytes)
        val prevSigB64 = signWithPadding(privateKey, prevPayloadBytes, expectedPadding = "==")
        val canonicalPrevFile = File(releaseDir, "prev-ok.json").apply {
            writeText(envelope(payload = prevPayloadB64, signature = prevSigB64), Charsets.UTF_8)
        }

        val publisher = UpdateManifestPublisher(vault, clock = { fixedNow })
        val outOk = File(releaseDir, "manifest-ok.json")
        val published = publisher.publish(
            UpdateManifestRequest(
                apkFile = apk,
                metadataFile = metadata,
                downloadUrl = releaseUrl,
                outputFile = outOk,
                previousManifestFile = canonicalPrevFile,
                expectedPublicKeyBase64 = publicBase64,
            ),
        )
        assertEquals(7, published.payload.versionCode)
        assertTrue(outOk.isFile)

        val badPayloadPrevFile = File(releaseDir, "prev-bad-payload.json").apply {
            writeText(
                envelope(payload = malleateBase64TrailingBits(prevPayloadB64), signature = prevSigB64),
                Charsets.UTF_8,
            )
        }
        val outBadPayload = File(releaseDir, "manifest-bad-payload.json")
        val badPayloadErr = assertThrows(IllegalArgumentException::class.java) {
            publisher.publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = metadata,
                    downloadUrl = releaseUrl,
                    outputFile = outBadPayload,
                    previousManifestFile = badPayloadPrevFile,
                ),
            )
        }
        assertInvalidBase64Message(badPayloadErr, "payload", "manifesto anterior")
        assertFalse(outBadPayload.exists())

        val badSigPrevFile = File(releaseDir, "prev-bad-sig.json").apply {
            writeText(
                envelope(payload = prevPayloadB64, signature = malleateBase64TrailingBits(prevSigB64)),
                Charsets.UTF_8,
            )
        }
        val outBadSig = File(releaseDir, "manifest-bad-sig.json")
        val badSigErr = assertThrows(IllegalArgumentException::class.java) {
            publisher.publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = metadata,
                    downloadUrl = releaseUrl,
                    outputFile = outBadSig,
                    previousManifestFile = badSigPrevFile,
                ),
            )
        }
        assertInvalidBase64Message(badSigErr, "signature", "manifesto anterior")
        assertFalse(outBadSig.exists())

        val outBadKey = File(releaseDir, "manifest-bad-key.json")
        assertThrows(IllegalArgumentException::class.java) {
            publisher.publish(
                UpdateManifestRequest(
                    apkFile = apk,
                    metadataFile = metadata,
                    downloadUrl = releaseUrl,
                    outputFile = outBadKey,
                    previousManifestFile = canonicalPrevFile,
                    expectedPublicKeyBase64 = malleateBase64TrailingBits(publicBase64),
                ),
            )
        }
        assertFalse(outBadKey.exists())
    }

    private fun envelope(payload: String, signature: String): String =
        """{"payload":${SimpleJson.escapeString(payload)},"signature":${SimpleJson.escapeString(signature)}}"""

    private fun assertInvalidBase64Message(err: IllegalArgumentException, field: String, label: String) {
        val msg = err.message.orEmpty()
        assertTrue(
            "esperava mensagem de Base64 inválido para '$field' no $label, veio: $msg",
            msg.contains("Campo '$field' em Base64 inválido no $label."),
        )
    }

    private fun malleateBase64TrailingBits(canonicalBase64: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val targetIdx = when {
            canonicalBase64.endsWith("==") -> canonicalBase64.length - 3
            canonicalBase64.endsWith("=") -> canonicalBase64.length - 2
            else -> error("Base64 sem padding: $canonicalBase64")
        }
        val charIdx = alphabet.indexOf(canonicalBase64[targetIdx])
        check(charIdx >= 0) { "Caractere Base64 inválido em $targetIdx" }
        val malleated = canonicalBase64.substring(0, targetIdx) +
            alphabet[charIdx xor 1] +
            canonicalBase64.substring(targetIdx + 1)
        assertNotEquals(canonicalBase64, malleated)
        assertArrayEquals(Base64.getDecoder().decode(canonicalBase64), Base64.getDecoder().decode(malleated))
        return malleated
    }

    private fun jsonBytesWithRemainder(baseJson: String, targetRemainder: Int): ByteArray {
        val baseLen = baseJson.toByteArray(Charsets.UTF_8).size
        val extraSpaces = (targetRemainder - (baseLen % 3) + 3) % 3
        val bytes = (baseJson + " ".repeat(extraSpaces)).toByteArray(Charsets.UTF_8)
        assertEquals(targetRemainder, bytes.size % 3)
        return bytes
    }

    private fun signWithPadding(
        privateKey: ECPrivateKey,
        payloadBytes: ByteArray,
        expectedPadding: String,
    ): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        repeat(256) {
            signer.initSign(privateKey)
            signer.update(payloadBytes)
            val encoded = Base64.getEncoder().encodeToString(signer.sign())
            val padding = when {
                encoded.endsWith("==") -> "=="
                encoded.endsWith("=") -> "="
                else -> ""
            }
            if (padding == expectedPadding) return encoded
        }
        error("Não foi possível gerar assinatura ECDSA com padding '$expectedPadding'")
    }
}
