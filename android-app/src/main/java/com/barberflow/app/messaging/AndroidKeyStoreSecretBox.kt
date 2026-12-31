package com.barberflow.app.messaging

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.Log
import androidx.annotation.RequiresApi
import java.security.InvalidKeyException
import java.security.Key
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.Collections
import java.util.IdentityHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.ShortBufferException
import javax.crypto.spec.GCMParameterSpec

internal interface KeyStoreHandle {
    fun getKey(alias: String): Key?
    fun containsAlias(alias: String): Boolean
    fun deleteEntry(alias: String)
}

internal interface AndroidKeyStoreBridge {
    fun openKeyStore(): KeyStoreHandle
    fun generateKey(alias: String): SecretKey
    fun createCipher(): Cipher
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33KeyStoreFailureInspector {
    fun isNodeTransientOrUserAuth(error: Throwable): Boolean =
        error is android.security.KeyStoreException &&
            (error.isTransientFailure || error.requiresUserAuthentication())

    fun isPermanentKeyStoreException(error: Throwable): Boolean =
        error is android.security.KeyStoreException &&
            !error.isTransientFailure &&
            !error.requiresUserAuthentication()
}

internal class AndroidKeyStoreSecretBox(
    private val keyAlias: String,
    aad: String,
    private val tag: String,
    private val encryptFailureMessage: String,
    private val keyStoreUnavailableMessage: String,
    private val prefix: String = MessagingSettings.DISMISSED_ENCRYPTED_PREFIX,
    private val keyStoreBridge: AndroidKeyStoreBridge = SystemAndroidKeyStoreBridge,
    private val useTestEphemeralFallback: Boolean = isRobolectricTestRuntime,
) : SecretBox, ByteSecretBox {
    private val aadBytes = aad.toByteArray(Charsets.UTF_8)
    @Volatile private var testOnlyEphemeralKey: SecretKey? = null

    private data class ResolvedEncryptKey(
        val keyStore: KeyStoreHandle?,
        val key: SecretKey,
        val useExplicitIv: Boolean,
        val freshlyCreated: Boolean,
    )

    override fun encrypt(plaintext: String): String? {
        return try {
            val (iv, encrypted) = encryptRaw(plaintext.toByteArray(Charsets.UTF_8)) ?: return null
            val encoder = Base64.getEncoder()
            "${prefix}${encoder.encodeToString(iv)}:${encoder.encodeToString(encrypted)}"
        } catch (error: Exception) {
            Log.w(tag, "$encryptFailureMessage:${errorName(error)}")
            null
        }
    }

    override fun decrypt(ciphertext: String): String {
        require(ciphertext.startsWith(prefix)) { "invalid_prefix" }
        val body = ciphertext.removePrefix(prefix)
        val separator = body.indexOf(':')
        require(separator > 0 && separator < body.lastIndex && body.indexOf(':', separator + 1) == -1) {
            "invalid_format"
        }
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(body.substring(0, separator))
        require(iv.size == GCM_IV_BYTES) { "invalid_iv" }
        val encrypted = decoder.decode(body.substring(separator + 1))
        require(encrypted.size >= GCM_TAG_BYTES) { "invalid_ciphertext" }
        return String(decryptRaw(iv, encrypted), Charsets.UTF_8)
    }

    override fun encryptBytes(plaintext: ByteArray): ByteArray? {
        return try {
            val (iv, encrypted) = encryptRaw(plaintext) ?: return null
            val wrapped = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, wrapped, 0, iv.size)
            System.arraycopy(encrypted, 0, wrapped, iv.size, encrypted.size)
            wrapped
        } catch (error: Exception) {
            Log.w(tag, "$encryptFailureMessage:${errorName(error)}")
            null
        }
    }

    override fun decryptBytes(wrapped: ByteArray): ByteArray {
        require(wrapped.size >= GCM_IV_BYTES + GCM_TAG_BYTES) { "invalid_envelope" }
        val iv = wrapped.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = wrapped.copyOfRange(GCM_IV_BYTES, wrapped.size)
        return decryptRaw(iv, encrypted)
    }

