package com.barberflow.app.messaging

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.barberflow.app.AppStartup
import com.barberflow.app.update.UpdateBackgroundCheck
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchdogStateClock0590Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val notifications: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val safetyPrefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
    private val diaryPrefs get() = context.getSharedPreferences("robot_diary", Context.MODE_PRIVATE)
    private val batteryPrefs get() = context.getSharedPreferences(BatteryReminder.PREFS_FILE, Context.MODE_PRIVATE)
    private val originalClock = RobotWatchdog.clock
    private val originalElapsedClock = RobotWatchdog.elapsedClock
    private val originalBackground = RobotWatchdog.background
    private val originalRebinder = AppStartup.listenerRebinder
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val listener = "${RuntimeEnvironment.getApplication().packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"
    private val moduleDir: File = listOf(File("."), File("android-app"))
        .first { File(it, "src/main/java/com/barberflow/app/messaging/RobotWatchdog.kt").isFile }

    private fun alert(): Notification? = shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID)

    private fun grantListener(granted: Boolean) {
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            if (granted) listener else "",
        )
    }

    private fun seedHourlyPause(base: Long, resumeAt: Long) {
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .putLong("op_hour_window", base - 45 * 60_000L)
            .remove("op_alert_signal")
            .commit()
    }

    /** Mascara comentarios e literais de string/char preservando indices e quebras de linha. */
    private fun maskCommentsAndStrings(source: String): String {
        val out = source.toCharArray()
        var i = 0
        val n = out.size
        while (i < n) {
            when {
                i + 2 < n && out[i] == '"' && out[i + 1] == '"' && out[i + 2] == '"' -> {
                    out[i] = ' '
                    out[i + 1] = ' '
                    out[i + 2] = ' '
                    i += 3
                    while (i < n) {
                        if (i + 2 < n && out[i] == '"' && out[i + 1] == '"' && out[i + 2] == '"') {
                            out[i] = ' '
                            out[i + 1] = ' '
                            out[i + 2] = ' '
                            i += 3
                            break
                        }
                        if (out[i] != '\n') out[i] = ' '
                        i++
                    }
                }
                out[i] == '/' && i + 1 < n && out[i + 1] == '/' -> {
                    while (i < n && out[i] != '\n') {
                        out[i] = ' '
                        i++
                    }
                }
                out[i] == '/' && i + 1 < n && out[i + 1] == '*' -> {
                    out[i] = ' '
                    out[i + 1] = ' '
                    i += 2
                    while (i < n) {
                        if (out[i] == '*' && i + 1 < n && out[i + 1] == '/') {
                            out[i] = ' '
                            out[i + 1] = ' '
                            i += 2
                            break
                        }
                        if (out[i] != '\n') out[i] = ' '
                        i++
                    }
                }
                out[i] == '"' -> {
                    out[i] = ' '
                    i++
                    while (i < n) {
                        val c = out[i]
                        if (c == '\\' && i + 1 < n) {
                            if (out[i] != '\n') out[i] = ' '
                            if (out[i + 1] != '\n') out[i + 1] = ' '
                            i += 2
                        } else {
                            if (c != '\n') out[i] = ' '
                            i++
                            if (c == '"') break
                        }
                    }
                }
                out[i] == '\'' -> {
                    out[i] = ' '
                    i++
                    while (i < n) {
                        val c = out[i]
                        if (c == '\\' && i + 1 < n) {
                            if (out[i] != '\n') out[i] = ' '
                            if (out[i + 1] != '\n') out[i + 1] = ' '
                            i += 2
                        } else {
                            if (c != '\n') out[i] = ' '
                            i++
                            if (c == '\'') break
                        }
                    }
                }
                else -> i++
            }
        }
        return String(out)
    }

    private fun extractBalancedArgs(source: String, openParenIndex: Int): String? {
        var depth = 1
        var i = openParenIndex + 1
        while (i < source.length && depth > 0) {
            when (source[i]) {
                '(' -> depth++
                ')' -> depth--
            }
            i++
        }
        return if (depth == 0) source.substring(openParenIndex + 1, i - 1) else null
    }

    @Before
    fun setup() {
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        diaryPrefs.edit().clear().commit()
        batteryPrefs.edit().clear().commit()
        notifications.cancelAll()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        robotLicenseProvider = { true }
        RobotWatchdog.background = { it.run() }
        RobotWatchdog.elapsedClock = { 500_000L }
        AppStartup.listenerRebinder = { }
        grantListener(true)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessagingSettings(context).apply {
            setListenerConnected(true)
            operationalEnabled = true
            paused = false
        }
    }

    @After
    fun tearDown() {
        RobotWatchdog.clock = originalClock
        RobotWatchdog.elapsedClock = originalElapsedClock
        RobotWatchdog.background = originalBackground
        AppStartup.listenerRebinder = originalRebinder
        robotLicenseProvider = originalLicense
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        RobotWatchdog.cancel(context)
        BatteryReminder.cancel(context)
        notifications.cancelAll()
        MessagingSettings(context).setListenerConnected(false)
        grantListener(false)
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        diaryPrefs.edit().clear().commit()
        batteryPrefs.edit().clear().commit()
    }

    @Test
    fun `watchdog passes injected clock to every RobotWatchState, RobotAlerts and BatteryReminder`() {
        val raw = File(moduleDir, "src/main/java/com/barberflow/app/messaging/RobotWatchdog.kt")
            .readText()
            .replace("\r\n", "\n")
        val masked = maskCommentsAndStrings(raw)
        val receiverIndex = masked.indexOf("class RobotWatchdogReceiver")
        assertTrue("nao encontrou RobotWatchdogReceiver em RobotWatchdog.kt", receiverIndex > 0)

        val callPattern = Regex("""\b(RobotWatchState|RobotAlerts|BatteryReminder)\s*\(""")
        val watchdogNowPattern = Regex("""\bnow\s*=\s*clock\b""")
        val receiverNowPattern = Regex("""\bnow\s*=\s*RobotWatchdog\.clock\b""")
        val counts = mutableMapOf<String, Int>()
        val violations = mutableListOf<String>()

        for (match in callPattern.findAll(masked)) {
            val start = match.range.first
            var prev = start - 1
            while (prev >= 0 && masked[prev].isWhitespace()) prev--
            if (prev >= 0 && masked[prev] == '.') continue
            val prevWord = masked.substring(0, start).trimEnd().takeLastWhile { it.isLetterOrDigit() || it == '_' }
            if (prevWord == "class" || prevWord == "object" || prevWord == "fun") continue

            val typeName = match.groupValues[1]
            val args = extractBalancedArgs(raw, match.range.last)
            assertTrue("parentese sem fechamento em $typeName", args != null)
            counts[typeName] = (counts[typeName] ?: 0) + 1

            val inReceiver = start >= receiverIndex
            val expectedPattern = if (inReceiver) receiverNowPattern else watchdogNowPattern
            if (!expectedPattern.containsMatchIn(args!!)) {
                val line = raw.substring(0, start).count { it == '\n' } + 1
                val scope = if (inReceiver) "RobotWatchdogReceiver" else "RobotWatchdog"
                violations += "$scope:$line $typeName(${args.trim()})"
            }
        }

        assertEquals(
            "instancias sem now = clock/RobotWatchdog.clock em RobotWatchdog.kt",
            emptyList<String>(),
            violations,
        )
        assertTrue("esperava ao menos 10 chamadas de RobotWatchState", (counts["RobotWatchState"] ?: 0) >= 10)
        assertTrue("esperava ao menos 10 chamadas de RobotAlerts", (counts["RobotAlerts"] ?: 0) >= 10)
        assertTrue("esperava ao menos 1 chamada de BatteryReminder", (counts["BatteryReminder"] ?: 0) >= 1)
    }

    @Test
    fun `watchdog run evaluates blind window expiration and future lastAliveAt using injected clock behind wall time`() {
        val base = System.currentTimeMillis() - 3 * 60 * 60_000L
        val blindFrom = base - 20 * 60_000L
        val blindUntil = base - 10 * 60_000L
        val state = RobotWatchState(context, now = { base })
        state.blindFrom = blindFrom
        state.blindUntil = blindUntil
        state.lastAliveAt = base + FUTURE_GENERATION_TOLERANCE_MS

        // Parede ja passou 3h10m de blindUntil, mas clock esta a 10 min e lastAliveAt no limite exato da tolerancia.
        RobotWatchdog.clock = { base }
        RobotWatchdog.run(context, maxUpdateTimeoutMs = 0L)
        assertEquals(blindFrom, state.blindFrom)
        assertEquals(blindUntil, state.blindUntil)
        assertEquals(base + FUTURE_GENERATION_TOLERANCE_MS, state.lastAliveAt)

        // 1 ms alem da tolerancia em relacao ao clock (mas ainda atras da parede): puxa lastAliveAt para clock.
        state.lastAliveAt = base + FUTURE_GENERATION_TOLERANCE_MS + 1L
        RobotWatchdog.run(context, maxUpdateTimeoutMs = 0L)
        assertEquals(base, state.lastAliveAt)
        assertEquals(blindFrom, state.blindFrom)
        assertEquals(blindUntil, state.blindUntil)

        // Limite exato de 60 min desde blindUntil no clock: janela continua ativa.
        RobotWatchdog.clock = { blindUntil + OperationalEventAge.BLIND_ANSWER_LIMIT_MS }
        RobotWatchdog.run(context, maxUpdateTimeoutMs = 0L)
        assertEquals(blindFrom, state.blindFrom)
        assertEquals(blindUntil, state.blindUntil)

        // 1 ms alem dos 60 min no clock: limpa a janela.
        RobotWatchdog.clock = { blindUntil + OperationalEventAge.BLIND_ANSWER_LIMIT_MS + 1L }
        RobotWatchdog.run(context, maxUpdateTimeoutMs = 0L)
        assertEquals(0L, state.blindFrom)
        assertEquals(0L, state.blindUntil)
    }

    @Test
    fun `watchdog run clears blind window expired on injected clock ahead of wall time even while wall window is still active`() {
        val wall = System.currentTimeMillis()
        val base = wall + 8 * 60_000L
        val blindUntil = base - OperationalEventAge.BLIND_ANSWER_LIMIT_MS - 1L
        val blindFrom = blindUntil - 10 * 60_000L
        val state = RobotWatchState(context, now = { base })
        state.blindFrom = blindFrom
        state.blindUntil = blindUntil
        state.lastAliveAt = blindUntil

        assertTrue(OperationalEventAge.blindWindowActive(blindFrom, blindUntil, wall))
        assertFalse(OperationalEventAge.blindWindowActive(blindFrom, blindUntil, base))

        RobotWatchdog.clock = { base }
        RobotWatchdog.run(context, maxUpdateTimeoutMs = 0L)

        assertEquals(0L, state.blindFrom)
        assertEquals(0L, state.blindUntil)
    }

    @Test
    fun `watchdog receiver and lifecycle methods keep nextTickAt aligned with injected clock and preserve hourly pause`() {
        val base = System.currentTimeMillis() - 3 * 60 * 60_000L
        var elapsedMs = 10_000L
        val queued = mutableListOf<Runnable>()
        val state = RobotWatchState(context, now = { base })
        RobotWatchdog.clock = { base }
        RobotWatchdog.elapsedClock = { elapsedMs }
        RobotWatchdog.background = { task -> queued += task }

        // arm() grava nextTickAt segundo clock.
        RobotWatchdog.arm(context)
        assertEquals(base + RobotWatchdog.INTERVAL_MS, state.nextTickAt)
        assertEquals(elapsedMs + RobotWatchdog.INTERVAL_MS, state.nextTickElapsed)

        // ACTION_TICK no receiver le expectedAt antes de zerar nextTickAt e repassa ao run() sem usar rede.
        val expectedAt = base - 2 * 60_000L
        state.nextTickAt = expectedAt
        RobotWatchdogReceiver().onReceive(context, Intent(RobotWatchdog.ACTION_TICK))
        assertEquals(0L, state.nextTickAt)
        assertEquals(1, queued.size)

        elapsedMs = 10_000L + UpdateBackgroundCheck.SAFE_RECEIVER_BUDGET_MS
        queued.single().run()
        assertEquals(base + RobotWatchdog.INTERVAL_MS, state.nextTickAt)
        assertEquals(elapsedMs + RobotWatchdog.INTERVAL_MS, state.nextTickElapsed)
        assertEquals(2 * 60_000L, diaryPrefs.getLong("tick_late_max_ms", -1L))

        // ensureArmed() preserva o carimbo dentro da janela e rearma quando o carimbo vai alem de MAX_AHEAD_MS.
        RobotWatchdog.clock = { base + 60_000L }
        elapsedMs += 60_000L
        RobotWatchdog.ensureArmed(context)
        assertEquals(base + RobotWatchdog.INTERVAL_MS, state.nextTickAt)

        RobotWatchdog.clock = { base }
        state.nextTickAt = base + 3 * RobotWatchdog.INTERVAL_MS
        RobotWatchdog.ensureArmed(context)
        assertEquals(base + RobotWatchdog.INTERVAL_MS, state.nextTickAt)

        // onClockChanged() preserva pausa horaria ativa em base e reposta PAUSA_HORA em silencio.
        watchPrefs.edit().clear().commit()
        val resumeAt = base + 15 * 60_000L
        seedHourlyPause(base, resumeAt)
        RobotWatchdog.onClockChanged(context)
        assertTrue(safetyPrefs.getBoolean("paused", false))
        assertEquals("PAUSA_HORA", state.activeAlertKind)
        assertEquals(resumeAt, state.activeAlertResumeAt)
        assertEquals(0L, state.lastSoundAt)
        val posted = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, posted.channelId)
        assertEquals(15 * 60_000L, posted.timeoutAfter)

        // onBootOrUpdate() rearma segundo clock sem apagar janela de cegueira existente, e cancel() zera nextTickAt.
        safetyPrefs.edit().putBoolean("paused", false).putBoolean("op_hourly_limit_paused", false).commit()
        notifications.cancelAll()
        val blindFrom = base - 20 * 60_000L
        val blindUntil = base - 10 * 60_000L
        state.blindFrom = blindFrom
        state.blindUntil = blindUntil
        RobotWatchdog.onBootOrUpdate(context)
        assertEquals(base + RobotWatchdog.INTERVAL_MS, state.nextTickAt)
        assertEquals(blindFrom, state.blindFrom)
        assertEquals(blindUntil, state.blindUntil)

        RobotWatchdog.cancel(context)
        assertEquals(0L, state.nextTickAt)
    }
}
