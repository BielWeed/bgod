package com.barberflow.app

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.barberflow.app.conversation.allCodePointsAreNameChars
import com.barberflow.app.conversation.extractFirstName
import com.barberflow.app.conversation.parseClientName
import com.barberflow.app.conversation.trimNonLetterOrDigitCodePoints
import com.barberflow.app.mensagens.parseWhatsAppMarkdown
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes da Fatia 3 da 0.5.89 (`fix-0589-unicode-codepoints`):
 * garante contagem e checagem por code points UTF-16 em `PersistentConversationCoordinator`,
 * `ConversationReplyFormatter` e `MensagensPresentation`, cobrindo BMP, acentos, letras e
 * digitos suplementares (U+1D400, U+1D41A, U+1D7CE), emojis nao-letra e surrogates isolados.
 */
class UnicodeCodePoints0589Test {
    private val mathBoldA = "\uD835\uDC00" // U+1D400 MATHEMATICAL BOLD CAPITAL A
    private val mathBoldLowerA = "\uD835\uDC1A" // U+1D41A MATHEMATICAL BOLD SMALL A
    private val mathDigitZero = "\uD835\uDFCE" // U+1D7CE MATHEMATICAL BOLD DIGIT ZERO
    private val grinningEmoji = "\uD83D\uDE00" // U+1F600 nao e letra nem digito
    private val highSurrogateOnly = "\uD835"
    private val lowSurrogateOnly = "\uDC00"

    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun readModuleFile(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    // ---------- 1. PersistentConversationCoordinator.kt ----------

    @Test
    fun `allCodePointsAreNameChars accepts BMP accents connectors and supplementary letters only`() {
        assertTrue(allCodePointsAreNameChars(""))
        assertTrue(allCodePointsAreNameChars("João"))
        assertTrue(allCodePointsAreNameChars("D'ávila"))
        assertTrue(allCodePointsAreNameChars("Ana-Clara"))
        assertTrue(allCodePointsAreNameChars("$mathBoldA$mathBoldLowerA"))
        assertTrue(allCodePointsAreNameChars("$mathBoldA-$mathBoldLowerA"))
        assertTrue(allCodePointsAreNameChars("$mathBoldA'$mathBoldLowerA"))

        assertFalse(allCodePointsAreNameChars("João1"))
        assertFalse(allCodePointsAreNameChars("João$mathDigitZero"))
        assertFalse(allCodePointsAreNameChars(mathDigitZero))
        assertFalse(allCodePointsAreNameChars("João$grinningEmoji"))
        assertFalse(allCodePointsAreNameChars(grinningEmoji))
        assertFalse(allCodePointsAreNameChars("João!"))
        assertFalse(allCodePointsAreNameChars("João Silva"))
        assertFalse(allCodePointsAreNameChars(highSurrogateOnly))
        assertFalse(allCodePointsAreNameChars(lowSurrogateOnly))
        assertFalse(allCodePointsAreNameChars("$mathBoldA$highSurrogateOnly"))
        assertFalse(allCodePointsAreNameChars("$mathBoldA$lowSurrogateOnly"))
        assertFalse(allCodePointsAreNameChars("$lowSurrogateOnly$highSurrogateOnly"))
    }

    @Test
    fun `parseClientName counts code points in dotted initials and 2 to 40 name bounds`() {
        // Inicial suplementar conta como 1 code point (nao 2 chars UTF-16).
        assertEquals("$mathBoldA. Carlos", parseClientName("$mathBoldA. Carlos"))
        assertEquals("$mathBoldA. $mathBoldA$mathBoldLowerA", parseClientName("$mathBoldA. $mathBoldA$mathBoldLowerA"))
        assertNull(parseClientName("$mathBoldA. $mathBoldLowerA"))
        assertNull(parseClientName("$mathBoldA$mathBoldLowerA. Carlos"))
        assertEquals("J. Silva", parseClientName("J. Silva"))
        assertEquals("Dr. Carlos", parseClientName("Dr. Carlos"))
        assertNull(parseClientName("Dr$highSurrogateOnly. Carlos"))
        assertNull(parseClientName("Dr$lowSurrogateOnly. Carlos"))

        // Minimo de 2 code points: 1 letra suplementar (length UTF-16 = 2) deve ser rejeitada.
        assertNull(parseClientName("A"))
        assertNull(parseClientName(mathBoldA))
        assertNull(parseClientName("-$mathBoldA-"))
        assertNull(parseClientName("'$mathBoldA'"))
        assertEquals("Jo", parseClientName("Jo"))
        assertEquals("$mathBoldA$mathBoldLowerA", parseClientName("$mathBoldA$mathBoldLowerA"))
        assertEquals("$mathBoldA $mathBoldLowerA", parseClientName("$mathBoldA $mathBoldLowerA"))

        // Maximo de 40 code points: 40 letras suplementares (length UTF-16 = 80) devem ser aceitas.
        val fortyBmp = "a".repeat(40)
        assertEquals("A" + "a".repeat(39), parseClientName(fortyBmp))
        assertNull(parseClientName("a".repeat(41)))

        val fortySupp = mathBoldA.repeat(40)
        assertEquals(fortySupp, parseClientName(fortySupp))
        assertNull(parseClientName(mathBoldA.repeat(41)))

        val mixedForty = "João ${mathBoldA.repeat(35)}" // 4 + 1 + 35 = 40 code points, length UTF-16 = 75
        assertEquals(mixedForty, parseClientName(mixedForty))
        assertNull(parseClientName("João ${mathBoldA.repeat(36)}"))

        // Digito suplementar, emoji nao-letra (puro ou interno) e surrogates isolados continuam rejeitados; emoji na borda e aparado.
        assertNull(parseClientName("$mathBoldA$mathDigitZero"))
        assertNull(parseClientName("$mathDigitZero$mathDigitZero"))
        assertNull(parseClientName("$grinningEmoji$grinningEmoji"))
        assertEquals("João", parseClientName("João$grinningEmoji"))
        assertNull(parseClientName("Jo${grinningEmoji}ão"))
        assertNull(parseClientName(highSurrogateOnly))
        assertNull(parseClientName(lowSurrogateOnly))
        assertNull(parseClientName("$lowSurrogateOnly$highSurrogateOnly"))
        assertNull(parseClientName("João$highSurrogateOnly"))
        assertNull(parseClientName("João$lowSurrogateOnly"))
    }

    @Test
    fun `trimNonLetterOrDigitCodePoints preserves supplementary letters and digits and trims non-letters safely`() {
        // BMP, acentos, pontuacao e emojis nas bordas.
        assertEquals("atendente", trimNonLetterOrDigitCodePoints("atendente"))
        assertEquals("atendente", trimNonLetterOrDigitCodePoints("!atendente!"))
        assertEquals("falar com o atendente", trimNonLetterOrDigitCodePoints("...falar com o atendente!!!"))
        assertEquals("éatendenteé", trimNonLetterOrDigitCodePoints("éatendenteé"))
        assertEquals("1atendente2", trimNonLetterOrDigitCodePoints(" 1atendente2 "))
        assertEquals("atendente", trimNonLetterOrDigitCodePoints("${grinningEmoji}atendente${grinningEmoji}"))

        // Letras e digitos suplementares nao podem ser comidos como se fossem pontuacao.
        assertEquals("${mathBoldA}atendente", trimNonLetterOrDigitCodePoints("${mathBoldA}atendente"))
        assertEquals("atendente${mathBoldLowerA}", trimNonLetterOrDigitCodePoints("atendente${mathBoldLowerA}"))
        assertEquals("${mathDigitZero}atendente", trimNonLetterOrDigitCodePoints("${mathDigitZero}atendente"))
        assertEquals("atendente${mathDigitZero}", trimNonLetterOrDigitCodePoints("atendente${mathDigitZero}"))
        assertEquals(
            "falar com o atendente${mathBoldA}",
            trimNonLetterOrDigitCodePoints("falar com o atendente${mathBoldA}"),
        )
        assertEquals(
            "${mathBoldA}atendente${mathDigitZero}",
            trimNonLetterOrDigitCodePoints("${grinningEmoji}${mathBoldA}atendente${mathDigitZero}${grinningEmoji}"),
        )
        assertEquals(mathBoldA, trimNonLetterOrDigitCodePoints(mathBoldA))
        assertEquals(mathDigitZero, trimNonLetterOrDigitCodePoints(mathDigitZero))

        // Entradas vazias, somente emoji e surrogates isolados/invertidos sem erro e sem cortar pares.
        assertEquals("atendente", trimNonLetterOrDigitCodePoints("${highSurrogateOnly}atendente${lowSurrogateOnly}"))
        assertEquals("atendente", trimNonLetterOrDigitCodePoints("${lowSurrogateOnly}atendente${highSurrogateOnly}"))
        assertEquals("", trimNonLetterOrDigitCodePoints(""))
        assertEquals("", trimNonLetterOrDigitCodePoints(grinningEmoji))
        assertEquals("", trimNonLetterOrDigitCodePoints("!!!${grinningEmoji}???"))
        assertEquals("", trimNonLetterOrDigitCodePoints(highSurrogateOnly))
        assertEquals("", trimNonLetterOrDigitCodePoints(lowSurrogateOnly))
        assertEquals("", trimNonLetterOrDigitCodePoints("$lowSurrogateOnly$highSurrogateOnly"))
    }

    // ---------- 2. ConversationReplyFormatter.kt ----------

    @Test
    fun `extractFirstName counts code points in 2 to 40 bounds and rejects invalid code points`() {
        // BMP e acentos.
        assertEquals("João", extractFirstName("joão Pedro"))
        assertEquals("Élen", extractFirstName("  --élen-- "))
        assertEquals("A" + "a".repeat(39), extractFirstName("a".repeat(40)))
        assertNull(extractFirstName("a".repeat(41)))
        assertNull(extractFirstName("A"))

        // Minimo de 2 code points: 1 letra suplementar (length UTF-16 = 2) deve ser rejeitada.
        assertNull(extractFirstName(mathBoldA))
        assertNull(extractFirstName("-$mathBoldA-"))
        assertNull(extractFirstName("'$mathBoldA'"))
        assertEquals("$mathBoldA$mathBoldLowerA", extractFirstName("$mathBoldA$mathBoldLowerA Silva"))
        assertEquals("$mathBoldA-$mathBoldLowerA", extractFirstName("$mathBoldA-$mathBoldLowerA"))

        // Maximo de 40 code points: 40 letras suplementares (length UTF-16 = 80) devem ser aceitas.
        val fortySupp = mathBoldA.repeat(40)
        assertEquals(fortySupp, extractFirstName(fortySupp))
        assertNull(extractFirstName(mathBoldA.repeat(41)))

        val mixedForty = "João${mathBoldA.repeat(36)}" // 4 + 36 = 40 code points, length UTF-16 = 76
        assertEquals(mixedForty, extractFirstName(mixedForty))
        assertNull(extractFirstName("João${mathBoldA.repeat(37)}"))

        // Digito suplementar, emoji nao-letra e surrogates isolados.
        assertNull(extractFirstName("João$mathDigitZero"))
        assertNull(extractFirstName("$mathDigitZero$mathDigitZero"))
        assertNull(extractFirstName("João$grinningEmoji"))
        assertNull(extractFirstName("$grinningEmoji$grinningEmoji"))
        assertNull(extractFirstName(highSurrogateOnly))
        assertNull(extractFirstName(lowSurrogateOnly))
        assertNull(extractFirstName("$mathBoldA$highSurrogateOnly"))
        assertNull(extractFirstName("$mathBoldA$lowSurrogateOnly"))
        assertNull(extractFirstName("$lowSurrogateOnly$highSurrogateOnly"))
    }

    // ---------- 3. MensagensPresentation.kt ----------

    @Test
    fun `parseWhatsAppMarkdown checks supplementary letters and digits as word characters around delimiters`() {
        // BMP e acentos colados nos marcadores continuam literais.
        listOf(
            "a*texto*",
            "*texto*b",
            "é*texto*",
            "*texto*é",
            "1*texto*",
            "*texto*2",
            "a_texto_",
            "_texto_b",
            "é_texto_",
            "_texto_é",
            "1_texto_",
            "_texto_2",
        ).forEach { literal ->
            val parsed = parseWhatsAppMarkdown(literal)
            assertEquals(literal, parsed.text)
            assertTrue("Esperava texto literal sem estilo para '$literal'", parsed.spanStyles.isEmpty())
        }

        // Letras e digitos suplementares colados antes ou depois do marcador bloqueiam formatacao.
        listOf(
            "${mathBoldA}*texto*",
            "*texto*${mathBoldA}",
            "${mathBoldLowerA}*texto*${mathBoldA}",
            "${mathDigitZero}*texto*",
            "*texto*${mathDigitZero}",
            "${mathBoldA}_texto_",
            "_texto_${mathBoldA}",
            "${mathBoldLowerA}_texto_${mathBoldA}",
            "${mathDigitZero}_texto_",
            "_texto_${mathDigitZero}",
        ).forEach { literal ->
            val parsed = parseWhatsAppMarkdown(literal)
            assertEquals(literal, parsed.text)
            assertTrue("Esperava texto literal sem estilo para '$literal'", parsed.spanStyles.isEmpty())
        }

        // Conteudo suplementar dentro de marcadores livres formata inteiro sem cortar par substituto.
        val boldSupp = parseWhatsAppMarkdown("*$mathBoldA$mathBoldLowerA*")
        assertEquals("$mathBoldA$mathBoldLowerA", boldSupp.text)
        assertEquals(1, boldSupp.spanStyles.size)
        assertEquals(0, boldSupp.spanStyles[0].start)
        assertEquals(4, boldSupp.spanStyles[0].end)
        assertEquals(FontWeight.Bold, boldSupp.spanStyles[0].item.fontWeight)

        val italicSupp = parseWhatsAppMarkdown("_${mathBoldA}_")
        assertEquals(mathBoldA, italicSupp.text)
        assertEquals(1, italicSupp.spanStyles.size)
        assertEquals(0, italicSupp.spanStyles[0].start)
        assertEquals(2, italicSupp.spanStyles[0].end)
        assertEquals(FontStyle.Italic, italicSupp.spanStyles[0].item.fontStyle)

        val boldDigitSupp = parseWhatsAppMarkdown("*${mathDigitZero}*")
        assertEquals(mathDigitZero, boldDigitSupp.text)
        assertEquals(1, boldDigitSupp.spanStyles.size)
        assertEquals(0, boldDigitSupp.spanStyles[0].start)
        assertEquals(2, boldDigitSupp.spanStyles[0].end)
        assertEquals(FontWeight.Bold, boldDigitSupp.spanStyles[0].item.fontWeight)

        // Emoji nao-letra colado antes ou depois permite formatacao.
        val emojiBold = parseWhatsAppMarkdown("${grinningEmoji}*texto*${grinningEmoji}")
        assertEquals("${grinningEmoji}texto${grinningEmoji}", emojiBold.text)
        assertEquals(1, emojiBold.spanStyles.size)
        assertEquals(2, emojiBold.spanStyles[0].start)
        assertEquals(7, emojiBold.spanStyles[0].end)
        assertEquals(FontWeight.Bold, emojiBold.spanStyles[0].item.fontWeight)

        val emojiItalic = parseWhatsAppMarkdown("${grinningEmoji}_texto_${grinningEmoji}")
        assertEquals("${grinningEmoji}texto${grinningEmoji}", emojiItalic.text)
        assertEquals(1, emojiItalic.spanStyles.size)
        assertEquals(2, emojiItalic.spanStyles[0].start)
        assertEquals(7, emojiItalic.spanStyles[0].end)
        assertEquals(FontStyle.Italic, emojiItalic.spanStyles[0].item.fontStyle)

        // Surrogates isolados nas bordas nao lancam excecao e nao viram letra/digito.
        val surrogateBold = parseWhatsAppMarkdown("${highSurrogateOnly}*texto*${lowSurrogateOnly}")
        assertEquals("${highSurrogateOnly}texto${lowSurrogateOnly}", surrogateBold.text)
        assertEquals(1, surrogateBold.spanStyles.size)
        assertEquals(1, surrogateBold.spanStyles[0].start)
        assertEquals(6, surrogateBold.spanStyles[0].end)
        assertEquals(FontWeight.Bold, surrogateBold.spanStyles[0].item.fontWeight)

        val surrogateItalic = parseWhatsAppMarkdown("${lowSurrogateOnly}_texto_${highSurrogateOnly}")
        assertEquals("${lowSurrogateOnly}texto${highSurrogateOnly}", surrogateItalic.text)
        assertEquals(1, surrogateItalic.spanStyles.size)
        assertEquals(1, surrogateItalic.spanStyles[0].start)
        assertEquals(6, surrogateItalic.spanStyles[0].end)
        assertEquals(FontStyle.Italic, surrogateItalic.spanStyles[0].item.fontStyle)

        // Guardas de indice nas extremidades da linha.
        assertEquals("*", parseWhatsAppMarkdown("*").text)
        assertEquals("_", parseWhatsAppMarkdown("_").text)
        assertEquals("ok", parseWhatsAppMarkdown("*ok*").text)
    }

    // ---------- 4. Guardiao estatico dos 3 arquivos da fatia ----------

    @Test
    fun `target files share helpers and contain no char-based length or isLetterOrDigit checks`() {
        val coordinatorPath = "src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt"
        val formatterPath = "src/main/java/com/barberflow/app/conversation/ConversationReplyFormatter.kt"
        val presentationPath = "src/main/java/com/barberflow/app/mensagens/MensagensPresentation.kt"

        val coordinator = readModuleFile(coordinatorPath)
        val formatter = readModuleFile(formatterPath)
        val presentation = readModuleFile(presentationPath)

        assertTrue(coordinator.contains("internal fun allCodePointsAreNameChars(text: String): Boolean"))
        assertTrue(coordinator.contains("base.codePointCount(0, base.length) == 1"))
        assertTrue(coordinator.contains("cleaned.codePointCount(0, cleaned.length) !in 2..40"))
        assertTrue(coordinator.contains("joined.codePointCount(0, joined.length) !in 2..40"))
        assertTrue(coordinator.contains("trimNonLetterOrDigitCodePoints(normalized).takeIf { it in ATTENDANT_COMMANDS }"))
        assertFalse(coordinator.contains("base.length == 1"))
        assertFalse(coordinator.contains("cleaned.length !in 2..40"))
        assertFalse(coordinator.contains("joined.length !in 2..40"))
        assertFalse(coordinator.contains(".trim { !it.isLetterOrDigit() }"))

        assertTrue(formatter.contains("first.codePointCount(0, first.length) !in 2..40"))
        assertTrue(formatter.contains("allCodePointsAreNameChars(first)"))
        assertFalse(formatter.contains("first.length !in 2..40"))
        assertFalse(formatter.contains("Character.codePointAt(first, index)"))

        assertTrue(
            presentation.contains(
                "if (openIndex > 0 && Character.isLetterOrDigit(Character.codePointBefore(line, openIndex))) return null",
            ),
        )
        assertTrue(
            presentation.contains(
                "val afterOk = candidate + 1 >= line.length || !Character.isLetterOrDigit(Character.codePointAt(line, candidate + 1))",
            ),
        )

        val charIsLetterOrDigitCall = Regex("""(?<!Character)\.isLetterOrDigit\s*\(|Char::isLetterOrDigit\b""")
        val offending = mutableListOf<String>()
        listOf(
            coordinatorPath to coordinator,
            formatterPath to formatter,
            presentationPath to presentation,
        ).forEach { (path, content) ->
            content.lines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (charIsLetterOrDigitCall.containsMatchIn(trimmed)) {
                    offending += "$path:${idx + 1}: $trimmed"
                }
            }
        }
        assertEquals(
            "Restaram chamadas Char.isLetterOrDigit fora da API de code point",
            emptyList<String>(),
            offending,
        )
    }
}
