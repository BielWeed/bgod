package com.barberflow.app.messaging

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.BadParcelableException
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Looper
import android.os.Parcelable
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.contatos.contactDisplayName
import com.barberflow.app.conversation.BookingChangeKind
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.conversation.OutboxSend
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [28])
class CryptoParsersAndOutbox0581Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private class MemorySecretBox(
        private val prefix: String = MessagingSettings.DISMISSED_ENCRYPTED_PREFIX,
        private val aad: ByteArray = "test-aad".toByteArray(Charsets.UTF_8),
        var failEncrypt: Boolean = false,
        var customEncrypt: ((String) -> String?)? = null,
    ) : SecretBox, ByteSecretBox {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
        private val random = SecureRandom()

        override fun encrypt(plaintext: String): String? {
            customEncrypt?.let { return it(plaintext) }
            if (failEncrypt) return null
            val wrapped = encryptBytes(plaintext.toByteArray(Charsets.UTF_8)) ?: return null
            val iv = wrapped.copyOfRange(0, 12)
            val body = wrapped.copyOfRange(12, wrapped.size)
            val enc = Base64.getEncoder()
            return "$prefix${enc.encodeToString(iv)}:${enc.encodeToString(body)}"
        }

        override fun decrypt(ciphertext: String): String {
            require(ciphertext.startsWith(prefix)) { "invalid_prefix" }
            val body = ciphertext.removePrefix(prefix)
            val sep = body.indexOf(':')
            require(sep > 0 && sep < body.lastIndex) { "invalid_format" }
            val dec = Base64.getDecoder()
            val iv = dec.decode(body.substring(0, sep))
            val encrypted = dec.decode(body.substring(sep + 1))
            val wrapped = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, wrapped, 0, iv.size)
            System.arraycopy(encrypted, 0, wrapped, iv.size, encrypted.size)
            return String(decryptBytes(wrapped), Charsets.UTF_8)
        }

        override fun encryptBytes(plaintext: ByteArray): ByteArray? {
            if (failEncrypt) return null
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val encrypted = cipher.doFinal(plaintext)
            return ByteArray(iv.size + encrypted.size).also {
                System.arraycopy(iv, 0, it, 0, iv.size)
                System.arraycopy(encrypted, 0, it, iv.size, encrypted.size)
            }
        }

        override fun decryptBytes(wrapped: ByteArray): ByteArray {
            require(wrapped.size >= 28) { "invalid_envelope" }
            val iv = wrapped.copyOfRange(0, 12)
            val encrypted = wrapped.copyOfRange(12, wrapped.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(encrypted)
        }
    }

    private fun sampleSnapshot(label: String = "Maria Privada"): DispatcherCacheSnapshot =
        DispatcherCacheSnapshot(
            firstSeenAt = linkedMapOf("ev-1" to 1_000L, "ev-2" to 2_000L),
            ownConversations = listOf(
                PersistedOwnConversation(
                    id = "wa:chat-1",
                    displayLabel = label,
                    identitySource = OperationalIdentitySource.SHORTCUT,
                    rememberedAt = 5_000L,
                    receivedAt = mapOf("own-1" to 4_900L),
                    events = listOf(
                        OperationalEvent(
                            eventKey = "own-1",
                            body = "Segredo do dono",
                            timestamp = 4_800L,
                            own = true,
                            media = false,
                            mediaFromBodyOnly = false,
                        ),
                    ),
                ),
            ),
        )

    private fun newMemoryDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    @Test
    fun `dispatcher cache store encrypts with enc2 fresh iv and migrates legacy enc1 and plaintext`() {
        val dir = File(context.cacheDir, "dcs-enc2-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, FileDispatcherCacheStore.FILE_NAME)
            val dekBox = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX)
            val legacyBox = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V1_PREFIX)
            val store = FileDispatcherCacheStore(file, dekBox = dekBox, legacySecretBox = legacyBox)

            val snap = sampleSnapshot()
            assertTrue(store.write(snap, store.currentClearEpoch()))
            val firstRaw = file.readText(Charsets.UTF_8)
            assertTrue(firstRaw.startsWith(FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX))
            assertFalse(firstRaw.contains("Maria Privada"))
            assertFalse(firstRaw.contains("Segredo do dono"))
            assertEquals(snap, store.read())

            assertTrue(store.write(snap, store.currentClearEpoch()))
            val secondRaw = file.readText(Charsets.UTF_8)
            assertNotEquals("cada gravacao deve usar novo IV/DEK", firstRaw, secondRaw)

            // Migra legado enc1:
            val legacyJson = """{"v":1,"firstSeen":{"ev-legacy":900},"own":[]}"""
            file.writeText(requireNotNull(legacyBox.encrypt(legacyJson)), Charsets.UTF_8)
            assertEquals(mapOf("ev-legacy" to 900L), store.read().firstSeenAt)
            assertTrue(store.write(snap, store.currentClearEpoch()))
            assertTrue(file.readText(Charsets.UTF_8).startsWith(FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX))

            // Migra legado em texto claro (<= 0.5.80):
            file.writeText("""{"v":1,"firstSeen":{"ev-plain":700},"own":[]}""", Charsets.UTF_8)
            assertEquals(mapOf("ev-plain" to 700L), store.read().firstSeenAt)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `dispatcher cache store fails closed preserving encrypted file and deleting legacy plaintext`() {
        val dir = File(context.cacheDir, "dcs-fail-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, FileDispatcherCacheStore.FILE_NAME)
            val dekBox = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX)
            val legacyBox = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V1_PREFIX)
            val store = FileDispatcherCacheStore(file, dekBox = dekBox, legacySecretBox = legacyBox)

            val snap = sampleSnapshot()
            assertTrue(store.write(snap, store.currentClearEpoch()))
            val encryptedBefore = file.readText(Charsets.UTF_8)

            dekBox.failEncrypt = true
            assertFalse(store.write(sampleSnapshot("Outro"), store.currentClearEpoch()))
            assertTrue("arquivo enc2 anterior deve ser preservado", file.isFile)
            assertEquals(encryptedBefore, file.readText(Charsets.UTF_8))

            // Legado em texto claro e removido em falha de cifra (fail-closed):
            file.writeText("""{"v":1,"firstSeen":{"ev-plain":123},"own":[]}""", Charsets.UTF_8)
            assertFalse(store.write(snap, store.currentClearEpoch()))
            assertFalse("legado em texto claro nao deve permanecer apos falha de cifra", file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `dispatcher cache store rejects tampered payload wrong key and respects clear epoch and size limit`() {
        val dir = File(context.cacheDir, "dcs-edge-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, FileDispatcherCacheStore.FILE_NAME)
            val dekBoxA = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX)
            val dekBoxB = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX)
            val storeA = FileDispatcherCacheStore(file, dekBox = dekBoxA, maxCacheBytes = 1024)
            val storeB = FileDispatcherCacheStore(file, dekBox = dekBoxB, maxCacheBytes = 1024)

            val snap = sampleSnapshot("Curto")
            assertTrue(storeA.write(snap, storeA.currentClearEpoch()))
            assertEquals(DispatcherCacheSnapshot.EMPTY, storeB.read())
            assertFalse("arquivo ilegivel deve ser descartado", file.exists())

            assertTrue(storeA.write(snap, storeA.currentClearEpoch()))
            val tampered = file.readText(Charsets.UTF_8).let { raw ->
                raw.dropLast(1) + if (raw.last() == 'A') 'B' else 'A'
            }
            file.writeText(tampered, Charsets.UTF_8)
            assertEquals(DispatcherCacheSnapshot.EMPTY, storeA.read())
            assertFalse(file.exists())

            // clearEpoch obsoleto nao grava:
            val staleEpoch = storeA.currentClearEpoch()
            storeA.clear()
            assertFalse(storeA.write(snap, staleEpoch))
            assertFalse(file.exists())

            // Poda conversa mais antiga para caber no limite de bytes:
            val oldConv = sampleSnapshot("Velha").ownConversations.single().copy(id = "wa:old", events = listOf(
                OperationalEvent("k-old", "x".repeat(400), 100L, own = true),
            ))
            val newConv = sampleSnapshot("Nova").ownConversations.single().copy(id = "wa:new", events = listOf(
                OperationalEvent("k-new", "oi", 200L, own = true),
            ))
            assertTrue(storeA.write(DispatcherCacheSnapshot(ownConversations = listOf(oldConv, newConv)), storeA.currentClearEpoch()))
            assertEquals(listOf("wa:new"), storeA.read().ownConversations.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `messaging settings encrypts dismissed warnings migrates plaintext and fails closed`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val box = MemorySecretBox()
        val settings = MessagingSettings(context, now = { 10_000L }, secretBox = box)

        assertTrue(settings.recordUnsentConfirmationWarningIfNew("Ana Clara", listOf("out-1"), 10_000L))
        val raw = prefs.getString("op_dismissed_confirmations", null)
        assertNotNull(raw)
        assertTrue(raw!!.startsWith(MessagingSettings.DISMISSED_ENCRYPTED_PREFIX))
        assertFalse(raw.contains("Ana Clara"))
        assertEquals(1, settings.dismissedConfirmationWarnings.size)
        assertTrue(settings.dismissedConfirmationWarnings.single().message.contains("Ana Clara"))

        // Fail-closed quando encrypt retorna null:
        box.failEncrypt = true
        assertFalse(settings.recordUnsentConfirmationWarningIfNew("Bruno Dias", listOf("out-2"), 11_000L))
        assertEquals(raw, prefs.getString("op_dismissed_confirmations", null))
        assertFalse(settings.isConfirmationWarningRecorded("out-2"))

        // Leitura transparente de legado em texto claro:
        box.failEncrypt = false
        prefs.edit()
            .putString("op_dismissed_confirmations", """[{"message":"Aviso legado","recordedAt":500}]""")
            .commit()
        assertEquals(listOf("Aviso legado"), settings.dismissedConfirmationWarnings.map { it.message })
        // Falha de cifra sobre legado em claro remove o claro (fail-closed)
        box.failEncrypt = true
        assertFalse(settings.recordDismissedConfirmationWarning("Aviso novo", 12_000L))
        assertFalse(prefs.contains("op_dismissed_confirmations"))
        box.failEncrypt = false
        prefs.edit()
            .putString("op_dismissed_confirmations", """[{"message":"Aviso legado 2","recordedAt":500}]""")
            .commit()
        assertTrue(settings.recordDismissedConfirmationWarning("Aviso novo", 12_000L))
        assertTrue(prefs.getString("op_dismissed_confirmations", "")!!.startsWith("enc1:"))
    }

    @Test
    fun `blind window notice encrypts entries reads legacy plaintext and fails closed`() {
        val prefs = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(BlindWindowNotice.CHANNEL_ID)
        manager.createNotificationChannel(
            NotificationChannel(BlindWindowNotice.CHANNEL_ID, BlindWindowNotice.CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH),
        )
        val box = MemorySecretBox()
        val posted = mutableListOf<Notification>()
        val notice = BlindWindowNotice(context, now = { 50_000L }, secretBox = box) { _, n -> posted += n }

        assertTrue(notice.record(10_000L, "wa:c1", "Carla Secreta"))
        val raw = prefs.getString("entries", null)
        assertNotNull(raw)
        assertTrue(raw!!.startsWith(BlindWindowNotice.ENCRYPTED_PREFIX))
        assertFalse(raw.contains("Carla Secreta"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
        assertEquals(1, posted.size)
        assertTrue(posted.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Carla Secreta"))

        // Fail-closed:
        box.failEncrypt = true
        assertFalse(notice.record(20_000L, "wa:c2", "Diego Oculto"))
        assertEquals(raw, prefs.getString("entries", null))

        // Legado em texto claro: falha de cifra limpa claro; sucesso migra para enc1:
        box.failEncrypt = true
        prefs.edit()
            .putLong("window_from", 30_000L)
            .putString("entries", """[{"id":"wa:old","name":"Elena Legado"}]""")
            .putBoolean("post_pending", true)
            .commit()
        assertFalse(notice.record(30_000L, "wa:new", "Fábio Novo"))
        assertFalse(prefs.contains("entries"))
        assertFalse(prefs.getBoolean("post_pending", true))
        box.failEncrypt = false
        prefs.edit()
            .putLong("window_from", 30_000L)
            .putString("entries", """[{"id":"wa:old","name":"Elena Legado"}]""")
            .putBoolean("post_pending", true)
            .commit()
        assertTrue(notice.record(30_000L, "wa:new", "Fábio Novo"))
        assertTrue(prefs.getString("entries", "")!!.startsWith("enc1:"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
        val text = posted.last().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text.contains("Elena Legado") && text.contains("Fábio Novo"))
    }

    @Test
    fun `uax29 grapheme cut handles flags zwj zwnj crlf and orphan high surrogates`() {
        val flag = "\uD83C\uDDE7\uD83C\uDDF7"
        val zwj = "\uD83D\uDC68\u200D\uD83E\uDDB0"
        val skin = "\uD83D\uDC4B\uD83C\uDFFD"
        assertEquals(0, graphemeCutIndex(flag, 3))
        assertEquals(4, graphemeCutIndex(flag, 4))
        assertEquals(0, graphemeCutIndex(zwj, 4))
        assertEquals(5, graphemeCutIndex(zwj, 5))
        assertEquals(0, graphemeCutIndex(skin, 3))
        assertEquals(4, graphemeCutIndex(skin, 4))
        assertEquals(2, graphemeCutIndex("a\u200Cb", 2))
        assertEquals(0, graphemeCutIndex("\r\nabc", 1))
        assertEquals(2, graphemeCutIndex("\r\nabc", 2))
        // High surrogate orfao removido em ambos os caminhos (<= e >)
        assertEquals("abc", safeTake("abc\uD83D", 10))
        assertEquals("abc", safeTake("abc\uD83Dxyz", 4))
        assertEquals("abc", truncateWithEllipsis("abc\uD83D", 10))
        // Contrato legado de safeGraphemeEnd preservado para ZWJ apos letra
        assertEquals(57, safeGraphemeEnd("a".repeat(58) + "\u200Db", 59))
        assertEquals(117, safeGraphemeEnd("a".repeat(118) + "\u200D\uD83D\uDE00", 120))
    }

    @Test
    fun `parsers harden corrupted bundles while preserving shortcutId BadParcelableException propagation`() = runBlocking {
        // Notification com extras invalidos (tipo errado em EXTRA_MESSAGES) e extras nulos falham fechado
        val badMessagesNotification = Notification().apply {
            extras = Bundle().apply {
                putString("android.selfDisplayName", "Barbearia")
                putString(Notification.EXTRA_MESSAGES, "invalido")
            }
        }
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 0L, badMessagesNotification))
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k", badMessagesNotification, 1_000L))
        val nullExtrasNotification = Notification().apply { extras = null }
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 0L, nullExtrasNotification))
        assertNull(NotificationParser.parse("com.whatsapp.w4b", "k", nullExtrasNotification, 1_000L))

        // Tipo errado em EXTRA_MESSAGING_PERSON falha fechado
        val wrongPerson = Notification.Builder(context, "test")
            .setStyle(Notification.MessagingStyle("Dono").addMessage("oi", 1_000L, Person.Builder().setName("Ana").setKey("k1").build()))
            .build()
        wrongPerson.extras.putString(Notification.EXTRA_MESSAGING_PERSON, "nao-eh-person")
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 0L, wrongPerson))

        // Tipo errado em uri de mensagem falha fechado
        val msgBundle = Bundle().apply {
            putCharSequence("text", "oi")
            putLong("time", 1_000L)
            putCharSequence("sender", "Ana")
            putString("uri", "nao-eh-uri")
        }
        val wrongUri = Notification.Builder(context, "test")
            .setStyle(Notification.MessagingStyle("Dono").addMessage("oi", 1_000L, Person.Builder().setName("Ana").setKey("k1").build()))
            .build()
        wrongUri.extras.putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf<Parcelable>(msgBundle))
        assertNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 0L, wrongUri))

        // shortcutId malformado ainda propaga BadParcelableException (contrato 0.5.80 / NotificationObservationTest)
        val badShortcut = object : Notification() {
            init {
                extras = Notification.Builder(context, "test")
                    .setStyle(Notification.MessagingStyle("Dono").addMessage("oi", 1_000L, Person.Builder().setName("Ana").setKey("k1").build()))
                    .build().extras
            }
            override fun getShortcutId(): String = throw BadParcelableException("parcel_malformado")
        }
        var caught = false
        try {
            OperationalNotificationParser.parse("com.whatsapp.w4b", 0L, badShortcut)
        } catch (_: BadParcelableException) {
            caught = true
        }
        assertTrue("BadParcelableException em shortcutId deve propagar", caught)

        // AndroidMessagingAdapter trata RuntimeException sem derrubar e propaga CancellationException
        val runtimeAdapter = AndroidMessagingAdapter(context) { throw IllegalStateException("boom") }
        assertTrue(runtimeAdapter.send("chat", "oi") is SendResult.Unavailable)

        var cancelledCaught = false
        val cancelAdapter = AndroidMessagingAdapter(context) { throw CancellationException("cancel") }
        try {
            cancelAdapter.send("chat", "oi")
        } catch (_: CancellationException) {
            cancelledCaught = true
        }
        assertTrue(cancelledCaught)
    }

    @Test
    fun `outbox dispatcher runs beforeClaim outside transaction`() = runBlocking {
        val db = newMemoryDb()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            db.dao().enqueue(OutboxEntity("o1", "wa:c1", "Oi", "reply:o1"))
            var beforeClaimCalls = 0
            var inTransactionDuringBeforeClaim = true
            val dispatcher = OutboxDispatcher(
                db = db,
                adapter = FakeMessagingAdapter(),
                beforeClaim = {
                    beforeClaimCalls += 1
                    inTransactionDuringBeforeClaim = db.inTransaction()
                },
            )
            assertEquals(SendResult.Sent, dispatcher.dispatch("o1"))
            assertEquals(1, beforeClaimCalls)
            assertFalse("beforeClaim nunca pode rodar dentro de db.withTransaction", inTransactionDuringBeforeClaim)
        } finally {
            db.close()
        }
    }

    @Test
    fun `outbox dispatcher unclaims before send on cancellation without cloning suppressed cancellation`() = runBlocking {
        val db = newMemoryDb()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            db.dao().enqueue(OutboxEntity("o-cancel", "wa:c1", "Oi", "reply:o-cancel"))
            val cancelCause = CancellationException("cancel-pre-send")
            val dispatcher = OutboxDispatcher(
                db = db,
                adapter = object : MessagingAdapter {
                    override suspend fun send(conversationId: String, body: String): SendResult {
                        val active = kotlin.coroutines.coroutineContext[OutboxSend]!!
                        active.tracksSendStart.set(true)
                        throw cancelCause
                    }
                },
            )
            var thrown: CancellationException? = null
            try {
                dispatcher.dispatch("o-cancel")
            } catch (e: CancellationException) {
                thrown = e
            }
            assertNotNull(thrown)
            assertEquals("cancel-pre-send", thrown!!.message)
            assertTrue(
                "nenhuma CancellationException clonada pode ir para suppressed",
                thrown!!.suppressed.isEmpty(),
            )
            val row = db.dao().outboxMessage("o-cancel")!!
            assertEquals("PENDING", row.state)
            assertEquals(0, row.attempts)
        } finally {
            db.close()
        }
    }

    @Test
    fun `outbox dispatcher unclaims on pre-adapter exception and tray unreadable without burning attempts`() = runBlocking {
        val db = newMemoryDb()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            db.dao().enqueue(OutboxEntity("o-pre", "wa:c1", "Oi", "reply:o-pre"))
            val preError = IllegalStateException("defer-boom")
            var thrown: Exception? = null
            try {
                OutboxDispatcher(
                    db = db,
                    adapter = FakeMessagingAdapter(),
                    deferGate = {
                        if (db.dao().outboxMessage("o-pre")?.state == "UNCERTAIN") throw preError
                        false
                    },
                ).dispatch("o-pre")
            } catch (e: Exception) {
                thrown = e
            }
            assertSame(preError, thrown)
            assertEquals("PENDING", db.dao().outboxMessage("o-pre")!!.state)
            assertEquals(0, db.dao().outboxMessage("o-pre")!!.attempts)

            // trayUnreadable sem sendStarted devolve para PENDING sem gastar attempt:
            db.dao().enqueue(OutboxEntity("o-tray", "wa:c1", "Oi", "reply:o-tray"))
            val res = OutboxDispatcher(
                db = db,
                adapter = object : MessagingAdapter {
                    override suspend fun send(conversationId: String, body: String): SendResult {
                        val active = kotlin.coroutines.coroutineContext[OutboxSend]!!
                        active.tracksSendStart.set(true)
                        active.trayUnreadable.set(true)
                        return SendResult.Unavailable("Notificação indisponível")
                    }
                },
                retryUnavailable = true,
            ).dispatch("o-tray")
            assertTrue(res is SendResult.Unavailable)
            assertEquals("PENDING", db.dao().outboxMessage("o-tray")!!.state)
            assertEquals(0, db.dao().outboxMessage("o-tray")!!.attempts)
        } finally {
            db.close()
        }
    }

    @Test
    fun `outbox dispatcher retryUnavailable clamps near Long MAX_VALUE without overflow`() = runBlocking {
        val db = newMemoryDb()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            db.dao().enqueue(OutboxEntity("o-max", "wa:c1", "Oi", "reply:o-max"))
            val res = OutboxDispatcher(
                db = db,
                adapter = object : MessagingAdapter {
                    override suspend fun send(conversationId: String, body: String): SendResult =
                        SendResult.Unavailable("Notificação substituída")
                },
                retryUnavailable = true,
                now = { Long.MAX_VALUE - 500L },
            ).dispatch("o-max")
            assertTrue(res is SendResult.Unavailable)
            val row = db.dao().outboxMessage("o-max")!!
            assertEquals("PENDING", row.state)
            assertEquals(Long.MAX_VALUE, row.nextAttemptAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun `messaging settings isPausedAsStored is pure while releaseExpiredHourlyLimitPauseIfNeeded releases outside tx`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val clock = AtomicLong(10_000L)
        val settings = MessagingSettings(context, now = { clock.get() })
        settings.operationalEnabled = true
        settings.paused = false
        settings.pauseForGlobalHourlyLimit()
        assertTrue(settings.isPausedAsStored())

        // Avanca alem do vencimento da pausa da hora: isPausedAsStored continua true sem commit.
        clock.set(10_000L + MessagingSettings.HOUR_WINDOW_MS + 1_000L)
        assertTrue(settings.isPausedAsStored())
        assertTrue(prefs.getBoolean("paused", false))

        settings.releaseExpiredHourlyLimitPauseIfNeeded()
        assertFalse(settings.isPausedAsStored())
        assertFalse(prefs.getBoolean("paused", true))
    }

    @Test
    fun `messaging settings claim applies CLOCK_BACK_SLACK_MS on small ntp rollback and prunes large rollback`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val settings = MessagingSettings(context, now = { 1_000_000L })
        val m1 = IncomingMessage("k1", "chat1", "Ana", "teste", 1_000_000L)
        assertTrue(settings.claim(m1, 1_000_000L))
        // Recuo NTP de 1 segundo: preserva dedup e cooldown de 60 s
        assertFalse(settings.claim(m1, 999_000L))
        assertFalse(settings.claim(m1.copy(eventKey = "k2"), 999_000L))
        // Recuo grande (> 10 min): libera cooldown e poda chaves futuras
        assertTrue(settings.claim(m1.copy(eventKey = "k3"), 300_000L))
    }

    @Test
    fun `alertStillApplies for FALHAS requires stoppedForSafety`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val settings = MessagingSettings(context, now = { 10_000L })
        settings.operationalEnabled = true
        settings.paused = false

        // Pausa manual nao e parada de seguranca:
        settings.paused = true
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))

        // Pausa da hora nao e parada de seguranca:
        settings.paused = false
        settings.pauseForGlobalHourlyLimit()
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))

        // Parada real de seguranca:
        assertTrue(settings.pauseForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))
    }

    @Test
    fun `claimOperationalReplyOutcomeIfActive refuses inactive states and deliverOperationalReply evaluates extraPermitted once`() = runBlocking {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val db = newMemoryDb()
        try {
            val settings = MessagingSettings(context, now = { 10_000L })
            settings.operationalEnabled = true
            settings.paused = true
            settings.setListenerConnected(true)
            assertNull(settings.claimOperationalReplyOutcomeIfActive("wa:c1", 10_000L, 1L))
            assertEquals(0, prefs.getInt("op_hour_count", 0))

            settings.paused = false
            val binding = ConversationBinding(
                conversationId = "wa:c1",
                displayLabel = "Ana",
                clientId = "c1",
                paused = false,
                lastSeenAt = 10_000L,
                automationSince = 1_000L,
            )
            db.dao().saveClient(ClientEntity("c1", "Ana", "11999999999"))
            db.dao().saveMessagingBinding(binding)
            val extraCalls = AtomicInteger(0)
            val result = deliverOperationalReply(
                bindings = ConversationBindings(db),
                settings = settings,
                expected = binding,
                conversationId = "wa:c1",
                now = { 10_000L },
                extraPermitted = {
                    extraCalls.incrementAndGet()
                    true
                },
                effect = { SendResult.Sent },
            )
            assertEquals(SendResult.Sent, result)
            assertEquals("extraPermitted deve ser avaliado uma unica vez", 1, extraCalls.get())
            assertEquals(1, prefs.getInt("op_hour_count", 0))
        } finally {
            db.close()
        }
    }

    @Test
    fun `isRedeliverableOperationalOutcome enforces positive allowlist`() {
        assertTrue(isRedeliverableOperationalOutcome(null, snapshotMismatchSeen = true, trayUnreadableSeen = false, unreadableInSend = false))
        assertTrue(isRedeliverableOperationalOutcome(null, snapshotMismatchSeen = false, trayUnreadableSeen = true, unreadableInSend = false))
        assertFalse(isRedeliverableOperationalOutcome(null, snapshotMismatchSeen = false, trayUnreadableSeen = false, unreadableInSend = false))
        assertTrue(isRedeliverableOperationalOutcome(SendResult.Unavailable("Notificação substituída"), false, false, false))
        assertTrue(isRedeliverableOperationalOutcome(SendResult.Unavailable("Notificação atualizada"), false, false, false))
        assertTrue(isRedeliverableOperationalOutcome(SendResult.Unavailable("Notificação indisponível"), false, false, false))
        assertTrue(isRedeliverableOperationalOutcome(SendResult.Unavailable("Vínculo ou autorização alterados"), true, false, false))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Unavailable("Vínculo ou autorização alterados"), false, false, false))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Unavailable("Automação pausada"), true, true, false))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Unavailable("Conversa não vinculada"), true, true, false))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Unavailable("Evento fora do prazo"), true, true, false))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Unavailable("Evento indisponível"), true, true, false))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Unavailable(MessagingSettings.HOURLY_LIMIT_DIAGNOSTIC), true, true, true))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Sent, true, true, true))
        assertFalse(isRedeliverableOperationalOutcome(SendResult.Failed("erro"), true, true, true))
    }

    @Test
    fun `c0 del c1 and bidi sanitization cleans display names warnings and booking titles`() {
        assertEquals("João Silva", contactDisplayName("Jo\u0000ão\u007F\u0085\u009B\u202ESilva"))
        assertNull(sanitizeClientDisplayNameOrNull("wa:12345"))
        assertNull(sanitizeClientDisplayNameOrNull("\u200D\u200D"))
        assertNull(sanitizeClientDisplayNameOrNull("\u0000\u007F\u0085"))
        assertTrue(unsentConfirmationWarningMessage("wa:abc").contains("para cliente "))
        assertTrue(unsentConfirmationWarningMessage("Ana\u0000\u0085Silva").contains("para Ana Silva "))
        assertEquals(
            "Cliente",
            bookingNoticeClientName(
                binding = null,
                client = ClientEntity("c1", "wa:999", "11999999999", nameConfirmed = true),
            ),
        )
        assertEquals(
            "Ana Silva",
            bookingNoticeClientName(
                binding = null,
                client = ClientEntity("c1", "Ana\u0007\u0085Silva", "11999999999", nameConfirmed = true),
            ),
        )
        assertEquals("Novo horário: AnaSilva", BookingAlerts.title(BookingChangeKind.BOOKED, "Ana\u0000\u202ESilva"))
        assertEquals("Novo horário: Ana Silva", BookingAlerts.title(BookingChangeKind.BOOKED, "Ana\u0000\u0085\u202ESilva"))
        assertEquals("Horário cancelado: Cliente", BookingAlerts.title(BookingChangeKind.CANCELLED, "wa:secret"))
    }

    @Test
    fun `recordUnsentConfirmationWarning executes inside NonCancellable`() = runBlocking {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val db = newMemoryDb()
        try {
            db.dao().saveClient(ClientEntity("c1", "Paula Mendes", "11999999999"))
            val settings = MessagingSettings(context, now = { 10_000L }, secretBox = MemorySecretBox())
            val outbox = listOf(OutboxEntity("o-warn-1", "wa:c1", "Confirmado", "confirm:1"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val job = scope.launch {
                    cancel("already-cancelled")
                    recordUnsentConfirmationWarning(db, settings, "c1", outbox)
                }
                job.join()
            } finally {
                scope.cancel()
            }
            assertEquals(1, settings.dismissedConfirmationWarnings.size)
            assertTrue(settings.dismissedConfirmationWarnings.single().message.contains("Paula Mendes"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `operational event dispatcher persists to cache store and resetState clears it`() = runBlocking {
        val dir = File(context.cacheDir, "dcs-disp-${System.nanoTime()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val file = File(dir, FileDispatcherCacheStore.FILE_NAME)
            val store = FileDispatcherCacheStore(
                file,
                dekBox = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX),
                legacySecretBox = MemorySecretBox(prefix = FileDispatcherCacheStore.ENCRYPTED_V1_PREFIX),
            )
            val processed = CompletableDeferred<Unit>()
            val clock = AtomicLong(10_000L)
            val dispatcher = OperationalEventDispatcher(
                scope = scope,
                now = { clock.get() },
                cacheStore = store,
                processAttempt = {
                    processed.complete(Unit)
                    null
                },
            )
            val batch = OperationalBatch(
                identityHash = "wa:" + "a".repeat(64),
                identitySource = OperationalIdentitySource.SHORTCUT,
                displayLabel = "Marcos",
                events = listOf(OperationalEvent("own-key", "Resposta dono", 9_900L, own = true)),
            )
            assertTrue(dispatcher.enqueue(batch, "notif-1"))
            withTimeout(5_000L) { processed.await() }
            withTimeout(5_000L) {
                while (!file.exists()) kotlinx.coroutines.delay(10L)
            }
            assertTrue(file.readText(Charsets.UTF_8).startsWith(FileDispatcherCacheStore.ENCRYPTED_V2_PREFIX))
            dispatcher.resetState()
            assertFalse(file.exists())
            dispatcher.stopAndJoin()
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `operational adapter marks tracksSendStart and unclaims on pre-send cancellation`() = runBlocking {
        val db = newMemoryDb()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            val convId = "wa:" + "b".repeat(64)
            db.dao().enqueue(OutboxEntity("o-adp-cancel", convId, "Resposta", "reply:o-adp-cancel"))
            val batch = OperationalBatch(
                identityHash = convId,
                identitySource = OperationalIdentitySource.SHORTCUT,
                displayLabel = "Cliente",
                events = listOf(OperationalEvent("ev-1", "Oi", 10_000L, own = false)),
            )
            val cancelCause = CancellationException("cancel-before-send")
            val adapter = OperationalAndroidAdapter(
                context = context,
                expected = batch,
                notificationKey = "notif-1",
                currentNotification = { throw cancelCause },
                profileSerial = { 0L },
                authorized = { true },
                deliver = { it() },
                now = { 10_500L },
                eventReceivedAt = mapOf("ev-1" to 10_000L),
            )
            var thrown: CancellationException? = null
            try {
                OutboxDispatcher(db = db, adapter = adapter, now = { 10_500L }).dispatch("o-adp-cancel")
            } catch (e: CancellationException) {
                thrown = e
            }
            assertNotNull(thrown)
            assertEquals("cancel-before-send", thrown!!.message)
            assertTrue(thrown!!.suppressed.isEmpty())
            val row = db.dao().outboxMessage("o-adp-cancel")!!
            assertEquals("PENDING", row.state)
            assertEquals(0, row.attempts)
        } finally {
            db.close()
        }
    }

    @Test
    fun `operational adapter marks trayUnreadable on SecurityException and RemoteException without burning attempts`() = runBlocking {
        val db = newMemoryDb()
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            val convId = "wa:" + "c".repeat(64)
            val batch = OperationalBatch(
                identityHash = convId,
                identitySource = OperationalIdentitySource.SHORTCUT,
                displayLabel = "Cliente",
                events = listOf(OperationalEvent("ev-2", "Oi", 10_000L, own = false)),
            )
            // 1) SecurityException em currentNotification
            db.dao().enqueue(OutboxEntity("o-sec", convId, "Resposta", "reply:o-sec"))
            val secAdapter = OperationalAndroidAdapter(
                context = context,
                expected = batch,
                notificationKey = "notif-2",
                currentNotification = { throw SecurityException("rebind") },
                profileSerial = { 0L },
                authorized = { true },
                deliver = { error("deliver nao pode ser chamado") },
                now = { 10_500L },
                eventReceivedAt = mapOf("ev-2" to 10_000L),
            )
            val secRes = OutboxDispatcher(db = db, adapter = secAdapter, retryUnavailable = true, now = { 10_500L }).dispatch("o-sec")
            assertTrue(secRes is SendResult.Unavailable)
            assertEquals("PENDING", db.dao().outboxMessage("o-sec")!!.state)
            assertEquals(0, db.dao().outboxMessage("o-sec")!!.attempts)

            // 2) RemoteException (DeadObjectException) em profileSerial
            db.dao().enqueue(OutboxEntity("o-rem", convId, "Resposta", "reply:o-rem"))
            val validNotif = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                1,
                null,
                0,
                0,
                0,
                Notification(),
                Process.myUserHandle(),
                10_000L,
            )
            val remAdapter = OperationalAndroidAdapter(
                context = context,
                expected = batch,
                notificationKey = validNotif.key,
                currentNotification = { validNotif },
                profileSerial = { throw DeadObjectException("dead") },
                authorized = { true },
                deliver = { error("deliver nao pode ser chamado") },
                now = { 10_500L },
                eventReceivedAt = mapOf("ev-2" to 10_000L),
            )
            val remRes = OutboxDispatcher(db = db, adapter = remAdapter, retryUnavailable = true, now = { 10_500L }).dispatch("o-rem")
            assertTrue(remRes is SendResult.Unavailable)
            assertEquals("PENDING", db.dao().outboxMessage("o-rem")!!.state)
            assertEquals(0, db.dao().outboxMessage("o-rem")!!.attempts)
        } finally {
            db.close()
        }
    }

    @Test
    fun `outbox dispatcher rethrows cancellation after post-send NonCancellable block`() = runBlocking {
        val db = newMemoryDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            db.dao().saveSettings(BotSettingsEntity(singleton = 1, paused = false))
            db.dao().enqueue(OutboxEntity("o-post-cancel", "wa:c1", "Oi", "reply:o-post-cancel"))
            val nowCalls = AtomicInteger(0)
            lateinit var job: kotlinx.coroutines.Job
            val cancellationSeen = CompletableDeferred<CancellationException?>()
            val dispatcher = OutboxDispatcher(
                db = db,
                adapter = object : MessagingAdapter {
                    override suspend fun send(conversationId: String, body: String): SendResult =
                        SendResult.Unavailable("Notificação substituída")
                },
                retryUnavailable = true,
                now = {
                    if (nowCalls.incrementAndGet() == 2) {
                        // Ocorre dentro de withContext(NonCancellable) pós-envio, após adapter.send() retornar normalmente.
                        job.cancel(CancellationException("cancel-post-send"))
                    }
                    10_500L
                },
            )
            job = scope.launch {
                try {
                    dispatcher.dispatch("o-post-cancel")
                    cancellationSeen.complete(null)
                } catch (cancelled: CancellationException) {
                    cancellationSeen.complete(cancelled)
                }
            }
            val thrown = withTimeout(10_000L) { cancellationSeen.await() }
            assertNotNull("cancelamento durante NonCancellable pós-envio não pode ser engolido", thrown)
            assertEquals("cancel-post-send", thrown!!.message)
            val row = db.dao().outboxMessage("o-post-cancel")!!
            assertEquals("PENDING", row.state)
            assertEquals(1, row.attempts)
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