    private fun encryptRaw(plaintext: ByteArray): Pair<ByteArray, ByteArray>? {
        var unavailableError: Throwable? = null
        val deleteErrors = ArrayList<Throwable>(2)
        val result = try {
            synchronized(keyLock) {
                val resolved = resolveKeyForEncryptLocked(
                    deleteErrors = deleteErrors,
                    onUnavailable = { unavailableError = it },
                ) ?: return@synchronized null
                try {
                    performEncrypt(resolved.key, resolved.useExplicitIv, plaintext)
                } catch (error: Exception) {
                    if (resolved.useExplicitIv ||
                        resolved.freshlyCreated ||
                        resolved.keyStore == null ||
                        !isRecoverableEncryptKeyFailure(error)
                    ) {
                        throw error
                    }
                    deleteAliasQuietly(resolved.keyStore, deleteErrors)
                    val regenerated = try {
                        ResolvedEncryptKey(
                            keyStore = resolved.keyStore,
                            key = keyStoreBridge.generateKey(keyAlias),
                            useExplicitIv = false,
                            freshlyCreated = true,
                        )
                    } catch (generateError: Exception) {
                        fallbackOrUnavailable(generateError) { unavailableError = it } ?: return@synchronized null
                    }
                    performEncrypt(regenerated.key, regenerated.useExplicitIv, plaintext)
                }
            }
        } finally {
            deleteErrors.forEach { error ->
                Log.w(tag, "falha ao remover alias do AndroidKeyStore:${errorName(error)}")
            }
        }
        unavailableError?.let { error ->
            Log.w(tag, "$keyStoreUnavailableMessage:${errorName(error)}")
        }
        return result
    }

    private fun performEncrypt(
        key: SecretKey,
        useExplicitIv: Boolean,
        plaintext: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val cipher = keyStoreBridge.createCipher()
        if (useExplicitIv) {
            val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        }
        cipher.updateAAD(aadBytes)
        val iv = cipher.iv
        check(iv != null && iv.size == GCM_IV_BYTES)
        val encrypted = cipher.doFinal(plaintext)
        return iv to encrypted
    }

