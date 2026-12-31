package com.barberflow.app.messaging

/**
 * Cifra valores sensíveis curtos em repouso (ex.: avisos de confirmação com nome de cliente e chaves DEK).
 * Em aparelhos Android reais usa AES-256-GCM com chave não-exportável no `AndroidKeyStore`.
 */
internal interface SecretBox {
    /** Devolve o texto cifrado prefixado com `enc1:`, ou `null` quando a cifra não está disponível. */
    fun encrypt(plaintext: String): String?

    /** Decifra um texto produzido por [encrypt]; lança exceção em formato inválido, adulteração ou chave ausente. */
    fun decrypt(ciphertext: String): String
}

/**
 * Cifra blocos binários curtos em repouso (ex.: DEK de 32 bytes para envelope encryption).
 * Em aparelhos Android reais usa AES-256-GCM com chave não-exportável no `AndroidKeyStore`.
 */
internal interface ByteSecretBox {
    /** Devolve `iv (12 B) || ciphertext+tag`, ou `null` quando a cifra não está disponível. */
    fun encryptBytes(plaintext: ByteArray): ByteArray?

    /** Decifra um bloco produzido por [encryptBytes]; lança exceção em formato inválido, adulteração ou chave ausente. */
    fun decryptBytes(wrapped: ByteArray): ByteArray
}
