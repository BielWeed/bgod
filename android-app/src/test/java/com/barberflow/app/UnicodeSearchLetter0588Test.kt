package com.barberflow.app

import com.barberflow.app.barbearia.hasSearchTextLetter
import com.barberflow.app.clientesconversas.FiltroClientes
import com.barberflow.app.clientesconversas.montarClientes
import com.barberflow.app.clientesconversas.primeiroNomeDe
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatoReconhecido
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.Reconhecimento
import com.barberflow.app.contatos.buscarContatos
import com.barberflow.app.conversation.extractFirstName
import com.barberflow.app.conversation.parseClientName
import com.barberflow.app.data.MessagingBindingEntity
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes da Fatia 3 da 0.5.88 (`fix-0588-unicode-search-letter`):
 * garante que todos os 6 arquivos de deteccao/parsing de letras reutilizam `hasSearchTextLetter`
 * e/ou iteracao segura por code points UTF-16 (`Character.codePointAt` / `isLetter` / `charCount`).
 */
class UnicodeSearchLetter0588Test {
    private val mathBoldA = "\uD835\uDC00" // U+1D400 MATHEMATICAL BOLD CAPITAL A
    private val mathBoldLowerA = "\uD835\uDC1A" // U+1D41A MATHEMATICAL BOLD SMALL A
    private val mathDigitZero = "\uD835\uDFCE" // U+1D7CE MATHEMATICAL BOLD DIGIT ZERO
    private val grinningEmoji = "\uD83D\uDE00" // U+1F600 nao e letra
    private val highSurrogateOnly = "\uD835"
    private val lowSurrogateOnly = "\uDC00"
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")

    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun readModuleFile(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    private fun blockedBinding(id: String, label: String, lastSeenAt: Long) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = label,
        clientId = null,
        paused = false,
        lastSeenAt = lastSeenAt,
        blocked = true,
    )

    private fun contatoReconhecido(chave: String, nome: String, numero: String) = ContatoReconhecido(
        contato = ContatoCelular(
            contactId = chave.hashCode().toLong(),
            chave = chave,
            nome = nome,
            numeros = listOf(NumeroContato(numero = numero, numeroNormalizado = null, tipo = 2, rotulo = null)),
        ),
        reconhecimento = Reconhecimento.Livre,
        conversaId = null,
        marcadorId = null,
        nomeRepetido = false,
        doisNumeros = false,
    )

    // ---------- 1. ClientesModelo.kt (ordenacao de BLOQUEADOS) ----------

    @Test
    fun `montarClientes blocked sorts supplementary letters with named entries and keeps non-letters last`() {
        val bindings = listOf(
            blockedBinding("b-phone", "+55 34 99999-0001", 1_000L),
            blockedBinding("b-emoji", "11999998888$grinningEmoji", 2_000L),
            blockedBinding("b-high", "11999998888$highSurrogateOnly", 3_000L),
            blockedBinding("b-low", "11999998888$lowSurrogateOnly", 4_000L),
            blockedBinding("b-zelia", "Zélia", 5_000L),
            blockedBinding("b-andre", "André", 6_000L),
            blockedBinding("b-math", "$mathBoldA$mathBoldLowerA", 7_000L),
        )

        val model = montarClientes(
            clients = emptyList(),
            bindings = bindings,
            sessions = emptyList(),
            appointments = emptyList(),
            now = 10_000L,
            zone = zone,
            filtro = FiltroClientes.BLOQUEADOS,
        )

        val names = model.linhas.map { it.nome }
        assertEquals(7, names.size)
        assertEquals(
            setOf("André", "Zélia", "$mathBoldA$mathBoldLowerA"),
            names.take(3).toSet(),
        )
        assertTrue(names.indexOf("André") < names.indexOf("Zélia"))
        assertEquals(
            setOf(
                "+55 34 99999-0001",
                "11999998888$grinningEmoji",
                "11999998888$highSurrogateOnly",
                "11999998888$lowSurrogateOnly",
            ),
            names.drop(3).toSet(),
        )
    }

    // ---------- 2. ContatosReconhecimento.kt (buscarContatos) ----------

    @Test
    fun `buscarContatos uses Unicode letter detection for digit mode and supplementary names`() {
        val lista = listOf(
            contatoReconhecido("k-andre", "André Souza", "(34) 99811-2020"),
            contatoReconhecido("k-math", "$mathBoldA$mathBoldLowerA Silva", "(34) 99123-4567"),
        )

        // Somente digitos, pontuacao, emojis nao-letra e surrogates isolados continuam no modo por digitos.
        assertEquals(listOf("k-andre"), buscarContatos(lista, "99811").map { it.chave })
        assertEquals(listOf("k-andre"), buscarContatos(lista, "+55 34 99811-2020").map { it.chave })
        assertEquals(listOf("k-andre"), buscarContatos(lista, "99811$grinningEmoji").map { it.chave })
        assertEquals(listOf("k-andre"), buscarContatos(lista, "99811$highSurrogateOnly").map { it.chave })
        assertEquals(listOf("k-andre"), buscarContatos(lista, "99811$lowSurrogateOnly").map { it.chave })

        // Letra BMP, acentuada ou suplementar UTF-16 impede cair no modo por digitos.
        assertTrue(buscarContatos(lista, "99811A").isEmpty())
        assertTrue(buscarContatos(lista, "99811é").isEmpty())
        assertTrue(buscarContatos(lista, "99811$mathBoldA").isEmpty())
        assertTrue(buscarContatos(lista, "99811$mathBoldLowerA").isEmpty())

        // Busca textual continua achando nomes BMP acentuados e suplementares.
        assertEquals(listOf("k-andre"), buscarContatos(lista, "ANDRE").map { it.chave })
        assertEquals(listOf("k-math"), buscarContatos(lista, "$mathBoldA$mathBoldLowerA").map { it.chave })
    }

