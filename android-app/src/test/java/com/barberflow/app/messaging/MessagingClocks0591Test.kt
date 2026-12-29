package com.barberflow.app.messaging

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.AppStartup
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPlan
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.data.AppDatabase
import com.barberflow.licensing.DeviceCode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Regressao deterministica da onda 0.5.91: propagacao do relogio injetado em RobotAlerts,
 * setPausedByOwner, TrialReminder, PaidReminder, WhatsAppNotificationService, readRobotStatus
 * e StoppedWithoutWarning.onAppCreate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessagingClocks0591Test {
    @get:Rule val temporary = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val safetyPrefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")
    private val minute = 60_000L

    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val originalWatchdogClock = RobotWatchdog.clock
    private val originalWatchdogBackground = RobotWatchdog.background
    private val originalLicense = robotLicenseProvider
    private val originalRebinder = AppStartup.listenerRebinder
    private val originalBootCount = StoppedWithoutWarning.bootCountProvider

    private var boot = 901
    private var watchdogNow = 0L

    @Before fun setUp() {
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        context.getSharedPreferences(TrialReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PaidReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { false }
        KeepAlive.starter = { _, _ -> }
        RobotWatchdog.background = { it.run() }
        watchdogNow = System.currentTimeMillis()
        RobotWatchdog.clock = { watchdogNow }
        robotLicenseProvider = { true }
        AppStartup.listenerRebinder = { }
        boot = 901
        StoppedWithoutWarning.bootCountProvider = { boot }
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
        )
        manager.cancelAll()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessagingSettings(context).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
    }

    @After fun tearDown() {
        ActivationRuntime.resetForTest()
        MessagingSettings(context).setListenerConnected(false)
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        RobotWatchdog.clock = originalWatchdogClock
        RobotWatchdog.background = originalWatchdogBackground
        robotLicenseProvider = originalLicense
        AppStartup.listenerRebinder = originalRebinder
        StoppedWithoutWarning.bootCountProvider = originalBootCount
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        manager.cancelAll()
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        context.getSharedPreferences(TrialReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PaidReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun posted(id: Int = RobotAlerts.NOTIFICATION_ID): Notification? = shadowOf(manager).getNotification(id)
    private fun Notification.bigText() = extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()

    private fun sbn(id: Int, body: String, at: Long): StatusBarNotification {
        val self = Person.Builder().setName("Loja").setKey("self").build()
        val peer = Person.Builder().setName("Cliente $id").setKey("peer-$id").build()
        val style = Notification.MessagingStyle(self)
            .setGroupConversation(false)
            .addMessage(Notification.MessagingStyle.Message(body, at, peer))
        val value = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId("chat-$id")
            .setStyle(style)
            .build()
        return StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            id,
            null,
            0,
            0,
            0,
            value,
            Process.myUserHandle(),
            at,
        )
    }

    private fun setupLicensedRuntime() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault-${UUID.randomUUID()}"))
        val token = keys.issuer().issue(deviceId)
        ActivationRuntime.setForTest(
            ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
        )
        val info = PackageInfo().apply {
            packageName = WHATSAPP_BUSINESS_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = WHATSAPP_BUSINESS_PACKAGE }
        }
        shadowOf(context.packageManager).installPackage(info)
    }

    @Test fun `RobotAlerts uses injected now for sound guard and hourly pause timeout`() {
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute // 31 min apos lastSound; relogio real ve apenas 5 min
        watchPrefs.edit().putLong("alert_last_sound_at", lastSound).commit()

        val loudAlerts = RobotAlerts(context, now = { fakeNow }, zone = { saoPaulo })
        assertTrue(loudAlerts.raise(RobotAlertKind.FALHAS))
        val notice = requireNotNull(posted())
        assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
        assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        loudAlerts.clear()

        val resumeAt = wallNow + 30 * minute
        val expiredAlerts = RobotAlerts(context, now = { wallNow + 35 * minute }, zone = { saoPaulo })
        assertFalse("pausa ja vencida em fakeNow nao pode ser postada", expiredAlerts.raise(RobotAlertKind.PAUSA_HORA, resumeAt))

        val activeAlerts = RobotAlerts(context, now = { wallNow + 10 * minute }, zone = { saoPaulo })
        assertTrue(activeAlerts.raise(RobotAlertKind.PAUSA_HORA, resumeAt))
        assertEquals(20 * minute, requireNotNull(posted()).timeoutAfter)
    }

    @Test fun `setPausedByOwner accepts optional now and clears strikes and active alert`() {
        val wallNow = System.currentTimeMillis()
        val fakeNow = wallNow + 35 * minute
        val settings = MessagingSettings(context, now = { fakeNow })
        watchPrefs.edit()
            .putLong("listener_last_alive_at", wallNow - 2 * 60 * minute)
            .putInt("watchdog_disconnected_strikes", 3)
            .commit()
        settings.paused = true
        assertTrue(RobotAlerts(context, now = { fakeNow }, zone = { saoPaulo }).raise(RobotAlertKind.FALHAS))
        assertNotNull(posted())

        settings.setPausedByOwner(context, false, now = { fakeNow })
        assertFalse(settings.paused)
        assertEquals(0, watchPrefs.getInt("watchdog_disconnected_strikes", -1))
        assertEquals(fakeNow, watchPrefs.getLong("listener_last_alive_at", 0L))
        assertNull(posted())
        assertNull(watchPrefs.getString("alert_active_kind", null))

        watchPrefs.edit().putInt("watchdog_disconnected_strikes", 2).commit()
        assertTrue(RobotAlerts(context, now = { fakeNow + 31 * minute }, zone = { saoPaulo }).raise(RobotAlertKind.FALHAS))
        assertNotNull(posted())

        // Chamada com parametro default continua compativel e limpa o estado.
        settings.setPausedByOwner(context, true)
        assertTrue(settings.paused)
        assertEquals(0, watchPrefs.getInt("watchdog_disconnected_strikes", -1))
        assertNull(posted())
    }

    @Test fun `TrialReminder and PaidReminder deliver notices with injected now without touching 7101`() {
        val trialEndsAt = Instant.parse("2026-12-27T02:59:59Z")
        val trialView = ActivationView(
            initialized = true,
            deviceCode = "ABCD-EFGH",
            activated = true,
            problem = null,
            plan = ActivationPlan.TRIAL,
            trialExpiresAt = trialEndsAt,
            trialLicenseId = UUID.fromString("11111111-1111-4111-8111-111111111111"),
        )
        assertTrue(TrialReminder(context, zone = { saoPaulo }).notifyIfDue(trialView, trialEndsAt.minus(Duration.ofHours(30))))
        assertNotNull(posted(TrialReminder.NOTIFICATION_ID))
        assertNull(posted(RobotAlerts.NOTIFICATION_ID))
        assertNotNull(manager.getNotificationChannel(RobotAlerts.CHANNEL_PARADO))

        val paidEndsAt = Instant.parse("2026-04-19T02:59:59Z")
        val paidView = ActivationView(
            initialized = true,
            deviceCode = "ABCD-EFGH",
            activated = true,
            problem = null,
            plan = ActivationPlan.PAID,
            expiresAt = paidEndsAt,
            licenseId = UUID.fromString("33333333-3333-4333-8333-333333333333"),
        )
        assertTrue(PaidReminder(context, zone = { saoPaulo }).notifyIfDue(paidView, Instant.parse("2026-04-14T15:00:00Z")))
        assertNotNull(posted(PaidReminder.NOTIFICATION_ID))
        assertNull(posted(RobotAlerts.NOTIFICATION_ID))
    }

    @Test fun `service lazy settings tracks clock changes after initialization`() {
        val wallNow = System.currentTimeMillis()
        val initialClock = wallNow - 2 * 60 * minute
        val resumeAt = wallNow + 30 * minute
        val shiftedClock = wallNow + 35 * minute
        watchdogNow = shiftedClock

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { initialClock }
            service.activeNotificationsProvider = { emptyArray() }
            service.rebindRequester = { }

            service.onListenerConnected()
            service.onListenerDisconnected()
            assertEquals(initialClock, safetyPrefs.getLong("diagnostic_at", 0L))

            safetyPrefs.edit()
                .putBoolean("operational", true)
                .putBoolean("paused", true)
                .putBoolean("op_hourly_limit_paused", true)
                .putLong("op_hourly_limit_resume_at", resumeAt)
                .putString("op_alert_signal", "hourly:$resumeAt")
                .commit()
            watchPrefs.edit()
                .putString("alert_active_kind", RobotAlertKind.PAUSA_HORA.name)
                .putLong("alert_active_resume_at", resumeAt)
                .commit()

            // Troca o clock depois de `lazy settings` ja ter sido instanciado.
            service.clock = { shiftedClock }
            service.onListenerConnected()

            assertFalse("pausa horaria deve vencer pelo clock() atualizado", safetyPrefs.getBoolean("paused", true))
            assertFalse("soltar a pausa apaga a marca do limite por hora", safetyPrefs.contains("op_hourly_limit_paused"))
            assertEquals(MessagingSettings.HOURLY_LIMIT_RECOVERED_DIAGNOSTIC, safetyPrefs.getString("diagnostic", null))
            assertEquals(shiftedClock, safetyPrefs.getLong("diagnostic_at", 0L))
            assertNull(safetyPrefs.getString("op_alert_signal", null))
            assertNull(watchPrefs.getString("alert_active_kind", null))
            assertEquals(shiftedClock, watchPrefs.getLong("listener_last_alive_at", 0L))
        } finally {
            controller.destroy()
        }
    }

    @Test fun `service deliverPendingAlert uses clock for sound guard`() {
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_safety_stopped", true)
            .putBoolean("op_failure_paused", true)
            .putInt("op_failures", 3)
            .putString("op_alert_signal", "failures")
            .commit()
        watchPrefs.edit().putLong("alert_last_sound_at", lastSound).commit()

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { fakeNow }
            service.onNotificationPosted(null)

            val notice = requireNotNull(posted())
            assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
            assertEquals(RobotAlerts.TEXT_FALHAS, notice.bigText())
            assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000) fun `service fatal error raises alert using clock for sound guard`() {
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute
        watchdogNow = fakeNow
        watchPrefs.edit().putLong("alert_last_sound_at", lastSound).commit()

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { fakeNow }
            service.profileSerialProvider = { 7L }
            service.operationalAttemptHandler = { throw IllegalStateException("falha simulada") }
            service.activeNotificationsProvider = { arrayOf(sbn(1, "oi", fakeNow)) }
            service.onListenerConnected()

            val deadline = System.currentTimeMillis() + 10_000L
            while (true) {
                val currentNotice = posted()
                val updated = currentNotice != null &&
                    (currentNotice.channelId != RobotAlerts.CHANNEL_PARADO ||
                        watchPrefs.getLong("alert_last_sound_at", 0L) != lastSound)
                if (updated) break
                check(System.currentTimeMillis() < deadline) { "o erro fatal nao atualizou o aviso" }
                Thread.sleep(10)
            }

            val notice = requireNotNull(posted())
            assertTrue(safetyPrefs.getBoolean("paused", false))
            assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
            assertEquals(RobotAlerts.TEXT_FALHAS, notice.bigText())
            assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        } finally {
            controller.destroy()
        }
    }

    @Test fun `service onListenerDisconnected raises permission alert using clock for sound guard`() {
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute
        watchPrefs.edit().putLong("alert_last_sound_at", lastSound).commit()

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { fakeNow }
            service.listenerAccessReader = { false }
            service.onListenerDisconnected()

            val notice = requireNotNull(posted())
            assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
            assertEquals(RobotAlerts.TEXT_PERMISSAO, notice.bigText())
            assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        } finally {
            controller.destroy()
        }
    }

    @Test fun `service robotIsBack clears strikes and drains alert using clock`() {
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute
        watchdogNow = fakeNow
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_safety_stopped", true)
            .putBoolean("op_failure_paused", true)
            .putInt("op_failures", 3)
            .putString("op_alert_signal", "failures")
            .commit()
        watchPrefs.edit()
            .putInt("watchdog_disconnected_strikes", 4)
            .putLong("alert_last_sound_at", lastSound)
            .commit()

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { fakeNow }
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            assertEquals(0, watchPrefs.getInt("watchdog_disconnected_strikes", -1))
            val notice = requireNotNull(posted())
            assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
            assertEquals(RobotAlerts.TEXT_FALHAS, notice.bigText())
            assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        } finally {
            controller.destroy()
        }
    }

    @Test fun `service queue unavailable raises failure alert using clock for sound guard`() {
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute
        watchPrefs.edit().putLong("alert_last_sound_at", lastSound).commit()

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { fakeNow }
            service.profileSerialProvider = { 7L }
            service.closeOperationalDispatcherForTest()
            service.onNotificationPosted(sbn(2, "oi", fakeNow))

            val notice = requireNotNull(posted())
            assertTrue(safetyPrefs.getBoolean("paused", false))
            assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
            assertEquals(RobotAlerts.TEXT_FALHAS, notice.bigText())
            assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        } finally {
            controller.destroy()
        }
    }

    @Test fun `readRobotStatus propagates now to MessagingSettings to release expired hourly pause`() = runBlocking {
        setupLicensedRuntime()
        val wallNow = System.currentTimeMillis()
        val resumeAt = wallNow + 30 * minute
        val fakeNow = wallNow + 35 * minute
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .commit()
        MessagingSettings(context).setListenerConnected(true)

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val status = readRobotStatus(context, db, now = fakeNow)
            assertFalse(status.paused)
            assertEquals(MessagingSettings.HOURLY_LIMIT_RECOVERED_DIAGNOSTIC, safetyPrefs.getString("diagnostic", null))
            assertEquals(fakeNow, safetyPrefs.getLong("diagnostic_at", 0L))
        } finally {
            db.close()
        }
    }

    @Test fun `readRobotStatus propagates now to RobotAlerts when draining failure signal`() = runBlocking {
        setupLicensedRuntime()
        val wallNow = System.currentTimeMillis()
        val lastSound = wallNow - 5 * minute
        val fakeNow = wallNow + 26 * minute
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_safety_stopped", true)
            .putBoolean("op_failure_paused", true)
            .putInt("op_failures", 3)
            .putString("op_alert_signal", "failures")
            .commit()
        watchPrefs.edit().putLong("alert_last_sound_at", lastSound).commit()

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val status = readRobotStatus(context, db, now = fakeNow)
            assertTrue(status.paused)
            val notice = requireNotNull(posted())
            assertEquals(RobotAlerts.CHANNEL_PARADO, notice.channelId)
            assertEquals(RobotAlerts.TEXT_FALHAS, notice.bigText())
            assertEquals(fakeNow, watchPrefs.getLong("alert_last_sound_at", 0L))
        } finally {
            db.close()
        }
    }

    @Test fun `StoppedWithoutWarning onAppCreate records supplied now and forgets alert on reboot`() {
        val fakeNow = 1_750_000_000_000L
        val version = 9001
        StoppedWithoutWarning.onAppCreate(context, version, fakeNow)
        assertEquals(0, StoppedWithoutWarning.read(context).total)

        RobotWatchState(context, now = { fakeNow }).lastKnownConnected = true
        StoppedWithoutWarning.onAppCreate(context, version, fakeNow + 5_000L)
        val counts = StoppedWithoutWarning.read(context)
        assertEquals(1, counts.total)
        assertEquals(fakeNow + 5_000L, counts.lastAt)
        assertFalse(watchPrefs.getBoolean("listener_last_known_connected", true))

        boot = 902
        watchPrefs.edit()
            .putBoolean("listener_last_known_connected", true)
            .putString("alert_active_kind", RobotAlertKind.FALHAS.name)
            .putLong("alert_active_resume_at", fakeNow + 10_000L)
            .commit()
        StoppedWithoutWarning.onAppCreate(context, version, fakeNow + 15_000L)
        assertEquals(1, StoppedWithoutWarning.read(context).total)
        assertNull(watchPrefs.getString("alert_active_kind", null))
        assertEquals(0L, watchPrefs.getLong("alert_active_resume_at", -1L))
        assertEquals(902, watchPrefs.getInt("last_boot_alert_cleared", -1))
    }
}
