package com.barberflow.app.messaging

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Process
import android.provider.Settings
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.security.AlgorithmParameters
import java.security.InvalidKeyException
import java.security.Key
import java.security.KeyPairGenerator
import java.security.ProviderException
import java.security.SecureRandom
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
import java.security.spec.AlgorithmParameterSpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherSpi
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [28], shadows = [OperationalPendingIntentShadow::class])
class KeystoreCacheSweep0585Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val safetyPrefs: SharedPreferences
        get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)

    private fun newAesKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()

    private fun newPublicKey(): Key =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public

    private class InterceptingCipher(
        private val delegate: Cipher,
        private val onInit: (opmode: Int, key: Key) -> Unit = { _, _ -> },
    ) : Cipher(
        object : CipherSpi() {
            override fun engineSetMode(mode: String?) = Unit
            override fun engineSetPadding(padding: String?) = Unit
            override fun engineGetBlockSize(): Int = delegate.blockSize
            override fun engineGetOutputSize(inputLen: Int): Int = delegate.getOutputSize(inputLen)
            override fun engineGetIV(): ByteArray? = delegate.iv
            override fun engineGetParameters(): AlgorithmParameters? = delegate.parameters

            override fun engineInit(opmode: Int, key: Key?, random: SecureRandom?) {
                requireNotNull(key)
                onInit(opmode, key)
                if (opmode == Cipher.ENCRYPT_MODE) {
                    val iv = ByteArray(12).also { (random ?: SecureRandom()).nextBytes(it) }
                    delegate.init(opmode, key, GCMParameterSpec(128, iv), random ?: SecureRandom())
                } else if (random != null) {
                    delegate.init(opmode, key, random)
                } else {
                    delegate.init(opmode, key)
                }
            }

            override fun engineInit(
                opmode: Int,
                key: Key?,
                params: AlgorithmParameterSpec?,
                random: SecureRandom?,
            ) {
                requireNotNull(key)
                onInit(opmode, key)
                when {
                    params != null && random != null -> delegate.init(opmode, key, params, random)
                    params != null -> delegate.init(opmode, key, params)
                    random != null -> delegate.init(opmode, key, random)
                    else -> delegate.init(opmode, key)
                }
            }

            override fun engineInit(
                opmode: Int,
                key: Key?,
                params: AlgorithmParameters?,
                random: SecureRandom?,
            ) {
                requireNotNull(key)
                onInit(opmode, key)
                when {
                    params != null && random != null -> delegate.init(opmode, key, params, random)
                    params != null -> delegate.init(opmode, key, params)
                    random != null -> delegate.init(opmode, key, random)
                    else -> delegate.init(opmode, key)
                }
            }

            override fun engineUpdateAAD(src: ByteArray, offset: Int, len: Int) {
                delegate.updateAAD(src, offset, len)
            }

            override fun engineUpdate(input: ByteArray?, inputOffset: Int, inputLen: Int): ByteArray? =
                delegate.update(input ?: ByteArray(0), inputOffset, inputLen)

            override fun engineUpdate(
                input: ByteArray?,
                inputOffset: Int,
                inputLen: Int,
                output: ByteArray?,
                outputOffset: Int,
            ): Int = delegate.update(input ?: ByteArray(0), inputOffset, inputLen, output ?: ByteArray(0), outputOffset)

            override fun engineDoFinal(input: ByteArray?, inputOffset: Int, inputLen: Int): ByteArray =
                delegate.doFinal(input ?: ByteArray(0), inputOffset, inputLen)

            override fun engineDoFinal(
                input: ByteArray?,
                inputOffset: Int,
                inputLen: Int,
                output: ByteArray?,
                outputOffset: Int,
            ): Int = delegate.doFinal(input ?: ByteArray(0), inputOffset, inputLen, output ?: ByteArray(0), outputOffset)
        },
        delegate.provider,
        delegate.algorithm,
    )

    private class FakeKeyStoreBridge(
        @Volatile var initialKey: Key? = null,
        @Volatile var aliasPresentWhenNull: Boolean = false,
    ) : AndroidKeyStoreBridge {
        @Volatile var currentKey: Key? = initialKey
        val openCalls = AtomicInteger(0)
        val getKeyCalls = AtomicInteger(0)
        val containsAliasCalls = AtomicInteger(0)
        val deleteCalls = AtomicInteger(0)
        val generateCalls = AtomicInteger(0)
        val encryptInitCalls = AtomicInteger(0)
        val decryptInitCalls = AtomicInteger(0)

        @Volatile var onOpenKeyStore: (() -> Unit)? = null
        @Volatile var onGetKey: ((String) -> Key?)? = null
        @Volatile var onContainsAlias: ((String) -> Boolean)? = null
        @Volatile var onDeleteEntry: ((String) -> Unit)? = null
        @Volatile var onGenerateKey: ((String) -> SecretKey)? = null
        @Volatile var onEncryptInit: ((Key) -> Unit)? = null
        @Volatile var onDecryptInit: ((Key) -> Unit)? = null

        override fun openKeyStore(): KeyStoreHandle {
            openCalls.incrementAndGet()
            onOpenKeyStore?.invoke()
            return object : KeyStoreHandle {
                override fun getKey(alias: String): Key? {
                    getKeyCalls.incrementAndGet()
                    return onGetKey?.invoke(alias) ?: currentKey
                }

                override fun containsAlias(alias: String): Boolean {
                    containsAliasCalls.incrementAndGet()
                    return onContainsAlias?.invoke(alias) ?: (currentKey != null || aliasPresentWhenNull)
                }

                override fun deleteEntry(alias: String) {
                    deleteCalls.incrementAndGet()
                    onDeleteEntry?.invoke(alias)
                    currentKey = null
                    aliasPresentWhenNull = false
                }
            }
        }

        override fun generateKey(alias: String): SecretKey {
            generateCalls.incrementAndGet()
            val generated = onGenerateKey?.invoke(alias)
                ?: KeyGenerator.getInstance("AES").apply { init(256, SecureRandom()) }.generateKey()
            currentKey = generated
            aliasPresentWhenNull = false
            return generated
        }

        override fun createCipher(): Cipher {
            val delegate = Cipher.getInstance("AES/GCM/NoPadding")
            return InterceptingCipher(
                delegate = delegate,
                onInit = { opmode, key ->
                    if (opmode == Cipher.ENCRYPT_MODE) {
                        encryptInitCalls.incrementAndGet()
                        onEncryptInit?.invoke(key)
                    } else {
                        decryptInitCalls.incrementAndGet()
                        onDecryptInit?.invoke(key)
                    }
                },
            )
        }
    }

    private fun newSecretBox(
        bridge: AndroidKeyStoreBridge,
        useTestEphemeralFallback: Boolean = false,
        tag: String = TEST_TAG,
    ): AndroidKeyStoreSecretBox = AndroidKeyStoreSecretBox(
        keyAlias = TEST_ALIAS,
        aad = TEST_AAD,
        tag = tag,
        encryptFailureMessage = "falha ao cifrar",
        keyStoreUnavailableMessage = "keystore indisponivel",
        keyStoreBridge = bridge,
        useTestEphemeralFallback = useTestEphemeralFallback,
    )

    @SuppressLint("NewApi")
    private fun instantiateApi33KeyStoreException(
        errorCode: Int,
        message: String = "segredo_keystore",
    ): android.security.KeyStoreException {
        val cls = android.security.KeyStoreException::class.java
        val twoArg = cls.declaredConstructors.firstOrNull {
            it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == String::class.java
        }
        if (twoArg != null) {
            twoArg.isAccessible = true
            return twoArg.newInstance(errorCode, message) as android.security.KeyStoreException
        }
        val threeArg = cls.declaredConstructors.firstOrNull {
            it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == String::class.java &&
                it.parameterTypes[2] == Int::class.javaPrimitiveType
        }
        checkNotNull(threeArg) { "Construtor de android.security.KeyStoreException não encontrado" }
        threeArg.isAccessible = true
        return threeArg.newInstance(errorCode, message, 0) as android.security.KeyStoreException
    }

    @SuppressLint("NewApi")
    private fun findApi33KeyStoreException(
        predicate: (android.security.KeyStoreException) -> Boolean,
        description: String,
    ): Pair<Int, android.security.KeyStoreException> {
        val candidates = listOf(18, 2, 7, 4, 3, 6, 16, 17, 22, 23, 24, 25, 26, -26, -31, -41, -48, -1000) +
            (1..40).toList() +
            (-100..-1).toList()
        for (code in candidates) {
            val candidate = runCatching { instantiateApi33KeyStoreException(code) }.getOrNull() ?: continue
            if (predicate(candidate)) return code to candidate
        }
        error("Nenhum android.security.KeyStoreException encontrado para: $description")
    }

    private data class RecordedWrite(
        val snapshot: DispatcherCacheSnapshot,
        val capturedEpoch: Long,
        val accepted: Boolean,
        val threadName: String,
    )

    private class FakeDispatcherCacheStore : DispatcherCacheStore {
        private val epoch = AtomicLong(0L)
        val writes = CopyOnWriteArrayList<RecordedWrite>()
        val blockNextWrite = AtomicBoolean(false)
        val writeStarted = CountDownLatch(1)
        val writeRelease = CountDownLatch(1)

        override fun currentClearEpoch(): Long = epoch.get()

        override fun read(): DispatcherCacheSnapshot = DispatcherCacheSnapshot.EMPTY

        override fun write(snapshot: DispatcherCacheSnapshot, capturedEpoch: Long): Boolean {
            if (blockNextWrite.compareAndSet(true, false)) {
                writeStarted.countDown()
                writeRelease.await(10L, TimeUnit.SECONDS)
            }
            val accepted = epoch.get() == capturedEpoch
            writes.add(
                RecordedWrite(
                    snapshot = snapshot,
                    capturedEpoch = capturedEpoch,
                    accepted = accepted,
                    threadName = Thread.currentThread().name,
                ),
            )
            return accepted
        }

        override fun clear(): Boolean {
            epoch.incrementAndGet()
            return true
        }
    }

    private fun operationalBatch(
        conversationId: String,
        eventKey: String,
        at: Long,
        own: Boolean = true,
    ): OperationalBatch = OperationalBatch(
        identityHash = conversationId,
        identitySource = OperationalIdentitySource.SHORTCUT,
        displayLabel = "Marcos",
        events = listOf(OperationalEvent(eventKey, "Ok, aguardamos", at, own = own)),
    )

    private fun ownerSbn(
        at: Long,
        shortcut: String,
        clientBody: String,
        ownerBody: String,
        id: Int,
    ): StatusBarNotification {
        val self = Person.Builder().setName("Barbearia").setKey("self").build()
        val peer = Person.Builder().setName("Cliente").setKey("peer-$shortcut").build()
        val notification = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(
                Notification.MessagingStyle(self)
                    .setGroupConversation(false)
                    .addMessage(Notification.MessagingStyle.Message(clientBody, at - 500L, peer))
                    .addMessage(Notification.MessagingStyle.Message(ownerBody, at, self)),
            )
            .build()
        return StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            id,
            null,
            0,
            0,
            0,
            notification,
            Process.myUserHandle(),
            at,
        )
    }

    private fun replySbn(
        id: Int,
        shortcut: String,
        body: String,
        at: Long,
        actionName: String,
    ): StatusBarNotification {
        val self = Person.Builder().setName("Barbearia").setKey("self").build()
        val peer = Person.Builder().setName("Thiago Barros").setKey("peer-$shortcut").build()
        val pending = PendingIntent.getBroadcast(context, id, Intent(actionName), PendingIntent.FLAG_UPDATE_CURRENT)
        shadowOf(pending).setCreatorPackage("com.whatsapp.w4b")
        val replyAction = Notification.Action.Builder(null, "Responder", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .addRemoteInput(RemoteInput.Builder("reply").build())
            .build()
        val notification = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .addAction(replyAction)
            .setStyle(
                Notification.MessagingStyle(self)
                    .setGroupConversation(false)
                    .addMessage(Notification.MessagingStyle.Message(body, at, peer)),
            )
            .build()
        return StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            id,
            null,
            0,
            0,
            0,
            notification,
            Process.myUserHandle(),
            at,
        )
    }

    private fun activateDevice(): File {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        val keysDir = File(context.cacheDir, "bf-0585-keys-${System.nanoTime()}").apply { mkdirs() }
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

    private fun seedBarbershopDb(db: AppDatabase, chatId: String, now: Long) = runBlocking {
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = true))
        dao.saveClient(ClientEntity("client-bf-0585", "Thiago Barros", ""))
        dao.saveService(ServiceEntity("cut", "Corte", 30, 1990))
        dao.saveProfessional(ProfessionalEntity("barber", "João"))
        for (day in 1..7) {
            dao.saveWorkingHours(WorkingHoursEntity("day-$day", "barber", day, 0, 24 * 60))
        }
        val bindings = ConversationBindings(db)
        bindings.observe(chatId, "Thiago Barros", now - 30_000L)
        assertTrue(bindings.link(chatId, "client-bf-0585"))
        assertTrue(bindings.resume(chatId, 0))
    }

    private fun isFromLateTraySweep(): Boolean {
        val stack = Thread.currentThread().stackTrace
        return stack.none { it.methodName == "onListenerConnected" } &&
            stack.any {
                it.methodName == "readActiveNotificationsOrNull" ||
                    (it.className.contains("WhatsAppNotificationService") && it.className.contains("scheduleTraySweep"))
            }
    }

    // ---------- 1) Keystore recovery e fail-closed ----------

    @Test(timeout = 15_000)
    fun `encrypt recovers once from recoverable getKey errors non SecretKey and orphan alias`() {
        val recoverableErrors = listOf(
            UnrecoverableKeyException("unrecoverable key"),
            UnrecoverableEntryException("unrecoverable entry"),
            java.security.KeyStoreException("keystore broken"),
            InvalidKeyException("invalid key"),
            ProviderException("provider broken"),
        )
        for (failure in recoverableErrors) {
            var failOnce = true
            val bridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
                onGetKey = {
                    if (failOnce) {
                        failOnce = false
                        throw failure
                    }
                    currentKey
                }
            }
            val box = newSecretBox(bridge)
            val cipherText = box.encrypt("aviso-barbearia")
            assertNotNull("esperava recuperacao para ${failure.javaClass.simpleName}", cipherText)
            assertEquals("aviso-barbearia", box.decrypt(cipherText!!))
            assertEquals(1, bridge.deleteCalls.get())
            assertEquals(1, bridge.generateCalls.get())
        }

        // Entrada existente não-SecretKey (PublicKey) -> deleteEntry + generateKey uma única vez.
        val nonSecretBridge = FakeKeyStoreBridge(initialKey = newPublicKey())
        val nonSecretBox = newSecretBox(nonSecretBridge)
        val encryptedNonSecret = nonSecretBox.encrypt("ok-non-secret")
        assertNotNull(encryptedNonSecret)
        assertEquals("ok-non-secret", nonSecretBox.decrypt(encryptedNonSecret!!))
        assertEquals(1, nonSecretBridge.deleteCalls.get())
        assertEquals(1, nonSecretBridge.generateCalls.get())

        // getKey == null com alias presente -> deleteEntry + generateKey uma única vez.
        val orphanAliasBridge = FakeKeyStoreBridge(initialKey = null, aliasPresentWhenNull = true)
        val orphanBox = newSecretBox(orphanAliasBridge)
        val encryptedOrphan = orphanBox.encrypt("ok-orphan")
        assertNotNull(encryptedOrphan)
        assertEquals("ok-orphan", orphanBox.decrypt(encryptedOrphan!!))
        assertEquals(1, orphanAliasBridge.containsAliasCalls.get())
        assertEquals(1, orphanAliasBridge.deleteCalls.get())
        assertEquals(1, orphanAliasBridge.generateCalls.get())
    }

    @Test(timeout = 15_000)
    fun `encrypt recovers once on invalidated key and never deletes in decrypt or on AEAD error`() {
        val staleKey = newAesKey()
        val bridge = FakeKeyStoreBridge(initialKey = staleKey).apply {
            onEncryptInit = { key ->
                if (key === staleKey) throw KeyPermanentlyInvalidatedException("invalidated")
            }
        }
        val box = newSecretBox(bridge)
        val cipherText = box.encrypt("confirmacao-corte")
        assertNotNull(cipherText)
        assertEquals("confirmacao-corte", box.decrypt(cipherText!!))
        assertEquals(1, bridge.deleteCalls.get())
        assertEquals(1, bridge.generateCalls.get())
        assertEquals(2, bridge.encryptInitCalls.get())

        // Se a chave recém-gerada também falhar no encryptInit, não pode repetir delete+generate.
        val alwaysInvalid = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onEncryptInit = { throw KeyPermanentlyInvalidatedException("still-invalid") }
        }
        assertNull(newSecretBox(alwaysInvalid).encrypt("nao-loopa"))
        assertEquals(1, alwaysInvalid.deleteCalls.get())
        assertEquals(1, alwaysInvalid.generateCalls.get())
        assertEquals(2, alwaysInvalid.encryptInitCalls.get())

        // AEADBadTagException / IllegalStateException não apagam chave.
        val nonRecoverable = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onEncryptInit = { throw AEADBadTagException("tag-mismatch") }
        }
        assertNull(newSecretBox(nonRecoverable).encrypt("sem-delete"))
        assertEquals(0, nonRecoverable.deleteCalls.get())
        assertEquals(0, nonRecoverable.generateCalls.get())

        // decrypt() nunca chama deleteEntry nem generateKey.
        val decryptBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onGetKey = { throw UnrecoverableKeyException("decrypt-fail") }
        }
        val thrown = runCatching { newSecretBox(decryptBridge).decrypt(cipherText) }.exceptionOrNull()
        assertNotNull(thrown)
        assertEquals(0, decryptBridge.deleteCalls.get())
        assertEquals(0, decryptBridge.generateCalls.get())
    }

    @Test(timeout = 15_000)
    fun `encrypt retry generateKey failure fails closed without PII and supports test ephemeral fallback`() {
        val nomeCliente = "Carlos_PII_0585"
        val staleKey = newAesKey()
        val noFallbackBridge = FakeKeyStoreBridge(initialKey = staleKey).apply {
            onDeleteEntry = { throw java.security.KeyStoreException("del:$nomeCliente") }
            onEncryptInit = { key ->
                if (key === staleKey) throw KeyPermanentlyInvalidatedException("init:$nomeCliente")
            }
            onGenerateKey = { throw ProviderException("gen:$nomeCliente") }
        }
        ShadowLog.clear()
        assertNull(newSecretBox(noFallbackBridge, useTestEphemeralFallback = false, tag = "KeyStoreRetry0585").encrypt(nomeCliente))
        assertEquals(1, noFallbackBridge.deleteCalls.get())
        assertEquals(1, noFallbackBridge.generateCalls.get())
        assertEquals(1, noFallbackBridge.encryptInitCalls.get())
        val logs = ShadowLog.getLogsForTag("KeyStoreRetry0585").map { it.msg.orEmpty() }
        assertTrue(logs.any { it.contains("falha ao remover alias do AndroidKeyStore") && it.contains("KeyStoreException") })
        assertTrue(logs.any { it.contains("keystore indisponivel") && it.contains("ProviderException") })
        assertTrue(logs.none { it.contains("falha ao cifrar") })
        assertTrue("logs não podem vazar PII", logs.none { it.contains(nomeCliente) })

        val staleFallback = newAesKey()
        val initKeys = ArrayList<Key>()
        val fallbackBridge = FakeKeyStoreBridge(initialKey = staleFallback).apply {
            onEncryptInit = { key ->
                initKeys.add(key)
                if (key === staleFallback) throw KeyPermanentlyInvalidatedException("stale")
            }
            onGenerateKey = { throw ProviderException("gen-failed") }
        }
        val fallbackBox = newSecretBox(fallbackBridge, useTestEphemeralFallback = true, tag = "KeyStoreRetryFb0585")
        val encrypted = fallbackBox.encrypt("valor-efemero")
        assertNotNull(encrypted)
        assertEquals(2, initKeys.size)
        assertNotSame(staleFallback, initKeys[1])
        fallbackBridge.onOpenKeyStore = { throw java.security.KeyStoreException("keystore-down") }
        assertEquals("valor-efemero", fallbackBox.decrypt(encrypted!!))
    }

    @Test(timeout = 15_000)
    fun `api 28 blocks deleteEntry and generateKey for UserNotAuthenticatedException including cause depth and cycle`() {
        val directGet = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onGetKey = { throw UserNotAuthenticatedException("auth-direct-get") }
        }
        assertNull(newSecretBox(directGet).encrypt("texto"))
        assertEquals(0, directGet.deleteCalls.get())
        assertEquals(0, directGet.generateCalls.get())

        val directEnc = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onEncryptInit = { throw UserNotAuthenticatedException("auth-direct-enc") }
        }
        assertNull(newSecretBox(directEnc).encrypt("texto"))
        assertEquals(0, directEnc.deleteCalls.get())
        assertEquals(0, directEnc.generateCalls.get())

        // Profundidade 8 (alcançada pelo teto MAX_CAUSE_CHAIN_DEPTH = 8): bloqueia.
        var depth8: Throwable = UserNotAuthenticatedException("depth-8")
        repeat(7) { depth8 = java.security.KeyStoreException("wrap-$it", depth8) }
        val depth8Bridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onGetKey = { throw depth8 }
        }
        assertNull(newSecretBox(depth8Bridge).encrypt("texto"))
        assertEquals(0, depth8Bridge.deleteCalls.get())
        assertEquals(0, depth8Bridge.generateCalls.get())

        // Profundidade 9 (além do teto): recupera normalmente.
        var depth9: Throwable = UserNotAuthenticatedException("depth-9")
        repeat(8) { depth9 = java.security.KeyStoreException("wrap-$it", depth9) }
        var failOnceDepth9 = true
        val depth9Bridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onGetKey = {
                if (failOnceDepth9) {
                    failOnceDepth9 = false
                    throw depth9
                }
                currentKey
            }
        }
        assertNotNull(newSecretBox(depth9Bridge).encrypt("texto"))
        assertEquals(1, depth9Bridge.deleteCalls.get())
        assertEquals(1, depth9Bridge.generateCalls.get())

        // Ciclo na cadeia de causas sem UserNotAuthenticatedException: termina sem StackOverflow e recupera.
        val cyclicA = object : java.security.KeyStoreException("cycle-a") {
            override val cause: Throwable get() = cyclicTarget
            lateinit var cyclicTarget: Throwable
        }
        val cyclicB = java.security.KeyStoreException("cycle-b", cyclicA)
        cyclicA.cyclicTarget = cyclicB
        var failOnceCycle = true
        val cycleBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onGetKey = {
                if (failOnceCycle) {
                    failOnceCycle = false
                    throw cyclicA
                }
                currentKey
            }
        }
        assertNotNull(newSecretBox(cycleBridge).encrypt("texto"))
        assertEquals(1, cycleBridge.deleteCalls.get())
        assertEquals(1, cycleBridge.generateCalls.get())
    }

    @Test(timeout = 15_000)
    @Config(sdk = [33])
    @SuppressLint("NewApi")
    fun `api 33 blocks transient and auth KeyStoreException and recovers permanent KeyStoreException`() {
        val transientEx = findApi33KeyStoreException({ it.isTransientFailure }, "isTransientFailure").second
        val authEx = findApi33KeyStoreException({ it.requiresUserAuthentication() }, "requiresUserAuthentication").second
        val (permanentRawCode, permanentEx) = findApi33KeyStoreException(
            { !it.isTransientFailure && !it.requiresUserAuthentication() },
            "permanent",
        )

        val blockedCases = listOf(
            transientEx,
            java.security.KeyStoreException("wrap-transient", transientEx),
            ProviderException("wrap-transient-provider", transientEx),
            authEx,
            java.security.KeyStoreException("wrap-auth", authEx),
            ProviderException("wrap-auth-provider", authEx),
            UserNotAuthenticatedException("api33-direct-auth"),
        )
        for (blocked in blockedCases) {
            val getBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
                onGetKey = { throw blocked }
            }
            assertNull(newSecretBox(getBridge).encrypt("texto"))
            assertEquals(0, getBridge.deleteCalls.get())
            assertEquals(0, getBridge.generateCalls.get())

            val encBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
                onEncryptInit = { throw blocked }
            }
            assertNull(newSecretBox(encBridge).encrypt("texto"))
            assertEquals(0, encBridge.deleteCalls.get())
            assertEquals(0, encBridge.generateCalls.get())
        }

        // Permanente: direta e embrulhada devem recuperar com 1 deleteEntry + 1 generateKey em getKey e encryptInit.
        val recoverableCases = listOf(
            permanentEx,
            java.security.KeyStoreException("wrap-permanent", permanentEx),
            ProviderException("wrap-permanent-provider", permanentEx),
        )
        for (recoverable in recoverableCases) {
            var failOnceGet = true
            val getBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
                onGetKey = {
                    if (failOnceGet) {
                        failOnceGet = false
                        throw recoverable
                    }
                    currentKey
                }
            }
            assertNotNull(newSecretBox(getBridge).encrypt("texto-get-ok"))
            assertEquals(1, getBridge.deleteCalls.get())
            assertEquals(1, getBridge.generateCalls.get())

            val staleKey = newAesKey()
            val encBridge = FakeKeyStoreBridge(initialKey = staleKey).apply {
                onEncryptInit = { key ->
                    if (key === staleKey) throw recoverable
                }
            }
            assertNotNull(newSecretBox(encBridge).encrypt("texto-enc-ok"))
            assertEquals(1, encBridge.deleteCalls.get())
            assertEquals(1, encBridge.generateCalls.get())
        }

        // Permanente embrulhando auth na cadeia de causas continua fail-closed.
        val permanentWrappingAuth = instantiateApi33KeyStoreException(permanentRawCode, "perm-wrap-auth").apply {
            initCause(authEx)
        }
        assertFalse(permanentWrappingAuth.isTransientFailure)
        assertFalse(permanentWrappingAuth.requiresUserAuthentication())
        val wrappedAuthGetBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onGetKey = { throw permanentWrappingAuth }
        }
        assertNull(newSecretBox(wrappedAuthGetBridge).encrypt("texto"))
        assertEquals(0, wrappedAuthGetBridge.deleteCalls.get())
        assertEquals(0, wrappedAuthGetBridge.generateCalls.get())
        val wrappedAuthEncBridge = FakeKeyStoreBridge(initialKey = newAesKey()).apply {
            onEncryptInit = { throw permanentWrappingAuth }
        }
        assertNull(newSecretBox(wrappedAuthEncBridge).encrypt("texto"))
        assertEquals(0, wrappedAuthEncBridge.deleteCalls.get())
        assertEquals(0, wrappedAuthEncBridge.generateCalls.get())
    }

    @Test(timeout = 20_000)
    fun `concurrent encrypt calls serialize recovery under keyLock with at most one regeneration`() {
        val staleKey = newAesKey()
        val bridge = FakeKeyStoreBridge(initialKey = staleKey).apply {
            onEncryptInit = { key ->
                if (key === staleKey) {
                    Thread.sleep(30L)
                    throw KeyPermanentlyInvalidatedException("stale-concurrent")
                }
            }
        }
        val box = newSecretBox(bridge)
        val threads = 6
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val futures = (0 until threads).map { idx ->
                pool.submit<String?> {
                    start.await(5L, TimeUnit.SECONDS)
                    box.encrypt("msg-$idx")
                }
            }
            start.countDown()
            val results = futures.map { it.get(10L, TimeUnit.SECONDS) }
            assertTrue(results.all { it != null })
            assertEquals(1, bridge.deleteCalls.get())
            assertEquals(1, bridge.generateCalls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------- 2) clearEpoch capturado no enqueue() + persistJob UNDISPATCHED ----------

    @Test(timeout = 20_000)
    fun `pre clear enqueue snapshot is rejected by store even when clear runs before flush`() = runBlocking {
        val store = FakeDispatcherCacheStore().apply {
            blockNextWrite.set(true)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { 10_000L },
            cacheStore = store,
            processAttempt = { null },
        )
        try {
            // Enfileira 1º lote para segurar a thread de persistência no write bloqueado.
            assertTrue(dispatcher.enqueue(operationalBatch("wa:" + "1".repeat(64), "ev-1", 9_500L), "k-1"))
            assertTrue("primeiro write deve ter iniciado", store.writeStarted.await(5L, TimeUnit.SECONDS))

            // Enfileira 2º lote ANTES de clear() (epoch ainda é 0).
            assertTrue(dispatcher.enqueue(operationalBatch("wa:" + "2".repeat(64), "ev-2", 9_600L), "k-2"))

            // clear() externo avança epoch para 1 antes de flushPersistSnapshot() rodar para o 2º lote.
            assertTrue(store.clear())
            assertEquals(1L, store.currentClearEpoch())

            store.writeRelease.countDown()
            dispatcher.stopAndJoin()

            // A escrita do 2º lote deve ter carregado capturedEpoch = 0 (epoch do enqueue), logo foi rejeitada.
            assertTrue(store.writes.size >= 2)
            assertEquals(0L, store.writes[1].capturedEpoch)
            assertFalse("snapshot pré-clear não pode ser aceito após clear()", store.writes[1].accepted)
        } finally {
            store.writeRelease.countDown()
            scope.cancel()
        }
    }

    @Test(timeout = 20_000)
    fun `enqueue after external clear captures new clearEpoch and persists`() = runBlocking {
        val store = FakeDispatcherCacheStore()
        assertTrue(store.clear())
        assertEquals(1L, store.currentClearEpoch())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { 20_000L },
            cacheStore = store,
            processAttempt = { null },
        )
        try {
            assertTrue(dispatcher.enqueue(operationalBatch("wa:" + "3".repeat(64), "ev-3", 19_500L), "k-3"))
            dispatcher.stopAndJoin()
            assertEquals(1, store.writes.size)
            assertEquals(1L, store.writes.single().capturedEpoch)
            assertTrue(store.writes.single().accepted)
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 20_000)
    fun `onDestroy does not block main thread and UNDISPATCHED persistJob flushes final snapshot in IO`() = runBlocking {
        MessagingSettings(context).apply {
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val store = FakeDispatcherCacheStore().apply {
            blockNextWrite.set(true)
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java)
        val service = controller.get()
        service.cacheStoreProvider = { store }
        service.profileSerialProvider = { 7L }
        service.activeNotificationsProvider = { emptyArray() }
        controller.create()

        val now = System.currentTimeMillis()
        val sbn1 = ownerSbn(at = now - 2_000L, shortcut = "chat-bf-d1", clientBody = "oi 1", ownerBody = "resp 1", id = 1)
        val sbn2 = ownerSbn(at = now - 1_000L, shortcut = "chat-bf-d2", clientBody = "oi 2", ownerBody = "resp 2", id = 2)
        val chat2Id = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbn2.notification)).identityHash
        val persistJob = checkNotNull(service.currentPersistJobForTest())
        val callerThreadName = Thread.currentThread().name

        service.onNotificationPosted(sbn1)
        assertTrue("primeira escrita devia iniciar em IO", store.writeStarted.await(5L, TimeUnit.SECONDS))
        service.onNotificationPosted(sbn2)

        controller.destroy()
        assertFalse("onDestroy não pode bloquear aguardando o flush em IO", persistJob.isCompleted)

        store.writeRelease.countDown()
        withTimeout(5_000L) { persistJob.join() }

        assertEquals(2, store.writes.size)
        assertTrue(store.writes.all { it.accepted })
        assertNotEquals(callerThreadName, store.writes.last().threadName)
        assertTrue(store.writes.last().snapshot.ownConversations.any { it.id == chat2Id })
    }

    // ---------- 3) Teto de scheduleTraySweep (por snapshot e global) ----------

    @Test(timeout = 60_000)
    fun `scheduleTraySweep caps repeated unreadable retries for same snapshot and resets on new snapshot`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also {
            it.openHelper.writableDatabase
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val now = System.currentTimeMillis()
            val sbn1 = replySbn(91, "chat-sweep-cap", "oi 1", now - 2_000L, "local.test.bf0585.sweep1")
            val chatId = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbn1.notification)).identityHash
            seedBarbershopDb(db, chatId, now)

            val service = controller.get()
            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(20L, 40L)
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            val sweepReads = AtomicInteger(0)
            service.activeNotificationsProvider = {
                if (isFromLateTraySweep()) {
                    sweepReads.incrementAndGet()
                    arrayOf(sbn1)
                } else {
                    null
                }
            }

            service.onNotificationPosted(sbn1)
            withTimeout(20_000L) {
                while (settings.lastDiagnostic != TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC) {
                    delay(20L)
                }
            }
            delay(250L)
            // Com delays.size = 2, no máximo 2 ciclos de sweep para o mesmo snapshot.
            assertEquals(2, sweepReads.get())
            assertEquals(TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC, settings.lastDiagnostic)

            // Snapshot NOVO na mesma conversa (novo eventKey) ganha orçamento novo e volta a ler a bandeja.
            settings.diagnostic("Limpo")
            val sbn2 = replySbn(91, "chat-sweep-cap", "oi 2", now - 500L, "local.test.bf0585.sweep1")
            service.activeNotificationsProvider = {
                if (isFromLateTraySweep()) {
                    sweepReads.incrementAndGet()
                    arrayOf(sbn2)
                } else {
                    null
                }
            }
            service.onNotificationPosted(sbn2)
            withTimeout(15_000L) {
                while (sweepReads.get() < 3) {
                    delay(20L)
                }
            }
            assertTrue("snapshot novo deve acionar novo sweep", sweepReads.get() >= 3)
        } finally {
            controller.destroy()
            db.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
            File(context.noBackupFilesDir, "activation.v1").delete()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `scheduleTraySweep global brake stops after MAX_GLOBAL_CONSECUTIVE_SWEEPS and resets on reconnect`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also {
            it.openHelper.writableDatabase
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(10L, 20L)
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            val sweepReads = AtomicInteger(0)
            val now = System.currentTimeMillis()
            val totalDistinct = WhatsAppNotificationService.MAX_GLOBAL_CONSECUTIVE_SWEEPS + 2

            for (i in 1..totalDistinct) {
                val sbn = replySbn(200 + i, "chat-global-$i", "msg $i", now - 2_000L + i, "local.test.bf0585.global.$i")
                val before = sweepReads.get()
                service.activeNotificationsProvider = {
                    if (isFromLateTraySweep()) {
                        sweepReads.incrementAndGet()
                        emptyArray()
                    } else {
                        null
                    }
                }
                if (i > WhatsAppNotificationService.MAX_GLOBAL_CONSECUTIVE_SWEEPS) {
                    settings.diagnostic("Limpo")
                }
                service.onNotificationPosted(sbn)
                if (i <= WhatsAppNotificationService.MAX_GLOBAL_CONSECUTIVE_SWEEPS) {
                    withTimeout(15_000L) {
                        while (sweepReads.get() == before) {
                            delay(10L)
                        }
                    }
                } else {
                    withTimeout(15_000L) {
                        while (settings.lastDiagnostic != TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC) {
                            delay(10L)
                        }
                    }
                    delay(120L)
                }
            }
            assertEquals(
                "freio global deve parar após MAX_GLOBAL_CONSECUTIVE_SWEEPS",
                WhatsAppNotificationService.MAX_GLOBAL_CONSECUTIVE_SWEEPS,
                sweepReads.get(),
            )
            assertEquals(TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC, settings.lastDiagnostic)

            // Reconexão (cancelTraySweep) reseta o freio global.
            settings.diagnostic("Reconexao")
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()
            val afterReconnect = replySbn(500, "chat-after-reconn", "oi", now + 100L, "local.test.bf0585.reconn")
            val readsBeforeReconnect = sweepReads.get()
            service.activeNotificationsProvider = {
                if (isFromLateTraySweep()) {
                    sweepReads.incrementAndGet()
                    emptyArray()
                } else {
                    null
                }
            }
            service.onNotificationPosted(afterReconnect)
            withTimeout(15_000L) {
                while (sweepReads.get() == readsBeforeReconnect) {
                    delay(10L)
                }
            }
            assertEquals(readsBeforeReconnect + 1, sweepReads.get())
        } finally {
            controller.destroy()
            db.close()
            settings.setListenerConnected(false)
            settings.clearLocalData()
            ActivationRuntime.resetForTest()
            File(context.noBackupFilesDir, "activation.v1").delete()
            keysDir.deleteRecursively()
        }
    }

    // ---------- 4) Poda global de op_chat_pause_reason_* ----------

    @Test(timeout = 30_000)
    fun `op_chat_pause_reason prune removes orphan and expired keys while keeping active hourly window`() {
        val settings = MessagingSettings(context).apply {
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val base = 10_000_000L
        val chat = "chat-prune-hourly"
        val digest = NotificationParser.digest(chat)
        val orphanKey = "op_chat_pause_reason_orphan_digest"

        for (n in 0 until MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES) {
            val at = base + (n / 10) * 60_000L + n % 10
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chat, at),
            )
        }
        assertEquals(
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT,
            settings.claimOperationalReplyOutcome(chat, base + 300_000L),
        )
        assertTrue(safetyPrefs.edit().putString(orphanKey, "motivo órfão").commit())
        assertTrue(safetyPrefs.contains(orphanKey))

        // Aos 30 min: chave órfã é podada; janela horária ainda ativa preserva o motivo.
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("other-chat", base + 30 * 60_000L),
        )
        assertFalse("chave órfã deve ser podada no próximo claim ALLOWED", safetyPrefs.contains(orphanKey))
        assertEquals(
            MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON,
            settings.conversationPauseReason(chat),
        )

        // Em >= 1 h: janela horária expira e o motivo é podado.
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("other-chat", base + MessagingSettings.HOUR_WINDOW_MS),
        )
        assertNull(settings.conversationPauseReason(chat))
        assertFalse(safetyPrefs.contains("op_chat_pause_reason_$digest"))
    }

    @Test(timeout = 30_000)
    fun `op_chat_pause_reason prune respects clock rollback and clears only resumed conversation on generation bump`() {
        val settings = MessagingSettings(context).apply {
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val base = 20_000_000L
        val chatMin = "chat-rb-min"
        val chatHour = "chat-rb-hour"
        val chatMinOnly = "chat-rb-min-only"
        val digestMinOnly = NotificationParser.digest(chatMinOnly)

        repeat(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES) { index ->
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chatMin, base + index, generation = 1L),
            )
        }
        assertEquals(
            OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT,
            settings.claimOperationalReplyOutcome(chatMin, base + 1_000L, generation = 1L),
        )

        for (n in 0 until MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES) {
            val at = base + (n / 10) * 60_000L + n % 10
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chatHour, at, generation = 1L),
            )
        }
        assertEquals(
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT,
            settings.claimOperationalReplyOutcome(chatHour, base + 300_000L, generation = 1L),
        )

        assertTrue(
            safetyPrefs.edit()
                .putLong("op_window_$digestMinOnly", base)
                .putInt("op_count_$digestMinOnly", MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES)
                .putString("op_chat_pause_reason_$digestMinOnly", MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON)
                .commit(),
        )

        // Recuo de relógio: nada é podado prematuramente.
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("other-rb", base - 5_000_000L, generation = 1L),
        )
        assertEquals(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON, settings.conversationPauseReason(chatMin))
        assertEquals(MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON, settings.conversationPauseReason(chatHour))
        assertEquals(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON, settings.conversationPauseReason(chatMinOnly))

        // Retomada explícita limpa só o motivo da própria conversa.
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome(chatHour, base + 360_000L, generation = 2L),
        )
        assertNull(settings.conversationPauseReason(chatHour))
        assertEquals(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON, settings.conversationPauseReason(chatMin))
        assertEquals(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON, settings.conversationPauseReason(chatMinOnly))

        // Após 10 min sem janela horária, motivo da conversa só-minuto é podado.
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("other-after", base + 600_000L, generation = 1L),
        )
        assertNull(settings.conversationPauseReason(chatMinOnly))
        assertFalse(safetyPrefs.contains("op_chat_pause_reason_$digestMinOnly"))
    }

    companion object {
        private const val TEST_ALIAS = "barberflow_test_keystore_0585"
        private const val TEST_AAD = "test_aad_0585"
        private const val TEST_TAG = "KeyStoreTest0585"
    }
}
