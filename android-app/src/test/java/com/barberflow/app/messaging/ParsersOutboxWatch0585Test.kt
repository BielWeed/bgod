package com.barberflow.app.messaging

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.Person
import android.content.Context
import android.provider.Settings
import androidx.room.Room
import androidx.room.RoomDatabase
import com.barberflow.app.AppStartup
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.CancellationException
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ParsersOutboxWatch0585Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val originalEnabled = KeepAlive.enabled
    private val originalStarter = KeepAlive.starter
    private val originalLicense = robotLicenseProvider
    private val originalRebinder = AppStartup.listenerRebinder
    private val originalBackground = RobotWatchdog.background
    private val listener = "${RuntimeEnvironment.getApplication().packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"

    private fun person(name: String, key: String? = null, uri: String? = null): Person =
        Person.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun messagingNotification(
        user: Person,
        messages: List<Notification.MessagingStyle.Message>,
        shortcut: String? = "chat-1",
    ): Notification {
        val style = Notification.MessagingStyle(user).setGroupConversation(false)
        messages.forEach { style.addMessage(it) }
        return Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
            .build()
    }

    private fun grantListener(granted: Boolean) {
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            if (granted) listener else "",
        )
    }

    private fun alarms() = shadowOf(alarmManager).scheduledAlarms

    @Before
    fun setup() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        robotLicenseProvider = { true }
        AppStartup.listenerRebinder = { }
        RobotWatchdog.background = { it.run() }
        grantListener(true)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        KeepAlive.enabled = originalEnabled
        KeepAlive.starter = originalStarter
        robotLicenseProvider = originalLicense
        AppStartup.listenerRebinder = originalRebinder
        RobotWatchdog.background = originalBackground
        grantListener(false)
        RobotWatchdog.cancel(context)
        ActivationRuntime.resetForTest()
    }

    // ---------- #3 NotificationParser.isOwnPerson & OperationalNotificationParser label ----------

    @Test
    fun `notification parser distinguishes homonymous client by key and uri before name fallback`() {
        val self = person(name = "Barbearia Central", key = "self-key", uri = "tel:+5511888888888")
        val homonymByKey = person(name = "Barbearia Central", key = "client-key")
        val homonymByUri = person(name = "Barbearia Central", uri = "tel:+5511999999999")
        val ownRenamedByKey = person(name = "Outro Nome", key = "self-key")
        val ownRenamedByUri = person(name = "Outro Nome", uri = "tel:+5511888888888")

        val keyNotif = messagingNotification(
            user = self,
            messages = listOf(Notification.MessagingStyle.Message("Quero cortar", 1_000L, homonymByKey)),
        )
        val parsedKey = NotificationParser.parse("com.whatsapp.w4b", "k1", keyNotif, 2_000L)
        assertNotNull("Cliente homônimo com key distinta não pode ser descartado como próprio", parsedKey)
        assertTrue(NotificationParser.observation(keyNotif, parsedKey).contains("próprio: não"))

        val uriNotif = messagingNotification(
            user = self,
            messages = listOf(Notification.MessagingStyle.Message("Quero barba", 1_100L, homonymByUri)),
        )
        val parsedUri = NotificationParser.parse("com.whatsapp.w4b", "k2", uriNotif, 2_000L)
        assertNotNull("Cliente homônimo com uri distinta não pode ser descartado como próprio", parsedUri)
        assertTrue(NotificationParser.observation(uriNotif, parsedUri).contains("próprio: não"))

        val ownKeyNotif = messagingNotification(
            user = self,
            messages = listOf(Notification.MessagingStyle.Message("Pode vir", 1_200L, ownRenamedByKey)),
        )
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k3", ownKeyNotif, 2_000L))
        assertTrue(NotificationParser.observation(ownKeyNotif, null).contains("próprio: sim"))

        val ownUriNotif = messagingNotification(
            user = self,
            messages = listOf(Notification.MessagingStyle.Message("Combinado", 1_300L, ownRenamedByUri)),
        )
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k4", ownUriNotif, 2_000L))
        assertTrue(NotificationParser.observation(ownUriNotif, null).contains("próprio: sim"))

        val multiPeerWithHomonym = messagingNotification(
            user = self,
            messages = listOf(
                Notification.MessagingStyle.Message("Oi", 1_000L, homonymByKey),
                Notification.MessagingStyle.Message("Opa", 1_100L, person("Outro Cliente", key = "other-key")),
            ),
        )
        assertNull(
            "Lote com cliente homônimo e outro peer deve ser recusado",
            NotificationParser.parse("com.whatsapp.w4b", "k5", multiPeerWithHomonym, 2_000L),
        )
    }

    @Test
    fun `notification parser ignores name uri and rejects invalid EXTRA_MESSAGING_PERSON type`() {
        val self = person(name = "Barbearia Central", uri = "name:Barbearia Central")
        val client = person(name = "Carlos", uri = "tel:+5511777777777")
        val notif = messagingNotification(
            user = self,
            messages = listOf(Notification.MessagingStyle.Message("Oi", 1_000L, client)),
        )
        assertNotNull(NotificationParser.parse("com.whatsapp.w4b", "k-name-uri", notif, 2_000L))

        notif.extras.putString(Notification.EXTRA_MESSAGING_PERSON, "invalido")
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k-invalid-person", notif, 2_000L))
    }

    @Test
    fun `operational notification parser preserves visible displayLabel when later message has invisible name`() {
        val self = person(name = "Barbearia", key = "self")
        val notif = messagingNotification(
            user = self,
            messages = listOf(
                Notification.MessagingStyle.Message("Oi", 1_000L, person("Rafael Silva", key = "peer-1")),
                Notification.MessagingStyle.Message("Tudo bem?", 2_000L, person("\u200B\u2060", key = "peer-1")),
            ),
        )
        val batch = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, notif))
        assertEquals("Rafael Silva", batch.displayLabel)

        val reversed = messagingNotification(
            user = self,
            messages = listOf(
                Notification.MessagingStyle.Message("Oi", 1_000L, person("\u200B", key = "peer-2")),
                Notification.MessagingStyle.Message("Sou o Marcos", 2_000L, person("Marcos", key = "peer-2")),
            ),
        )
        val batchReversed = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, reversed))
        assertEquals("Marcos", batchReversed.displayLabel)
    }

    @Test
    fun `operational notification parser normalizes self and sender names with NFC and invisibles via contactDisplayName`() {
        val selfNfd = person(name = "Joa\u0303o Barbeiro", key = null)
        val selfNfc = person(name = "\u200BJoão\u00A0Barbeiro\u202E", key = null)
        val client = person(name = "Pedro\u00A0Alves", key = null)
        val notif = messagingNotification(
            user = selfNfd,
            messages = listOf(
                Notification.MessagingStyle.Message("Bom dia", 1_000L, client),
                Notification.MessagingStyle.Message("Bom dia, Pedro!", 2_000L, selfNfc),
            ),
            shortcut = "chat-nfc",
        )
        val batch = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, notif))
        assertEquals(listOf(false, true), batch.events.map { it.own })
    }

    // ---------- #2 addSuppressedToSameClassRoot & unclaimStarted ----------

    @Test
    fun `addSuppressedToSameClassRoot attaches to same class root, stops at different class, and handles cycles`() {
        val root = CancellationException("root")
        val clone1 = CancellationException("clone-1").apply { initCause(root) }
        val clone2 = CancellationException("clone-2").apply { initCause(clone1) }
        val secondary = IllegalStateException("secondary")
        addSuppressedToSameClassRoot(clone2, secondary)
        assertTrue(root.suppressed.contains(secondary))
        assertTrue(clone1.suppressed.isEmpty())
        assertTrue(clone2.suppressed.isEmpty())

        // Não atravessa classe diferente.
        val foreign = IllegalStateException("foreign")
        val wrapped = CancellationException("wrapped").apply { initCause(foreign) }
        val otherErr = RuntimeException("other")
        addSuppressedToSameClassRoot(wrapped, otherErr)
        assertTrue(wrapped.suppressed.contains(otherErr))
        assertTrue(foreign.suppressed.isEmpty())

        // Auto-supressão e ciclos não travam nem lançam.
        val cycleA = CancellationException("a")
        val cycleB = CancellationException("b")
        cycleA.initCause(cycleB)
        cycleB.initCause(cycleA)
        addSuppressedToSameClassRoot(cycleA, cycleA)
        addSuppressedToSameClassRoot(cycleA, cycleB)
        val outside = IllegalArgumentException("outside")
        addSuppressedToSameClassRoot(cycleA, outside)
        assertTrue(cycleB.suppressed.contains(outside))
    }

    @Test
    fun `outbox dispatcher unclaimStarted blocks second unclaimOutbox when first pre-send unclaim fails`() = runBlocking {
        val unclaimCalls = AtomicInteger(0)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback(
                RoomDatabase.QueryCallback { sql, _ ->
                    if (sql.contains("UPDATE outbox SET state='PENDING'", ignoreCase = true)) {
                        val call = unclaimCalls.incrementAndGet()
                        if (call == 1) throw IllegalStateException("unclaim-boom")
                    }
                },
                Executor { it.run() },
            )
            .build()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            db.dao().enqueue(OutboxEntity("o-guard", "wa:c1", "Oi", "reply:o-guard"))
            var thrown: Exception? = null
            try {
                OutboxDispatcher(
                    db = db,
                    adapter = object : MessagingAdapter {
                        override suspend fun send(conversationId: String, body: String): SendResult = SendResult.Sent
                    },
                    pauseGate = { false },
                    deferGate = { db.dao().outboxMessage("o-guard")?.state == "UNCERTAIN" },
                ).dispatch("o-guard")
            } catch (e: Exception) {
                thrown = e
            }
            assertNotNull(thrown)
            assertEquals("unclaim-boom", thrown!!.message)
            assertEquals("unclaimStarted deve impedir segundo unclaimOutbox", 1, unclaimCalls.get())
        } finally {
            db.close()
        }
    }

    // ---------- #13 RobotWatchState, KeepAlive, RobotWatchdog ----------

    @Test
    fun `clearBlindWindowIfExpired reads clock under lock and pulls future lastAliveAt back in one write`() {
        var clock = 1_760_000_000_000L
        val state = RobotWatchState(context, now = { clock })
        val minute = 60_000L
        val farFuture = clock + 30 * minute

        // Sem argumento usa now() interno; stamp <= 0 não apaga janela.
        state.blindFrom = farFuture - 10 * minute
        state.blindUntil = farFuture
        state.blindResumeAt = farFuture
        state.lastAliveAt = farFuture
        assertFalse(state.clearBlindWindowIfExpired(0L))
        assertEquals(farFuture, state.blindUntil)
        assertEquals(farFuture, state.lastAliveAt)

        // Sem passar at, lê now() dentro da trava, limpa janela e puxa lastAliveAt.
        assertTrue(state.clearBlindWindowIfExpired())
        assertEquals(0L, state.blindFrom)
        assertEquals(0L, state.blindUntil)
        assertEquals(0L, state.blindResumeAt)
        assertEquals(clock, state.lastAliveAt)

        // Dentro da tolerância (5 min) preserva lastAliveAt.
        val smallFuture = clock + 5 * minute
        state.lastAliveAt = smallFuture
        assertFalse(state.clearBlindWindowIfExpired())
        assertEquals(smallFuture, state.lastAliveAt)

        // activeBlind* sem argumento funcionam e ignoram relógio <= 0.
        clock = 0L
        assertEquals(0L to 0L, state.activeBlindWindow())
        assertEquals(0L, state.activeBlindResumeAt())
        assertTrue(state.activeBlindSegments().isEmpty())
    }

    @Test
    fun `KeepAlive reconcile cancels RobotWatchdog alarm when license is confirmed INVALID`() {
        val settings = MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }
        assertTrue(settings.operationalEnabled)
        RobotWatchdog.arm(context)
        assertEquals(1, alarms().size)

        robotLicenseProvider = { false }
        KeepAlive.reconcile(context)

        assertTrue("Alarme do vigia deve ser cancelado sob licença INVALID confirmada", alarms().isEmpty())
        assertTrue(RobotWatchState(context).keepAliveStoppedForLicense)
    }

    @Test
    fun `RobotWatchdog onBootOrUpdate returns early on confirmed INVALID without strike, alarm, or recover`() {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
        val state = RobotWatchState(context).apply {
            disconnectedStrikes = 0
            keepAliveStartRefused = true
            keepAliveStoppedForLicense = false
        }
        RobotWatchdog.arm(context)
        assertEquals(1, alarms().size)

        var recoverCalls = 0
        AppStartup.listenerRebinder = { recoverCalls += 1 }
        robotLicenseProvider = { false }

        RobotWatchdog.onBootOrUpdate(context)

        assertEquals(0, recoverCalls)
        assertEquals(0, state.disconnectedStrikes)
        assertTrue(state.keepAliveStoppedForLicense)
        assertFalse(state.keepAliveStartRefused)
        assertTrue("Alarme pré-existente deve ser cancelado no boot com licença INVALID confirmada", alarms().isEmpty())
        assertFalse(settings.listenerConnected)
    }

    @Test
    fun `RobotWatchdog onBootOrUpdate keeps arm, strike, and recover when license is VALID`() {
        MessagingSettings(context).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
        var recoverCalls = 0
        AppStartup.listenerRebinder = { recoverCalls += 1 }
        robotLicenseProvider = { true }

        RobotWatchdog.onBootOrUpdate(context)

        assertEquals(1, alarms().size)
        assertEquals(1, RobotWatchState(context).disconnectedStrikes)
        assertEquals(1, recoverCalls)
    }
}
