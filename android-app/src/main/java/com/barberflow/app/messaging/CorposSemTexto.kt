package com.barberflow.app.messaging

import java.util.Locale

// Regras puras (sem Android) para reconhecer, só pelo texto, o que o WhatsApp mostra quando a mensagem não é texto.
// O celular (leitor de notificações) e o computador (leitor de avisos do Windows) usam as mesmas.

/** O WhatsApp varia a frase ("apagada pelo admin Bia", "Bia apagou esta mensagem"): basta falar de apagar E de mensagem. */
private val SPEAKS_OF_DELETING = Regex("""\b(?:apagad\w*|apagou|deleted|eliminad\w*|eliminaste|eliminó)""")
private val SPEAKS_OF_MESSAGE = Regex("""\b(?:mensage\w*|message|mensaje)""")

private const val DELETED_PREFIX = "\uD83D\uDEAB" // 🚫 Mensagem apagada

private val NON_TEXT_PREFIXES = listOf(
    "\uD83D\uDCF7", // 📷 Foto
    "\uD83C\uDFA5", // 🎥 Vídeo
    "\uD83D\uDCF9", // 📹 Vídeo
    "\uD83C\uDF9E", // 🎞 GIF
    "\uD83D\uDC7E", // 👾 GIF
    "\uD83C\uDFA4", // 🎤 Mensagem de voz
    "\uD83C\uDFB5", // 🎵 Áudio
    "\uD83C\uDFA7", // 🎧 Áudio
    "\uD83D\uDC9F", // 💟 Figurinha
    "\uD83D\uDCC4", // 📄 Documento
    "\uD83D\uDCCA", // 📊 Enquete
    "\uD83D\uDCCD", // 📍 Localização
    "\uD83D\uDC64", // 👤 Contato
    DELETED_PREFIX,
)

private fun hasLetterOrDigit(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        if (Character.isLetterOrDigit(cp)) return true
        index += Character.charCount(cp)
    }
    return false
}

/** "🚫 hoje não consigo ir" é recado do cliente. Só é mensagem apagada o 🚫 sozinho ou com uma frase que fala de apagar mensagem. */
private fun isTypedForbiddenSign(trimmed: String): Boolean {
    if (!trimmed.startsWith(DELETED_PREFIX)) return false
    val rest = stripInvisibleChars(trimmed.removePrefix(DELETED_PREFIX)).trim().lowercase(Locale.ROOT)
    return hasLetterOrDigit(rest) && !(SPEAKS_OF_DELETING.containsMatchIn(rest) && SPEAKS_OF_MESSAGE.containsMatchIn(rest))
}

internal fun isNonTextBody(body: String, own: Boolean): Boolean {
    val trimmed = body.trim { it.isWhitespace() || isInvisibleChar(it) }
    if (trimmed.isEmpty()) return false
    // A mensagem da própria barbearia fica como está: o eco do robô é reconhecido a partir dela.
    if (!own && isTypedForbiddenSign(trimmed)) return false
    if (NON_TEXT_PREFIXES.any { trimmed.startsWith(it) }) return true
    val normalized = stripInvisibleChars(trimmed).trimEnd('.').lowercase(Locale.ROOT)
    return normalized in WHATSAPP_NON_TEXT_EXACT_BODIES || REACTION_PREFIX.containsMatchIn(normalized) ||
        MEDIA_REACTION_PREFIX.containsMatchIn(normalized)
}