    // ---------- 3. ClienteDetalheSheet.kt (primeiroNomeDe) ----------

    @Test
    fun `primeiroNomeDe splits supplementary letter names and keeps non-letter labels intact`() {
        assertEquals("Bruno", primeiroNomeDe("Bruno Lima"))
        assertEquals("André", primeiroNomeDe("  André Souza "))
        assertEquals("+55 34 99877-1203", primeiroNomeDe("+55 34 99877-1203"))
        assertEquals("12345 $grinningEmoji", primeiroNomeDe("12345 $grinningEmoji"))
        assertEquals("12345 $highSurrogateOnly", primeiroNomeDe("12345 $highSurrogateOnly"))
        assertEquals("12345 $lowSurrogateOnly", primeiroNomeDe("12345 $lowSurrogateOnly"))
        assertEquals("", primeiroNomeDe("   "))

        assertEquals("$mathBoldA$mathBoldLowerA", primeiroNomeDe("$mathBoldA$mathBoldLowerA Silva"))
        assertEquals(mathBoldA, primeiroNomeDe("$mathBoldA 999"))
        assertEquals("999", primeiroNomeDe("999 $mathBoldLowerA"))
    }

    // ---------- 4. ClienteLinha.kt (contrato estatico + predicado compartilhado) ----------

    @Test
    fun `cliente linha delegates phone detection to hasSearchTextLetter`() {
        val src = readModuleFile("src/main/java/com/barberflow/app/clientesconversas/ClienteLinha.kt")
        assertTrue(
            "ClienteLinha.kt deve importar hasSearchTextLetter",
            src.contains("import com.barberflow.app.barbearia.hasSearchTextLetter"),
        )
        assertTrue(
            "ClienteLinha.kt deve usar !hasSearchTextLetter(linha.nome) em ehTelefone",
            src.contains("val ehTelefone = !hasSearchTextLetter(linha.nome)"),
        )
        assertFalse(hasSearchTextLetter("+55 34 99877-1203"))
        assertFalse(hasSearchTextLetter("12345$grinningEmoji"))
        assertFalse(hasSearchTextLetter("12345$highSurrogateOnly"))
        assertFalse(hasSearchTextLetter("12345$lowSurrogateOnly"))
        assertTrue(hasSearchTextLetter("João"))
        assertTrue(hasSearchTextLetter("$mathBoldA$mathBoldLowerA"))
    }

    // ---------- 5. ConversationReplyFormatter.kt (extractFirstName) ----------

    @Test
    fun `extractFirstName accepts supplementary UTF-16 letters and rejects non-letters and lone surrogates`() {
        // BMP, acentos e pontuacao permitida.
        assertEquals("João", extractFirstName("joão Pedro"))
        assertEquals("Élen", extractFirstName("  --élen-- "))
        assertEquals("D'ávila", extractFirstName("D'ávila Souza"))
        assertEquals("Ana-clara", extractFirstName("Ana-Clara"))

        // Letras suplementares UTF-16 com e sem conectores.
        assertEquals("$mathBoldA$mathBoldLowerA", extractFirstName("$mathBoldA$mathBoldLowerA Silva"))
        assertEquals("$mathBoldA-$mathBoldLowerA", extractFirstName("$mathBoldA-$mathBoldLowerA"))
        assertEquals("D'${mathBoldA}vila", extractFirstName("d'${mathBoldA}vila"))
        // Na 0.5.89, codePointCount conta 1 letra suplementar como 1 code point (abaixo do minimo de 2).
        assertNull(extractFirstName(mathBoldA))

        // Digitos, pontuacao invalida, emojis nao-letra e surrogates isolados.
        assertNull(extractFirstName(""))
        assertNull(extractFirstName("1234"))
        assertNull(extractFirstName("João1"))
        assertNull(extractFirstName("João!"))
        assertNull(extractFirstName("João$grinningEmoji"))
        assertNull(extractFirstName("$grinningEmoji$grinningEmoji"))
        assertNull(extractFirstName("João$mathDigitZero"))
        assertNull(extractFirstName(highSurrogateOnly))
        assertNull(extractFirstName(lowSurrogateOnly))
        assertNull(extractFirstName("João$highSurrogateOnly"))
        assertNull(extractFirstName("João$lowSurrogateOnly"))
        assertNull(extractFirstName("$mathBoldA$highSurrogateOnly"))
        assertNull(extractFirstName("$mathBoldA$lowSurrogateOnly"))
    }

