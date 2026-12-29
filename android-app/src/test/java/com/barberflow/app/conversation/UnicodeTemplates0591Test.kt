package com.barberflow.app.conversation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes da Fatia 4 da 0.5.91 (`fix-0591-unicode-templates`):
 * garante truncagem Unicode-safe de valores de template em `MessageTemplates.render`
 * (sem partir pares substitutos, bandeiras ou sequencias ZWJ, sem reticencias, sem ZWJ solto
 * e sem high surrogate isolado no fim) e deteccao de digitos por code point via
 * `hasAnyDigitCodePoint` em `parseClientName` e `extractFirstName`.
 */
class UnicodeTemplates0591Test {
    private val grinningEmoji = "\uD83D\uDE00" // U+1F600
    private val brazilFlag = "\uD83C\uDDE7\uD83C\uDDF7" // 🇧🇷 (4 chars UTF-16)
    private val manRedHairZwj = "\uD83D\uDC68\u200D\uD83E\uDDB0" // 👨‍🦰 (5 chars UTF-16)
    private val mathBoldA = "\uD835\uDC00" // U+1D400 MATHEMATICAL BOLD CAPITAL A
    private val mathBoldLowerA = "\uD835\uDC1A" // U+1D41A MATHEMATICAL BOLD SMALL A
    private val mathDigitZero = "\uD835\uDFCE" // U+1D7CE MATHEMATICAL BOLD DIGIT ZERO
    private val mathDigitNine = "\uD835\uDFD7" // U+1D7D7 MATHEMATICAL BOLD DIGIT NINE
    private val highSurrogateOnly = "\uD83D"
    private val lowSurrogateOnly = "\uDFCE"

    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun readModuleFile(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    private fun renderClientToken(value: String): String =
        MessageTemplates.render("greeting", "{{client}}", mapOf("client" to value))

    private fun assertSafeBoundaryValue(rendered: String, expected: String) {
        assertEquals(expected, rendered)
        assertTrue("Esperava length <= 240, recebeu ${rendered.length}", rendered.length <= 240)
        assertTrue("Valor renderizado nao deveria ficar vazio", rendered.isNotEmpty())
        assertFalse("Nao pode terminar com high surrogate isolado", rendered.last().isHighSurrogate())
        assertFalse("Nao pode terminar com ZWJ solto", rendered.endsWith('\u200D'))
        assertFalse("Nao pode terminar com espaco solto", rendered.last().isWhitespace())
        assertFalse("Nao deve adicionar reticencias no truncamento", rendered.endsWith('…'))
    }

    @Test
    fun `render truncates supplementary emoji flag and zwj cleanly at 240 boundary`() {
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(239) + grinningEmoji),
            "a".repeat(239),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + grinningEmoji),
            "a".repeat(238) + grinningEmoji,
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + brazilFlag),
            "a".repeat(238),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(236) + brazilFlag),
            "a".repeat(236) + brazilFlag,
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + manRedHairZwj),
            "a".repeat(238),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(235) + manRedHairZwj),
            "a".repeat(235) + manRedHairZwj,
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + "\u200D" + grinningEmoji),
            "a".repeat(237),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(239) + "\u200Db"),
            "a".repeat(238),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(237) + grinningEmoji + "\u200Db"),
            "a".repeat(237),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(239) + highSurrogateOnly),
            "a".repeat(239),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + " " + grinningEmoji),
            "a".repeat(238),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(240) + "xyz"),
            "a".repeat(240),
        )
        // High surrogate isolado seguido de ZWJ ou espaco na ponta (length > 240 e length <= 240).
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(237) + "\u200D" + highSurrogateOnly + " x"),
            "a".repeat(237),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(235) + grinningEmoji + "\u200D" + highSurrogateOnly + " x"),
            "a".repeat(235) + grinningEmoji,
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(236) + "\u200D" + highSurrogateOnly + highSurrogateOnly + " x"),
            "a".repeat(236),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(237) + " " + highSurrogateOnly + " x"),
            "a".repeat(237),
        )
        assertSafeBoundaryValue(
            renderClientToken("João\u200D" + highSurrogateOnly),
            "João",
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + "\u200D" + highSurrogateOnly),
            "a".repeat(238),
        )
        // Marcas combinantes NFD (e + U+0301) na borda 240.
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(239) + "e\u0301"),
            "a".repeat(239),
        )
        assertSafeBoundaryValue(
            renderClientToken("a".repeat(238) + "e\u0301"),
            "a".repeat(238) + "e\u0301",
        )
        // Valor valido <= 240 com espacos finais e sem high surrogate solto nao e alterado.
        assertEquals("João   ", renderClientToken("João   "))
    }

    @Test
    fun `render preserves normal accented and emoji client values without ellipsis`() {
        assertEquals(
            "Olá, João!",
            MessageTemplates.render("greeting", "Olá, {{client}}!", mapOf("client" to "João")),
        )
        assertEquals(
            "Olá, Maria $grinningEmoji!",
            MessageTemplates.render("greeting", "Olá, {{client}}!", mapOf("client" to "Maria $grinningEmoji")),
        )
        assertEquals(
            "Olá, " + "a".repeat(239) + "!",
            MessageTemplates.render(
                "greeting",
                "Olá, {{client}}!",
                mapOf("client" to "a".repeat(239) + grinningEmoji),
            ),
        )
    }

    @Test
    fun `hasAnyDigitCodePoint detects bmp and supplementary digits and ignores non-digits`() {
        assertFalse(hasAnyDigitCodePoint(""))
        assertFalse(hasAnyDigitCodePoint("João"))
        assertFalse(hasAnyDigitCodePoint("D'ávila"))
        assertFalse(hasAnyDigitCodePoint("Ana-Clara"))
        assertFalse(hasAnyDigitCodePoint("$mathBoldA$mathBoldLowerA"))
        assertFalse(hasAnyDigitCodePoint(grinningEmoji))
        assertFalse(hasAnyDigitCodePoint(highSurrogateOnly))
        assertFalse(hasAnyDigitCodePoint(lowSurrogateOnly))
        assertFalse(hasAnyDigitCodePoint("$lowSurrogateOnly\uD835"))

        assertTrue(hasAnyDigitCodePoint("0"))
        assertTrue(hasAnyDigitCodePoint("João1"))
        assertTrue(hasAnyDigitCodePoint("\u0660"))
        assertTrue(hasAnyDigitCodePoint(mathDigitZero))
        assertTrue(hasAnyDigitCodePoint(mathDigitNine))
        assertTrue(hasAnyDigitCodePoint("João$mathDigitZero"))
        assertTrue(hasAnyDigitCodePoint("$mathBoldA$mathDigitZero"))
    }

    @Test
    fun `parseClientName and extractFirstName reject supplementary digits and accept normal names`() {
        assertNull(parseClientName(mathDigitZero))
        assertNull(parseClientName("João$mathDigitZero"))
        assertNull(parseClientName("$mathBoldA$mathDigitZero"))
        assertNull(parseClientName("João $mathDigitZero"))
        assertNull(parseClientName("Dr$mathDigitZero. Carlos"))
        assertNull(parseClientName("João1"))
        assertNull(parseClientName("Jo${grinningEmoji}ão"))

        assertEquals("João Pedro", parseClientName("João Pedro"))
        assertEquals("Ana-clara D'ávila", parseClientName("Ana-Clara D'Ávila"))
        assertEquals("Lucas", parseClientName("😎 Lucas"))
        assertEquals("João", parseClientName("João$grinningEmoji"))
        assertEquals("$mathBoldA$mathBoldLowerA", parseClientName("$mathBoldA$mathBoldLowerA"))

        assertNull(extractFirstName(mathDigitZero))
        assertNull(extractFirstName("João$mathDigitZero"))
        assertNull(extractFirstName("$mathBoldA$mathDigitZero"))
        assertNull(extractFirstName("João$mathDigitNine Silva"))
        assertNull(extractFirstName("João1"))
        assertNull(extractFirstName("João$grinningEmoji"))
        assertNull(extractFirstName("$grinningEmoji Carlos"))

        assertEquals("João", extractFirstName("João Pedro"))
        assertEquals("Ana-clara", extractFirstName("Ana-Clara D'Ávila"))
        assertEquals("D'ávila", extractFirstName("D'Ávila"))
        assertEquals("$mathBoldA$mathBoldLowerA", extractFirstName("$mathBoldA$mathBoldLowerA Silva"))
    }

    @Test
    fun `target files delegate template truncation and digit checks to shared unicode helpers`() {
        val templates = readModuleFile("src/main/java/com/barberflow/app/conversation/MessageTemplates.kt")
        val coordinator = readModuleFile("src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt")
        val formatter = readModuleFile("src/main/java/com/barberflow/app/conversation/ConversationReplyFormatter.kt")

        assertTrue(templates.contains("import com.barberflow.app.messaging.safeTake"))
        assertTrue(templates.contains("import com.barberflow.app.messaging.truncateDisplayLabel"))
        assertTrue(templates.contains("internal fun truncateTemplateValue(raw: String, maxChars: Int = 240): String"))
        assertTrue(templates.contains("truncateTemplateValue(values.getValue(it.groupValues[1]), 240)"))
        assertFalse(templates.contains(".take(240)"))

        assertTrue(coordinator.contains("internal fun hasAnyDigitCodePoint(text: String): Boolean"))
        assertTrue(coordinator.contains("if (!hasSearchTextLetter(cleaned) || hasAnyDigitCodePoint(cleaned)) return null"))
        assertFalse(coordinator.contains("cleaned.any { it.isDigit() }"))

        assertTrue(formatter.contains("if (!hasSearchTextLetter(first) || hasAnyDigitCodePoint(first)) return null"))
        assertFalse(formatter.contains("first.any { it.isDigit() }"))
    }
}
