package com.barberflow.app.messaging

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import com.barberflow.app.AppStartup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessagingParserClocks0588Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val notifications: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val safetyPrefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
    private val originalClock = RobotWatchdog.clock
    private val originalBackground = RobotWatchdog.background
    private val originalRebinder = AppStartup.listenerRebinder
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val listener = "${RuntimeEnvironment.getApplication().packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"
    private val starts = mutableListOf<Intent>()

    private fun person(name: String? = null, key: String? = null, uri: String? = null): Person =
        Person.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun message(body: String, at: Long, sender: Person?): Notification.MessagingStyle.Message =
        Notification.MessagingStyle.Message(body, at, sender)

    private fun notification(
        user: Person,
        messages: List<Notification.MessagingStyle.Message>,
        shortcut: String? = "chat-0588",
    ): Notification {
        val style = Notification.MessagingStyle(user).setGroupConversation(false)
        messages.forEach { style.addMessage(it) }
        return Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
            .build()
    }

    private fun parse(value: Notification, profile: Long = 7L): OperationalBatch? =
        OperationalNotificationParser.parse("com.whatsapp.w4b", profile, value)

    @Suppress("DEPRECATION")
    private fun withRawMessageText(value: Notification, index: Int, text: CharSequence): Notification {
        val raw = requireNotNull(value.extras.getParcelableArray(Notification.EXTRA_MESSAGES)).copyOf()
        val updated = Bundle(raw[index] as Bundle).apply {
            putCharSequence("text", text)
        }
        raw[index] = updated
        value.extras.putParcelableArray(Notification.EXTRA_MESSAGES, raw)
        return value
    }

    private fun alert(): Notification? = shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID)

    private fun grantListener(granted: Boolean) {
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            if (granted) listener else "",
        )
    }

    private fun invalidIdentityCandidates(displayName: String): List<Person> = listOf(
        person(name = displayName, key = ""),
        person(name = displayName, key = "   "),
        person(name = displayName, key = "k".repeat(1025)),
        person(name = displayName, uri = ""),
        person(name = displayName, uri = "   "),
        person(name = displayName, uri = "tel:" + "1".repeat(1021)),
        person(name = displayName, uri = "name:" + "a".repeat(1020)),
        person(name = displayName, key = "valid-key", uri = "   "),
        person(name = displayName, key = "valid-key", uri = "tel:" + "1".repeat(1021)),
        person(name = displayName, key = "   ", uri = "tel:+5511999999999"),
        person(name = displayName, key = "k".repeat(1025), uri = "tel:+5511999999999"),
    )

    @Before
    fun setup() {
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        notifications.cancelAll()
        starts.clear()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, intent -> starts += intent }
        robotLicenseProvider = { true }
        RobotWatchdog.background = { it.run() }
        AppStartup.listenerRebinder = { }
        grantListener(true)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessagingSettings(context).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
    }

    @After
    fun tearDown() {
        RobotWatchdog.clock = originalClock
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
    }

    // ---------- 1. OperationalNotificationParser: hasInvalidIdentity ----------

    @Test
    fun `operational parser rejects non homonymous sender with blank or oversized identity`() {
        val selves = listOf(
            person(name = "Barbearia Central", key = "self-key"),
            person(name = "Barbearia Central"),
        )
        for (self in selves) {
            for (candidate in invalidIdentityCandidates("Carlos")) {
                val notif = notification(
                    user = self,
                    messages = listOf(message("Oi", 1_000L, candidate)),
                    shortcut = "chat-0588",
                )
                assertNull(
                    "Remetente nao homonimo com identidade invalida deve rejeitar o lote",
                    parse(notif),
                )
            }
        }
    }

    @Test
    fun `operational parser rejects homonymous sender with blank or oversized identity`() {
        val selves = listOf(
            person(name = "Barbearia Central", key = "self-key"),
            person(name = "Barbearia Central"),
        )
        val validClient = person(name = "Carlos", key = "client-key")
        for (self in selves) {
            for (candidate in invalidIdentityCandidates("Barbearia Central")) {
                val solo = notification(
                    user = self,
                    messages = listOf(message("Oi", 1_000L, candidate)),
                    shortcut = "chat-0588",
                )
                assertNull(
                    "Remetente homonimo com identidade invalida nao pode virar fala propria",
                    parse(solo),
                )

                val mixed = notification(
                    user = self,
                    messages = listOf(
                        message("Resposta suspeita", 1_000L, candidate),
                        message("Quero cortar", 2_000L, validClient),
                    ),
                    shortcut = "chat-0588",
                )
                assertNull(
                    "Lote com homonimo invalido e cliente valido deve ser rejeitado por inteiro",
                    parse(mixed),
                )
            }
        }
    }

    @Test
    fun `operational parser rejects whole batch when invalid identity message is oversized body blank or paired with valid sibling`() {
        val self = person(name = "Barbearia Central", key = "self-key")
        val validClient = person(name = "Carlos", key = "client-key")
        val badCandidates = listOf(
            person(name = "Carlos", key = "   "),
            person(name = "Carlos", key = "k".repeat(1025)),
            person(name = "Carlos", uri = "tel:" + "1".repeat(1021)),
            person(name = "Barbearia Central", key = "k".repeat(1025)),
        )
        for (bad in badCandidates) {
            val earlier = notification(
                user = self,
                messages = listOf(
                    message("Primeira", 1_000L, bad),
                    message("Segunda", 2_000L, validClient),
                ),
            )
            assertNull(parse(earlier))

            val later = notification(
                user = self,
                messages = listOf(
                    message("Primeira", 1_000L, validClient),
                    message("Segunda", 2_000L, bad),
                ),
            )
            assertNull(parse(later))

            val oversizedBody = withRawMessageText(
                notification(
                    user = self,
                    messages = listOf(
                        message("placeholder", 1_000L, bad),
                        message("oi", 2_000L, validClient),
                    ),
                ),
                index = 0,
                text = "x".repeat(5000),
            )
            assertNull(parse(oversizedBody))

            val invisibleBody = notification(
                user = self,
                messages = listOf(
                    message("\u200B", 1_000L, bad),
                    message("oi", 2_000L, validClient),
                ),
            )
            assertNull(parse(invisibleBody))
        }

        // Controle positivo: corpo acima de MAX_BODY (4096) com remetente valido continua sendo pulado sozinho.
        // No API 34 o MessagingStyle.Message trunca o texto em 1024 chars ao montar a notificacao; injetamos
        // 5000 chars direto no Bundle de EXTRA_MESSAGES para exercitar o limite real de 4096 do parser.
        val validOversized = withRawMessageText(
            notification(
                user = self,
                messages = listOf(
                    message("placeholder", 1_000L, validClient),
                    message("oi", 2_000L, validClient),
                ),
            ),
            index = 0,
            text = "x".repeat(5000),
        )
        @Suppress("DEPRECATION")
        val injectedLength = (validOversized.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!![0] as Bundle)
            .getCharSequence("text")?.length
        assertEquals(5000, injectedLength)
        val batch = requireNotNull(parse(validOversized))
        assertEquals(listOf("oi"), batch.events.map { it.body })
        assertEquals(listOf(false), batch.events.map { it.own })
    }

    @Test
    fun `operational parser accepts exact max identity length and genuine anonymous sender`() {
        val selves = listOf(
            person(name = "Barbearia Central", key = "self-key"),
            person(name = "Barbearia Central"),
        )
        val maxKey = person(name = "Carlos", key = "k".repeat(1024))
        val maxTelUri = person(name = "Carlos", uri = "tel:" + "1".repeat(1020))
        val maxNameUri = person(name = "Carlos", uri = "name:" + "a".repeat(1019))
        val anonymous = person(name = "Carlos")

        for (self in selves) {
            val anonBatch = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Oi", 1_000L, anonymous)), shortcut = "chat-0588")),
            )
            assertEquals(OperationalIdentitySource.SHORTCUT, anonBatch.identitySource)
            assertEquals(listOf(false), anonBatch.events.map { it.own })

            val keyWithShortcut = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Oi", 1_000L, maxKey)), shortcut = "chat-0588")),
            )
            assertEquals(OperationalIdentitySource.SHORTCUT, keyWithShortcut.identitySource)

            val keyNoShortcut = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Oi", 1_000L, maxKey)), shortcut = null)),
            )
            assertEquals(OperationalIdentitySource.PERSON_KEY, keyNoShortcut.identitySource)

            val uriWithShortcut = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Oi", 1_000L, maxTelUri)), shortcut = "chat-0588")),
            )
            assertEquals(OperationalIdentitySource.SHORTCUT, uriWithShortcut.identitySource)

            val uriNoShortcut = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Oi", 1_000L, maxTelUri)), shortcut = null)),
            )
            assertEquals(OperationalIdentitySource.PERSON_URI, uriNoShortcut.identitySource)

            val nameUriBatch = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Oi", 1_000L, maxNameUri)), shortcut = "chat-0588")),
            )
            assertEquals(OperationalIdentitySource.SHORTCUT, nameUriBatch.identitySource)
            assertEquals(listOf(false), nameUriBatch.events.map { it.own })

            val nullPersonOwn = requireNotNull(
                parse(notification(user = self, messages = listOf(message("Resposta", 1_000L, null)), shortcut = "chat-0588")),
            )
            assertEquals(listOf(true), nullPersonOwn.events.map { it.own })

            val sameNameOwn = requireNotNull(
                parse(
                    notification(
                        user = self,
                        messages = listOf(message("Resposta", 1_000L, person(name = "Barbearia Central"))),
                        shortcut = "chat-0588",
                    ),
                ),
            )
            assertEquals(listOf(true), sameNameOwn.events.map { it.own })
        }
    }

    // ---------- 2. WhatsAppNotificationService: @Volatile em clock e elapsedClock ----------

    @Test
    fun `service clock and elapsedClock fields are volatile`() {
        val clockField = WhatsAppNotificationService::class.java.getDeclaredField("clock")
        val elapsedClockField = WhatsAppNotificationService::class.java.getDeclaredField("elapsedClock")
        assertTrue("clock precisa ser @Volatile", Modifier.isVolatile(clockField.modifiers))
        assertTrue("elapsedClock precisa ser @Volatile", Modifier.isVolatile(elapsedClockField.modifiers))
    }

    // ---------- 3. RobotWatchdog: MessagingSettings(app, now = clock) ----------

    @Test
    fun `watchdog onClockChanged releases expired hourly pause using injected clock even when wall clock is earlier`() {
        val base = System.currentTimeMillis() + 30 * 60_000L
        val resumeAt = base - 1_000L
        RobotWatchdog.clock = { base }

        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PAUSA_HORA, resumeAt = resumeAt))
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .putLong("op_hour_window", base - 60 * 60_000L - 1_000L)
            .putString("op_alert_signal", "hourly:$resumeAt")
            .commit()

        assertFalse(MessagingSettings(context, now = { base }).alertStillApplies(RobotAlertKind.PAUSA_HORA, resumeAt))
        assertTrue(MessagingSettings(context, now = System::currentTimeMillis).alertStillApplies(RobotAlertKind.PAUSA_HORA, resumeAt))

        RobotWatchdog.onClockChanged(context)

        assertFalse(safetyPrefs.getBoolean("paused", true))
        assertFalse(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        assertNull(RobotWatchState(context).activeAlertKind)
        assertNull(alert())
    }

    @Test
    fun `watchdog run releases expired hourly pause using injected clock even when wall clock is earlier`() {
        val base = System.currentTimeMillis() + 30 * 60_000L
        val resumeAt = base - 1_000L
        RobotWatchdog.clock = { base }
        MessagingSettings(context).setListenerConnected(true)

        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PAUSA_HORA, resumeAt = resumeAt))
        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .putLong("op_hour_window", base - 60 * 60_000L - 1_000L)
            .putString("op_alert_signal", "hourly:$resumeAt")
            .commit()

        RobotWatchdog.run(context)

        assertFalse(safetyPrefs.getBoolean("paused", true))
        assertFalse(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        assertNull(RobotWatchState(context).activeAlertKind)
        assertNull(alert())
    }

    @Test
    fun `watchdog run and onClockChanged keep active hourly pause when injected clock is before resumeAt even if wall clock passed it`() {
        val base = System.currentTimeMillis() - 30 * 60_000L
        val resumeAt = base + 15 * 60_000L
        RobotWatchdog.clock = { base }
        MessagingSettings(context).setListenerConnected(true)

        safetyPrefs.edit()
            .putBoolean("operational", true)
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", resumeAt)
            .putLong("op_hour_window", base - 45 * 60_000L)
            .commit()

        assertTrue(MessagingSettings(context, now = { base }).pausedOnlyForHourlyLimit())
        assertTrue(MessagingSettings(context, now = { base }).alertStillApplies(RobotAlertKind.PAUSA_HORA, resumeAt))
        assertFalse(MessagingSettings(context, now = System::currentTimeMillis).alertStillApplies(RobotAlertKind.PAUSA_HORA, resumeAt))

        // Desde 0.5.89, RobotAlerts(app, now = clock) usa o relogio injetado, entao onClockChanged() reposta PAUSA_HORA
        // em silencio e run() preserva pausa e aviso mesmo com resumeAt atras de System.currentTimeMillis().
        RobotWatchdog.onClockChanged(context)
        assertTrue(safetyPrefs.getBoolean("paused", false))
        assertTrue(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        assertEquals(resumeAt, safetyPrefs.getLong("op_hourly_limit_resume_at", -1L))
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        assertEquals(resumeAt, RobotWatchState(context).activeAlertResumeAt)
        assertEquals(0L, RobotWatchState(context).lastSoundAt)
        val postedByClockChange = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, postedByClockChange.channelId)
        assertEquals(15 * 60_000L, postedByClockChange.timeoutAfter)

        RobotWatchdog.run(context)
        assertTrue(safetyPrefs.getBoolean("paused", false))
        assertTrue(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        assertEquals(resumeAt, safetyPrefs.getLong("op_hourly_limit_resume_at", -1L))
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        assertEquals(resumeAt, RobotWatchState(context).activeAlertResumeAt)
        assertEquals(0L, RobotWatchState(context).lastSoundAt)
        val postedAfterRun = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, postedAfterRun.channelId)
        assertEquals(15 * 60_000L, postedAfterRun.timeoutAfter)
    }

    @Test
    fun `watchdog keeps reconcileStaleMaintenancePause behavior unchanged when injected clock is shifted`() {
        val settings = MessagingSettings(context)

        // 1) before_commit com robo ligado no onBootOrUpdate e relogio adiantado: vira parada de seguranca com alerta FALHAS.
        settings.setListenerConnected(true)
        settings.pauseForMaintenance()
        RobotWatchdog.clock = { System.currentTimeMillis() + 30 * 60_000L }
        RobotWatchdog.onBootOrUpdate(context)
        assertFalse(safetyPrefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.paused)
        assertTrue(settings.stoppedForSafety())
        assertEquals(RobotAlerts.TEXT_FALHAS, requireNotNull(alert()).extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())

        // 2) before_commit com pausa manual no run e relogio atrasado: segue pausado sem parada de seguranca nem alerta.
        notifications.cancelAll()
        watchPrefs.edit().clear().commit()
        settings.operationalEnabled = true
        settings.setListenerConnected(true)
        settings.paused = true
        settings.pauseForMaintenance()
        RobotWatchdog.clock = { System.currentTimeMillis() - 30 * 60_000L }
        RobotWatchdog.run(context)
        assertFalse(safetyPrefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.paused)
        assertFalse(settings.stoppedForSafety())
        assertNull(alert())

        // 3) after_commit no onBootOrUpdate e relogio adiantado: limpa dados locais e nao inicia KeepAlive.
        notifications.cancelAll()
        watchPrefs.edit().clear().commit()
        starts.clear()
        settings.operationalEnabled = true
        settings.pauseForMaintenance()
        safetyPrefs.edit().putString("op_maintenance_phase", "after_commit").commit()
        RobotWatchdog.clock = { System.currentTimeMillis() + 30 * 60_000L }
        RobotWatchdog.onBootOrUpdate(context)
        assertFalse(safetyPrefs.getBoolean("op_maintenance_pause", false))
        assertFalse(settings.operationalEnabled)
        assertTrue(starts.isEmpty())
        assertNull(alert())
    }
}
