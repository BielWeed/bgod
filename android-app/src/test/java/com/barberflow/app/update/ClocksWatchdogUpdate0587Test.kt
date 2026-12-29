package com.barberflow.app.update

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import com.barberflow.app.AppStartup
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalEventDispatcher
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.ReplyPacing
import com.barberflow.app.messaging.RetryDirective
import com.barberflow.app.messaging.RobotAlerts
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.messaging.RobotWatchdog
import com.barberflow.app.messaging.measurePacingWaitMs
import com.barberflow.app.messaging.robotLicenseProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Cobertura da fatia 1 da 0.5.87 (versionCode 92, Room v17):
 * - janela de retorno de permissao de instalacao (`PERMISSION_RETURN_TIMEOUT_MS`) ancorada em
 *   `elapsedRealtime` + `BOOT_COUNT`, com fallback seguro para relogio de parede e estado legado;
 * - espera de retry (`RetryDirective.delayMs`) e medicao de `ReplyPacing` (`measurePacingWaitMs`)
 *   protegidas contra saltos de relogio de parede e overflow de `Long`;
 * - `RobotWatchdog` (`arm`, `ensureArmed`, `repostHourlyPauseIfDue`) respeitando costuras de relogio
 *   e detectando atraso/salto monotonicamente sem quebrar contratos existentes.
 */
class ClocksWatchdogUpdate0587Test : CacaK4UpdateBase() {
    private val alarmManager: AlarmManager get() = app.getSystemService(AlarmManager::class.java)
    private val notifications: NotificationManager get() = app.getSystemService(NotificationManager::class.java)
    private val originalWatchdogClock = RobotWatchdog.clock
    private val originalWatchdogElapsed = RobotWatchdog.elapsedClock
    private val originalWatchdogBackground = RobotWatchdog.background
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val originalRebinder = AppStartup.listenerRebinder

    private var wallClock = 1_800_000_000_000L
    private var elapsedClock = 500_000L
    private var bootCount = 7

    @Before
    fun setUp0587() {
        wallClock = nowMs
        elapsedClock = 500_000L
        bootCount = 7
        app.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        notifications.cancelAll()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notifications).setNotificationsEnabled(true)

        UpdateRuntime.clockMillis = { wallClock }
        UpdateRuntime.elapsedClockMillis = { elapsedClock }
        UpdateRuntime.bootCountProvider = { bootCount }
        UpdateRuntime.installedVersionCodeProvider = { 51 }

