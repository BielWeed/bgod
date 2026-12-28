package com.barberflow.licensetool

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.time.Instant
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateManifestBase640599Test {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val fixedNow: Instant = Instant.parse("2026-12-27T16:00:00Z")
    private val releaseUrl = "https://updates.example.test/barber-0.5.81.apk"
    private val invalidBase64Samples = listOf(
        "***invalido***",
        "AAAA ",
        "AA_A",
        "A",
        "AA==A",
    )

    private fun validPayloadBase64(): String {
        val json =
            """{"packageName":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","versionCode":6,"versionName":"0.5.81","issuedAt":1000,"expiresAt":2000,"downloadUrl":"$releaseUrl","sha256":"${"a".repeat(64)}"}"""
        return Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    private fun envelope(payload: String, signature: String): String =
        """{"payload":${SimpleJson.escapeString(payload)},"signature":${SimpleJson.escapeString(signature)}}"""

    private fun assertInvalidBase64Message(
        err: IllegalArgumentException,
        expectedField: String,
        expectedLabel: String,
    ) {
        assertEquals("Campo '$expectedField' em Base64 inválido no $expectedLabel.", err.message)
        assertFalse("não deve vazar inglês do JDK: ${err.message}", err.message!!.contains("Illegal base64", ignoreCase = true))
        assertNull("não deve expor causa crua do JDK", err.cause)
    }

    @Test
    fun verifyEnvelope_rejectsInvalidBase64InPayloadAndSignatureWithoutLeakingEnglish() {
        val vaultDir = File(tempFolder.root, "cofre-base64-envelope")
        val publicBase64 = UpdateKeyVault(vaultDir).create()
        val validPayload = validPayloadBase64()
        val validSig = Base64.getEncoder().encodeToString(ByteArray(70) { 1 })

        for (bad in invalidBase64Samples) {
            val payloadErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.verifyEnvelope(
                    envelope = envelope(payload = bad, signature = validSig),
                    expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                    publicKeyBase64 = publicBase64,
                    nowMs = 1500L,
                )
            }
            assertInvalidBase64Message(payloadErr, "payload", "manifesto")

            val sigErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.verifyEnvelope(
                    envelope = envelope(payload = validPayload, signature = bad),
                    expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                    publicKeyBase64 = publicBase64,
                    nowMs = 1500L,
                )
            }
            assertInvalidBase64Message(sigErr, "signature", "manifesto")
        }

        // Controle: Base64 válido com assinatura incorreta continua caindo na checagem ECDSA.
        val sigMismatch = assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestValidator.verifyEnvelope(
                envelope = envelope(payload = validPayload, signature = validSig),
                expectedPackageName = UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                publicKeyBase64 = publicBase64,
                nowMs = 1500L,
            )
        }
        assertTrue(sigMismatch.message!!.contains("Assinatura ECDSA"))
    }

    @Test
    fun verifyReferenceSignature_rejectsInvalidBase64InPayloadAndSignatureWithoutLeakingEnglish() {
        val vaultDir = File(tempFolder.root, "cofre-base64-ref")
        val vault = UpdateKeyVault(vaultDir).apply { create() }
        val publicKey = vault.loadPublicKey()
        val validPayload = validPayloadBase64()
        val validSig = Base64.getEncoder().encodeToString(ByteArray(70) { 1 })

        for (label in listOf("manifesto anterior", "manifesto do canal")) {
            for (bad in invalidBase64Samples) {
                val payloadErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyReferenceSignature(
                        envelope = envelope(payload = bad, signature = validSig),
                        publicKey = publicKey,
                        titleLabel = label,
                    )
                }
                assertInvalidBase64Message(payloadErr, "payload", label)

                val sigErr = assertThrows(IllegalArgumentException::class.java) {
                    UpdateManifestValidator.verifyReferenceSignature(
                        envelope = envelope(payload = validPayload, signature = bad),
                        publicKey = publicKey,
                        titleLabel = label,
                    )
                }
                assertInvalidBase64Message(sigErr, "signature", label)
            }
        }
    }

    @Test
    fun referenceReadersAndCli_rejectInvalidBase64WithoutLeakingEnglishOrTouchingOutput() {
        val validSig = Base64.getEncoder().encodeToString(ByteArray(70) { 1 })
        for (bad in invalidBase64Samples) {
            val badEnvelope = envelope(payload = bad, signature = validSig)

            val versionErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.readVersionCodeFromManifest(
                    badEnvelope,
                    UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                )
            }
            assertInvalidBase64Message(versionErr, "payload", "manifesto anterior")

            val previousErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.readPreviousManifest(
                    badEnvelope,
                    UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                )
            }
            assertInvalidBase64Message(previousErr, "payload", "manifesto anterior")

            val canalErr = assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestValidator.readIssuedAtFromManifest(
                    badEnvelope,
                    UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME,
                )
            }
            assertInvalidBase64Message(canalErr, "payload", "manifesto do canal")
        }

        val vaultDir = File(tempFolder.root, "cofre-base64-cli")
        UpdateKeyVault(vaultDir).create()
        val releaseDir = File(tempFolder.root, "release-base64-cli").apply { mkdirs() }
        val apk = File(releaseDir, "android-app-release.apk").apply {
            writeBytes("fake-apk-0599".toByteArray(Charsets.UTF_8))
        }
        val metadata = File(releaseDir, "output-metadata.json").apply {
            writeText(
                """{"applicationId":"${UpdateManifestPublisher.BARBERFLOW_PACKAGE_NAME}","elements":[{"outputFile":"android-app-release.apk","versionCode":7,"versionName":"0.5.81"}]}""",
                Charsets.UTF_8,
            )
        }
        val badRef = File(releaseDir, "bad-ref.json").apply {
            writeText(envelope(payload = "***invalido***", signature = validSig), Charsets.UTF_8)
        }
        val outManifest = File(releaseDir, "manifest-out.json").apply {
            writeText("intacto", Charsets.UTF_8)
        }
        val originalOutBytes = outManifest.readBytes()

        for ((flag, expectedLabel) in listOf("--anterior" to "manifesto anterior", "--canal" to "manifesto do canal")) {
            val err = ByteArrayOutputStream()
            val exitCode = runCli(
                args = arrayOf(
                    "atualizacao-manifesto",
                    "--apk", apk.absolutePath,
                    "--metadata", metadata.absolutePath,
                    "--url", releaseUrl,
                    flag, badRef.absolutePath,
                    "--saida", outManifest.absolutePath,
                    "--pasta", vaultDir.absolutePath,
                ),
                out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8),
                err = PrintStream(err, true, Charsets.UTF_8),
                clock = { fixedNow },
            )
            assertEquals(1, exitCode)
            val stderr = err.toString(Charsets.UTF_8)
            assertTrue("stderr inesperado ($flag): $stderr", stderr.contains("Campo 'payload' em Base64 inválido no $expectedLabel."))
            assertFalse("não deve vazar inglês ($flag): $stderr", stderr.contains("Illegal base64", ignoreCase = true))
            assertArrayEquals(originalOutBytes, outManifest.readBytes())
        }
    }
}
