package com.barberflow.app.messaging

import android.util.Log
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.util.Base64

private const val TAG = "MessagingSettings"

/**
 * No celular, o cofre é a chave do AndroidKeyStore. No computador é a DPAPI do Windows: a chave é da conta do Windows de
 * quem roda o robô, e o arquivo copiado para outra conta ou outro computador não abre. Fora do Windows `encrypt` devolve
 * `null`, como o app quando o cofre não está disponível: nada é gravado em texto claro.
 */
internal class CofreDoWindows(finalidade: String) : SecretBox {
    private val finalidade = finalidade.toByteArray(Charsets.UTF_8)

    override fun encrypt(plaintext: String): String? = try {
        val cifrado = Crypt32Util.cryptProtectData(
            plaintext.toByteArray(Charsets.UTF_8),
            finalidade,
            WinCrypt.CRYPTPROTECT_UI_FORBIDDEN,
            "",
            null,
        )
        MessagingSettings.DISMISSED_ENCRYPTED_PREFIX + Base64.getEncoder().encodeToString(cifrado)
    } catch (erro: Exception) {
        falhou(erro)
    } catch (erro: LinkageError) {
        falhou(erro)
    }

    override fun decrypt(ciphertext: String): String {
        require(ciphertext.startsWith(MessagingSettings.DISMISSED_ENCRYPTED_PREFIX)) { "invalid_prefix" }
        val cifrado = Base64.getDecoder().decode(ciphertext.removePrefix(MessagingSettings.DISMISSED_ENCRYPTED_PREFIX))
        val aberto = try {
            Crypt32Util.cryptUnprotectData(cifrado, finalidade, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, null)
        } catch (erro: LinkageError) {
            // Quem lê os avisos trata Exception: a biblioteca que não carrega não pode derrubar o robô.
            throw IllegalStateException("key_unavailable", erro)
        }
        return String(aberto, Charsets.UTF_8)
    }

    private fun falhou(erro: Throwable): String? {
        Log.w(TAG, "dismissed_warnings_encrypt_failed:${erro.javaClass.simpleName}")
        return null
    }
}

/** O mesmo nome que o app declara em `AndroidKeyStoreSecretBox.kt`: é o cofre que `MessagingSettings(context)` usa. */
internal val defaultMessagingSecretBox: SecretBox = CofreDoWindows("op_dismissed_confirmations")