    private fun decryptRaw(iv: ByteArray, encrypted: ByteArray): ByteArray {
        require(iv.size == GCM_IV_BYTES) { "invalid_iv" }
        require(encrypted.size >= GCM_TAG_BYTES) { "invalid_ciphertext" }
        return synchronized(keyLock) {
            val key = resolveKeyForDecryptLocked() ?: throw IllegalStateException("key_unavailable")
            val cipher = keyStoreBridge.createCipher()
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aadBytes)
            cipher.doFinal(encrypted)
        }
    }

    private fun resolveKeyForEncryptLocked(
        deleteErrors: MutableList<Throwable>,
        onUnavailable: (Throwable) -> Unit,
    ): ResolvedEncryptKey? {
        val keyStore = try {
            keyStoreBridge.openKeyStore()
        } catch (error: Exception) {
            return fallbackOrUnavailable(error, onUnavailable)
        }
        val needsDeleteBeforeCreate = try {
            val existing = keyStore.getKey(keyAlias)
            when {
                existing is SecretKey -> return ResolvedEncryptKey(
                    keyStore = keyStore,
                    key = existing,
                    useExplicitIv = false,
                    freshlyCreated = false,
                )
                existing == null -> keyStore.containsAlias(keyAlias)
                else -> true
            }
        } catch (error: Exception) {
            if (!isRecoverableGetKeyFailure(error)) {
                return fallbackOrUnavailable(error, onUnavailable)
            }
            true
        }
        if (needsDeleteBeforeCreate) {
            deleteAliasQuietly(keyStore, deleteErrors)
        }
        val created = try {
            keyStoreBridge.generateKey(keyAlias)
        } catch (error: Exception) {
            return fallbackOrUnavailable(error, onUnavailable)
        }
        return ResolvedEncryptKey(
            keyStore = keyStore,
            key = created,
            useExplicitIv = false,
            freshlyCreated = true,
        )
    }

    private fun fallbackOrUnavailable(
        error: Throwable,
        onUnavailable: (Throwable) -> Unit,
    ): ResolvedEncryptKey? {
        if (useTestEphemeralFallback) {
            return ResolvedEncryptKey(
                keyStore = null,
                key = getOrCreateTestOnlyKey(),
                useExplicitIv = true,
                freshlyCreated = true,
            )
        }
        onUnavailable(error)
        return null
    }

    private fun resolveKeyForDecryptLocked(): SecretKey? = try {
        val keyStore = keyStoreBridge.openKeyStore()
        keyStore.getKey(keyAlias) as? SecretKey
    } catch (error: Exception) {
        if (useTestEphemeralFallback) {
            testOnlyEphemeralKey
        } else {
            throw error
        }
    }

    private fun deleteAliasQuietly(
        keyStore: KeyStoreHandle,
        deleteErrors: MutableList<Throwable>,
    ) {
        try {
            keyStore.deleteEntry(keyAlias)
        } catch (error: Exception) {
            deleteErrors.add(error)
        }
    }

    private fun isTransientOrUserAuthFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        while (current != null && depth < MAX_CAUSE_CHAIN_DEPTH && visited.add(current)) {
            if (current is UserNotAuthenticatedException) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                Api33KeyStoreFailureInspector.isNodeTransientOrUserAuth(current)
            ) {
                return true
            }
            current = current.cause
            depth += 1
        }
        return false
    }

    private fun isApi33PermanentKeyStoreException(error: Throwable): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            Api33KeyStoreFailureInspector.isPermanentKeyStoreException(error)

    private fun isRecoverableGetKeyFailure(error: Throwable): Boolean {
        if (isTransientOrUserAuthFailure(error)) return false
        return error is UnrecoverableKeyException ||
            error is UnrecoverableEntryException ||
            error is java.security.KeyStoreException ||
            error is InvalidKeyException ||
            error is ProviderException ||
            isApi33PermanentKeyStoreException(error)
    }

    private fun isRecoverableEncryptKeyFailure(error: Throwable): Boolean {
        if (error is AEADBadTagException ||
            error is IllegalStateException ||
            error is IllegalArgumentException ||
            error is BadPaddingException ||
            error is IllegalBlockSizeException ||
            error is ShortBufferException
        ) {
            return false
        }
        if (isTransientOrUserAuthFailure(error)) return false
        return error is KeyPermanentlyInvalidatedException ||
            error is InvalidKeyException ||
            error is UnrecoverableKeyException ||
            error is UnrecoverableEntryException ||
            error is ProviderException ||
            error is java.security.KeyStoreException ||
            isApi33PermanentKeyStoreException(error)
    }

    private fun getOrCreateTestOnlyKey(): SecretKey {
        testOnlyEphemeralKey?.let { return it }
        return KeyGenerator.getInstance("AES").apply { init(256, secureRandom) }.generateKey()
            .also { testOnlyEphemeralKey = it }
    }

    private object SystemAndroidKeyStoreBridge : AndroidKeyStoreBridge {
        override fun openKeyStore(): KeyStoreHandle {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            return object : KeyStoreHandle {
                override fun getKey(alias: String): Key? = keyStore.getKey(alias, null)
                override fun containsAlias(alias: String): Boolean = keyStore.containsAlias(alias)
                override fun deleteEntry(alias: String) {
                    keyStore.deleteEntry(alias)
                }
            }
        }

        override fun generateKey(alias: String): SecretKey {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            return generator.generateKey()
        }

        override fun createCipher(): Cipher = Cipher.getInstance(TRANSFORMATION)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = 16
        private const val GCM_IV_BYTES = 12
        private const val MAX_CAUSE_CHAIN_DEPTH = 8
        private val keyLock = Any()
        private val secureRandom = SecureRandom()

        private fun errorName(error: Throwable): String =
            error.javaClass.simpleName.ifBlank { "Exception" }

        // Robolectric 4.14 não inclui provedor AndroidKeyStore (chegou no 4.19); em testes JVM usa chave AES-256-GCM
        // efêmera em memória (nunca texto claro em disco). Em APK de produção a classe RuntimeEnvironment não existe.
        private val isRobolectricTestRuntime: Boolean by lazy {
            Build.FINGERPRINT == "robolectric" && try {
                Class.forName("org.robolectric.RuntimeEnvironment")
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}

/** O cofre que `MessagingSettings(context)` usa no celular; o módulo `:computador` declara o dele com o mesmo nome. */
internal val defaultMessagingSecretBox: SecretBox = AndroidKeyStoreSecretBox(
    keyAlias = "barberflow_dismissed_confirmations_v1",
    aad = "op_dismissed_confirmations",
    tag = MessagingSettings.TAG,
    encryptFailureMessage = "dismissed_warnings_encrypt_failed",
    keyStoreUnavailableMessage = "keystore_unavailable",
)
