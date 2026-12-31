package com.barberflow.app.screens

import com.barberflow.app.messaging.stripInvisibleChars

// Sem Android: o computador compila este mesmo arquivo.

internal const val MAX_CATALOG_NAME_LENGTH = 120
private val CATALOG_NAME_LINE_BREAKS = Regex("[\r\n\t\u0085\u2028\u2029]+")

/** Remove invisíveis (preservando ZWJ interno), troca quebras/tabulação por espaço e limita sem partir par substituto. */
internal fun limitCatalogName(raw: String, maxChars: Int = MAX_CATALOG_NAME_LENGTH): String {
    if (maxChars <= 0) return ""
    val visible = stripInvisibleChars(raw, keepZwj = true, keepVariationSelectors = true)
    val singleLine = if (visible.any { it == '\n' || it == '\r' || it == '\t' || it == '\u0085' || it == '\u2028' || it == '\u2029' }) {
        CATALOG_NAME_LINE_BREAKS.replace(visible, " ")
    } else {
        visible
    }
    if (singleLine.length <= maxChars) return singleLine
    var cut = maxChars
    while (cut > 0 && singleLine[cut - 1].isHighSurrogate()) {
        cut -= 1
    }
    return singleLine.substring(0, cut)
}
