package com.barberflow.app.update

import android.content.Context
import android.content.Intent
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URL
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.RejectedExecutionException
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateAuxHardening0581Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val keys = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()
    private val config: UpdateConfiguration
        get() = UpdateConfiguration(
            "https://updates.example.test/manifest.json",
            Base64.getEncoder().encodeToString(keys.public.encoded),
        )

    @Before
    fun setUp() {
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
        UpdateCleanup.updatesDir(context).deleteRecursively()
        context.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        UpdateBackgroundCheck.resetForTest()
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(context).deleteRecursively()
    }

    private fun payload(issuedAt: Long = 1000L, expiresAt: Long = 2000L): String =
        JSONObject()
            .put("packageName", "com.barberflow.app")
            .put("versionCode", 5)
            .put("versionName", "0.5.81")
            .put("issuedAt", issuedAt)
            .put("expiresAt", expiresAt)
            .put("downloadUrl", "https://updates.example.test/app.apk")
            .put("sha256", "a".repeat(64))
            .toString()

    private fun signEnvelope(payloadJson: String, tamperSig: Boolean = false): String {
        val bytes = payloadJson.toByteArray(Charsets.UTF_8)
        val sig = if (tamperSig) {
            ByteArray(70)
        } else {
            Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private); update(bytes) }.sign()
        }
        return JSONObject()
            .put("payload", Base64.getEncoder().encodeToString(bytes))
            .put("signature", Base64.getEncoder().encodeToString(sig))
            .toString()
    }

    @Test(timeout = 30_000)
    fun verifyReadingWithNegativeNowThrowsValidityForValidManifestAndSecurityForTampered() {
        val verifier = UpdateVerifier(config)
        val valid = signEnvelope(payload())
        try {
            verifier.verifyReading(valid, "com.barberflow.app", 1, now = -1L)
            fail("esperava UpdateManifestValidityException")
        } catch (_: UpdateManifestValidityException) {
        }

        val tampered = signEnvelope(payload(), tamperSig = true)
        try {
            verifier.verifyReading(tampered, "com.barberflow.app", 1, now = -1L)
            fail("esperava rejeição de segurança")
        } catch (e: IllegalArgumentException) {
            assertFalse(e is UpdateManifestValidityException)
            assertEquals("Update manifest rejected", e.message)
        }
    }

    @Test(timeout = 30_000)
    fun verifyReadingRejectsZeroIssuedAtDuplicateKeysAndTrailingGarbage() {
        val verifier = UpdateVerifier(config)
        val zeroIssued = signEnvelope(payload(issuedAt = 0L, expiresAt = 2000L))
        try {
            verifier.verifyReading(zeroIssued, "com.barberflow.app", 1, now = 1500L)
            fail("esperava rejeição de issuedAt == 0")
        } catch (e: IllegalArgumentException) {
            assertFalse(e is UpdateManifestValidityException)
        }

        val valid = signEnvelope(payload())
        try {
            verifier.verifyReading("$valid {}", "com.barberflow.app", 1, now = 1500L)
            fail("esperava rejeição de lixo ao final")
        } catch (e: IllegalArgumentException) {
            assertFalse(e is UpdateManifestValidityException)
        }

        val dupPayload = payload().replaceFirst("\"versionCode\":5", "\"versionCode\":5,\"versionCode\":5")
        try {
            verifier.verifyReading(signEnvelope(dupPayload), "com.barberflow.app", 1, now = 1500L)
            fail("esperava rejeição de chave duplicada")
        } catch (e: IllegalArgumentException) {
            assertFalse(e is UpdateManifestValidityException)
        }
    }

    @Test(timeout = 30_000)
    fun verifyReadingAcceptsSingleLeadingBomAndRejectsDoubleBom() {
        val verifier = UpdateVerifier(config)
        val valid = signEnvelope(payload())
        assertEquals(5, verifier.verifyReading("\uFEFF$valid", "com.barberflow.app", 1, now = 1500L).update?.versionCode)
        try {
            verifier.verifyReading("\uFEFF\uFEFF$valid", "com.barberflow.app", 1, now = 1500L)
            fail("esperava rejeição de duplo BOM")
        } catch (e: IllegalArgumentException) {
            assertFalse(e is UpdateManifestValidityException)
        }
    }

    @Test(timeout = 30_000)
    fun cleanupTwoArgPreservesFutureApksAndThreeArgRemovesUnlistedFutureApks() {
        val dir = tempFolder.newFolder("updates")
        val v4 = File(dir, "4.apk").apply { writeBytes(byteArrayOf(1)) }
        val v6 = File(dir, "6.apk").apply { writeBytes(byteArrayOf(2)) }
        val v7 = File(dir, "7.apk").apply { writeBytes(byteArrayOf(3)) }
        val part = File(dir, "7.apk.part").apply { writeBytes(byteArrayOf(4)) }

        assertEquals(2, UpdateCleanup.cleanOldUpdates(dir, installedVersionCode = 5))
        assertFalse(v4.exists())
        assertFalse(part.exists())
        assertTrue(v6.exists())
        assertTrue(v7.exists())

        assertEquals(1, UpdateCleanup.cleanOldUpdates(dir, installedVersionCode = 5, keepFutureVersionCodes = setOf(7)))
        assertFalse(v6.exists())
        assertTrue(v7.exists())
    }

    @Test(timeout = 30_000)
    fun downloaderBlocksLocalAndPrivateHostsAndAllowsPublicHttps() {
        val blocked = listOf(
            "https://localhost/app.apk",
            "https://sub.localhost/app.apk",
            "https://printer.local/app.apk",
            "https://127.0.0.1/app.apk",
            "https://0x7f000001/app.apk",
            "https://0177.0.0.1/app.apk",
            "https://10.0.0.1/app.apk",
            "https://100.64.0.1/app.apk",
            "https://169.254.169.254/latest/meta-data/",
            "https://172.16.0.1/app.apk",
            "https://192.168.1.1/app.apk",
            "https://[::1]/app.apk",
            "https://[::ffff:127.0.0.1]/app.apk",
            "https://[fc00::1]/app.apk",
            "https://[fe80::1]/app.apk",
            "https://[64:ff9b::1]/app.apk",
            "https://[2002:7f00:0001::]/app.apk",
        )
        for (url in blocked) {
            try {
                UpdateDownloader.validateDownloadUri(url)
                fail("deveria bloquear URL: $url")
            } catch (e: UpdateDownloadException) {
                assertEquals(url, UpdateDownloadFailure.INVALID_URL, e.failure)
            }
        }
        assertEquals(
            "github.com",
            UpdateDownloader.validateDownloadUri("https://github.com/org/repo/app.apk").host,
        )
    }

    @Test(timeout = 30_000)
    fun downloaderSendsAcceptEncodingIdentityAndBarberFlowUserAgent() {
        val headers = linkedMapOf<String, String>()
        val payloadBytes = "apk-content".toByteArray(Charsets.UTF_8)
        val sha256 = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payloadBytes)
            .toLowerHex()
        val fakeConnection = object : HttpsURLConnection(URL("https://updates.example.test/app.apk")) {
            override fun setRequestProperty(key: String, value: String) { headers[key] = value }
            override fun getResponseCode(): Int = 200
            override fun getContentLengthLong(): Long = payloadBytes.size.toLong()
            override fun getInputStream() = ByteArrayInputStream(payloadBytes)
            override fun disconnect() {}
            override fun usingProxy(): Boolean = false
            override fun connect() {}
            override fun getCipherSuite(): String = ""
            override fun getLocalCertificates(): Array<Certificate>? = null
            override fun getServerCertificates(): Array<Certificate> = emptyArray()
        }
        val downloader = UpdateDownloader(
            updatesDir = tempFolder.newFolder("dl"),
            open = { fakeConnection },
        )
        val out = downloader.download(
            VerifiedUpdate(5, "0.5.81", "https://updates.example.test/app.apk", sha256, Long.MAX_VALUE),
        )
        assertTrue(out.isFile)
        assertEquals("identity", headers["Accept-Encoding"])
        assertEquals("BarberFlow", headers["User-Agent"])
    }

    @Test(timeout = 30_000)
    fun backgroundCheckMapsRejectedExecutionExceptionToBusyDiagnostic() {
        UpdateRuntime.configProvider = { config }
        UpdateRuntime.clockMillis = { 1_800_000_000_000L }
        UpdateRuntime.installedVersionCodeProvider = { 1 }
        UpdateBackgroundCheck.manifestReader = { _, _, _ ->
            throw RejectedExecutionException("segredo interno do executor")
        }

        assertFalse(UpdateBackgroundCheck.runIfDue(context))
        assertEquals("busy", SharedPrefsUpdateCheckStore(context).readLastBackgroundDiagnostic())
    }

    @Test(timeout = 30_000)
    fun updateCheckReceiverIgnoresNullIntentAndHandlesRejectedAlarmExecutor() {
        UpdateRuntime.configProvider = { config }
        UpdateRuntime.installedVersionCodeProvider = { 1 }
        UpdateCheckReceiver().onReceive(context, null)

        UpdateBackgroundCheck.alarmBackground = { throw RejectedExecutionException("lotado") }
        try {
            UpdateCheckReceiver().onReceive(context, Intent(UpdateBackgroundCheck.ACTION_CHECK))
            fail("esperava RejectedExecutionException propagada após finish()")
        } catch (_: RejectedExecutionException) {
        }
    }

    @Test(timeout = 30_000)
    fun updateCheckReceiverMyPackageReplacedCleansOldUpdates() {
        val dir = UpdateCleanup.updatesDir(context).apply { mkdirs() }
        val oldApk = File(dir, "4.apk").apply { writeBytes(byteArrayOf(1)) }
        val newApk = File(dir, "6.apk").apply { writeBytes(byteArrayOf(2)) }
        val part = File(dir, "6.apk.part").apply { writeBytes(byteArrayOf(3)) }

        UpdateRuntime.configProvider = { config }
        UpdateRuntime.installedVersionCodeProvider = { 5 }
        UpdateBackgroundCheck.alarmBackground = { it.run() }

        UpdateCheckReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(oldApk.exists())
        assertFalse(part.exists())
        assertTrue(newApk.exists())
    }
}
