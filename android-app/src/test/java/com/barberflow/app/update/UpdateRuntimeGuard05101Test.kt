package com.barberflow.app.update

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateRuntimeGuard05101Test {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
    }

    @After
    fun tearDown() {
        UpdateRuntime.resetForTest()
    }

    @Test(timeout = 30_000)
    fun `launchConfirmationIntent mapeia ActivityNotFoundException SecurityException RuntimeException e relanca CancellationException`() {
        val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL")

        val notFoundContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                throw ActivityNotFoundException("sem atividade")
            }
        }
        assertEquals(
            UpdateFailureReason.INSTALL_FAILED,
            UpdateInstaller.launchConfirmationIntent(notFoundContext, confirm),
        )

        val securityContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                throw SecurityException("bloqueado")
            }
        }
        assertEquals(
            UpdateFailureReason.INSTALL_BLOCKED,
            UpdateInstaller.launchConfirmationIntent(securityContext, confirm),
        )

        val runtimeContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                throw IllegalStateException("falha de binder")
            }
        }
        assertEquals(
            UpdateFailureReason.INSTALL_FAILED,
            UpdateInstaller.launchConfirmationIntent(runtimeContext, confirm),
        )

        val cancelContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                throw CancellationException("cancelado")
            }
        }
        try {
            UpdateInstaller.launchConfirmationIntent(cancelContext, confirm)
            fail("esperava CancellationException relancada")
        } catch (_: CancellationException) {
            // esperado
        }
    }

    @Test(timeout = 30_000)
    fun `UpdateInstallReceiver relanca CancellationException e preserva fallback em RuntimeException`() {
        val events = mutableListOf<InstallCallbackEvent>()
        UpdateInstaller.setEventListener { events.add(it) }

        val confirmIntent = Intent("android.content.pm.action.CONFIRM_INSTALL")
        val broadcast = Intent(UpdateInstaller.ACTION_INSTALL_RESULT).apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(PackageInstaller.EXTRA_SESSION_ID, 51)
            putExtra(Intent.EXTRA_INTENT, confirmIntent)
        }

        val runtimeContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                throw IllegalStateException("binder indisponivel")
            }
        }
        UpdateInstallReceiver().onReceive(runtimeContext, broadcast)
        assertEquals(1, events.size)
        val pending = events.single() as InstallCallbackEvent.PendingUserAction
        assertEquals(51, pending.sessionId)
        assertEquals(false, pending.launchedFromReceiver)

        val cancelContext = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) {
                throw CancellationException("cancelado")
            }
        }
        try {
            UpdateInstallReceiver().onReceive(cancelContext, broadcast)
            fail("esperava CancellationException relancada no receiver")
        } catch (_: CancellationException) {
            // esperado
        }
    }

    @Test(timeout = 30_000)
    fun `UpdateRuntime limpa activeInstallUpdate quando job e cancelado antes do registro de sessao`() = runBlocking {
        val payload = "apk-guard-test".toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val update = VerifiedUpdate(
            versionCode = 99,
            versionName = "0.9.9",
            downloadUrl = "https://updates.example.test/app-99.apk",
            sha256 = sha256,
            expiresAt = System.currentTimeMillis() + 86_400_000L,
        )
        val tempApk = File(app.cacheDir, "guard-test-99.apk").apply { writeBytes(payload) }
        val enteredInstaller = CountDownLatch(1)
        val releaseInstaller = CountDownLatch(1)
        val abandonedSessions = java.util.Collections.synchronizedList(mutableListOf<Int>())

        try {
            UpdateRuntime.apkDownloader = { _, _, _, _ -> tempApk }
            UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
            UpdateRuntime.canInstallChecker = { true }
            UpdateRuntime.sessionAbandoner = { _, sessionId -> abandonedSessions.add(sessionId) }
            UpdateRuntime.apkInstaller = { _, _, _, _, onSessionCreated ->
                enteredInstaller.countDown()
                assertTrue("esperava liberacao do instalador", releaseInstaller.await(10, TimeUnit.SECONDS))
                onSessionCreated(77)
                77
            }

            UpdateRuntime.startUpdate(app, update)
            assertTrue("esperava entrada em apkInstaller", enteredInstaller.await(10, TimeUnit.SECONDS))
            assertEquals(update, UpdateRuntime.activeInstallUpdateForTest())

            UpdateRuntime.cancelActiveJobForTest()
            releaseInstaller.countDown()
            UpdateRuntime.awaitIdleForTest()

            assertNull(
                "activeInstallUpdate precisa ser limpo quando cancelado antes do registro da sessao",
                UpdateRuntime.activeInstallUpdateForTest(),
            )
            assertEquals(
                "sessao criada apos cancelamento deve ser abandonada fora de scopeLock",
                listOf(77),
                abandonedSessions,
            )
            assertTrue(
                "apos cancelamento sem sessao registrada, estado nao deve ir para AwaitingConfirmation",
                UpdateRuntime.state.value !is UpdateCheckState.AwaitingConfirmation,
            )
        } finally {
            releaseInstaller.countDown()
            tempApk.delete()
        }
    }

    @Test(timeout = 30_000)
    fun `UpdateRuntime nao chama apkInstaller quando job e cancelado antes da instalacao`() = runBlocking {
        val payload = "apk-pre-install-cancel".toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val update = VerifiedUpdate(
            versionCode = 100,
            versionName = "1.0.0",
            downloadUrl = "https://updates.example.test/app-100.apk",
            sha256 = sha256,
            expiresAt = System.currentTimeMillis() + 86_400_000L,
        )
        val tempApk = File(app.cacheDir, "guard-test-100.apk").apply { writeBytes(payload) }
        val enteredValidator = CountDownLatch(1)
        val releaseValidator = CountDownLatch(1)
        var installerCalled = false

        try {
            UpdateRuntime.apkDownloader = { _, _, _, _ -> tempApk }
            UpdateRuntime.apkValidator = { _, _, _ ->
                enteredValidator.countDown()
                assertTrue("esperava liberacao do validador", releaseValidator.await(10, TimeUnit.SECONDS))
                ApkValidationResult.Valid
            }
            UpdateRuntime.canInstallChecker = { true }
            UpdateRuntime.apkInstaller = { _, _, _, _, _ ->
                installerCalled = true
                88
            }

            UpdateRuntime.startUpdate(app, update)
            assertTrue("esperava entrada em apkValidator", enteredValidator.await(10, TimeUnit.SECONDS))
            UpdateRuntime.cancelActiveJobForTest()
            releaseValidator.countDown()
            UpdateRuntime.awaitIdleForTest()

            assertEquals(false, installerCalled)
            assertNull(UpdateRuntime.activeInstallUpdateForTest())
        } finally {
            releaseValidator.countDown()
            tempApk.delete()
        }
    }
}
