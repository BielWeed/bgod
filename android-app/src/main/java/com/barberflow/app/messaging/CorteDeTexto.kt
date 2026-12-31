package com.barberflow.app.messaging

internal const val MAX_OUTBOUND_BODY_LENGTH = 4000

/**
 * Calcula o maior índice UTF-16 <= [maxUtf16] que não parte um cluster de grafema visível ao meio
 * (pares substitutos, marcas combinantes/NFD, ZWNJ, seletores de variação, keycaps, tags,
 * modificadores Fitzpatrick, sequências ZWJ só entre pictogramas e pares de Regional Indicator).
 * Varredura linear O(min(N, max)) baseada nas regras UAX #29 (GB3/GB4/GB9/GB11/GB12/GB13),
 * em Kotlin puro (evita `java.text.BreakIterator`, cuja versão do JDK 17 parte sequências ZWJ,
 * bandeiras e tons de pele).
 */
internal fun graphemeCutIndex(text: String, maxUtf16: Int): Int {
    if (maxUtf16 <= 0 || text.isEmpty()) return 0
    var end = if (text.length <= maxUtf16) {
        text.length
    } else {
        var clusterEnd = 0
        while (clusterEnd < text.length) {
            val nextEnd = nextGraphemeClusterEnd(text, clusterEnd)
            if (nextEnd > maxUtf16) break
            clusterEnd = nextEnd
        }
        clusterEnd
    }
    while (end > 0 && text[end - 1].isHighSurrogate()) {
        end -= 1
    }
    return end
}

private fun nextGraphemeClusterEnd(text: String, start: Int): Int {
    val firstCp = Character.codePointAt(text, start)
    var end = start + Character.charCount(firstCp)
    if (firstCp == '\r'.code) {
        return if (end < text.length && text[end] == '\n') end + 1 else end
    }
    if (isControlOrNewline(firstCp)) {
        return end
    }
    if (isRegionalIndicator(firstCp) && end < text.length) {
        val secondCp = Character.codePointAt(text, end)
        if (isRegionalIndicator(secondCp)) {
            end += Character.charCount(secondCp)
        }
    }
    var canJoinAfterZwj = isZwjJoinablePictograph(firstCp)
    while (end < text.length) {
        val cp = Character.codePointAt(text, end)
        when {
            isGraphemeExtender(cp) -> end += Character.charCount(cp)
            cp == 0x200D -> {
                end += 1
                if (canJoinAfterZwj && end < text.length) {
                    val joined = Character.codePointAt(text, end)
                    if (isZwjJoinablePictograph(joined)) {
                        end += Character.charCount(joined)
                    } else {
                        canJoinAfterZwj = false
                    }
                } else {
                    canJoinAfterZwj = false
                }
            }
            else -> break
        }
    }
    return end
}

private fun isControlOrNewline(codePoint: Int): Boolean =
    codePoint == '\n'.code ||
        when (Character.getType(codePoint)) {
            Character.CONTROL.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            -> true
            else -> false
        }

private fun isRegionalIndicator(codePoint: Int): Boolean =
    codePoint in 0x1F1E6..0x1F1FF

private fun isZwjJoinablePictograph(codePoint: Int): Boolean =
    (codePoint in 0x1F000..0x1FAFF && !isRegionalIndicator(codePoint) && codePoint !in 0x1F3FB..0x1F3FF) ||
        codePoint in 0x2600..0x27BF ||
        codePoint in 0x2B00..0x2BFF ||
        codePoint in 0x2194..0x21AA ||
        codePoint in 0x2300..0x23FF ||
        codePoint in 0x25A0..0x25FF ||
        codePoint == 0x2934 ||
        codePoint == 0x2935 ||
        codePoint == 0x3030 ||
        codePoint == 0x303D ||
        codePoint == 0x3297 ||
        codePoint == 0x3299

private fun isGraphemeExtender(codePoint: Int): Boolean =
    when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        -> true
        else -> codePoint == 0x200C ||
            codePoint in 0xFE00..0xFE0F ||
            codePoint in 0xE0100..0xE01EF ||
            codePoint in 0x1F3FB..0x1F3FF ||
            codePoint in 0xE0020..0xE007F
    }

/**
 * Maior índice UTF-16 `<= maxChars` sem partir grafemas visíveis no JDK 17 nem no Android
 * (delega ao corte UAX #29 puro [graphemeCutIndex] e também recua sobre `\u200D` solto na borda do corte).
 */
internal fun safeGraphemeEnd(text: String, maxChars: Int): Int {
    if (maxChars <= 0 || text.isEmpty()) return 0
    var cut = graphemeCutIndex(text, maxChars)
    if (cut < text.length) {
        while (cut > 0 && text[cut - 1] == '\u200D') {
            cut -= 1
            if (cut > 0) {
                cut -= Character.charCount(Character.codePointBefore(text, cut))
            }
        }
        while (cut > 0 && text[cut - 1].isHighSurrogate()) {
            cut -= 1
        }
    }
    return cut.coerceIn(0, text.length)
}

/**
 * Corta um rótulo de exibição para no máximo [maxChars] unidades UTF-16 sem partir grafemas (pares substitutos,
 * ZWJ, bandeiras, tom de pele ou marcas combinantes), removendo espaço ou ZWJ solto que sobrar na ponta cortada.
 * Strings já dentro do limite são preservadas intactas.
 */
internal fun truncateDisplayLabel(raw: String, maxChars: Int = 120): String {
    if (maxChars <= 0) return ""
    if (raw.length <= maxChars) return raw
    return raw.substring(0, safeGraphemeEnd(raw, maxChars))
        .trimEnd { it.isWhitespace() || it == '\u200D' }
}

/**
 * Corta [text] para no máximo [maxChars] unidades UTF-16 terminando com "…" quando excede o limite,
 * sem partir grafemas ao meio. Com [preferWordBoundary], recua até um espaço mantendo >= 60% do limite.
 */
internal fun truncateWithEllipsis(
    text: String,
    maxChars: Int,
    preferWordBoundary: Boolean = false,
): String {
    if (maxChars <= 0) return ""
    if (text.length <= maxChars) return safeTake(text, maxChars)
    if (maxChars == 1) return "…"
    var cut = graphemeCutIndex(text, maxChars - 1)
    if (cut == 0) return "…"
    if (preferWordBoundary && cut < text.length) {
        if (text[cut].isWhitespace()) {
            var trimmed = cut
            while (trimmed > 0 && text[trimmed - 1].isWhitespace()) trimmed -= 1
            if (trimmed > 0) cut = trimmed
        } else {
            val minCut = (cut * 6 + 9) / 10
            var spaceIndex = cut - 1
            while (spaceIndex >= minCut && !text[spaceIndex].isWhitespace()) spaceIndex -= 1
            if (spaceIndex >= minCut) {
                while (spaceIndex > 0 && text[spaceIndex - 1].isWhitespace()) spaceIndex -= 1
                if (spaceIndex >= minCut) cut = spaceIndex
            }
        }
    }
    return text.substring(0, cut) + "…"
}

/** Guarda final de envio: nenhuma resposta do robô sai com mais de [MAX_OUTBOUND_BODY_LENGTH] caracteres. */
internal fun truncateOutboundBody(body: String): String =
    truncateWithEllipsis(body, MAX_OUTBOUND_BODY_LENGTH)
