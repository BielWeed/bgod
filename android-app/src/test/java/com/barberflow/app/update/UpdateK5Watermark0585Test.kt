package com.barberflow.app.update

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Lote 0.5.85: protecao K5 contra corrida apagando aviso valido de nova versao.
 *
 * Cobre:
 * 1) [UpdateNotification.clearIfWithdrawn] recusa leitura com `readingIssuedAt` abaixo de `max_manifest_issued_at`,
 *    mesmo quando acima de `last_notified_manifest_issued_at`.
 * 2) [UpdateNotification.clearIfWithdrawn] segue limpando para `readingIssuedAt` igual ou acima da marca d'agua
 *    (com idempotencia e fallback legado sem chave explicita).
 * 3) [UpdateRuntime.executeStartupTasks] nao aciona `clearWithdrawnNotice` quando uma leitura concorrente
 *    avanca `max_manifest_issued_at` antes da rechecagem sob `scopeLock`, e continua acionando fora de `scopeLock`
 *    quando a leitura segue admitida.
 * 4) `hydrateCachedUpdate` (via `ensureStartupCleanup`) limpa aviso retirado de v6 mas preserva aviso valido de v7
 *    ao descartar cache velho de v6.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateK5Watermark0585Test {
    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private val prefs
        get() = app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE)

    private val store: SharedPrefsUpdateCheckStore
        get() = SharedPrefsUpdateCheckStore(app)

    private val notifications: NotificationManager
        get() = app.getSystemService(NotificationManager::class.java)

    private lateinit var testConfig: UpdateConfiguration
    private val baseNowMs = 1_800_000_000_000L
    private var currentClock = baseNowMs
    private val installedVersion = 5

    @Before
    fun setUp() {
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        testConfig = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded),
        )
        resetScenario()
    }

    @After
    fun tearDown() {
        UpdateBackgroundCheck.cancelAlarm(app)
        UpdateBackgroundCheck.resetForTest()
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        prefs.edit().clear().commit()
        notifications.cancelAll()
        notifications.deleteNotificationChannel(UpdateNotification.CHANNEL_ID)
    }

    private fun resetScenario() {
        UpdateBackgroundCheck.cancelAlarm(app)
        UpdateBackgroundCheck.resetForTest()
        UpdateRuntime.resetForTest()
        UpdateCleanup.updatesDir(app).deleteRecursively()
        prefs.edit().clear().commit()
        notifications.cancelAll()
        notifications.deleteNotificationChannel(UpdateNotification.CHANNEL_ID)
        shadowOf(notifications).setNotificationsEnabled(true)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        currentClock = baseNowMs
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { currentClock }
        UpdateRuntime.installedVersionCodeProvider = { installedVersion }
        UpdateBackgroundCheck.alarmBackground = { it.run() }
    }

    private fun sampleUpdate(versionCode: Int): VerifiedUpdate {
        val content = byteArrayOf(0x50, 0x4B, 0x03, 0x04, versionCode.toByte())
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(content)
            .joinToString("") { "%02x".format(it) }
        return VerifiedUpdate(
            versionCode = versionCode,
            versionName = "0.5.$versionCode",
            downloadUrl = "https://updates.example.test/releases/v$versionCode.apk",
            sha256 = sha256,
            expiresAt = baseNowMs + 30L * 86_400_000L,
        )
    }

    private fun writeCachedApk(versionCode: Int): Pair<File, VerifiedUpdate> {
        val update = sampleUpdate(versionCode)
        val content = byteArrayOf(0x50, 0x4B, 0x03, 0x04, versionCode.toByte())
        val apk = File(UpdateCleanup.updatesDir(app).apply { mkdirs() }, "$versionCode.apk")
        apk.writeBytes(content)
        return apk to update
    }

    private fun trayNotice(): Notification? =
        shadowOf(notifications).getNotification(UpdateNotification.NOTIFICATION_ID)

    private fun postNoticeV6At1000AndRaiseWatermarkTo2000(): VerifiedUpdate {
        val v6 = sampleUpdate(6)
        assertTrue(UpdateNotification(app).notifyIfNew(v6, installedVersionCode = installedVersion, manifestIssuedAt = 1_000L))
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, manifestIssuedAt = 2_000L))
        assertEquals(6, store.readLastNotifiedVersionCode())
        assertEquals(1_000L, store.readLastNotifiedManifestIssuedAt())
        assertEquals(2_000L, store.readMaxManifestIssuedAt())
        assertNotNull("aviso da v6 deve estar ativo na bandeja", trayNotice())
        assertFalse(store.isNotificationCleared())
        return v6
    }

    private fun assertScopeLockIsFree(label: String) {
        val acquired = AtomicBoolean(false)
        val errorRef = AtomicReference<Throwable?>(null)
        val probe = Thread {
            try {
                UpdateRuntime.withScopeLockForTest { acquired.set(true) }
            } catch (error: Throwable) {
                errorRef.set(error)
            }
        }.apply { isDaemon = true }
        probe.start()
        probe.join(5_000L)
        assertFalse("$label nao pode bloquear scopeLock", probe.isAlive)
        assertNull("$label nao deve gerar erro no probe", errorRef.get())
        assertTrue("$label deve rodar fora de scopeLock", acquired.get())
    }

    @Test(timeout = 30_000)
    fun `clearIfWithdrawn rejects reading below max_manifest_issued_at even when above notice stamp`() {
        postNoticeV6At1000AndRaiseWatermarkTo2000()

        assertFalse(
            "leitura abaixo da marca d'agua K5 nao pode limpar aviso valido",
            UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 1_500L),
        )
        assertNotNull("notificacao valida deve continuar na bandeja", trayNotice())
        assertFalse("update_notification_cleared nao pode virar true", store.isNotificationCleared())

        for (staleStamp in listOf(1_999L, 1_000L, ManifestReading.UNKNOWN_ISSUED_AT, -1L)) {
            assertFalse(
                "carimbo $staleStamp abaixo da marca 2000 nao pode limpar",
                UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = staleStamp),
            )
            assertNotNull("notificacao deve permanecer apos carimbo $staleStamp", trayNotice())
            assertFalse(store.isNotificationCleared())
        }
    }

    @Test(timeout = 30_000)
    fun `clearIfWithdrawn clears when reading equals or exceeds max_manifest_issued_at and handles legacy fallback`() {
        postNoticeV6At1000AndRaiseWatermarkTo2000()
        assertTrue(
            "carimbo igual a marca d'agua K5 deve limpar o aviso",
            UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 2_000L),
        )
        assertNull("notificacao deve ser cancelada na bandeja", trayNotice())
        assertTrue(store.isNotificationCleared())
        assertFalse(
            "segunda chamada apos limpeza deve ser idempotente",
            UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 2_500L),
        )

        resetScenario()
        postNoticeV6At1000AndRaiseWatermarkTo2000()
        assertTrue(
            "carimbo maior que a marca d'agua K5 deve limpar o aviso",
            UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 2_500L),
        )
        assertNull("notificacao deve ser cancelada na bandeja", trayNotice())
        assertTrue(store.isNotificationCleared())

        resetScenario()
        val v6 = sampleUpdate(6)
        assertTrue(UpdateNotification(app).notifyIfNew(v6, installedVersionCode = installedVersion, manifestIssuedAt = 1_000L))
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        prefs.edit().remove(SharedPrefsUpdateCheckStore.KEY_MAX_MANIFEST_ISSUED_AT).commit()
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_MAX_MANIFEST_ISSUED_AT))
        assertEquals(2_000L, store.readMaxManifestIssuedAt())

        assertFalse(
            "sem chave explicita, leitura abaixo do fallback (2000) nao limpa",
            UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 1_500L),
        )
        assertNotNull(trayNotice())
        assertFalse(store.isNotificationCleared())

        assertTrue(
            "sem chave explicita, leitura igual ao fallback (2000) limpa",
            UpdateNotification(app).clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 2_000L),
        )
        assertNull(trayNotice())
        assertTrue(store.isNotificationCleared())
    }

    @Test(timeout = 30_000)
    fun `executeStartupTasks skips clearWithdrawnNotice when concurrent reading advances watermark before scopeLock`() =
        runBlocking {
            val v6 = sampleUpdate(6)
            UpdateBackgroundCheck.manifestReader = { _, _, _ -> ManifestReading(v6, 1_000L) }
            assertTrue(UpdateBackgroundCheck.runIfDue(app))
            assertNotNull(trayNotice())
            assertFalse(store.isNotificationCleared())

            currentClock += UpdateAutoChecker.INTERVAL_MS + 1_000L

            val startupFetched = AtomicBoolean(false)
            val raceTriggered = AtomicBoolean(false)
            val racerThread = AtomicReference<Thread?>(null)
            val clearNoticeCalls = AtomicInteger(0)
            val raceError = AtomicReference<Throwable?>(null)
            UpdateRuntime.manifestReader = {
                startupFetched.set(true)
                ManifestReading(null, 1_500L)
            }
            UpdateRuntime.clockMillis = {
                if (startupFetched.get() && raceTriggered.compareAndSet(false, true)) {
                    val raceDone = CountDownLatch(1)
                    val racer = Thread({
                        try {
                            assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v6, manifestIssuedAt = 2_000L))
                        } catch (t: Throwable) {
                            raceError.compareAndSet(null, t)
                        } finally {
                            raceDone.countDown()
                        }
                    }, "k5-startup-race-thread").apply { isDaemon = true }
                    racerThread.set(racer)
                    racer.start()
                    check(raceDone.await(5, TimeUnit.SECONDS)) { "timeout na corrida de marca d'agua" }
                }
                currentClock
            }
            UpdateRuntime.installedVersionCodeProvider = {
                if (startupFetched.get() && Thread.currentThread() !== racerThread.get()) {
                    clearNoticeCalls.incrementAndGet()
                }
                installedVersion
            }

            UpdateRuntime.runStartupTasks(app)

            assertTrue("corrida deve ter sido executada", raceTriggered.get())
            assertNull("erro na thread concorrente: ${raceError.get()}", raceError.get())
            assertEquals(
                "clearWithdrawnNotice nao deve ser chamado quando admitReading retorna false sob scopeLock",
                0,
                clearNoticeCalls.get(),
            )
            assertEquals(2_000L, store.readMaxManifestIssuedAt())
            assertEquals(v6, store.readCachedUpdate())
            assertEquals(UpdateCheckState.Available(v6), UpdateRuntime.state.value)
            assertEquals(v6, UpdateRuntime.availableBannerUpdate.value)
            assertNotNull("aviso valido da v6 deve permanecer na bandeja", trayNotice())
            assertFalse("aviso valido nao pode ser marcado como limpo", store.isNotificationCleared())
        }

    @Test(timeout = 30_000)
    fun `executeStartupTasks clears withdrawn notice outside scopeLock when reading stays admitted`() =
        runBlocking {
            val v6 = sampleUpdate(6)
            UpdateBackgroundCheck.manifestReader = { _, _, _ -> ManifestReading(v6, 1_000L) }
            assertTrue(UpdateBackgroundCheck.runIfDue(app))
            assertNotNull(trayNotice())
            assertFalse(store.isNotificationCleared())

            currentClock += UpdateAutoChecker.INTERVAL_MS + 1_000L

            val startupFetched = AtomicBoolean(false)
            val clearNoticeCalls = AtomicInteger(0)
            val lockCheckError = AtomicReference<Throwable?>(null)
            val scopeLockWasFree = AtomicBoolean(false)
            UpdateRuntime.manifestReader = {
                startupFetched.set(true)
                ManifestReading(null, 2_000L)
            }
            UpdateRuntime.installedVersionCodeProvider = {
                if (startupFetched.get()) {
                    try {
                        assertScopeLockIsFree("clearWithdrawnNotice")
                        scopeLockWasFree.set(true)
                    } catch (error: Throwable) {
                        lockCheckError.compareAndSet(null, error)
                    }
                    clearNoticeCalls.incrementAndGet()
                }
                installedVersion
            }

            UpdateRuntime.runStartupTasks(app)

            assertNull("clearWithdrawnNotice deve rodar fora de scopeLock: ${lockCheckError.get()}", lockCheckError.get())
            assertTrue("clearWithdrawnNotice deve observar scopeLock livre", scopeLockWasFree.get())
            assertEquals("clearWithdrawnNotice deve ser acionado uma vez fora de scopeLock", 1, clearNoticeCalls.get())
            assertEquals(2_000L, store.readMaxManifestIssuedAt())
            assertNull(store.readCachedUpdate())
            assertEquals(UpdateCheckState.UpToDate, UpdateRuntime.state.value)
            assertNull("aviso de versao retirada deve sair da bandeja", trayNotice())
            assertTrue(store.isNotificationCleared())
        }

    @Test(timeout = 30_000)
    fun `clearIfWithdrawn and admitReading concurrently never deadlock and preserve valid notice`() {
        postNoticeV6At1000AndRaiseWatermarkTo2000()
        val notification = UpdateNotification(app)
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val error = AtomicReference<Throwable?>(null)

        val admitThread = Thread({
            try {
                assertTrue(start.await(5, TimeUnit.SECONDS))
                for (i in 1..80) {
                    assertTrue(UpdateRuntime.admitReading(app, 2_000L + i * 10L))
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            } finally {
                done.countDown()
            }
        }, "k5-admit-thread").apply { isDaemon = true }

        val clearThread = Thread({
            try {
                assertTrue(start.await(5, TimeUnit.SECONDS))
                for (i in 1..80) {
                    assertFalse(notification.clearIfWithdrawn(installedVersionCode = installedVersion, readingIssuedAt = 1_500L))
                }
            } catch (t: Throwable) {
                error.compareAndSet(null, t)
            } finally {
                done.countDown()
            }
        }, "k5-clear-thread").apply { isDaemon = true }

        admitThread.start()
        clearThread.start()
        start.countDown()

        assertTrue("nao pode haver deadlock entre scopeLock e UpdateNotification.LOCK", done.await(15, TimeUnit.SECONDS))
        assertNull("erro inesperado: ${error.get()}", error.get())
        assertEquals(2_800L, store.readMaxManifestIssuedAt())
        assertNotNull("aviso valido deve permanecer intacto", trayNotice())
        assertFalse(store.isNotificationCleared())
    }

    @Test(timeout = 30_000)
    fun `hydrateCachedUpdate clears withdrawn v6 notice when no newer valid offer exists`() {
        val (apk6, v6) = writeCachedApk(6)
        assertTrue(UpdateNotification(app).notifyIfNew(v6, installedVersionCode = installedVersion, manifestIssuedAt = 2_000L))
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertTrue(store.admitManifestIssuedAt(3_000L))
        assertNotNull(trayNotice())

        UpdateRuntime.ensureStartupCleanup(app)

        assertNull(store.readCachedUpdate())
        assertFalse("6.apk retirado deve ser apagado", apk6.exists())
        assertNull("aviso retirado de v6 deve sair da bandeja", trayNotice())
        assertTrue(store.isNotificationCleared())
    }

    @Test(timeout = 30_000)
    fun `hydrateCachedUpdate preserves valid v7 notice when discarding withdrawn cached v6`() {
        val (apk6, v6) = writeCachedApk(6)
        val (apk7, v7) = writeCachedApk(7)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 3_000L))
        assertTrue(UpdateNotification(app).notifyIfNew(v7, installedVersionCode = installedVersion, manifestIssuedAt = 3_000L))
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertEquals(v6, store.readCachedUpdate())
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        assertNotNull(trayNotice())

        UpdateRuntime.ensureStartupCleanup(app)

        assertNull(store.readCachedUpdate())
        assertFalse("6.apk retirado deve ser apagado", apk6.exists())
        assertTrue("7.apk valido deve ser preservado", apk7.exists())
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        assertEquals(v7, UpdateRuntime.availableBannerUpdate.value)
        assertNotNull("notificacao valida de v7 deve permanecer na bandeja", trayNotice())
        assertFalse(store.isNotificationCleared())
        assertEquals(7, store.readLastNotifiedVersionCode())
        assertEquals(3_000L, store.readLastNotifiedManifestIssuedAt())
    }

    @Test(timeout = 30_000)
    fun `hydrateCachedUpdate preserves valid v7 notice when onScreen is null`() {
        val (apk6, v6) = writeCachedApk(6)
        val v7 = sampleUpdate(7)
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)
        assertFalse(UpdateRuntime.state.value is UpdateCheckState.Available)
        assertNull(UpdateRuntime.availableBannerUpdate.value)
        assertTrue(UpdateNotification(app).notifyIfNew(v7, installedVersionCode = installedVersion, manifestIssuedAt = 3_000L))
        assertTrue(store.admitManifestIssuedAt(3_000L))
        assertEquals(v6, store.readCachedUpdate())
        assertNotNull("deve iniciar com aviso de v7 na bandeja", trayNotice())

        UpdateRuntime.ensureStartupCleanup(app)

        assertNull("deve limpar cache retirado de v6", store.readCachedUpdate())
        assertFalse("deve apagar 6.apk retirado", apk6.exists())
        assertNull("deve manter banner vazio", UpdateRuntime.availableBannerUpdate.value)
        assertFalse(UpdateRuntime.state.value is UpdateCheckState.Available)
        assertNotNull("deve preservar notificacao valida de v7", trayNotice())
        assertFalse("nao deve marcar notificacao como limpa", store.isNotificationCleared())
        assertEquals(7, store.readLastNotifiedVersionCode())
        assertEquals(3_000L, store.readLastNotifiedManifestIssuedAt())
    }

    @Test(timeout = 30_000)
    fun `hydrateCachedUpdate preserves earlier v7 notice when valid v7 is on screen`() {
        val (apk6, v6) = writeCachedApk(6)
        val (apk7, v7) = writeCachedApk(7)
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 2_000L))
        assertTrue(UpdateNotification(app).notifyIfNew(v7, installedVersionCode = installedVersion, manifestIssuedAt = 2_000L))
        assertTrue(UpdateRuntime.publishBackgroundUpdate(app, v7, manifestIssuedAt = 3_000L))
        store.writeCachedUpdate(v6, manifestIssuedAt = 2_000L)

        UpdateRuntime.ensureStartupCleanup(app)

        assertNull(store.readCachedUpdate())
        assertFalse("6.apk retirado deve ser apagado", apk6.exists())
        assertTrue("7.apk valido deve ser preservado", apk7.exists())
        assertEquals(UpdateCheckState.Available(v7), UpdateRuntime.state.value)
        assertEquals(v7, UpdateRuntime.availableBannerUpdate.value)
        assertNotNull(
            "aviso anterior da propria v7 (2000) deve permanecer enquanto v7 (3000) esta em tela",
            trayNotice(),
        )
        assertFalse(store.isNotificationCleared())
        assertEquals(7, store.readLastNotifiedVersionCode())
        assertEquals(2_000L, store.readLastNotifiedManifestIssuedAt())
    }
}