        RobotWatchdog.background = { it.run() }
        robotLicenseProvider = { true }
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        AppStartup.listenerRebinder = { }
    }

    @After
    fun tearDown0587() {
        RobotWatchdog.clock = originalWatchdogClock
        RobotWatchdog.elapsedClock = originalWatchdogElapsed
        RobotWatchdog.background = originalWatchdogBackground
        robotLicenseProvider = originalLicense
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        AppStartup.listenerRebinder = originalRebinder
        notifications.cancelAll()
        app.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun preparePermissionRequest(versionCode: Int = 52): Pair<VerifiedUpdate, ByteArray> {
        val (offer, cachedApk) = cachedOffer(versionCode, issuedAt = 2_000L)
        val apkBytes = cachedApk.readBytes()
        cachedApk.delete()
        UpdateRuntime.setAvailableUpdateForTest(offer)
        UpdateRuntime.canInstallChecker = { false }
        UpdateRuntime.permissionSettingsOpener = { true }
        UpdateRuntime.startUpdate(app, offer)
        assertEquals(UpdateCheckState.NeedsPermission(offer), UpdateRuntime.state.value)
        UpdateRuntime.openPermissionSettings(app)
        assertEquals(PendingPermissionReturn(versionCode, wallClock), store.readPendingPermissionReturn())
        return offer to apkBytes
    }

    private fun simulateProcessRestart(
        newWallMs: Long,
        newElapsedMs: Long,
        newBootCount: Int,
        downloadPayload: ByteArray,
        installCalls: AtomicInteger,
        downloadCalls: AtomicInteger,
    ) {
        wallClock = newWallMs
        elapsedClock = newElapsedMs
        bootCount = newBootCount
        UpdateRuntime.resetForTest()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { config }
        UpdateRuntime.clockMillis = { wallClock }
        UpdateRuntime.elapsedClockMillis = { elapsedClock }
        UpdateRuntime.bootCountProvider = { bootCount }
        UpdateRuntime.installedVersionCodeProvider = { 51 }
        UpdateRuntime.canInstallChecker = { true }
        UpdateRuntime.apkValidator = { _, _, _ -> ApkValidationResult.Valid }
        UpdateRuntime.apkDownloader = { dir, target, _, _ ->
            downloadCalls.incrementAndGet()
            dir.mkdirs()
            java.io.File(dir, "${target.versionCode}.apk").apply { writeBytes(downloadPayload) }
        }
        UpdateRuntime.apkInstaller = { _, _, _, _, onCreated ->
            installCalls.incrementAndGet()
            onCreated(77)
            77
        }
    }

    // ---------- 1. PERMISSION_RETURN_TIMEOUT_MS monotonico + BOOT_COUNT + legado ----------

    @Test(timeout = 30_000)
    fun `permission return ignores backward wall clock jump in same boot`() {
        val (offer, apkBytes) = preparePermissionRequest(52)
        val downloads = AtomicInteger(0)
        val installs = AtomicInteger(0)

        simulateProcessRestart(
            newWallMs = wallClock - 60 * 60_000L,
            newElapsedMs = elapsedClock + 2 * 60_000L,
            newBootCount = 7,
            downloadPayload = apkBytes,
            installCalls = installs,
            downloadCalls = downloads,
        )

        UpdateRuntime.onResumeInUpdatePanel(app)
        runBlocking { UpdateRuntime.awaitIdleForTest() }

        assertEquals(UpdateCheckState.AwaitingConfirmation(offer), UpdateRuntime.state.value)
        assertEquals(1, downloads.get())
        assertEquals(1, installs.get())
        assertNull(store.readPendingPermissionReturn())
    }

    @Test(timeout = 30_000)
    fun `permission return ignores forward wall clock jump in same boot`() {
        val (offer, apkBytes) = preparePermissionRequest(52)
        val downloads = AtomicInteger(0)
        val installs = AtomicInteger(0)

        simulateProcessRestart(
            newWallMs = wallClock + 60 * 60_000L,
            newElapsedMs = elapsedClock + 2 * 60_000L,
            newBootCount = 7,
            downloadPayload = apkBytes,
            installCalls = installs,
            downloadCalls = downloads,
        )

        UpdateRuntime.onResumeInUpdatePanel(app)
        runBlocking { UpdateRuntime.awaitIdleForTest() }

        assertEquals(UpdateCheckState.AwaitingConfirmation(offer), UpdateRuntime.state.value)
        assertEquals(1, downloads.get())
        assertEquals(1, installs.get())
        assertNull(store.readPendingPermissionReturn())
    }

    @Test(timeout = 30_000)
    fun `permission return expires on monotonic timeout even with frozen wall clock`() {
        val (offer, apkBytes) = preparePermissionRequest(52)
        val downloads = AtomicInteger(0)
        val installs = AtomicInteger(0)

        simulateProcessRestart(
            newWallMs = wallClock,
            newElapsedMs = elapsedClock + UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
            newBootCount = 7,
            downloadPayload = apkBytes,
            installCalls = installs,
            downloadCalls = downloads,
        )

        UpdateRuntime.onResumeInUpdatePanel(app)
        runBlocking { UpdateRuntime.awaitIdleForTest() }

        assertEquals(UpdateCheckState.Available(offer), UpdateRuntime.state.value)
        assertEquals(0, downloads.get())
        assertEquals(0, installs.get())
        assertNull(store.readPendingPermissionReturn())
    }

    @Test
    fun `permission return window handles reboot fallback, missing boot count, legacy prefs and inverted elapsed`() {
        val baseWall = 1_800_000_000_000L
        val baseElapsed = 200_000L
        val pending = PendingPermissionReturn(versionCode = 52, requestedAtMs = baseWall)
        val record = PendingPermissionReturnRecord(
            pending = pending,
            requestedElapsedMs = baseElapsed,
            bootCount = 7,
        )

        // Reinicio (BOOT_COUNT mudou): cai no relogio de parede em vez de comparar elapsedRealtime reiniciado.
        assertTrue(
            record.isWithinWindow(
                nowMs = baseWall + 2 * 60_000L,
                nowElapsedMs = 5_000L,
                currentBootCount = 8,
                timeoutMs = UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
            ),
        )
        assertFalse(
            record.isWithinWindow(
                nowMs = baseWall + UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
                nowElapsedMs = 5_000L,
                currentBootCount = 8,
                timeoutMs = UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
            ),
        )
        // BOOT_COUNT indisponivel (-1): fallback seguro para relogio de parede.
        assertTrue(
            record.isWithinWindow(
                nowMs = baseWall + 3 * 60_000L,
                nowElapsedMs = baseElapsed + 99 * 60_000L,
                currentBootCount = -1,
                timeoutMs = UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
            ),
        )
        assertFalse(
            record.isWithinWindow(
                nowMs = baseWall + UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
                nowElapsedMs = baseElapsed + 1_000L,
                currentBootCount = -1,
                timeoutMs = UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
            ),
        )
        // Elapsed invertido no mesmo boot: nao trava pendente.
        assertFalse(
            record.isWithinWindow(
                nowMs = baseWall + 1_000L,
                nowElapsedMs = baseElapsed - 1L,
                currentBootCount = 7,
                timeoutMs = UpdateRuntime.PERMISSION_RETURN_TIMEOUT_MS,
            ),
        )

        // Registro legado da 0.5.86 (sem chaves de elapsed/bootCount).
        prefs.edit()
            .clear()
            .putInt(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_VERSION_CODE, 52)
            .putLong(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_AT_MS, baseWall)
            .commit()
        val legacy = requireNotNull(store.readPendingPermissionReturnRecord())
        assertEquals(PendingPermissionReturn(52, baseWall), legacy.pending)
        assertEquals(-1L, legacy.requestedElapsedMs)
        assertEquals(-1, legacy.bootCount)

        // Sobrescrita com assinatura legada de 2 argumentos limpa chaves monotonicas antigas.
        store.writePendingPermissionReturn(52, baseWall, requestedElapsedMs = baseElapsed, bootCount = 7)
        assertTrue(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_ELAPSED_MS))
        assertTrue(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_BOOT_COUNT))
        store.writePendingPermissionReturn(52, baseWall + 1_000L)
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_ELAPSED_MS))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_BOOT_COUNT))

        store.writePendingPermissionReturn(52, baseWall, requestedElapsedMs = baseElapsed, bootCount = 7)
        store.clearPendingPermissionReturn()
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_VERSION_CODE))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_AT_MS))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_ELAPSED_MS))
        assertFalse(prefs.contains(SharedPrefsUpdateCheckStore.KEY_PENDING_PERMISSION_BOOT_COUNT))
    }

    @Test(timeout = 30_000)
    fun `permission return falls back safely when bootCountProvider throws`() {
        val (offer, apkBytes) = preparePermissionRequest(52)
        val downloads = AtomicInteger(0)
        val installs = AtomicInteger(0)

        simulateProcessRestart(
            newWallMs = wallClock + 2 * 60_000L,
            newElapsedMs = elapsedClock + 99 * 60_000L,
            newBootCount = 7,
            downloadPayload = apkBytes,
            installCalls = installs,
            downloadCalls = downloads,
        )
        UpdateRuntime.bootCountProvider = { throw SecurityException("indisponivel") }

        UpdateRuntime.onResumeInUpdatePanel(app)
        runBlocking { UpdateRuntime.awaitIdleForTest() }

        assertEquals(UpdateCheckState.AwaitingConfirmation(offer), UpdateRuntime.state.value)
        assertEquals(1, installs.get())
        assertNull(store.readPendingPermissionReturn())
    }

    // ---------- 2. RetryDirective.delayMs e measurePacingWaitMs ----------

    @Test
    fun `computeRetryWaitMs honors monotonic delayMs and clamps extreme or overflowing values`() {
        val now = 1_800_000_000_000L

        // delayMs explicito ignora salto de parede para frente ou para tras.
        assertEquals(
            1_000L,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now - 3_600_000L, trayRetry = true, delayMs = 1_000L),
                nowMs = now,
            ),
        )
        assertEquals(
            1_000L,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now + 3_600_000L, trayRetry = true, delayMs = 1_000L),
                nowMs = now,
            ),
        )
        // Valores negativos, zero ou gigantes sao sempre limitados.
        assertEquals(
            1L,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now, delayMs = -500L),
                nowMs = now,
            ),
        )
        assertEquals(
            1L,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now, delayMs = 0L),
                nowMs = now,
            ),
        )
        assertEquals(
            OperationalEventDispatcher.MAX_RETRY_DELAY_MS,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now, delayMs = 999_999L),
                nowMs = now,
            ),
        )
        assertEquals(
            OperationalEventDispatcher.MAX_RETRY_DELAY_MS + OperationalMessageProcessor.FUTURE_SKEW_BUFFER_MS,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now, futureSkew = true, delayMs = 999_999L),
                nowMs = now,
            ),
        )
        // Sem delayMs: protege contra overflow de Long.
        assertEquals(
            OperationalEventDispatcher.MAX_RETRY_DELAY_MS,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = Long.MAX_VALUE),
                nowMs = -10L,
            ),
        )
        assertEquals(
            1L,
            OperationalEventDispatcher.computeRetryWaitMs(
                RetryDirective(nextAttemptAt = now - 5_000L),
                nowMs = now,
            ),
        )
    }

    @Test(timeout = 10_000)
    fun `dispatcher retries promptly with monotonic delayMs even after large backward wall clock jump`() = runBlocking {
        val fakeNow = AtomicLong(1_800_000_000_000L)
        val attempts = AtomicInteger(0)
        val retried = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { fakeNow.get() },
            processAttempt = { work ->
                val count = attempts.incrementAndGet()
                if (count == 1) {
                    // Simula recuo de 1 h no relogio de parede com atraso monotonico de 20 ms.
                    fakeNow.addAndGet(-3_600_000L)
                    RetryDirective(nextAttemptAt = 1_800_000_000_000L + 10_000L, trayRetry = true, delayMs = 20L)
                } else {
                    assertEquals(1, work.trayAttempt)
                    retried.complete(Unit)
                    null
                }
            },
        )
        try {
            val batch = OperationalBatch(
                identityHash = "wa:" + "a".repeat(64),
                identitySource = OperationalIdentitySource.SHORTCUT,
                displayLabel = "Cliente Teste",
                events = listOf(OperationalEvent("ev-1", "oi", fakeNow.get(), own = false)),
            )
            assertTrue(dispatcher.enqueue(batch, "notif-1"))
            withTimeout(2_000L) { retried.await() }
            assertEquals(2, attempts.get())
        } finally {
            dispatcher.stopAndJoin()
            scope.cancel()
        }
    }

    @Test
    fun `measurePacingWaitMs uses monotonic elapsed clock and prevents negative or huge waits`() = runBlocking {
        val mono = AtomicLong(10_000L)
        val normal = measurePacingWaitMs({ mono.get() }) {
            mono.addAndGet(3_200L)
        }
        assertEquals(3_200L, normal)

        // Relogio monotonico invertido (so em teste): devolve 0 ms, nunca negativo.
        val inverted = measurePacingWaitMs({ mono.get() }) {
            mono.addAndGet(-5_000L)
        }
        assertEquals(0L, inverted)

        // Salto extremo / overflow: limitado a ReplyPacing.MAX_DELAY_MS + 1_000L.
        mono.set(0L)
        val capped = measurePacingWaitMs({ mono.get() }) {
            mono.set(Long.MAX_VALUE)
        }
        assertEquals(ReplyPacing.MAX_DELAY_MS + 1_000L, capped)
    }

    // ---------- 3. RobotWatchdog arm / ensureArmed / repostHourlyPauseIfDue ----------

    @Test
    fun `watchdog arm and ensureArmed respect clock seams and survive clock jumps and overflow`() {
        MessagingSettings(app).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
        var wNow = 1_800_000_000_000L
        var wElapsed = 100_000L
        RobotWatchdog.clock = { wNow }
        RobotWatchdog.elapsedClock = { wElapsed }

        RobotWatchdog.arm(app)
        val state = RobotWatchState(app)
        assertEquals(wNow + RobotWatchdog.INTERVAL_MS, state.nextTickAt)
        assertEquals(wElapsed + RobotWatchdog.INTERVAL_MS, state.nextTickElapsed)
        val initialTrigger = shadowOf(alarmManager).scheduledAlarms.single().triggerAtTime
        assertEquals(wElapsed + RobotWatchdog.INTERVAL_MS, initialTrigger)

        // Salto de parede pequeno para tras (-5 min, dentro de MAX_AHEAD_MS): mantem o alarme monotonico.
        wNow -= 5 * 60_000L
        wElapsed += 60_000L
        RobotWatchdog.ensureArmed(app)
        assertEquals(initialTrigger, shadowOf(alarmManager).scheduledAlarms.single().triggerAtTime)

        // Elapsed passou mais de 10 min alem do planejado mesmo com relogio de parede parado: rearma.
        wElapsed = initialTrigger + RobotWatchdog.INTERVAL_MS + 1_000L
        RobotWatchdog.ensureArmed(app)
        assertEquals(wElapsed + RobotWatchdog.INTERVAL_MS, state.nextTickElapsed)
        assertEquals(wNow + RobotWatchdog.INTERVAL_MS, state.nextTickAt)

        // Reinicio simulado (elapsed menor que planned alem de INTERVAL_MS): rearma.
        state.recordNextTick(at = wNow + RobotWatchdog.INTERVAL_MS, elapsed = 900_000L)
        wElapsed = 5_000L
        RobotWatchdog.ensureArmed(app)
        assertEquals(wElapsed + RobotWatchdog.INTERVAL_MS, state.nextTickElapsed)

        // Protecao contra overflow de Long em nextTickAt: rearma sem travar.
        wNow = -10L
        state.recordNextTick(at = Long.MAX_VALUE, elapsed = wElapsed + RobotWatchdog.INTERVAL_MS)
        RobotWatchdog.ensureArmed(app)
        assertEquals(wNow + RobotWatchdog.INTERVAL_MS, state.nextTickAt)
        assertEquals(wElapsed + RobotWatchdog.INTERVAL_MS, state.nextTickElapsed)
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)
        assertTrue(SystemClock.elapsedRealtime() >= 0L)
    }

    @Test
    fun `watchdog repostHourlyPauseIfDue honors injectable clock`() {
        val settings = MessagingSettings(app)
        settings.operationalEnabled = true
        settings.setListenerConnected(true)
        val baseWallMs = System.currentTimeMillis()
        val resumeAt = baseWallMs + 30 * 60_000L
        val safetyPrefs = app.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        safetyPrefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .commit()

        // Com o relogio do vigia ja apos resumeAt, libera a pausa horaria vencida e nao reposta PAUSA_HORA
        // mesmo que o wall clock real nao tenha passado.
        RobotWatchdog.clock = { baseWallMs + 45 * 60_000L }
        notifications.cancelAll()
        RobotAlerts(app).forgetAfterReboot()
        RobotWatchdog.run(app, countsAsRound = false)
        assertFalse(safetyPrefs.getBoolean("paused", true))
        assertFalse(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        assertNull(shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID))
        assertNull(RobotWatchState(app).activeAlertKind)

        // Controle: regrava a pausa horaria ativa (a execucao anterior a liberou corretamente) e,
        // com o relogio do vigia antes de resumeAt, reposta PAUSA_HORA em silencio.
        safetyPrefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .remove("op_alert_signal")
            .commit()
        RobotWatchdog.clock = { baseWallMs + 5 * 60_000L }
        RobotWatchdog.run(app, countsAsRound = false)
        assertEquals("PAUSA_HORA", RobotWatchState(app).activeAlertKind)
        assertNotNull(shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID))
    }
}