    // ---------- 6. PersistentConversationCoordinator.kt (parseClientName) ----------

    @Test
    fun `parseClientName handles supplementary UTF-16 code points safely in all checks`() {
        // Regressao BMP e acentos.
        assertEquals("João Pedro", parseClientName("joão pedro"))
        assertEquals("Dr. Carlos", parseClientName("Dr. Carlos"))
        assertEquals("J. Silva", parseClientName("J. Silva"))
        assertEquals("Oier", parseClientName("Oier"))
        assertNull(parseClientName("Oi-Maria"))
        assertNull(parseClientName("Dr. A"))

        // :231 e :247 — letras suplementares, hifen e apostrofo.
        assertEquals("$mathBoldA$mathBoldLowerA Silva", parseClientName("$mathBoldA$mathBoldLowerA Silva"))
        assertEquals("$mathBoldA-$mathBoldLowerA", parseClientName("$mathBoldA-$mathBoldLowerA"))
        assertEquals("$mathBoldA'$mathBoldLowerA", parseClientName("$mathBoldA'$mathBoldLowerA"))
        assertEquals("João D'${mathBoldA}vila", parseClientName("João D'${mathBoldA}vila"))

        // :251 — 1 letra suplementar tem length 2 em UTF-16, mas conta como apenas 1 letra.
        assertNull(parseClientName("Dr. $mathBoldA"))
        assertEquals("Dr. $mathBoldA$mathBoldLowerA", parseClientName("Dr. $mathBoldA$mathBoldLowerA"))
        assertEquals("Dr. ${mathBoldA}a", parseClientName("Dr. ${mathBoldA}a"))

        // :254 — trimStart nao pode descartar letra suplementar inicial e cair no prefixo "oi".
        assertEquals("${mathBoldA}oi", parseClientName("${mathBoldA}oi"))

        // :257 — letra suplementar logo apos prefixo rejeitado nao pode parecer nao-letra.
        assertEquals("Oi$mathBoldA", parseClientName("Oi$mathBoldA"))
        assertEquals("Menu$mathBoldA", parseClientName("Menu$mathBoldA"))
        assertEquals("Sim$mathBoldA", parseClientName("Sim$mathBoldA"))

        // :214 — surrogate isolado na abreviacao e ponto fora de abreviacoes permitidas.
        assertNull(parseClientName("Dr$highSurrogateOnly. Carlos"))
        // Na 0.5.89, isAllowedDottedWord usa codePointCount, aceitando 1 inicial suplementar com ponto.
        assertEquals("$mathBoldA. Carlos", parseClientName("$mathBoldA. Carlos"))

        // Digitos, pontuacao interna, emojis nao-letra e surrogates isolados.
        assertNull(parseClientName("1234"))
        assertNull(parseClientName("Carlos 2"))
        assertNull(parseClientName("Car!los"))
        assertNull(parseClientName("$grinningEmoji$grinningEmoji"))
        assertNull(parseClientName("A${grinningEmoji}B"))
        assertNull(parseClientName("A${mathDigitZero}B"))
        assertNull(parseClientName(highSurrogateOnly))
        assertNull(parseClientName(lowSurrogateOnly))
        assertNull(parseClientName("Oi$highSurrogateOnly"))
        assertNull(parseClientName("Oi$lowSurrogateOnly"))
        assertNull(parseClientName("$mathBoldA$highSurrogateOnly"))
        assertNull(parseClientName("$mathBoldA$lowSurrogateOnly"))
    }

    // ---------- 7. Guardiao estatico dos 6 arquivos da fatia ----------

    @Test
    fun `target files contain no remaining char-based isLetter calls`() {
        val targetFiles = listOf(
            "src/main/java/com/barberflow/app/clientesconversas/ClientesModelo.kt",
            "src/main/java/com/barberflow/app/contatos/ContatosReconhecimento.kt",
            "src/main/java/com/barberflow/app/clientesconversas/ClienteDetalheSheet.kt",
            "src/main/java/com/barberflow/app/clientesconversas/ClienteLinha.kt",
            "src/main/java/com/barberflow/app/conversation/ConversationReplyFormatter.kt",
            "src/main/java/com/barberflow/app/conversation/PersistentConversationCoordinator.kt",
        )
        val charIsLetterCall = Regex("""(?<!Character)\.(isLetter)\s*\(|Char::isLetter\b""")
        val offending = mutableListOf<String>()
        for (path in targetFiles) {
            readModuleFile(path).lines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                if (charIsLetterCall.containsMatchIn(trimmed)) {
                    offending += "$path:${idx + 1}: $trimmed"
                }
            }
        }
        assertEquals("Restaram chamadas Char.isLetter fora da API de code point", emptyList<String>(), offending)
    }
}
