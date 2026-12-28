package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.BadParcelableException
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Parcelable
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPendingIntent
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Implements(PendingIntent::class)
class IpcAlertsPendingIntentShadow : ShadowPendingIntent() {
    var creatorUser: UserHandle? = Process.myUserHandle()
    var creatorPackageError: Throwable? = null
    var creatorUserHandleError: Throwable? = null

    @Implementation
    public override fun getCreatorPackage(): String? {
        creatorPackageError?.let { throw it }
        return super.getCreatorPackage()
    }

    @Implementation
    fun getCreatorUserHandle(): UserHandle? {
        creatorUserHandleError?.let { throw it }
        return creatorUser
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [IpcAlertsPendingIntentShadow::class])
class IpcAlertsAndOrphanConfirmationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val context: Context get() = app
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val safetyPrefs: SharedPreferences
        get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs: SharedPreferences
        get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)

    private val chat = "wa:" + "a".repeat(64)
    private val chatHour = "wa:" + "b".repeat(64)
    private val baseClock = Instant.parse("2026-10-15T12:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        BarberRequestThrottle(context).clear()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also {
            it.openHelper.writableDatabase
        }
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true))
        }
    }

    @After
    fun tearDown() {
        db.close()
        MessagingSettings(context).setListenerConnected(false)
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        BarberRequestThrottle(context).clear()
        ActivationRuntime.resetForTest()
        File(context.noBackupFilesDir, "activation.v1").delete()
    }

    private fun activateDevice(): File {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        val keysDir = File(context.cacheDir, "ipc-orphan-keys-${System.nanoTime()}").apply { mkdirs() }
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val keys = TestKeys(keysDir)
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val activation = ActivationRuntime.newController(context, keys.verifier)
        runBlocking {
            activation.initialize()
            assertEquals(ActivationResult.ACTIVATED, activation.activate(keys.issuer().issue(deviceId)))
        }
        ActivationRuntime.setForTest(activation)
        return keysDir
    }

    private fun activateSettings(settings: MessagingSettings) {
        settings.operationalEnabled = true
        settings.paused = false
        settings.setListenerConnected(true)
    }

    private fun person(name: String, key: String): Person =
        Person.Builder().setName(name).setKey(key).build()

    private fun pendingIntentForReply(
        requestCode: Int,
        actionName: String,
    ): Pair<PendingIntent, IpcAlertsPendingIntentShadow> {
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(actionName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val shadow = Shadow.extract<IpcAlertsPendingIntentShadow>(pending)
        shadow.setCreatorPackage("com.whatsapp.w4b")
        shadow.creatorUser = Process.myUserHandle()
        shadow.creatorPackageError = null
        shadow.creatorUserHandleError = null
        return pending to shadow
    }

    private fun replySbn(
        id: Int,
        shortcut: String,
        messages: List<Pair<String, Long>>,
        peerName: String = "Cliente Teste",
        withReplyAction: Boolean = true,
        actionName: String = "local.test.reply.$id",
        notificationOverride: ((Notification) -> Notification)? = null,
    ): Triple<StatusBarNotification, OperationalBatch, IpcAlertsPendingIntentShadow?> {
        val self = person("Barbearia", "self")
        val peer = person(peerName, "peer-$shortcut")
        val style = Notification.MessagingStyle(self).setGroupConversation(false)
        for ((body, at) in messages) {
            style.addMessage(Notification.MessagingStyle.Message(body, at, peer))
        }
        val builder = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
        var shadow: IpcAlertsPendingIntentShadow? = null
        if (withReplyAction) {
            val (pending, pendingShadow) = pendingIntentForReply(id, actionName)
            shadow = pendingShadow
            val replyAction = Notification.Action.Builder(null, "Responder", pending)
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                .addRemoteInput(RemoteInput.Builder("reply").setAllowFreeFormInput(true).build())
                .build()
            builder.addAction(replyAction)
        }
        val built = builder.build()
        val finalNotification = notificationOverride?.invoke(built) ?: built
        val latestAt = messages.maxOf { it.second }
        val sbn = StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            id,
            null,
            0,
            0,
            0,
            finalNotification,
            Process.myUserHandle(),
            latestAt,
        )
        val batch = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, built))
        return Triple(sbn, batch, shadow)
    }

    private suspend fun seedShop(
        bindings: ConversationBindings,
        chatId: String,
        clientId: String,
        clientName: String,
    ): ConversationBinding {
        db.dao().saveClient(ClientEntity(clientId, clientName, ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        for (day in 1..7) {
            db.dao().saveWorkingHours(WorkingHoursEntity("day-$day", "barber", day, 0, 24 * 60))
        }
        bindings.observe(chatId, clientName, baseClock - 30_000L)
        assertTrue(bindings.link(chatId, clientId))
        assertTrue(bindings.resume(chatId, 0L))
        return requireNotNull(bindings.get(chatId))
    }

    private suspend fun seedPendingOutbox(
        chatId: String,
        clientId: String,
        clientName: String,
        outboxId: String,
        dedupKey: String,
        body: String,
        now: Long,
        seenEventKey: String? = null,
    ) {
        val bindings = ConversationBindings(db)
        db.dao().saveClient(ClientEntity(clientId, clientName, ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        for (day in 1..7) {
            db.dao().saveWorkingHours(WorkingHoursEntity("day-$day", "barber", day, 0, 24 * 60))
        }
        bindings.observe(chatId, clientName, now - 30_000L)
        assertTrue(bindings.link(chatId, clientId))
        assertTrue(bindings.resume(chatId, 0L))
        if (seenEventKey != null) {
            db.dao().insertEvent(InboundEventEntity(seenEventKey, now))
        }
        db.dao().enqueue(OutboxEntity(outboxId, chatId, body, dedupKey, state = "PENDING", attempts = 0, nextAttemptAt = 0L))
    }

    private suspend fun waitUntil(message: String, timeoutMs: Long = 15_000L, predicate: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(50)
        }
        assertTrue(message, predicate())
    }

    private fun runOnDaemonThreadAndJoin(block: () -> Unit) {
        var failure: Throwable? = null
        val thread = Thread {
            try {
                block()
            } catch (error: Throwable) {
                failure = error
            }
        }.apply {
            isDaemon = true
            start()
        }
        thread.join(5_000L)
        assertFalse("thread auxiliar não encerrou", thread.isAlive)
        failure?.let { throw it }
    }

    private fun setBarberChannelImportance(importance: Int) {
        val existing = manager.getNotificationChannel(BarberRequestAlerts.CHANNEL_ID)
        if (existing != null) {
            existing.importance = importance
        } else {
            manager.createNotificationChannel(
                NotificationChannel(BarberRequestAlerts.CHANNEL_ID, BarberRequestAlerts.CHANNEL_NAME, importance),
            )
        }
        assertEquals(importance, manager.getNotificationChannel(BarberRequestAlerts.CHANNEL_ID)?.importance)
    }

    @Test(timeout = 30_000)
    fun `replyActionOutcome distinguishes transient IPC failures from missing reply action and rethrows cancellation`() {
        val (sbn, _, shadow) = replySbn(10, "ipc-outcome", listOf("oi" to baseClock))
        val pendingShadow = requireNotNull(shadow)
        assertTrue(
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) { 7L }
                is OperationalReplyActionOutcome.Found,
        )
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", -1L, sbn.notification) { 7L },
        )
        assertNull(OperationalNotificationParser.replyAction("com.whatsapp.w4b", -1L, sbn.notification) { 7L })

        pendingShadow.creatorPackageError = DeadObjectException("ipc")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) { 7L },
        )
        pendingShadow.creatorPackageError = SecurityException("rebind")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) { 7L },
        )
        pendingShadow.creatorPackageError = null

        pendingShadow.creatorUserHandleError = DeadObjectException("ipc-user")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) { 7L },
        )
        pendingShadow.creatorUserHandleError = null

        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) { -1L },
        )
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) {
                throw DeadObjectException("user-manager")
            },
        )

        var cancelledRethrown = false
        pendingShadow.creatorPackageError = CancellationException("cancel")
        try {
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, sbn.notification) { 7L }
        } catch (_: CancellationException) {
            cancelledRethrown = true
        } finally {
            pendingShadow.creatorPackageError = null
        }
        assertTrue(cancelledRethrown)

        val (noReplySbn, _, _) = replySbn(11, "no-reply", listOf("oi" to baseClock), withReplyAction = false)
        assertEquals(
            OperationalReplyActionOutcome.Missing,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, noReplySbn.notification) { 7L },
        )
    }

    @Test(timeout = 30_000)
    fun `OperationalAndroidAdapter maps negative serial, replyAction IPC failure and RemoteException without pausing robot`() = runBlocking {
        val settings = MessagingSettings(context, now = { baseClock })
        activateSettings(settings)
        val (sbn, batch, shadow) = replySbn(12, "adapter-ipc", listOf("oi" to baseClock))
        val pendingShadow = requireNotNull(shadow)

        fun assertTransientNoPause(result: SendResult) {
            assertEquals(SendResult.Unavailable("Notificação indisponível"), result)
            repeat(5) { settings.recordOperationalResult(result) }
            assertFalse("falha transitória de IPC não pode pausar o robô", settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))
        }

        val negSerialAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { -1L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock + 1_000L },
        )
        assertTransientNoPause(negSerialAdapter.send(batch.identityHash, "Oi"))

        pendingShadow.creatorPackageError = DeadObjectException("ipc")
        val replyIpcAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { 7L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock + 1_000L },
        )
        assertTransientNoPause(replyIpcAdapter.send(batch.identityHash, "Oi"))
        pendingShadow.creatorPackageError = null

        val remoteCurrentAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { throw DeadObjectException("tray") },
            profileSerial = { 7L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock + 1_000L },
        )
        assertTransientNoPause(remoteCurrentAdapter.send(batch.identityHash, "Oi"))

        val remoteSerialAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { throw DeadObjectException("serial") },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock + 1_000L },
        )
        assertTransientNoPause(remoteSerialAdapter.send(batch.identityHash, "Oi"))

        val (noReplySbn, noReplyBatch, _) = replySbn(13, "adapter-missing", listOf("oi" to baseClock), withReplyAction = false)
        val missingAdapter = OperationalAndroidAdapter(
            context = context,
            expected = noReplyBatch,
            notificationKey = noReplySbn.key,
            currentNotification = { noReplySbn },
            profileSerial = { 7L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock + 1_000L },
        )
        assertEquals(SendResult.Unavailable("Sem ação de resposta compatível"), missingAdapter.send(noReplyBatch.identityHash, "Oi"))
    }

    @Test(timeout = 30_000)
    fun `lookupTrayNotification maps RemoteException to Unreadable and rethrows CancellationException`() {
        var unreadableCalls = 0
        val lookup = lookupTrayNotification(
            notificationKey = "k",
            readActiveNotifications = { throw DeadObjectException("ipc") },
            onUnreadable = { unreadableCalls++ },
        )
        assertEquals(TrayNotificationLookup.Unreadable, lookup)
        assertEquals(1, unreadableCalls)

        var cancelledRethrown = false
        try {
            lookupTrayNotification(
                notificationKey = "k",
                readActiveNotifications = { throw CancellationException("cancel") },
            )
        } catch (_: CancellationException) {
            cancelledRethrown = true
        }
        assertTrue(cancelledRethrown)
    }

    @Test(timeout = 30_000)
    fun `matchesLookup with negative serial and RemoteException schedules trayRetry and delivers on recovery`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, batch, _) = replySbn(21, "neg-serial", listOf("oi" to (now - 1_000L)), actionName = "local.test.reply.neg")
            val eventKey = batch.events.single().eventKey
            val outboxId = "reply:$eventKey"
            seedPendingOutbox(batch.identityHash, "c-neg", "Ivo", outboxId, "confirm:neg-1", "Confirmado!", now, seenEventKey = eventKey)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            val serialCalls = AtomicInteger(0)
            val sawNeg = AtomicBoolean(false)
            service.profileSerialProvider = {
                if (serialCalls.incrementAndGet() == 2 && sawNeg.compareAndSet(false, true)) -1L else 7L
            }
            service.activeNotificationsProvider = { arrayOf(sbn) }
            service.onNotificationPosted(sbn)

            waitUntil("entrega após serial negativo transitório") {
                db.dao().outboxMessage(outboxId)?.state == "SENT"
            }
            assertTrue(sawNeg.get())
            assertFalse(settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))

            val (sbn2, batch2, _) = replySbn(22, "remote-init", listOf("oi" to (now - 900L)), actionName = "local.test.reply.rem")
            val eventKey2 = batch2.events.single().eventKey
            val outboxId2 = "reply:$eventKey2"
            seedPendingOutbox(batch2.identityHash, "c-rem", "Rui", outboxId2, "confirm:rem-1", "Confirmado!", now, seenEventKey = eventKey2)

            val serialCalls2 = AtomicInteger(0)
            val sawRemote = AtomicBoolean(false)
            service.profileSerialProvider = {
                if (serialCalls2.incrementAndGet() == 2 && sawRemote.compareAndSet(false, true)) {
                    throw DeadObjectException("UserManager caiu")
                }
                7L
            }
            service.activeNotificationsProvider = { arrayOf(sbn2) }
            service.onNotificationPosted(sbn2)

            waitUntil("entrega após RemoteException em matchesLookup") {
                db.dao().outboxMessage(outboxId2)?.state == "SENT"
            }
            assertTrue(sawRemote.get())
            assertFalse(settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `pauseIfCurrent pauses unchanged binding and skips when blocked resumed relinked separated or unlinked`() = runBlocking {
        val bindings = ConversationBindings(db)
        db.dao().saveClient(ClientEntity("client-2", "Bia Lima", ""))

        val unchanged = seedShop(bindings, chatId = chat, clientId = "client-1", clientName = "Ana Souza")
        db.dao().enqueue(OutboxEntity("reply:unchanged", chat, "Oi", "dedup:unchanged"))
        assertTrue(bindings.pauseIfCurrent(unchanged, needsAttention = true, now = baseClock + 10L))
        val pausedRow = requireNotNull(bindings.get(chat))
        assertTrue(pausedRow.paused)
        assertEquals(OperationalMessageProcessor.LOOP_BREAKER_LIMIT, pausedRow.invalidStreak)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:unchanged")?.state)

        // Confirma que returnToRobot (ownerActionMutex) segue operando normalmente.
        assertEquals(ReturnToRobotResult.RETURNED, bindings.returnToRobot(chat, requireWaitingForBarber = false, now = baseClock + 20L))
        val beforeBlock = requireNotNull(bindings.get(chat))
        assertTrue(bindings.block(chat))
        assertFalse(bindings.pauseIfCurrent(beforeBlock, needsAttention = true, now = baseClock + 30L))
        val afterBlock = requireNotNull(bindings.get(chat))
        assertTrue(afterBlock.blocked)
        assertEquals(0, afterBlock.invalidStreak)

        assertTrue(bindings.unblock(chat, baseClock + 40L))
        val beforeResume = requireNotNull(bindings.get(chat))
        assertTrue(bindings.resume(chat, baseClock + 50L))
        db.dao().enqueue(OutboxEntity("reply:fresh-gen", chat, "Nova", "dedup:fresh-gen"))
        assertFalse(bindings.pauseIfCurrent(beforeResume, needsAttention = true, now = baseClock + 60L))
        assertFalse(requireNotNull(bindings.get(chat)).paused)
        assertEquals("PENDING", db.dao().outboxMessage("reply:fresh-gen")?.state)

        val beforeRelink = requireNotNull(bindings.get(chat))
        assertTrue(bindings.relink(chat, "client-2", baseClock + 70L))
        assertFalse(bindings.pauseIfCurrent(beforeRelink, needsAttention = true, now = baseClock + 80L))
        assertEquals("client-2", requireNotNull(bindings.get(chat)).clientId)
        assertFalse(requireNotNull(bindings.get(chat)).paused)

        val beforeSeparate = requireNotNull(bindings.get(chat))
        assertTrue(bindings.separate(chat, baseClock + 90L))
        assertFalse(bindings.pauseIfCurrent(beforeSeparate, needsAttention = true, now = baseClock + 100L))
        assertNull(requireNotNull(bindings.get(chat)).clientId)
        assertFalse(requireNotNull(bindings.get(chat)).paused)

        assertTrue(bindings.link(chat, "client-1"))
        assertTrue(bindings.resume(chat, baseClock + 110L))
        val beforeUnlink = requireNotNull(bindings.get(chat))
        assertTrue(bindings.unlink(chat))
        assertFalse(bindings.pauseIfCurrent(beforeUnlink, needsAttention = true, now = baseClock + 120L))
        assertEquals(0, requireNotNull(bindings.get(chat)).invalidStreak)
    }

    @Test(timeout = 30_000)
    fun `deliverOperationalReply does not overwrite concurrent block on minute limit or concurrent resume on hourly limit`() = runBlocking {
        val bindings = ConversationBindings(db)
        val expectedMin = seedShop(bindings, chatId = chat, clientId = "client-min", clientName = "Ana")
        val expectedHour = seedShop(bindings, chatId = chatHour, clientId = "client-hour", clientName = "Bia")
        val settings = MessagingSettings(context, now = { baseClock })
        activateSettings(settings)

        repeat(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES) {
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chat, baseClock, expectedMin.automationSince),
            )
        }
        val minNowCalls = AtomicInteger(0)
        val minResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedMin,
            conversationId = chat,
            now = {
                val call = minNowCalls.incrementAndGet()
                if (call == 2) {
                    runOnDaemonThreadAndJoin { runBlocking { assertTrue(bindings.block(chat)) } }
                }
                baseClock + call
            },
            extraPermitted = { true },
            effect = { SendResult.Sent },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON), minResult)
        val afterMin = requireNotNull(bindings.get(chat))
        assertTrue(afterMin.blocked)
        assertEquals(0, afterMin.invalidStreak)
        assertEquals(0L, afterMin.pausedAt)

        for (n in 0 until MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES) {
            val at = baseClock - 5 * minute + (n / 10) * minute + (n % 10)
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chatHour, at, expectedHour.automationSince),
            )
        }
        val hourNowCalls = AtomicInteger(0)
        val hourResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedHour,
            conversationId = chatHour,
            now = {
                val call = hourNowCalls.incrementAndGet()
                if (call == 2) {
                    runOnDaemonThreadAndJoin {
                        runBlocking {
                            assertTrue(bindings.resume(chatHour, baseClock + 100L))
                            db.dao().enqueue(OutboxEntity("reply:new-gen-hour", chatHour, "Nova", "dedup:new-gen-hour"))
                        }
                    }
                }
                baseClock + call
            },
            extraPermitted = { true },
            effect = { SendResult.Sent },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON), hourResult)
        val afterHour = requireNotNull(bindings.get(chatHour))
        assertFalse(afterHour.paused)
        assertEquals(0, afterHour.invalidStreak)
        assertEquals("PENDING", db.dao().outboxMessage("reply:new-gen-hour")?.state)
    }

    @Test(timeout = 30_000)
    fun `muted pedido_barbeiro channel posts visually without burning 30-min sound throttle`() = runBlocking {
        val bindings = ConversationBindings(db)
        seedShop(bindings, chatId = chat, clientId = "client-muted", clientName = "Marina Silva")
        db.dao().saveConversation(
            ConversationSessionEntity(
                conversationId = chat,
                clientId = "client-muted",
                step = "HUMAN",
                service = null,
                professional = null,
                date = null,
                time = null,
                paused = false,
                updatedAt = baseClock,
                bookingKey = "bk-muted",
            ),
        )
        val throttle = BarberRequestThrottle(context)

        for (importance in listOf(NotificationManager.IMPORTANCE_LOW, NotificationManager.IMPORTANCE_MIN)) {
            throttle.clear()
            setBarberChannelImportance(importance)
            assertFalse(BarberRequestAlerts(context).raise(chat, "Marina Silva", silent = false))
            assertNotNull(
                "canal silenciado ($importance) ainda deve exibir aviso na bandeja",
                shadowOf(manager).getNotification(chat, BarberRequestAlerts.NOTIFICATION_ID),
            )
            OwnerNoticeDelivery.deliver(context, db, OwnerNotice.BarberRequested(chat, at = baseClock))
            assertTrue(
                "canal silenciado ($importance) não pode queimar o throttle de 30 min",
                throttle.allows(chat, baseClock + 1_000L),
            )
            assertTrue(BarberRequestAlerts(context).raise(chat, "Marina Silva", silent = true))
        }

        setBarberChannelImportance(NotificationManager.IMPORTANCE_HIGH)
        assertTrue(BarberRequestAlerts(context).raise(chat, "Marina Silva", silent = false))
        OwnerNoticeDelivery.deliver(context, db, OwnerNotice.BarberRequested(chat, at = baseClock + 2_000L))
        assertFalse(
            "canal audível deve gravar o throttle de 30 min",
            throttle.allows(chat, baseClock + 3_000L),
        )
    }

    @Test(timeout = 30_000)
    fun `caminho A - notification disappearing between initialLookup and snapshotCurrent cancels orphan confirmation and warns`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, batch, _) = replySbn(31, "path-a", listOf("obrigada" to (now - 1_000L)), peerName = "Carla A")
            val orphanId = "reply:prev-path-a"
            seedPendingOutbox(batch.identityHash, "c-path-a", "Carla A", orphanId, "confirm:prev-path-a", "Confirmado!", now)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            // Call 1 (initialLookup): presente. Call 2 (snapshotCurrent antes da tx): presente.
            // Call 3 (snapshotCurrent dentro da tx -> StaleBatchException) e seguintes: sumiu da bandeja.
            val reads = AtomicInteger(0)
            service.activeNotificationsProvider = {
                if (reads.incrementAndGet() <= 2) arrayOf(sbn) else emptyArray()
            }
            service.onNotificationPosted(sbn)

            waitUntil("confirmação órfã cancelada com aviso após StaleBatchException") {
                db.dao().outboxMessage(orphanId)?.state == "CANCELLED" &&
                    settings.isConfirmationWarningRecorded(orphanId)
            }
            assertEquals(1, settings.dismissedConfirmationWarnings.size)
            assertTrue(settings.dismissedConfirmationWarnings.single().message.contains("Carla A"))
            assertTrue(shadowOf(app).broadcastIntents.isEmpty())
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `caminho B - notification updated to more than 25 messages cancels orphan confirmation and warns`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (validSbn, batch, _) = replySbn(32, "path-b", listOf("oi" to (now - 1_000L)), peerName = "Bruno B")
            val orphanId = "reply:prev-path-b"
            seedPendingOutbox(batch.identityHash, "c-path-b", "Bruno B", orphanId, "confirm:prev-path-b", "Confirmado!", now)

            val self = person("Barbearia", "self")
            val peer = person("Bruno B", "peer-path-b")
            val singleStyle = Notification.MessagingStyle(self).setGroupConversation(false)
                .addMessage(Notification.MessagingStyle.Message("msg 1", now - 26_000L, peer))
            val rejectedNotification = Notification.Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setShortcutId("path-b")
                .setStyle(singleStyle)
                .build()
            @Suppress("DEPRECATION")
            val rawBase = requireNotNull(rejectedNotification.extras.getParcelableArray(Notification.EXTRA_MESSAGES)).first() as Bundle
            val raw26 = Array<Parcelable>(26) { idx ->
                Bundle(rawBase).apply {
                    putCharSequence("text", "msg ${idx + 1}")
                    putLong("time", now - 26_000L + (idx + 1) * 1_000L)
                }
            }
            rejectedNotification.extras.putParcelableArray(Notification.EXTRA_MESSAGES, raw26)
            assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, rejectedNotification))
            val rejectedSbn = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                32,
                null,
                0,
                0,
                0,
                rejectedNotification,
                Process.myUserHandle(),
                now,
            )
            assertEquals(validSbn.key, rejectedSbn.key)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            service.activeNotificationsProvider = { arrayOf(rejectedSbn) }
            service.onNotificationPosted(validSbn)

            waitUntil("confirmação órfã cancelada quando parser rejeita > 25 mensagens") {
                db.dao().outboxMessage(orphanId)?.state == "CANCELLED" &&
                    settings.isConfirmationWarningRecorded(orphanId)
            }
            assertEquals(1, settings.dismissedConfirmationWarnings.size)
            assertTrue(settings.dismissedConfirmationWarnings.single().message.contains("Bruno B"))
            assertTrue(shadowOf(app).broadcastIntents.isEmpty())
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `BadParcelableException in matchesLookup is treated as unreadable retry and does not cancel orphan confirmation`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (validSbn, batch, _) = replySbn(
                33,
                "bad-parcel",
                listOf("oi" to (now - 1_000L)),
                peerName = "Dora D",
                actionName = "local.test.reply.badparcel",
            )
            val eventKey = batch.events.single().eventKey
            val outboxId = "reply:$eventKey"
            seedPendingOutbox(batch.identityHash, "c-bad", "Dora D", outboxId, "confirm:bad-1", "Confirmado!", now, seenEventKey = eventKey)

            val brokenNotification = object : Notification() {
                init {
                    extras = validSbn.notification.extras
                }

                override fun getShortcutId(): String = throw BadParcelableException("extras malformados")
            }
            val brokenSbn = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                33,
                null,
                0,
                0,
                0,
                brokenNotification,
                Process.myUserHandle(),
                now - 1_000L,
            )
            assertEquals(validSbn.key, brokenSbn.key)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            val reads = AtomicInteger(0)
            service.activeNotificationsProvider = {
                if (reads.incrementAndGet() == 1) arrayOf(brokenSbn) else arrayOf(validSbn)
            }
            service.onNotificationPosted(validSbn)

            waitUntil("entrega após BadParcelableException transitória sem cancelar confirmação") {
                db.dao().outboxMessage(outboxId)?.state == "SENT"
            }
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
            assertFalse(settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }
}
