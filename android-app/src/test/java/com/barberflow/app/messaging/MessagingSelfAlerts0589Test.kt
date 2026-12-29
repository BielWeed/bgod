package com.barberflow.app.messaging

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.Person as CompatPerson
import com.barberflow.app.AppStartup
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessagingSelfAlerts0589Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val notifications: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val powerManager: PowerManager get() = context.getSystemService(PowerManager::class.java)
    private val safetyPrefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
    private val batteryPrefs get() = context.getSharedPreferences(BatteryReminder.PREFS_FILE, Context.MODE_PRIVATE)
    private val originalClock = RobotWatchdog.clock
    private val originalBackground = RobotWatchdog.background
    private val originalRebinder = AppStartup.listenerRebinder
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val listener = "${RuntimeEnvironment.getApplication().packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"

    private fun person(name: String? = null, key: String? = null, uri: String? = null): Person =
        Person.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun compatPerson(name: String? = null, key: String? = null, uri: String? = null): CompatPerson =
        CompatPerson.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun message(body: String, at: Long, sender: Person?): Notification.MessagingStyle.Message =
        Notification.MessagingStyle.Message(body, at, sender)

    private fun notification(
        user: Person,
        messages: List<Notification.MessagingStyle.Message>,
        shortcut: String? = "chat-0589",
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

    private fun alert(): Notification? = shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID)

    private fun batteryReminder(): Notification? = shadowOf(notifications).getNotification(BatteryReminder.NOTIFICATION_ID)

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

    @Before
    fun setup() {
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        batteryPrefs.edit().clear().commit()
        notifications.cancelAll()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        robotLicenseProvider = { true }
        RobotWatchdog.background = { it.run() }
        AppStartup.listenerRebinder = { }
        grantListener(true)
        shadowOf(powerManager).setIgnoringBatteryOptimizations(context.packageName, false)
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
        shadowOf(powerManager).setIgnoringBatteryOptimizations(context.packageName, false)
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        batteryPrefs.edit().clear().commit()
    }

    // ---------- 1. OperationalNotificationParser: identityUser misto ----------

    @Test
    fun `operational parser recognizes own reply when identityUser has valid key and invalid uri`() {
        val client = person(name = "Carlos", key = "client-key")
        val invalidUris = listOf("", "   ", "tel:" + "1".repeat(1021), "name:Barbearia Central")
        val ownSenders = listOf(
            person(name = "Atendente", key = "self-key"),
            person(name = "Barbearia Central", key = "self-key"),
            person(name = "Atendente", key = "self-key", uri = "tel:+5511888888888"),
        )
        for (badUri in invalidUris) {
            val self = person(name = "Barbearia Central", key = "self-key", uri = badUri)
            for (ownSender in ownSenders) {
                for (shortcut in listOf("chat-0589", null)) {
                    val batch = requireNotNull(
                        parse(
                            notification(
                                user = self,
                                messages = listOf(
                                    message("Oi", 1_000L, client),
                                    message("Pode vir", 2_000L, ownSender),
                                ),
                                shortcut = shortcut,
                            ),
                        ),
                    )
                    assertEquals(listOf(false, true), batch.events.map { it.own })
                    assertEquals("Carlos", batch.displayLabel)
                }
            }

            // Cliente homonimo com key ou uri distinta continua sendo cliente (own = false).
            val homonymKey = requireNotNull(
                parse(
                    notification(
                        user = self,
                        messages = listOf(message("Quero cortar", 1_000L, person(name = "Barbearia Central", key = "other-key"))),
                        shortcut = "chat-0589",
                    ),
                ),
            )
            assertEquals(listOf(false), homonymKey.events.map { it.own })

            val homonymUri = requireNotNull(
                parse(
                    notification(
                        user = self,
                        messages = listOf(message("Quero barba", 1_000L, person(name = "Barbearia Central", uri = "tel:+5511999999999"))),
                        shortcut = "chat-0589",
                    ),
                ),
            )
            assertEquals(listOf(false), homonymUri.events.map { it.own })

            // Mesmo sem nome visivel no identityUser, a key valida segue reconhecendo a fala propria.
            val namelessSelf = person(name = " ", key = "self-key", uri = badUri)
            val namelessBatch = requireNotNull(
                parse(
                    notification(
                        user = namelessSelf,
                        messages = listOf(
                            message("Oi", 1_000L, client),
                            message("Resposta", 2_000L, person(name = "Atendente", key = "self-key")),
                        ),
                        shortcut = null,
                    ),
                ),
            )
            assertEquals(listOf(false, true), namelessBatch.events.map { it.own })
        }
    }

    @Test
    fun `operational parser recognizes own reply when identityUser has valid uri and invalid key`() {
        val selfUri = "tel:+5511888888888"
        val client = person(name = "Carlos", key = "client-key")
        val invalidKeys = listOf("", "   ", "k".repeat(1025))
        val ownSenders = listOf(
            person(name = "Atendente", uri = selfUri),
            person(name = "Barbearia Central", uri = selfUri),
            person(name = "Atendente", key = "self-key", uri = selfUri),
        )
        for (badKey in invalidKeys) {
            val self = person(name = "Barbearia Central", key = badKey, uri = selfUri)
            for (ownSender in ownSenders) {
                for (shortcut in listOf("chat-0589", null)) {
                    val batch = requireNotNull(
                        parse(
                            notification(
                                user = self,
                                messages = listOf(
                                    message("Oi", 1_000L, client),
                                    message("Pode vir", 2_000L, ownSender),
                                ),
                                shortcut = shortcut,
                            ),
                        ),
                    )
                    assertEquals(listOf(false, true), batch.events.map { it.own })
                    assertEquals("Carlos", batch.displayLabel)
                }
            }

            // Cliente homonimo com key ou uri distinta continua sendo cliente (own = false).
            val homonymUri = requireNotNull(
                parse(
                    notification(
                        user = self,
                        messages = listOf(message("Quero cortar", 1_000L, person(name = "Barbearia Central", uri = "tel:+5511999999999"))),
                        shortcut = "chat-0589",
                    ),
                ),
            )
            assertEquals(listOf(false), homonymUri.events.map { it.own })

            val homonymKey = requireNotNull(
                parse(
                    notification(
                        user = self,
                        messages = listOf(message("Quero barba", 1_000L, person(name = "Barbearia Central", key = "other-key"))),
                        shortcut = "chat-0589",
                    ),
                ),
            )
            assertEquals(listOf(false), homonymKey.events.map { it.own })

            // Mesmo sem nome visivel no identityUser, a uri valida segue reconhecendo a fala propria.
            val namelessSelf = person(name = " ", key = badKey, uri = selfUri)
            val namelessBatch = requireNotNull(
                parse(
                    notification(
                        user = namelessSelf,
                        messages = listOf(
                            message("Oi", 1_000L, client),
                            message("Resposta", 2_000L, person(name = "Atendente", uri = selfUri)),
                        ),
                        shortcut = null,
                    ),
                ),
            )
            assertEquals(listOf(false, true), namelessBatch.events.map { it.own })
        }
    }

    @Test
    fun `operational parser keeps conflicting key or uri as peer when identityUser has both valid`() {
        val self = person(name = "Barbearia Central", key = "self-key", uri = "tel:+5511888888888")

        val conflictingKey = requireNotNull(
            parse(
                notification(
                    user = self,
                    messages = listOf(message("Oi", 1_000L, person(name = "Barbearia Central", key = "other-key", uri = "tel:+5511888888888"))),
                ),
            ),
        )
        assertEquals(listOf(false), conflictingKey.events.map { it.own })

        val conflictingUri = requireNotNull(
            parse(
                notification(
                    user = self,
                    messages = listOf(message("Oi", 1_000L, person(name = "Barbearia Central", key = "self-key", uri = "tel:+5511999999999"))),
                ),
            ),
        )
        assertEquals(listOf(false), conflictingUri.events.map { it.own })

        val matched = requireNotNull(
            parse(
                notification(
                    user = self,
                    messages = listOf(
                        message("1", 1_000L, person(name = "Atendente", key = "self-key")),
                        message("2", 2_000L, person(name = "Atendente", uri = "tel:+5511888888888")),
                        message("3", 3_000L, person(name = "Atendente", key = "self-key", uri = "tel:+5511888888888")),
                    ),
                ),
            ),
        )
        assertEquals(listOf(true, true, true), matched.events.map { it.own })
    }

    @Test
    fun `operational parser still rejects mixed invalid message person and keeps personIdentity strict`() {
        val selves = listOf(
            person(name = "Barbearia Central", key = "self-key", uri = "   "),
            person(name = "Barbearia Central", key = "k".repeat(1025), uri = "tel:+5511888888888"),
        )
        val mixedMessageSenders = listOf(
            person(name = "Barbearia Central", key = "self-key", uri = "   "),
            person(name = "Barbearia Central", key = "self-key", uri = "tel:" + "1".repeat(1021)),
            person(name = "Barbearia Central", key = "   ", uri = "tel:+5511888888888"),
            person(name = "Barbearia Central", key = "k".repeat(1025), uri = "tel:+5511888888888"),
            person(name = "Carlos", key = "client-key", uri = "   "),
            person(name = "Carlos", key = "client-key", uri = "tel:" + "1".repeat(1021)),
            person(name = "Carlos", key = "   ", uri = "tel:+5511999999999"),
            person(name = "Carlos", key = "k".repeat(1025), uri = "tel:+5511999999999"),
        )
        val validClient = person(name = "Carlos", key = "client-key")
        for (self in selves) {
            for (badSender in mixedMessageSenders) {
                assertNull(
                    parse(
                        notification(
                            user = self,
                            messages = listOf(
                                message("Suspeita", 1_000L, badSender),
                                message("Oi", 2_000L, validClient),
                            ),
                        ),
                    ),
                )
            }
        }

        // personIdentity continua estrito para chamadores de 1 pessoa (ex.: NotificationParser).
        assertNull(OperationalNotificationParser.personIdentity(compatPerson(name = "A", key = "k", uri = "   ")))
        assertNull(OperationalNotificationParser.personIdentity(compatPerson(name = "A", key = "k", uri = "tel:" + "1".repeat(1021))))
        assertNull(OperationalNotificationParser.personIdentity(compatPerson(name = "A", key = "   ", uri = "tel:+5511888888888")))
        assertNull(OperationalNotificationParser.personIdentity(compatPerson(name = "A", key = "k".repeat(1025), uri = "tel:+5511888888888")))
        assertEquals(
            OperationalIdentitySource.PERSON_KEY to "k",
            OperationalNotificationParser.personIdentity(compatPerson(name = "A", key = "k")),
        )
        assertEquals(
            OperationalIdentitySource.PERSON_URI to "tel:+5511888888888",
            OperationalNotificationParser.personIdentity(compatPerson(name = "A", uri = "tel:+5511888888888")),
        )
    }

    // ---------- 2. OperationalNotificationParser: isTypedForbiddenSign UTF-16 ----------

    @Test
    fun `operational parser handles supplementary code points and lone surrogates after forbidden sign`() {
        val self = person(name = "Barbearia Central", key = "self-key")
        val client = person(name = "Carlos", key = "client-key")

        // U+1D400 (letra suplementar), U+1D7CE (digito suplementar), U+10400 (letra suplementar com minuscula),
        // BMP e surrogate isolado seguido de letra valida.
        val typed = listOf(
            "\uD83D\uDEAB \uD835\uDC00",
            "\uD83D\uDEAB \uD835\uDFCE",
            "\uD83D\uDEAB \uD801\uDC00",
            "\uD83D\uDEAB \uD835\uDC00\u200B",
            "\uD83D\uDEAB\uFE0F \uD835\uDFCE",
            "\uD83D\uDEAB \uD835a",
            "\uD83D\uDEAB \uD835\uD835\uDC00",
            "\uD83D\uDEAB hoje",
            "\uD83D\uDEAB 1",
        )
        typed.forEachIndexed { idx, text ->
            val batch = requireNotNull(parse(notification(self, listOf(message(text, 1_000L + idx, client)))))
            val event = batch.events.single()
            assertFalse("Esperava media=false para '$text'", event.media)
            assertFalse("Esperava mediaFromBodyOnly=false para '$text'", event.mediaFromBodyOnly)
            assertEquals(text, event.body)
        }

        // Emojis nao-letra, surrogates isolados sem letra e frase de apagar mensagem continuam sendo nao-texto.
        val nonText = listOf(
            "\uD83D\uDEAB",
            "\uD83D\uDEAB ",
            "\uD83D\uDEAB \uD83D\uDC4D",
            "\uD83D\uDEAB \uD83C\uDF89",
            "\uD83D\uDEAB \uD83D\uDD25",
            "\uD83D\uDEAB \uD835",
            "\uD83D\uDEAB \uDC00",
            "\uD83D\uDEAB \uDC00\uD835",
            "\uD83D\uDEAB \uD835\u200B",
            "\uD83D\uDEAB \uD835!",
            "\uD83D\uDEAB \uD835\uDC00 mensagem apagada",
        )
        nonText.forEachIndexed { idx, text ->
            val batch = requireNotNull(parse(notification(self, listOf(message(text, 2_000L + idx, client)))))
            val event = batch.events.single()
            assertTrue("Esperava media=true para '$text'", event.media)
            assertTrue("Esperava mediaFromBodyOnly=true para '$text'", event.mediaFromBodyOnly)
            assertEquals(text, event.body)
        }

        // Mensagem propria mantem o comportamento atual (nao aplica isTypedForbiddenSign).
        val ownBatch = requireNotNull(
            parse(notification(self, listOf(message("\uD83D\uDEAB \uD835\uDC00", 3_000L, self)))),
        )
        val ownEvent = ownBatch.events.single()
        assertTrue(ownEvent.own)
        assertTrue(ownEvent.media)
        assertTrue(ownEvent.mediaFromBodyOnly)
    }

    // ---------- 3. RobotWatchdog: RobotAlerts(app, now = clock) e BatteryReminder(app, now = clock) ----------

    @Test
    fun `watchdog reposts PAUSA_HORA using injected clock even when clock is behind wall time`() {
        val base = System.currentTimeMillis() - 30 * 60_000L
        val resumeAt = base + 15 * 60_000L
        RobotWatchdog.clock = { base }
        MessagingSettings(context).setListenerConnected(true)
        seedHourlyPause(base, resumeAt)

        // run() reposta PAUSA_HORA usando RobotWatchdog.clock mesmo com resumeAt no passado do relogio de parede.
        RobotWatchdog.run(context)
        assertTrue(safetyPrefs.getBoolean("paused", false))
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        assertEquals(resumeAt, RobotWatchState(context).activeAlertResumeAt)
        assertEquals(0L, RobotWatchState(context).lastSoundAt)
        val postedByRun = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, postedByRun.channelId)
        assertEquals(15 * 60_000L, postedByRun.timeoutAfter)

        // onClockChanged() tambem reposta quando o aviso sumiu da bandeja.
        notifications.cancelAll()
        RobotAlerts(context, now = { base }).forgetAfterReboot()
        assertNull(alert())
        RobotWatchdog.onClockChanged(context)
        assertTrue(safetyPrefs.getBoolean("paused", false))
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        assertEquals(resumeAt, RobotWatchState(context).activeAlertResumeAt)
        assertEquals(0L, RobotWatchState(context).lastSoundAt)
        val postedByClockChange = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, postedByClockChange.channelId)
        assertEquals(15 * 60_000L, postedByClockChange.timeoutAfter)

        // onClockChanged() substitui PAUSA_HORA ativo quando o resumeAt gravado mudou.
        val updatedResumeAt = base + 20 * 60_000L
        seedHourlyPause(base, updatedResumeAt)
        RobotWatchdog.onClockChanged(context)
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        assertEquals(updatedResumeAt, RobotWatchState(context).activeAlertResumeAt)
        assertEquals(20 * 60_000L, requireNotNull(alert()).timeoutAfter)

        // Limite exato: quando clock alcanca updatedResumeAt, libera a pausa e limpa o aviso.
        RobotWatchdog.clock = { updatedResumeAt }
        RobotWatchdog.run(context)
        assertFalse(safetyPrefs.getBoolean("paused", true))
        assertNull(RobotWatchState(context).activeAlertKind)
        assertNull(alert())
    }

    @Test
    fun `watchdog propagates clock to RobotAlerts sound guard and BatteryReminder cooldown`() {
        val base = System.currentTimeMillis() - 48 * 60 * 60_000L

        // Guarda de som de 30 min em RobotAlerts(app, now = clock): parede ja passou 48h, mas clock so avancou 10 min.
        grantListener(false)
        RobotWatchState(context).lastSoundAt = base
        RobotWatchdog.clock = { base + 10 * 60_000L }
        RobotWatchdog.run(context)
        val mutedAlert = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, mutedAlert.channelId)
        assertEquals(RobotAlerts.TEXT_PERMISSAO, mutedAlert.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals(base, RobotWatchState(context).lastSoundAt)

        // Exatamente 30 min no clock injetado: volta a tocar no canal de parada e atualiza lastSoundAt com o clock.
        notifications.cancelAll()
        RobotAlerts(context, now = { base + RobotAlerts.SOUND_GUARD_MS }).forgetAfterReboot()
        val unmutedAt = base + RobotAlerts.SOUND_GUARD_MS
        RobotWatchdog.clock = { unmutedAt }
        RobotWatchdog.run(context)
        val ringingAlert = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PARADO, ringingAlert.channelId)
        assertEquals(unmutedAt, RobotWatchState(context).lastSoundAt)

        // Cooldown de 24h em BatteryReminder(app, now = clock): parede ja passou 48h, mas clock nao completou 24h.
        grantListener(true)
        MessagingSettings(context).setListenerConnected(true)
        batteryPrefs.edit().putLong("last_reminded_at", base).commit()
        RobotWatchdog.clock = { base + BatteryReminder.INTERVAL_MS - 1L }
        RobotWatchdog.run(context)
        assertNull(batteryReminder())

        val remindAt = base + BatteryReminder.INTERVAL_MS
        RobotWatchdog.clock = { remindAt }
        RobotWatchdog.run(context)
        assertNotNull(batteryReminder())
        assertEquals(remindAt, batteryPrefs.getLong("last_reminded_at", -1L))
    }
}
