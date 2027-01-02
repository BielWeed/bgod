package com.barberflow.app.conversation

import androidx.room.withTransaction
import com.barberflow.app.agenda.FreeSlotsIndex
import com.barberflow.app.barbearia.hasSearchTextLetter
import com.barberflow.app.data.*
import com.barberflow.app.messaging.isInvisibleChar
import com.barberflow.app.messaging.stripInvisibleChars
import com.barberflow.app.messaging.truncateWithEllipsis
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.UUID

/** O que o robô fez com um horário de verdade (para avisar o dono no celular depois da gravação). */
enum class BookingChangeKind { BOOKED, CANCELLED, RESCHEDULED }

/**
 * Um agendamento que o robô acabou de criar, cancelar ou remarcar. Só existe quando a loja realmente mudou
 * (nunca num COMPLETE que apenas carrega a reserva anterior). [previousStartsAtEpochMs] é o início ANTES da mudança
 * (cancelar e remarcar), lido antes de gravar.
 */
data class BookingChange(
    val kind: BookingChangeKind,
    val appointmentId: String,
    val previousStartsAtEpochMs: Long? = null,
)

data class ProcessResult(
    val session: Session,
    val reply: String? = null,
    val duplicate: Boolean = false,
    val bookingId: String? = null,
    val outboxId: String? = null,
    val unrecognizedInput: Boolean = false,
    /** O cliente pediu um atendente nesta mensagem (transição para HUMAN). Só no robô de verdade. */
    val humanRequested: Boolean = false,
    /** Mudança real de agendamento nesta mensagem. Só no robô de verdade. */
    val bookingChange: BookingChange? = null,
    /** O robô desistiu na 3ª mensagem não entendida (transição para HUMAN). Só no robô de verdade. */
    val robotGaveUp: Boolean = false,
)

private val REJECTED_NAME_PREFIXES = listOf(
    "menu", "voltar", "sair", "cancelar", "agendar", "marcar", "remarcar", "reagendar", "mudar", "muda", "trocar", "troca", "alterar", "passar", "adiar", "horario",
    "atendente", "falar", "reiniciar", "agendamentos", "meus agendamentos", "consultar", "confirmar", "inicio",
    "quero", "queria", "gostaria", "preciso",
    "oi", "ola", "opa", "eai", "eae", "e ai",
    "bom dia", "boa tarde", "boa noite", "tudo bem", "td certo",
    "obrigado", "obrigada", "valeu", "flw", "obg", "obgd", "tchau",
    "brigado", "brigada", "grato", "grata", "suave", "aceitam", "seguinte", "precisava",
    "desculpa", "desculpe", "perdao", "combinado", "fechado", "fechou",
    "por favor", "tanto faz", "outro dia", "semana que vem", "boa semana", "bom trabalho",
    "qualquer", "quais",
    "sim", "nao", "ok",
    // "Oi, meu amor" fala com a barbearia. "Linda" e "Flor" sozinhos são nomes.
    "minha linda", "meu lindo", "minha querida", "meu querido", "minha flor", "meu amor", "meu bem", "meu anjo", "minha amiga", "meu amigo",
)

/** Voto de festa na resposta à pergunta do nome ("Feliz ano novo!"). "Feliz" ou "Natal" sozinhos podem ser sobrenome. */
private val HOLIDAY_WISH = Regex("""\b(?:feliz (?:ano|novo ano|virada|natal|pascoa|aniversario|dia)|(?:boas|otimas) festas|boas entradas|(?:bom|abencoado) natal|(?:bom|otimo|prospero) ano|boa virada)\b""")

internal val CURLY_APOSTROPHES = Regex("[\u2018\u2019\u00B4`]")

/** Serviços que o cliente escreve no lugar do nome, sem acento. "Corte Real" é sobrenome. */
private const val SERVICE_WORDS = "corte(?![ -]real\\b)|cortar|barba|cabelos?|sobrancelhas?|degrade|pezinho"

/**
 * Começo de quem ignora a pergunta do nome e já diz o que quer ("Corte e barba", "Tem horário hoje"). Só o COMEÇO e só a palavra
 * inteira: "João Barba", "Maria Beleza" e "Corte Real" são nomes. "Terça", "Quinta" e "Domingo" sozinhos também podem ser.
 */
private val NOT_A_NAME_START = Regex(
    "^(?:(?:(?:so|um|fazer) )*(?:[ao] )?(?:$SERVICE_WORDS)|eu|ja|cliente|horarios|agendamento|encaixe|posso|" +
        "tem|vagas?|pode|da (?:pra|para)|hoje|amanha|agora|sabado|segunda|quarta|sexta|(?:terca|quinta)[ -]feira|" +
        "(?:na|no) (?:segunda|terca|quarta|quinta|sexta|sabado|domingo)|(?:pra|pro|para) \\S+|(?:(?:de|a|pela) )?(?:manha|tarde|noite)|depois|mais tarde|" +
        "quanto|qual|quando|onde|que|como|aceita|precos?|valor(?:es)?|tabela|endereco|" +
        "fala (?:ai|mano|irmao|chefe|parceiro|amigo|meu)|salve|tudo|beleza|blz|vlw|oi{2,}|oi+e+|k{3,}|ta)\\b",
)

private val EXTRA_NOT_A_NAME_START = Regex(
    "^(?:td\\s+(?:bem|bom)|de\\s+boa|boa\\s+(?:chefe|amigo)|novo\\s+aqui|" +
        "so\\s+(?:quero|queria|gostaria|preciso|precisava|vou|vim|olhando|vendo|perguntando)|" +
        "(?:vou|vim)\\s+(?:(?:pelo|pela|pra|pro|para|de)\\s+)?(?:(?:[ao]|um|uma)\\s+)?(?:$SERVICE_WORDS|agendar|marcar|remarcar|reagendar|fazer))\\b",
)

private val GREETING_PREFIXES: List<List<String>> = listOf(
    listOf("bom", "dia"),
    listOf("boa", "tarde"),
    listOf("boa", "noite"),
    listOf("e", "ai"),
    listOf("fala", "ai"),
    listOf("oi"),
    listOf("ola"),
    listOf("opa"),
    listOf("eai"),
    listOf("eae"),
    listOf("salve"),
)

private val ALLOWED_NAME_ABBREVIATIONS = setOf("dr", "dra", "sr", "sra", "prof", "profa", "jr")

private val INTRO_NAME_PHRASES: List<List<String>> = listOf(
    listOf("pode", "me", "chamar", "de"),
    listOf("pode", "chamar", "de"),
    listOf("o", "meu", "nome", "e"),
    listOf("meu", "nome", "e"),
    listOf("eu", "me", "chamo"),
    listOf("eu", "sou", "o"),
    listOf("eu", "sou", "a"),
    listOf("aqui", "e", "o"),
    listOf("aqui", "e", "a"),
    listOf("me", "chamo"),
    listOf("eu", "chamo"),
    listOf("chamo"),
    listOf("eu", "sou"),
    listOf("sou", "o"),
    listOf("sou", "a"),
    listOf("aqui", "e"),
    listOf("e", "o"),
    listOf("e", "a"),
    listOf("sou"),
)

private val GREETING_INTRO_PHRASES: List<List<String>> =
    INTRO_NAME_PHRASES.filterNot { it == listOf("e", "o") || it == listOf("e", "a") }

private fun isEdgeNoiseCodePoint(cp: Int): Boolean {
    if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return true
    if (cp == '!'.code || cp == '.'.code || cp == ','.code || cp == ';'.code ||
        cp == ':'.code || cp == '~'.code || cp == '*'.code || cp == '_'.code ||
        cp == '-'.code || cp == '\''.code
    ) return true
    if (cp <= Char.MAX_VALUE.code && isInvisibleChar(cp.toChar())) return true
    if (cp == 0x20E3 || cp in 0xE0020..0xE007F) return true
    return when (Character.getType(cp)) {
        Character.OTHER_SYMBOL.toInt(),
        Character.MODIFIER_SYMBOL.toInt(),
        Character.MATH_SYMBOL.toInt(),
        Character.CURRENCY_SYMBOL.toInt(),
        -> true
        else -> false
    }
}

private fun trimEdgeNoise(text: String): String {
    var start = 0
    var end = text.length
    while (start < end) {
        val cp = Character.codePointAt(text, start)
        if (!isEdgeNoiseCodePoint(cp)) break
        start += Character.charCount(cp)
    }
    while (end > start) {
        val cp = Character.codePointBefore(text, end)
        if (!isEdgeNoiseCodePoint(cp)) break
        end -= Character.charCount(cp)
    }
    return text.substring(start, end)
}

private fun stripAccentsLower(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")

private fun matchPhrasePrefix(
    tokens: List<String>,
    startIndex: Int,
    phrase: List<String>,
    trailingPunct: String,
): Int? {
    if (tokens.size - startIndex < phrase.size) return null
    for (i in phrase.indices) {
        val rawToken = if (i == phrase.lastIndex) {
            tokens[startIndex + i].trimEnd { it in trailingPunct }
        } else {
            tokens[startIndex + i]
        }
        if (stripAccentsLower(rawToken) != phrase[i]) return null
    }
    return phrase.size
}

private fun stripIntroPhrase(text: String): String {
    val tokens = text.split(" ")
    for (phrase in INTRO_NAME_PHRASES) {
        val len = matchPhrasePrefix(tokens, 0, phrase, ":,-;.")
        if (len != null) {
            return trimEdgeNoise(tokens.drop(len).joinToString(" "))
                .replace(Regex("\\s+"), " ")
        }
    }
    for (greeting in GREETING_PREFIXES) {
        val greetingLen = matchPhrasePrefix(tokens, 0, greeting, ":,-;.!") ?: continue
        var introStart = greetingLen
        while (introStart < tokens.size && tokens[introStart].all { it in ":,-;.!" }) {
            introStart += 1
        }
        for (phrase in GREETING_INTRO_PHRASES) {
            val introLen = matchPhrasePrefix(tokens, introStart, phrase, ":,-;.")
            if (introLen != null) {
                return trimEdgeNoise(tokens.drop(introStart + introLen).joinToString(" "))
                    .replace(Regex("\\s+"), " ")
            }
        }
    }
    return text
}

private fun allCodePointsAreLetters(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        if (!Character.isLetter(cp)) return false
        index += Character.charCount(cp)
    }
    return true
}

internal fun allCodePointsAreNameChars(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        if (!Character.isLetter(cp) && cp != '-'.code && cp != '\''.code) return false
        index += Character.charCount(cp)
    }
    return true
}

internal fun hasAnyDigitCodePoint(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        if (Character.isDigit(cp)) return true
        index += Character.charCount(cp)
    }
    return false
}

private fun countLetterCodePoints(text: String): Int {
    var count = 0
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        if (Character.isLetter(cp)) count += 1
        index += Character.charCount(cp)
    }
    return count
}

private fun trimStartNonLetterCodePoints(text: String): String {
    var index = 0
    while (index < text.length) {
        val cp = Character.codePointAt(text, index)
        if (Character.isLetter(cp)) return text.substring(index)
        index += Character.charCount(cp)
    }
    return ""
}

internal fun trimNonLetterOrDigitCodePoints(text: String): String {
    var start = 0
    var end = text.length
    while (start < end) {
        val cp = Character.codePointAt(text, start)
        if (Character.isLetterOrDigit(cp)) break
        start += Character.charCount(cp)
    }
    while (end > start) {
        val cp = Character.codePointBefore(text, end)
        if (Character.isLetterOrDigit(cp)) break
        end -= Character.charCount(cp)
    }
    return text.substring(start, end)
}

private fun isAllowedDottedWord(word: String, isLastWord: Boolean): Boolean {
    if (isLastWord || !word.endsWith('.')) return false
    val base = word.dropLast(1)
    if (base.isEmpty() || !allCodePointsAreLetters(base)) return false
    return base.codePointCount(0, base.length) == 1 || stripAccentsLower(base) in ALLOWED_NAME_ABBREVIATIONS
}

/** Validates and formats a customer name replied on first WhatsApp contact (2..40 chars, <= 4 words, no digits, >= 1 letter). */
internal fun parseClientName(raw: String): String? {
    if (raw.any { it == '\n' || it == '\r' || it.code < 32 }) return null
    // O teclado do iPhone troca o apóstrofo reto pelo curvo ("D’Ávila"); outros mandam o acento solto ("D´Ávila").
    val nfc = stripInvisibleChars(
        normalizeUnicodeSpaces(Normalizer.normalize(raw, Normalizer.Form.NFC)).replace(CURLY_APOSTROPHES, "'"),
    )
    val trimmed = trimEdgeNoise(nfc)
    if ('?' in trimmed) return null
    val collapsed = trimmed.replace(Regex("\\s+"), " ")
    if (collapsed.isEmpty()) return null
    val cleaned = stripIntroPhrase(collapsed)
    if (cleaned.codePointCount(0, cleaned.length) !in 2..40) return null
    if (!hasSearchTextLetter(cleaned) || hasAnyDigitCodePoint(cleaned)) return null
    val rawWords = cleaned.split(" ")
    if (rawWords.size > 4) return null
    var hasAllowedDottedWord = false
    val words = rawWords.mapIndexed { idx, rawWord ->
        if (isAllowedDottedWord(rawWord, idx == rawWords.lastIndex)) {
            hasAllowedDottedWord = true
            rawWord
        } else {
            rawWord.trim { it == '-' || it == '\'' }
        }
    }
    val hasInvalidWord = words.withIndex().any { (idx, word) ->
        if (isAllowedDottedWord(rawWords[idx], idx == rawWords.lastIndex) && word == rawWords[idx]) {
            false
        } else {
            !hasSearchTextLetter(word) || !allCodePointsAreNameChars(word)
        }
    }
    if (hasInvalidWord) return null
    if (hasAllowedDottedWord && words.none { !it.endsWith('.') && countLetterCodePoints(it) >= 2 }) return null
    val joined = words.joinToString(" ")
    if (joined.codePointCount(0, joined.length) !in 2..40) return null
    val normalized = trimStartNonLetterCodePoints(stripAccentsLower(joined))
    if (REJECTED_NAME_PREFIXES.any { prefix ->
            normalized == prefix ||
                (normalized.startsWith(prefix) && !Character.isLetter(Character.codePointAt(normalized, prefix.length)))
        }
    ) return null
    if (HOLIDAY_WISH.containsMatchIn(normalized) ||
        NOT_A_NAME_START.containsMatchIn(normalized) ||
        EXTRA_NOT_A_NAME_START.containsMatchIn(normalized)
    ) return null
    val locale = Locale.forLanguageTag("pt-BR")
    return words.joinToString(" ") { word ->
        val lower = word.lowercase(locale)
        lower.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
        }
    }
}

/** Parses a direct time typed by the customer ("15:00", "9:30", "15h", "15h30") into canonical "HH:mm". */
internal fun parseTypedTime(raw: String): String? {
    val trimmed = raw.trim()
    val match = Regex("^(\\d{1,2})(?::(\\d{2})|[hH](\\d{2})?)$").matchEntire(trimmed) ?: return null
    val hour = match.groupValues[1].toIntOrNull() ?: return null
    val minutePart = match.groupValues[2].ifEmpty { match.groupValues[3] }
    val minute = if (minutePart.isEmpty()) 0 else minutePart.toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return "%02d:%02d".format(Locale.ROOT, hour, minute)
}

class PersistentConversationCoordinator(
    private val db: AppDatabase,
    private val operational: Boolean = false,
    private val pauseGate: suspend (String) -> Boolean = { db.dao().settingsValue()?.paused != false }
) {
    // Cada lote operacional cria uma instância: só respostas PENDING enfileiradas aqui valem como rajada.
    private val enqueuedOutboxIds = Collections.synchronizedSet(HashSet<String>())

    /** Inbound claim, state, reservation and reply commit together or all roll back. */
    suspend fun process(
        eventId: String,
        conversationId: String,
        clientId: String,
        text: String,
        now: Long,
        paused: Boolean = false,
        preservePendingPrompt: Boolean = false,
        handoffOnUnrecognized: Boolean = false,
        sentAt: Long = now,
    ): ProcessResult {
        var enqueuedId: String? = null
        val result = db.withTransaction {
        require(eventId.isNotBlank() && conversationId.isNotBlank() && clientId.isNotBlank())
        val dao = db.dao()
        val client = requireNotNull(dao.client(clientId)) { "Cadastre o cliente antes de iniciar a conversa." }
        val stored = dao.conversation(conversationId)
        require(stored == null || stored.clientId == clientId) { "Conversa vinculada a outro cliente." }
        var current = stored?.toSession() ?: Session()
        var bookingKey = stored?.bookingKey ?: UUID.randomUUID().toString()
        if (dao.insertEvent(InboundEventEntity(eventId, now)) == -1L) {
            return@withTransaction ProcessResult(current, duplicate = true, bookingId = current.completedAppointmentId(bookingKey))
        }
        if (stored == null) db.menus().delete(conversationId)
        if (paused || pauseGate(conversationId) || current.paused || current.step == Step.HUMAN) {
            dao.cancelPendingOutbox(conversationId)
            dao.saveConversation(current.toEntity(conversationId, clientId, now, bookingKey))
            return@withTransaction ProcessResult(current)
        }
        val preferences = dao.conversationPreferences() ?: ConversationPreferencesEntity()
        val withEmojis = ConversationStyles.usesDecorativeEmojis(preferences.stylePresetId)
        // WhatsApp automation always operates through numbered menus (menusOnly column retained in Room).
        val menusOnly = true
        val zone = businessZone()
        val storeToday = zone?.let { Instant.ofEpochMilli(now).atZone(it).toLocalDate() }
        val engine = ConversationEngine(
            menuQuestion = text("menu_question"),
            menusOnly = menusOnly,
            referenceYear = storeToday?.year ?: LocalDate.now().year,
            referenceDate = storeToday,
        )
        val timedOut = stored != null && now - stored.updatedAt > preferences.timeoutMinutes * 60_000L
        val expired = timedOut && current.step != Step.COMPLETE
        val pendingPrompt = if (preservePendingPrompt && stored != null && !timedOut) {
            dao.pendingOutboxForConversation(conversationId)
                .lastOrNull { !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) && it.attempts < 3 }
        } else null
        if (!client.nameConfirmed) {
            val normalized = normalize(text)
            val attendant = attendantCommand(normalized)
            // Engole enquanto a pergunta do nome DESTA sessão/cliente ainda não chegou ao cliente, ou enquanto há um
            // "não entendi" na fila e o balão seguinte também não é nome: o nome válido continua passando.
            if (pendingPrompt != null &&
                current.step == Step.ASK_NAME &&
                attendant == null &&
                (!nameQuestionReachedClient(conversationId, clientId, bookingKey) || smallTalkReply(text) != null || parseClientName(text) == null)
            ) {
                return@withTransaction ProcessResult(
                    session = current,
                    reply = null,
                    outboxId = pendingPrompt.id,
                    unrecognizedInput = false,
                )
            }
            // A newer inbound event supersedes unsent prompts while preserving pending confirmations. Never erase evidence of an attempted send.
            dao.cancelSupersededOutbox(conversationId)
            val transition = when {
                attendant != null ->
                    engine.handle(current, attendant)
                current.step == Step.ASK_NAME &&
                    !expired &&
                    (!preservePendingPrompt || nameQuestionReachedClient(conversationId, clientId, bookingKey)) -> {
                    val greeted = smallTalkReply(text)
                    val parsedName = if (greeted == null) parseClientName(text) else null
                    if (parsedName != null) {
                        dao.saveClient(client.copy(name = parsedName, nameConfirmed = true))
                        saveMenu(conversationId, now, MenuSnapshot("MAIN"))
                        Transition(
                            Session(step = Step.SERVICE),
                            joinBlocks(
                                text("menu_question"),
                                MenuCopy.MAIN_LINES,
                                MenuCopy.MAIN_FOOTER,
                            ),
                            messageKey = "name_registered",
                        )
                    } else if (operational && handoffOnUnrecognized) {
                        engine.handle(current, "atendente").copy(unrecognizedInput = true)
                    } else if (greeted != null) {
                        // Ainda conta no limite contra robô: outro robô também cumprimenta.
                        Transition(Session(step = Step.ASK_NAME), joinBlocks(greeted, "Antes de começarmos, qual é o seu *nome*?"), unrecognizedInput = true)
                    } else {
                        Transition(
                            Session(step = Step.ASK_NAME),
                            "",
                            messageKey = "name_invalid",
                            unrecognizedInput = true,
                        )
                    }
                }
                else -> {
                    if (stored != null) bookingKey = UUID.randomUUID().toString()
                    db.menus().delete(conversationId)
                    Transition(
                        Session(step = Step.ASK_NAME),
                        "Antes de começarmos, qual é o seu *nome*?",
                        messageKey = "greeting",
                    )
                }
            }
            val next = transition.session
            if (next.step == Step.HUMAN) {
                dao.cancelPendingOutbox(conversationId)
                db.menus().delete(conversationId)
            }
            dao.saveConversation(next.toEntity(conversationId, clientId, now, bookingKey))
            if (preferences.metricsConsent) {
                val started = current.step == Step.ASK_NAME && next.step == Step.SERVICE
                val human = current.step != Step.HUMAN && next.step == Step.HUMAN && !transition.unrecognizedInput
                if (started || human) {
                    val source = if (operational) "operational" else "simulator"
                    val metrics = dao.conversationMetrics(source) ?: ConversationMetricsEntity(source)
                    fun increment(value: Long, counted: Boolean) = if (counted && value < Long.MAX_VALUE) value + 1 else value
                    dao.saveConversationMetrics(
                        metrics.copy(
                            started = increment(metrics.started, started),
                            human = increment(metrics.human, human),
                        ),
                    )
                }
            }
            val enteredHuman = operational && current.step != Step.HUMAN && next.step == Step.HUMAN
            val robotGaveUp = enteredHuman && transition.unrecognizedInput
            val humanRequested = enteredHuman && !robotGaveUp
            val reply = if (next.step != Step.HUMAN && (transition.reply.isNotBlank() || transition.messageKey != null)) {
                ConversationReplyFormatter(db).format(transition, clientId, preferences).takeIf { it.isNotBlank() }
            } else if (enteredHuman) HumanWaiting.CONFIRMATION else null
            val outboxId = reply?.let {
                val id = "reply:$eventId"
                val key = when {
                    enteredHuman -> HumanWaiting.handoffKey(conversationId, now, eventId)
                    next.step == Step.ASK_NAME -> askNameKey(clientId, bookingKey, eventId)
                    else -> id
                }
                check(dao.enqueue(OutboxEntity(id, conversationId, it, key)) != -1L) { "Reply key already exists" }
                enqueuedId = id
                id
            }
            if (outboxId != null && next.step == Step.SERVICE) {
                saveMenu(conversationId, now, MenuSnapshot("MAIN", outboxId = outboxId))
            }
            return@withTransaction ProcessResult(
                next,
                reply,
                outboxId = outboxId,
                unrecognizedInput = reply != null && transition.unrecognizedInput,
                humanRequested = humanRequested,
                robotGaveUp = robotGaveUp,
            )
        }
        val normalizedInput = normalize(text)
        val optionNumber = menuOptionNumber(text)
        val initialMenu = MenuSnapshot.read(db.menus().get(conversationId))
        // "Sim" escrito só vale como resposta ao que o cliente já recebeu. O número 1 tem regra própria: ver [unansweredSinceReview].
        val clearYes = isClearYes(text) &&
            (!preservePendingPrompt || answersShownMessage(conversationId, initialMenu?.rebuiltOutboxId, sentAt))
        if (pendingPrompt != null) {
            if (!isEffectiveInputForCurrentStep(conversationId, current, text, normalizedInput, initialMenu, menusOnly, zone, clearYes, clientId, now)) {
                return@withTransaction ProcessResult(
                    session = current,
                    reply = null,
                    bookingId = current.completedAppointmentId(bookingKey),
                    outboxId = pendingPrompt.id,
                    unrecognizedInput = false,
                )
            }
        }
        val restart = normalizedInput in setOf("menu", "reiniciar") || (menusOnly && optionNumber == 0)
        // Olha o estado da resposta do menu ANTES de cancelSupersededOutbox cancelar pendentes de rajada.
        // O 1 do resumo depois de uma mensagem que ficou sem resposta também reenvia o resumo: o próximo 1 confirma.
        val menuUndelivered = !timedOut && !restart && preservePendingPrompt && (
            isMenuUndelivered(conversationId, initialMenu) ||
                current.step == Step.REVIEW && optionNumber == 1 && unansweredSinceReview(conversationId, initialMenu?.rebuiltOutboxId, sentAt)
            )
        // A newer inbound event supersedes unsent prompts while preserving pending confirmations. Never erase evidence of an attempted send.
        dao.cancelSupersededOutbox(conversationId)
        val wasComplete = current.step == Step.COMPLETE
        if (timedOut || restart) {
            current = Session()
            bookingKey = UUID.randomUUID().toString()
            db.menus().delete(conversationId)
        }
        val action = when {
            restart -> null
            timedOut -> if (normalizedInput in APPOINTMENTS_COMMANDS) {
                appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone)
            } else if (asksAboutOwnBooking(text, clientId, now)) {
                // Um número junto na rajada ainda não viu esta lista.
                appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone).copy(menuRebuilt = true)
            } else {
                null
            }
            else -> actionTransition(current, text, clientId, now, conversationId, menusOnly, engine, menuUndelivered, zone)
        }
        if (action != null && action.session != current) bookingKey = UUID.randomUUID().toString()
        val attendant = attendantCommand(normalizedInput)
        var transition = when {
            attendant != null -> engine.handle(current, attendant)
            action != null -> action
            expired -> mainMenu(conversationId, now, engine).let { it.copy(messageKey = "expired") }
            else -> validatedTransition(current, text, now, engine, conversationId, clientId, menusOnly, withEmojis, menuUndelivered, zone, clearYes)
        }
        if (!timedOut && !restart && wasComplete && transition.session.step != Step.COMPLETE) {
            bookingKey = UUID.randomUUID().toString()
        }
        val bookingAttempt = transition.command is Command.ConfirmBooking
        val confirmationAction = transition.command is Command.ConfirmBooking ||
            transition.command is Command.CancelBooking ||
            transition.command is Command.RescheduleBooking
        // Estado do agendamento ANTES de gravar: é o que separa uma mudança de verdade (aviso ao dono) de um COMPLETE
        // que só repete uma reserva antiga. Só no robô de verdade; o simulador não lê nada a mais.
        val commandBeforeConfirm = transition.command
        val appointmentBefore = if (!operational) null else when (commandBeforeConfirm) {
            is Command.ConfirmBooking -> dao.appointment(bookingKey)
            is Command.CancelBooking, is Command.RescheduleBooking ->
                transition.session.targetAppointmentId?.let { dao.appointment(it) }
            null -> null
        }
        transition = when (transition.command) {
            is Command.ConfirmBooking -> confirm(transition, current, clientId, bookingKey, now, conversationId, menusOnly, preferences, zone)
            is Command.CancelBooking, is Command.RescheduleBooking -> confirmExisting(transition, current, clientId, bookingKey, now, conversationId, menusOnly, preferences, zone)
            null -> transition
        }
        transition = when {
            !transition.menuRendered && transition.session.step == Step.DATE && current.step != Step.DATE ->
                dateMenu(conversationId, now, transition.session, transition.menuPrefix, menusOnly, zone = zone).let {
                    if (transition.menuRebuilt) it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.DATE) else it
                }
            !transition.menuRendered && transition.session.step == Step.TIME && current.step != Step.TIME && transition.session.date != null ->
                timeMenu(conversationId, now, transition.session, transition.menuPrefix, menusOnly, withEmojis = withEmojis, zone = zone).let {
                    if (transition.menuRebuilt) it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) else it
                }
            else -> transition
        }
        // Continua contando como não entendida: a proteção contra robô falando com robô não muda.
        val greeted = if (transition.unrecognizedInput) smallTalk(current, initialMenu, text) else null
        if (greeted != null) transition = repeatQuestion(transition)
        // "Tudo certo" no resumo não confirma nem é cumprimento: só repete as opções.
        val greeting = greeted.orEmpty().takeUnless { current.step == Step.REVIEW && '?' !in text && it.endsWith("Tudo bem por aqui.") }.orEmpty()
        if (operational && handoffOnUnrecognized && transition.unrecognizedInput) {
            transition = engine.handle(current, "atendente").copy(unrecognizedInput = true)
        }
        val next = transition.session
        // Pedir o barbeiro cancela o que o robô ainda ia perguntar. No robô de verdade NÃO cancela a confirmação de um horário que
        // acabou de ser gravado na agenda (deste lote ou de um lote anterior): ela sai na mesma mensagem do aviso do pedido.
        if (next.step == Step.HUMAN) {
            if (operational) dao.cancelSupersededOutbox(conversationId) else dao.cancelPendingOutbox(conversationId)
        }
        if (next.step in setOf(Step.HUMAN, Step.COMPLETE)) db.menus().delete(conversationId)
        dao.saveConversation(next.toEntity(conversationId, clientId, now, bookingKey))
        if (preferences.metricsConsent) {
            val started = action == null && current.step == Step.START && next.step == Step.SERVICE && next.mode == ConversationMode.BOOK
            val completed = bookingAttempt && next.step == Step.COMPLETE
            val failed = bookingAttempt && next.step != Step.COMPLETE
            val human = current.step != Step.HUMAN && next.step == Step.HUMAN && !transition.unrecognizedInput
            if (started || completed || failed || human) {
                val source = if (operational) "operational" else "simulator"
                val metrics = dao.conversationMetrics(source) ?: ConversationMetricsEntity(source)
                fun increment(value: Long, counted: Boolean) = if (counted && value < Long.MAX_VALUE) value + 1 else value
                dao.saveConversationMetrics(metrics.copy(started = increment(metrics.started, started),
                    completed = increment(metrics.completed, completed), failed = increment(metrics.failed, failed), human = increment(metrics.human, human)))
            }
        }
        // Pedido de barbeiro ou 3ª mensagem não entendida no robô de verdade: o cliente recebe UM aviso (linha `handoff:`, a única que sai em HUMAN).
        val enteredHuman = operational && current.step != Step.HUMAN && next.step == Step.HUMAN
        val robotGaveUp = enteredHuman && transition.unrecognizedInput
        val humanRequested = enteredHuman && !robotGaveUp
        val reply = if (next.step != Step.HUMAN && (transition.reply.isNotBlank() || transition.messageKey != null)) {
            joinBlocks(greeting, ConversationReplyFormatter(db).format(transition, clientId, preferences)).takeIf { it.isNotBlank() }
        } else if (enteredHuman) HumanWaiting.CONFIRMATION else null
        val completedAppointmentId = next.completedAppointmentId(bookingKey)
        val isConfirmation = confirmationAction && next.step == Step.COMPLETE
        val outboxId = reply?.let {
            val id = "reply:$eventId"
            val deduplicationKey = when {
                enteredHuman -> HumanWaiting.handoffKey(conversationId, now, eventId)
                !isConfirmation -> id
                !completedAppointmentId.isNullOrBlank() ->
                    "$CONFIRMATION_DEDUP_PREFIX$eventId$CONFIRMATION_APPOINTMENT_MARKER$completedAppointmentId"
                else -> "$CONFIRMATION_DEDUP_PREFIX$eventId"
            }
            check(dao.enqueue(OutboxEntity(id, conversationId, it, deduplicationKey)) != -1L) { "Reply key already exists" }
            enqueuedId = id
            id
        }
        if (outboxId != null) {
            MenuSnapshot.read(db.menus().get(conversationId))?.let { saved ->
                val trackDelivery = next.step != Step.REVIEW && saved.kind in TRACKED_MENU_KINDS
                val nextRebuilt = if (transition.menuRebuilt) outboxId else saved.rebuiltOutboxId
                val nextOutbox = if (trackDelivery && (saved.outboxId == null || transition.menuRebuilt)) {
                    outboxId
                } else {
                    saved.outboxId
                }
                if (nextRebuilt != saved.rebuiltOutboxId || nextOutbox != saved.outboxId) {
                    saveMenu(conversationId, now, saved.copy(rebuiltOutboxId = nextRebuilt, outboxId = nextOutbox))
                }
            }
        }
        val bookingChange = if (operational && isConfirmation) {
            realBookingChange(commandBeforeConfirm, appointmentBefore, completedAppointmentId)
        } else null
        ProcessResult(
            next,
            reply,
            bookingId = completedAppointmentId,
            outboxId = outboxId,
            unrecognizedInput = reply != null && transition.unrecognizedInput,
            humanRequested = humanRequested,
            bookingChange = bookingChange,
            robotGaveUp = robotGaveUp,
        )
        }
        enqueuedId?.let { enqueuedOutboxIds += it }
        return result
    }

    /**
     * A pergunta do nome DESTA sessão/cliente já chegou ao cliente (SENT, ou UNCERTAIN: pode ter chegado)?
     * Aceita só linhas `askname:` com o `clientId` e `bookingKey` atuais (e depois do último pedido de barbeiro):
     * envios antigos de outro cliente após "Separar"/"Trocar cliente", de antes do timeout ou avisos de espera
     * nunca contam como pergunta do nome desta sessão. A fila vem da linha mais nova para a mais antiga.
     */
    private suspend fun nameQuestionReachedClient(
        conversationId: String,
        clientId: String,
        bookingKey: String,
    ): Boolean {
        val prefix = askNamePrefix(clientId, bookingKey)
        return db.dao().outboxForConversation(conversationId, 100)
            .takeWhile { !it.deduplicationKey.startsWith(HumanWaiting.HANDOFF_PREFIX) }
            .any { it.deduplicationKey.startsWith(prefix) && it.podeTerChegado }
    }

    /**
     * A lista reconstruída salva em [menu] já saiu para o cliente (SENT ou UNCERTAIN)?
     * Menus normais (`rebuiltOutboxId == null`) já valem; menus reconstruídos após alteração no catálogo/agenda
     * só aceitam escolha numérica depois que a resposta correspondente sai da fila.
     */
    private suspend fun rebuiltMenuReachedClient(conversationId: String, menu: MenuSnapshot?): Boolean {
        val outboxId = menu?.rebuiltOutboxId ?: return true
        val row = db.dao().outboxMessage(outboxId) ?: return false
        return row.conversationId == conversationId && row.podeTerChegado
    }

    /**
     * O menu salvo em [menu] não chegou ao cliente (FAILED, CANCELLED, linha inexistente ou PENDING de lote anterior)?
     * Deve ser avaliado ANTES de [BarberDao.cancelSupersededOutbox], para manter pendentes de rajada deste lote válidos.
     */
    private suspend fun isMenuUndelivered(conversationId: String, menu: MenuSnapshot?): Boolean {
        if (menu == null) return false
        val rebuiltId = menu.rebuiltOutboxId
        if (rebuiltId != null) {
            val row = db.dao().outboxMessage(rebuiltId) ?: return true
            return row.conversationId != conversationId || !row.podeTerChegado
        }
        val sentId = menu.outboxId ?: return false
        val row = db.dao().outboxMessage(sentId) ?: return true
        if (row.conversationId != conversationId) return true
        return when {
            row.podeTerChegado -> false
            row.state == "PENDING" -> sentId !in enqueuedOutboxIds
            else -> true
        }
    }

    /**
     * A resposta escrita em [sentAt] é ao que está na tela? A mensagem [shownId] (resumo ou "Você quis dizer?") tem de ter saído,
     * depois dela só podem ter saído respostas comuns do robô, e a resposta tem de ser mais nova que a última delas.
     * A linha mais nova da conversa tem de ter saído: se está na fila, falhou ou foi cancelada, o cliente disse algo que ficou sem
     * resposta ("só muda o horário" + "ok"). O que o robô viu e nem respondeu zera a hora do envio ([BarberDao.forgetOutboxSentAt]).
     */
    private suspend fun answersShownMessage(conversationId: String, shownId: String?, sentAt: Long): Boolean {
        val rows = db.dao().outboxForConversation(conversationId, 100)
        val shown = rows.indexOfFirst { it.id == shownId }
        if (shown < 0 || rows[shown].state != "SENT") return false
        val last = rows.first()
        return last.state == "SENT" && last.nextAttemptAt in 1..sentAt &&
            rows.take(shown + 1).filter { it.podeTerChegado }.all { it.deduplicationKey == it.id }
    }

    /**
     * Depois do resumo [reviewId] o cliente mandou outra coisa ("só muda o horário") e a resposta não saiu, ou só saiu depois de
     * ele escrever o 1? Vale também para o que o robô viu e não respondeu ([BarberDao.forgetOutboxSentAt]). Com o próprio resumo
     * sendo a última mensagem, a hora do cliente não é comparada: relógio errado no celular não pode repetir o resumo sem fim.
     */
    private suspend fun unansweredSinceReview(conversationId: String, reviewId: String?, sentAt: Long): Boolean {
        val last = db.dao().outboxForConversation(conversationId, 100).firstOrNull { it.deduplicationKey == it.id } ?: return false
        return if (last.id == reviewId) last.state == "SENT" && last.nextAttemptAt == 0L
        else last.state != "SENT" || last.nextAttemptAt !in 1..sentAt
    }

    /** Compara o antes com o depois: só devolve mudança quando a loja realmente mudou (reserve/cancel/reschedule são idempotentes). */
    private suspend fun realBookingChange(command: Command?, before: AppointmentEntity?, completedId: String?): BookingChange? = when (command) {
        is Command.ConfirmBooking ->
            if (before == null && !completedId.isNullOrBlank()) BookingChange(BookingChangeKind.BOOKED, completedId) else null
        is Command.CancelBooking ->
            if (before != null && before.status == "CONFIRMED" && db.dao().appointment(before.id)?.status == "CANCELLED") {
                BookingChange(BookingChangeKind.CANCELLED, before.id, before.startsAtEpochMs)
            } else null
        is Command.RescheduleBooking -> {
            val after = before?.let { db.dao().appointment(it.id) }
            if (before != null && after != null && before.status == "CONFIRMED" && after.status == "CONFIRMED" &&
                after.startsAtEpochMs != before.startsAtEpochMs
            ) BookingChange(BookingChangeKind.RESCHEDULED, before.id, before.startsAtEpochMs) else null
        }
        null -> null
    }

    /** This is an operator action. No inbound message may resume a human-controlled session. */
    suspend fun resume(conversationId: String, now: Long): Boolean = db.withTransaction {
        val existing = db.dao().conversation(conversationId) ?: return@withTransaction false
        db.dao().cancelPendingOutbox(conversationId)
        db.menus().delete(conversationId)
        db.dao().saveConversation(Session(step = Step.SERVICE).toEntity(conversationId, existing.clientId, now, UUID.randomUUID().toString()))
        true
    }

    /**
     * Returns true when [text] is a command with effect or a valid answer for [current]/[menu].
     * Used while a previous prompt is still PENDING so burst messages that are not valid answers
     * are silently consumed without cancelling the unsent prompt or counting toward invalidStreak.
     */
    private suspend fun isEffectiveInputForCurrentStep(
        conversationId: String,
        current: Session,
        text: String,
        input: String,
        menu: MenuSnapshot?,
        menusOnly: Boolean,
        zone: ZoneId?,
        clearYes: Boolean,
        clientId: String,
        now: Long,
    ): Boolean {
        val optionNumber = menuOptionNumber(text)
        if (attendantCommand(input) != null || input in setOf("menu", "reiniciar", "voltar", "agendamentos", "meus agendamentos", "consultar")) {
            return true
        }
        if (menusOnly && optionNumber == 0) return true
        if (menu?.kind == "APPOINTMENTS") {
            if (!rebuiltMenuReachedClient(conversationId, menu)) return false
            return (menu.hasMore && menu.isMoreChoice(text)) ||
                (menu.hasPrevious && menu.isPreviousChoice(text)) ||
                menu.choice(text) != null
        }
        if (menu?.kind == "ACTION") {
            if (!rebuiltMenuReachedClient(conversationId, menu)) return false
            return optionNumber == 1 || optionNumber == 2 || menu.isBackChoice(text) || input in setOf("reagendar", "cancelar")
        }
        return when (current.step) {
            Step.ASK_NAME, Step.COMPLETE, Step.CONFIRMING -> true
            Step.SERVICE -> when (menu?.kind) {
                null -> input in setOf("oi", "ola", "inicio")
                "MAIN" -> rebuiltMenuReachedClient(conversationId, menu) &&
                    (optionNumber == 1 || optionNumber == 2 || optionNumber == 3 || input == "agendar" ||
                        // "Opa" e, no balão seguinte, "quero cortar o cabelo": o pedido vale mais que a resposta do "opa" na fila.
                        menu.outboxId?.let { db.dao().outboxMessage(it)?.podeTerChegado } == true && (
                            isAppointmentCommand(text) || asksToMove(text, clientId, now) ||
                                !searchServices(text)?.ids.isNullOrEmpty() && !bookingLimitReached(clientId, now)
                            )
                        )
                "SERVICES" -> isAppointmentCommand(text) || asksToMoveOwnBooking(text, clientId, now) ||
                    rebuiltMenuReachedClient(conversationId, menu) && (
                        searchServices(text)?.straight == true ||
                            (menu.hasMore && menu.isMoreChoice(text)) ||
                            (menu.hasPrevious && menu.isPreviousChoice(text)) ||
                            menu.isBackChoice(text) ||
                            menu.choice(text) != null ||
                            answersSuggestion(menu, text, clearYes)
                        )
                else -> false
            }
            Step.PROFESSIONAL -> menu?.kind == "PROFESSIONALS" && (
                isAppointmentCommand(text) || asksToMoveOwnBooking(text, clientId, now) ||
                    rebuiltMenuReachedClient(conversationId, menu) && (
                        searchProfessionals(text)?.straight == true ||
                            (menu.hasMore && menu.isMoreChoice(text)) ||
                            (menu.hasPrevious && menu.isPreviousChoice(text)) ||
                            menu.isBackChoice(text) ||
                            menu.choice(text) != null ||
                            answersSuggestion(menu, text, clearYes)
                        )
                )
            Step.DATE -> zone == null || (
                menu?.kind == "DATE" &&
                    rebuiltMenuReachedClient(conversationId, menu) &&
                    (menu.isBackChoice(text) || menu.choice(text.trim()) != null)
                )
            Step.TIME -> menu?.kind == "TIME" &&
                rebuiltMenuReachedClient(conversationId, menu) && (
                (menu.hasMore && menu.isMoreChoice(text)) ||
                    (menu.hasPrevious && menu.isPreviousChoice(text)) ||
                    menu.isBackChoice(text) ||
                    menu.choice(text.trim()) != null
                )
            // Há resposta na fila: o cliente disse algo depois do resumo ("só muda o horário"), então o 1 espera ela chegar.
            Step.REVIEW -> rebuiltMenuReachedClient(conversationId, menu) && (if (menusOnly) optionNumber == 2 else input == "confirmar")
            Step.START, Step.HUMAN -> false
        }
    }

    /** O "sim" escrito confirma só o agendamento novo. Remarcação e cancelamento continuam exigindo o número. */
    private fun confirmsBooking(current: Session, clearYes: Boolean): Boolean = clearYes && current.mode == ConversationMode.BOOK

    /** "Você quis dizer X?" respondido por escrito: um sim claro escolhe X, "não" mostra a lista toda. */
    private fun answersSuggestion(menu: MenuSnapshot, text: String, clearYes: Boolean): Boolean =
        menu.suggestion != null && (clearYes || isPlainNo(text))

    private suspend fun validatedTransition(
        current: Session,
        text: String,
        now: Long,
        engine: ConversationEngine,
        conversationId: String,
        clientId: String,
        menusOnly: Boolean,
        withEmojis: Boolean,
        menuUndelivered: Boolean = false,
        zone: ZoneId?,
        clearYes: Boolean,
    ): Transition {
        val input = normalize(text)
        val optionNumber = menuOptionNumber(text)
        val menu = MenuSnapshot.read(db.menus().get(conversationId))
        if (input in setOf("menu", "reiniciar")) return mainMenu(conversationId, now, engine)
        attendantCommand(input)?.let { return engine.handle(current, it) }
        if (menusOnly && optionNumber == 0) return mainMenu(conversationId, now, engine)
        // O número de "Voltar" só vale na etapa da lista que o mostrou (a revisão guarda a lista de horários) e depois que ela chegou.
        val choseBack = !menuUndelivered && menu != null && menu.kind == BACK_MENU_KINDS[current.step] && menu.query == null && menu.isBackChoice(text)
        if (input == "voltar" || choseBack) {
            val back = engine.handle(current, "voltar")
            if (current.step == Step.COMPLETE) return back
            if (current.mode != ConversationMode.BOOK) {
                return when {
                    current.mode == ConversationMode.CANCEL -> mainMenu(conversationId, now, engine)
                    current.step == Step.DATE -> {
                        // Antes dos dias de um reagendamento vem o cartão "Reagendar / Cancelar".
                        val booking = current.targetAppointmentId?.let { db.dao().appointment(it) }
                        if (booking == null || !validBooking(booking, clientId, now)) staleAppointment(conversationId, menusOnly)
                        else actionCard(conversationId, now, bookingChoice(booking, zone), menusOnly).copy(menuRebuilt = true)
                    }
                    back.session.step == Step.DATE ->
                        invalidRescheduleTargetTransition(conversationId, clientId, now, current, menu, menusOnly)
                            ?: inactiveRescheduleRefusal(
                                conversationId,
                                back.session.service.orEmpty(),
                                back.session.professional.orEmpty(),
                                menusOnly,
                            ) ?: dateMenu(conversationId, now, back.session, menusOnly = menusOnly, zone = zone)
                                .let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.DATE) }
                    back.session.step == Step.TIME ->
                        invalidRescheduleTargetTransition(conversationId, clientId, now, current, menu, menusOnly)
                            ?: inactiveRescheduleRefusal(
                                conversationId,
                                back.session.service.orEmpty(),
                                back.session.professional.orEmpty(),
                                menusOnly,
                            ) ?: back.copy(menuRebuilt = true)
                    else -> back
                }
            }
            return when (back.session.step) {
                Step.START, Step.ASK_NAME -> mainMenu(conversationId, now, engine)
                Step.SERVICE -> servicesMenu(conversationId, now, menusOnly)
                    .let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
                // Um barbeiro so: a lista de barbeiros foi pulada na ida, entao voltar dos dias leva aos servicos.
                Step.PROFESSIONAL -> invalidSelectedServiceTransition(conversationId, clientId, now, back.session, menu, menusOnly)
                    ?: if (onlyActiveProfessional() != null) {
                        servicesMenu(conversationId, now, menusOnly).let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
                    } else {
                        professionalsMenu(conversationId, now, back.session, menu?.service, menusOnly, header = text("professional_question"))
                            .let { it.copy(menuRebuilt = it.session.step == Step.PROFESSIONAL) }
                    }
                Step.DATE, Step.TIME -> invalidSelectedServiceTransition(conversationId, clientId, now, back.session, menu, menusOnly)
                    ?: inactiveSelectedProfessionalId(back.session)?.let { inactiveId ->
                        inactiveProfessionalTransition(conversationId, now, back.session, menu, inactiveId, menusOnly, withEmojis, zone)
                    }
                    ?: back.copy(menuRebuilt = true)
                else -> back
            }
        }
        return when (current.step) {
            Step.SERVICE -> {
                if (menu == null && input in setOf("oi", "ola", "inicio")) return mainMenu(conversationId, now, engine)
                if (menu?.kind == "MAIN") {
                    // Menu principal não chegou ao cliente: reenvia sem escolher opção nem contar inválida.
                    if (menuUndelivered && input != "agendar") {
                        return mainMenu(conversationId, now, engine).copy(menuRebuilt = true)
                    }
                    return when {
                        optionNumber == 1 || input == "agendar" -> if (bookingLimitReached(clientId, now)) {
                            bookingLimitRefusal(conversationId, now, menusOnly)
                        } else {
                            servicesMenu(conversationId, now, menusOnly)
                        }
                        optionNumber == 2 -> appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone)
                        optionNumber == 3 -> engine.handle(current, "atendente")
                        // "Opa, quero cortar o cabelo": mostra o que achou e pergunta, como na tela de serviços. Nada é escolhido aqui.
                        // É um pedido entendido, como o "agendar": quem disse "opa" e "tudo bem?" antes não cai no barbeiro.
                        else -> (if (bookingLimitReached(clientId, now)) null else serviceSearchMenu(conversationId, now, text.trim(), 0))
                            ?: engine.invalid(current, joinBlocks(MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER))
                    }
                }
                val serviceSnapshot = menu?.takeIf { it.kind == "SERVICES" }
                suspend fun shownList(page: Int, query: String? = serviceSnapshot?.query): Transition =
                    query?.let { serviceSearchMenu(conversationId, now, it, page) }
                        ?: servicesMenu(conversationId, now, menusOnly, page = if (serviceSnapshot?.query == null) page else 0)
                            .let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
                // A lista não chegou: manda de novo, sem escolher nem contar erro.
                if (serviceSnapshot != null && menuUndelivered) return shownList(serviceSnapshot.page)
                val greeted = smallTalk(current, menu, text) != null
                if (greeted && serviceSnapshot?.query != null) return shownList(serviceSnapshot.page).copy(unrecognizedInput = true)
                val typed = serviceSnapshot?.takeUnless { greeted }?.let { searchServices(text) }
                if (typed != null && typed.ids.isNotEmpty() && !typed.straight) {
                    return shownList(0, text.trim()).copy(unrecognizedInput = true)
                }
                val canSelectFromMenu = !menuUndelivered
                if (serviceSnapshot != null && canSelectFromMenu) {
                    if (serviceSnapshot.hasMore && serviceSnapshot.isMoreChoice(text)) return shownList(serviceSnapshot.page + 1)
                    if (serviceSnapshot.hasPrevious && serviceSnapshot.isPreviousChoice(text)) {
                        return shownList((serviceSnapshot.page - 1).coerceAtLeast(0))
                    }
                    if (serviceSnapshot.isBackChoice(text) || (serviceSnapshot.suggestion != null && isPlainNo(text))) {
                        return shownList(0, query = null)
                    }
                }
                val services = db.dao().activeServices()
                val selected = if (menuOptionNumber(text) != null) {
                    if (serviceSnapshot == null || !canSelectFromMenu) null else serviceSnapshot.choice(text)
                } else if (typed?.straight == true) {
                    // O que está na tela vale com o preço que o cliente viu: se mudou, cai na checagem de serviço alterado.
                    val id = typed.ids.single()
                    serviceSnapshot?.items?.firstOrNull { it.id == id } ?: services.firstOrNull { it.id == id }?.let(::serviceChoice)
                } else if (clearYes && canSelectFromMenu && serviceSnapshot?.suggestion != null) serviceSnapshot.suggestion
                else if (menusOnly) null
                else services.filter { it.id == text.trim() || normalize(it.name) == input }.singleOrNull()?.let(::serviceChoice)
                if (selected == null) {
                    val servicesById = services.associateBy { it.id }
                    val displayedStillValid = serviceSnapshot != null &&
                        serviceSnapshot.query == null &&
                        serviceSnapshot.items.isNotEmpty() &&
                        serviceSnapshot.items.all { item ->
                            val service = servicesById[item.id]
                            service != null && serviceChoice(service) == item
                        }
                    val expectedPages = if (displayedStillValid) paginateMenuItems(services) else emptyList()
                    val paginationStillValid = serviceSnapshot != null &&
                        displayedStillValid &&
                        serviceSnapshot.page <= expectedPages.lastIndex &&
                        serviceSnapshot.hasMore == (serviceSnapshot.page < expectedPages.lastIndex) &&
                        serviceSnapshot.hasPrevious == (serviceSnapshot.page > 0)
                    var rebuiltChanged = false
                    val effectiveMenu = if (paginationStillValid && serviceSnapshot != null) {
                        serviceSnapshot
                    } else {
                        val page = serviceSnapshot?.takeIf { it.query == null }?.page ?: 0
                        val rebuilt = buildServicesSnapshot(services, page)
                            ?: return servicesMenu(conversationId, now, menusOnly)
                        if (serviceSnapshot == null || !menuSnapshotsIdentical(serviceSnapshot, rebuilt)) {
                            saveMenu(conversationId, now, rebuilt)
                            rebuiltChanged = true
                        }
                        rebuilt
                    }
                    val shown = joinBlocks(effectiveMenu.lines(), if (menusOnly) "0️⃣ Menu principal" else "")
                    val instructions = joinBlocks("Escolha um serviço pelo *número* ou escreva o nome:", shown)
                    (if (typed == null) engine.invalid(current, instructions) else notFound(current, "Não encontrei esse serviço.", instructions))
                        .copy(menuRebuilt = rebuiltChanged || !canSelectFromMenu)
                } else if (services.none { serviceChoice(it) == selected }) {
                    staleServiceTransition(conversationId, now, menusOnly)
                } else {
                    val withService = engine.handle(current, selected.id).session
                    val onlyProfessional = onlyActiveProfessional()
                    val next = if (onlyProfessional == null) {
                        professionalsMenu(conversationId, now, withService, selected, menusOnly)
                    } else {
                        // Um barbeiro so: nao ha o que escolher, vai direto aos dias. O nome dele aparece na revisao.
                        saveMenu(conversationId, now, MenuSnapshot("ACTIVE", service = selected, professional = onlyProfessional))
                        engine.handle(withService, onlyProfessional.id)
                    }
                    // Escolheu escrevendo: um número junto na rajada ainda é da lista anterior, não da próxima.
                    if (optionNumber == null) next.copy(menuRebuilt = true) else next
                }
            }
            Step.PROFESSIONAL -> {
                invalidSelectedServiceTransition(conversationId, clientId, now, current, menu, menusOnly)?.let { return it }
                val professionalSnapshot = menu?.takeIf { it.kind == "PROFESSIONALS" }
                suspend fun shownList(page: Int, query: String? = professionalSnapshot?.query): Transition =
                    query?.let { professionalSearchMenu(conversationId, now, current, professionalSnapshot?.service, it, page) }
                        ?: professionalsMenu(
                            conversationId,
                            now,
                            current,
                            professionalSnapshot?.service,
                            menusOnly,
                            page = if (professionalSnapshot?.query == null) page else 0,
                            header = if (professionalSnapshot?.query == null) null else text("professional_question"),
                        ).let { it.copy(menuRebuilt = it.session.step == Step.PROFESSIONAL) }
                if (professionalSnapshot != null && menuUndelivered) return shownList(professionalSnapshot.page)
                val greeted = smallTalk(current, menu, text) != null
                if (greeted && professionalSnapshot?.query != null) return shownList(professionalSnapshot.page).copy(unrecognizedInput = true)
                val typed = professionalSnapshot?.takeUnless { greeted }?.let { searchProfessionals(text) }
                if (typed != null && typed.ids.isNotEmpty() && !typed.straight) {
                    return shownList(0, text.trim()).copy(unrecognizedInput = true)
                }
                val canSelectFromMenu = !menuUndelivered
                if (professionalSnapshot != null && canSelectFromMenu) {
                    if (professionalSnapshot.hasMore && professionalSnapshot.isMoreChoice(text)) return shownList(professionalSnapshot.page + 1)
                    if (professionalSnapshot.hasPrevious && professionalSnapshot.isPreviousChoice(text)) {
                        return shownList((professionalSnapshot.page - 1).coerceAtLeast(0))
                    }
                    if (professionalSnapshot.query != null &&
                        (professionalSnapshot.isBackChoice(text) || (professionalSnapshot.suggestion != null && isPlainNo(text)))
                    ) {
                        return shownList(0, query = null)
                    }
                }
                val professionals = db.dao().activeProfessionals()
                val selected = if (menuOptionNumber(text) != null) {
                    if (professionalSnapshot != null && canSelectFromMenu) professionalSnapshot.choice(text) else null
                } else if (typed?.straight == true) professionalChoices(professionals).firstOrNull { it.id == typed.ids.single() }
                else if (clearYes && canSelectFromMenu && professionalSnapshot?.suggestion != null) professionalSnapshot.suggestion
                else if (menusOnly) null
                else if (input == "qualquer") ANY_PROFESSIONAL_CHOICE
                else professionals.filter { it.id == text.trim() || normalize(it.name) == input }.singleOrNull()?.let(::professionalChoice)
                when {
                    selected == null -> {
                        val selectedService = professionalSnapshot?.service ?: menu?.service ?: current.service?.let { db.dao().service(it) }?.let(::serviceChoice)
                        val professionalsById = professionals.associateBy { it.id }
                        val displayedStillValid = professionalSnapshot != null &&
                            professionalSnapshot.query == null &&
                            professionalSnapshot.items.isNotEmpty() &&
                            professionalSnapshot.service == selectedService &&
                            professionalSnapshot.items.all { item ->
                                if (item.id == "qualquer") {
                                    professionals.isNotEmpty() && item == ANY_PROFESSIONAL_CHOICE
                                } else {
                                    val professional = professionalsById[item.id]
                                    professional != null && professionalChoice(professional) == item
                                }
                            }
                        val expectedPages = if (displayedStillValid) {
                            paginateMenuItems(professionals.map(::professionalChoice) + ANY_PROFESSIONAL_CHOICE, withBack = professionalSnapshot?.hasBack == true)
                        } else {
                            emptyList()
                        }
                        val paginationStillValid = professionalSnapshot != null &&
                            displayedStillValid &&
                            professionalSnapshot.page <= expectedPages.lastIndex &&
                            professionalSnapshot.hasMore == (professionalSnapshot.page < expectedPages.lastIndex) &&
                            professionalSnapshot.hasPrevious == (professionalSnapshot.page > 0)
                        var rebuiltChanged = false
                        val effectiveMenu = if (paginationStillValid && professionalSnapshot != null) {
                            professionalSnapshot
                        } else {
                            val page = professionalSnapshot?.takeIf { it.query == null }?.page ?: 0
                            val rebuilt = buildProfessionalsSnapshot(professionals, selectedService, page, withBack = menusOnly)
                                ?: return professionalsMenu(conversationId, now, current, selectedService, menusOnly)
                            if (professionalSnapshot == null || !menuSnapshotsIdentical(professionalSnapshot, rebuilt)) {
                                saveMenu(conversationId, now, rebuilt)
                                rebuiltChanged = true
                            }
                            rebuilt
                        }
                        val shown = joinBlocks(effectiveMenu.lines(), menusFooter(menusOnly, effectiveMenu).trimStart())
                        val instructions = joinBlocks("Escolha um profissional pelo *número* ou escreva o nome:", shown)
                        (if (typed == null) engine.invalid(current, instructions) else notFound(current, "Não encontrei esse profissional.", instructions))
                            .copy(menuRebuilt = rebuiltChanged || !canSelectFromMenu)
                    }
                    (selected.id == "qualquer" && professionals.isEmpty()) || (selected.id != "qualquer" && professionals.none { professionalChoice(it) == selected }) ->
                        professionalsMenu(conversationId, now, current, menu?.service, menusOnly).let {
                            it.copy(
                                reply = joinBlocks("Esse profissional mudou ou não está disponível.", it.reply),
                                messageKey = null,
                                menuRebuilt = it.session.step == Step.PROFESSIONAL,
                            )
                        }
                    else -> {
                        saveMenu(conversationId, now, MenuSnapshot("ACTIVE", service = menu?.service, professional = selected))
                        engine.handle(current, selected.id).copy(menuRebuilt = optionNumber == null)
                    }
                }
            }
            Step.DATE -> {
                val dateSnapshot = menu?.takeIf { it.kind == "DATE" }
                invalidSelectedServiceTransition(conversationId, clientId, now, current, dateSnapshot ?: menu, menusOnly)?.let { return it }
                val inactiveProfessionalId = inactiveSelectedProfessionalId(current)
                if (inactiveProfessionalId != null) {
                    return inactiveProfessionalTransition(
                        conversationId,
                        now,
                        current,
                        dateSnapshot,
                        inactiveProfessionalId,
                        menusOnly,
                        withEmojis,
                        zone,
                    )
                }
                val resolvedZone = zone ?: return Transition(current, "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}")
                val today = Instant.ofEpochMilli(now).atZone(resolvedZone).toLocalDate()
                if (dateSnapshot != null && menuUndelivered) {
                    return dateMenu(conversationId, now, current, menusOnly = menusOnly, zone = resolvedZone)
                        .let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.DATE) }
                }
                val canSelectFromMenu = !menuUndelivered
                val chosen = if (canSelectFromMenu) dateSnapshot?.choice(text.trim()) else null
                if (chosen != null) {
                    val day = try { LocalDate.parse(chosen.id) } catch (_: java.time.DateTimeException) { null }
                    if (day == null || day < today || !dayHasHours(current.professional.orEmpty(), day)) {
                        dateMenu(
                            conversationId,
                            now,
                            current,
                            text("unavailable_day_warning"),
                            menusOnly,
                            emptyPrefix = UNAVAILABLE_DAY_REASON,
                            zone = resolvedZone,
                        ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.DATE) }
                    } else {
                        Transition(current.copy(step = Step.TIME, date = chosen.id, time = null), "")
                    }
                } else {
                    val date = if (menusOnly) null else parseDate(text.trim(), today)
                    if (date == null || date < today) {
                        if (menusOnly || !canSelectFromMenu) {
                            val retry = dateMenu(conversationId, now, current, prefix = null, menusOnly = menusOnly, zone = resolvedZone)
                            if (retry.session.step == Step.DATE) {
                                val menuChanged = !canSelectFromMenu || reprintChangedMenu(conversationId, dateSnapshot)
                                if (!menuChanged && dateSnapshot != null) {
                                    saveMenu(conversationId, now, dateSnapshot)
                                }
                                retry.copy(
                                    messageKey = "invalid",
                                    unrecognizedInput = true,
                                    menuRebuilt = menuChanged,
                                )
                            } else {
                                retry
                            }
                        } else {
                            engine.invalid(current, "Informe uma data válida, de hoje em diante (*DD/MM* ou *DD/MM/AAAA*), ou responda com o *número*.")
                        }
                    } else Transition(current.copy(step = Step.TIME, date = date.toString(), time = null), "")
                }
            }
            Step.TIME -> {
                val timeSnapshot = menu?.takeIf { it.kind == "TIME" }
                invalidSelectedServiceTransition(conversationId, clientId, now, current, timeSnapshot ?: menu, menusOnly)?.let { return it }
                val inactiveProfessionalId = inactiveSelectedProfessionalId(current)
                if (inactiveProfessionalId != null) {
                    return inactiveProfessionalTransition(
                        conversationId,
                        now,
                        current,
                        timeSnapshot,
                        inactiveProfessionalId,
                        menusOnly,
                        withEmojis,
                        zone,
                    )
                }
                if (timeSnapshot != null && menuUndelivered) {
                    return timeMenu(conversationId, now, current, menusOnly = menusOnly, page = timeSnapshot.page, withEmojis = withEmojis, zone = zone)
                        .let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                }
                val canSelectFromMenu = !menuUndelivered
                val askedMore = canSelectFromMenu && timeSnapshot != null && timeSnapshot.hasMore && (
                    timeSnapshot.isMoreChoice(text) ||
                        (!menusOnly && input in setOf("ver mais", "ver mais horarios", "mais horarios"))
                    )
                if (askedMore && timeSnapshot != null) {
                    return timeMenu(
                        conversationId,
                        now,
                        current,
                        menusOnly = menusOnly,
                        page = timeSnapshot.page + 1,
                        afterSlot = timeSnapshot.items.lastOrNull()?.id,
                        withEmojis = withEmojis,
                        zone = zone,
                    ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                }
                val askedPrevious = canSelectFromMenu && timeSnapshot != null && timeSnapshot.hasPrevious && (
                    timeSnapshot.isPreviousChoice(text) ||
                        (!menusOnly && input in setOf("horarios anteriores", "anteriores", "ver anteriores"))
                    )
                if (askedPrevious && timeSnapshot != null) {
                    return timeMenu(
                        conversationId,
                        now,
                        current,
                        menusOnly = menusOnly,
                        page = (timeSnapshot.page - 1).coerceAtLeast(0),
                        beforeSlot = timeSnapshot.items.firstOrNull()?.id,
                        withEmojis = withEmojis,
                        zone = zone,
                    ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                }
                val chosen = if (canSelectFromMenu) timeSnapshot?.choice(text.trim()) else null
                // In menusOnly mode, free text time input is refused (ConversationMenusModeTest).
                val typed = if (chosen == null && !menusOnly) parseTypedTime(text) else null
                val time = chosen?.id ?: typed
                val start = slot(current.date, time, zone)
                val chosenAvailability = if (chosen != null && start != null && start > now) {
                    slotAvailabilityFor(current, start, zone)
                } else null
                when {
                    chosen != null && start != null && start <= now ->
                        timeMenu(
                            conversationId,
                            now,
                            current,
                            text("past_time_warning"),
                            menusOnly,
                            page = timeSnapshot?.page ?: 0,
                            withEmojis = withEmojis,
                            fallbackPrefix = PAST_TIME_REASON,
                            zone = zone,
                        ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                    chosen != null && (start == null || chosenAvailability != SlotAvailability.FREE) -> {
                        val (prefix, fallbackPrefix) = unavailableTimePrefixes(chosenAvailability ?: SlotAvailability.UNAVAILABLE)
                        timeMenu(
                            conversationId,
                            now,
                            current,
                            prefix,
                            menusOnly,
                            page = timeSnapshot?.page ?: 0,
                            withEmojis = withEmojis,
                            fallbackPrefix = fallbackPrefix,
                            zone = zone,
                        ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                    }
                    start == null || start <= now ->
                        if (menusOnly || !canSelectFromMenu) {
                            val retry = timeMenu(conversationId, now, current, menusOnly = menusOnly, page = timeSnapshot?.page ?: 0, withEmojis = withEmojis, zone = zone)
                            when (retry.session.step) {
                                Step.TIME -> {
                                    val menuChanged = !canSelectFromMenu || reprintChangedMenu(conversationId, timeSnapshot)
                                    if (!menuChanged && timeSnapshot != null) {
                                        saveMenu(conversationId, now, timeSnapshot)
                                    }
                                    retry.copy(
                                        messageKey = "invalid",
                                        unrecognizedInput = true,
                                        menuRebuilt = menuChanged,
                                    )
                                }
                                Step.START -> retry
                                else -> retry.copy(unrecognizedInput = true, menuRebuilt = retry.menuRebuilt || retry.session.step == Step.DATE)
                            }
                        }
                        else engine.invalid(current, "Informe um horário futuro válido (*HH:mm*).")
                    else -> reviewFor(engine, current, requireNotNull(time), menusOnly)
                }
            }
            Step.REVIEW -> {
                val reviewCta = text(if (current.mode == ConversationMode.CANCEL) "cancel_review_cta_menus" else "review_cta_menus")
                if (menuUndelivered) {
                    // Resumo não chegou ao cliente (envio falhou ou foi cancelado): reenvia sem gravar nem contar como inválida.
                    return if (current.mode == ConversationMode.CANCEL) {
                        val target = menu?.target
                        val booking = current.targetAppointmentId?.let { db.dao().appointment(it) }
                        if (target == null || booking == null || !validBooking(booking, clientId, now) || !bookingMatchesChoice(booking, target)) {
                            staleAppointment(conversationId, menusOnly)
                        } else {
                            beginAction(conversationId, "cancelar", booking, bookingChoice(booking, zone), menusOnly)
                        }
                    } else {
                        invalidSelectedServiceTransition(conversationId, clientId, now, current, menu, menusOnly)?.let { return it }
                        val inactiveProfessionalId = inactiveSelectedProfessionalId(current)
                        if (inactiveProfessionalId != null) {
                            return inactiveProfessionalTransition(
                                conversationId,
                                now,
                                current,
                                menu,
                                inactiveProfessionalId,
                                menusOnly,
                                withEmojis,
                                zone,
                            )
                        }
                        val time = current.time?.takeIf { it.isNotBlank() }
                        if (time != null && zone == null) {
                            return Transition(
                                current,
                                "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}",
                            )
                        }
                        val start = slot(current.date, time, zone)
                        val availability = if (time != null && start != null && start > now) {
                            slotAvailabilityFor(current, start, zone)
                        } else null
                        when {
                            time == null ->
                                timeMenu(conversationId, now, current.copy(step = Step.TIME, time = null), menusOnly = menusOnly, page = menu?.page ?: 0, withEmojis = withEmojis, zone = zone)
                                    .let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                            start != null && start <= now ->
                                timeMenu(
                                    conversationId,
                                    now,
                                    current.copy(step = Step.TIME, time = null),
                                    text("past_time_warning"),
                                    menusOnly,
                                    page = menu?.page ?: 0,
                                    withEmojis = withEmojis,
                                    fallbackPrefix = PAST_TIME_REASON,
                                    zone = zone,
                                ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                            start == null || availability != SlotAvailability.FREE -> {
                                val (prefix, fallbackPrefix) = unavailableTimePrefixes(availability ?: SlotAvailability.UNAVAILABLE)
                                timeMenu(
                                    conversationId,
                                    now,
                                    current.copy(step = Step.TIME, time = null),
                                    prefix,
                                    menusOnly,
                                    page = menu?.page ?: 0,
                                    withEmojis = withEmojis,
                                    fallbackPrefix = fallbackPrefix,
                                    zone = zone,
                                ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                            }
                            else ->
                                reviewFor(engine, current.copy(step = Step.TIME, time = null), time, menusOnly)
                                    .takeIf { it.session.step == Step.REVIEW }
                                    ?.let { if (givesUp(text)) it.copy(reply = joinBlocks(nothingDoneYet(current, clientId, now), it.reply)) else it }
                                    ?: timeMenu(conversationId, now, current.copy(step = Step.TIME, time = null), menusOnly = menusOnly, page = menu?.page ?: 0, withEmojis = withEmojis, zone = zone)
                                        .let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                        }
                    }
                }
                // O dono pode ter cancelado ou mudado pelo aplicativo depois do resumo: aí não há o que confirmar.
                if (menusOnly && current.mode != ConversationMode.BOOK && optionNumber != 1 && optionNumber != 2) {
                    val booking = current.targetAppointmentId?.let { db.dao().appointment(it) }
                    val shown = menu?.target
                    if (booking == null || shown == null || !validBooking(booking, clientId, now) || !bookingMatchesChoice(booking, shown)) {
                        // Já com o menu na tela: o "2" vale na hora, e quem segue sem escolher continua contando no limite de 3.
                        return mainMenu(conversationId, now, engine).copy(
                            reply = joinBlocks("Esse agendamento mudou ou não está disponível.", MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER),
                            messageKey = null,
                            unrecognizedInput = true,
                            menuRebuilt = true,
                        )
                    }
                }
                // Quem quer desistir não pode ver só "1 Confirmar": o 1 marca ou muda o horário. Conta como não entendida.
                if (menusOnly && current.mode != ConversationMode.CANCEL && givesUp(text)) {
                    return Transition(current, explainedChoices(current, clientId, now, reviewCta), unrecognizedInput = true)
                }
                val reviewTransition = when {
                    menusOnly && (optionNumber == 1 || confirmsBooking(current, clearYes)) -> engine.handle(current, "confirmar")
                    menusOnly && optionNumber == 2 -> if (current.mode == ConversationMode.CANCEL) {
                        mainMenu(conversationId, now, engine)
                    } else {
                        invalidSelectedServiceTransition(conversationId, clientId, now, current, menu, menusOnly)
                            ?: inactiveSelectedProfessionalId(current)?.let { inactiveId ->
                                inactiveProfessionalTransition(conversationId, now, current, menu, inactiveId, menusOnly, withEmojis, zone)
                            }
                            ?: engine.handle(current, "voltar").copy(menuRebuilt = true)
                    }
                    menusOnly -> engine.invalid(current, reviewCta)
                    else -> engine.handle(current, text)
                }
                if (menusOnly && reviewTransition.unrecognizedInput) {
                    // Cumprimento e "tudo certo" só repetem as opções.
                    val onlyChoices = current.mode == ConversationMode.CANCEL || smallTalkReply(text) != null
                    engine.invalid(reviewTransition.session, if (onlyChoices) reviewCta else explainedChoices(current, clientId, now, reviewCta))
                } else {
                    reviewTransition
                }
            }
            // Mensagem sem lista (nada livre, nada marcado): so os numeros mostrados nela valem; o resto abre o menu principal.
            Step.START -> when {
                menuUndelivered -> mainMenu(conversationId, now, engine)
                menu?.kind == NO_AVAILABILITY_MENU && optionNumber == 2 ->
                    appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone)
                menu?.kind == NO_AVAILABILITY_MENU && optionNumber == 3 -> engine.handle(current, "atendente")
                menu?.kind == NO_APPOINTMENTS_MENU && optionNumber == 1 ->
                    if (bookingLimitReached(clientId, now)) bookingLimitRefusal(conversationId, now, menusOnly)
                    else servicesMenu(conversationId, now, menusOnly)
                else -> mainMenu(conversationId, now, engine)
            }
            Step.ASK_NAME -> mainMenu(conversationId, now, engine)
            else -> engine.handle(current, text)
        }
    }

    private suspend fun actionTransition(
        current: Session,
        text: String,
        clientId: String,
        now: Long,
        conversationId: String,
        menusOnly: Boolean,
        engine: ConversationEngine,
        menuUndelivered: Boolean = false,
        zone: ZoneId?,
    ): Transition? {
        val input = normalize(text)
        val optionNumber = menuOptionNumber(text)
        if (input in APPOINTMENTS_COMMANDS) {
            return appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone)
        }
        if (attendantCommand(input) != null || input in setOf("menu", "reiniciar")) return null
        val snapshot = MenuSnapshot.read(db.menus().get(conversationId))
        val searching = (current.step == Step.SERVICE && snapshot?.kind == "SERVICES") || (current.step == Step.PROFESSIONAL && snapshot?.kind == "PROFESSIONALS")
        // No menu principal e nas telas de busca, "cancelar" e "remarcar" abrem a lista de agendamentos; o resto é decidido lá, por número.
        // "Mudar meu horário" e "quero cancelar" também valem na primeira mensagem e logo depois de marcar. Quem não tem horário segue de onde estava:
        // só o menu principal responde que ainda não há o que mudar.
        val opensList = when {
            current.step == Step.SERVICE && snapshot?.kind == "MAIN" -> isAppointmentCommand(text) || asksToMove(text, clientId, now)
            searching -> isAppointmentCommand(text) || asksToMoveOwnBooking(text, clientId, now)
            current.step == Step.START || current.step == Step.COMPLETE -> asksAboutOwnBooking(text, clientId, now)
            else -> false
        }
        if (opensList) {
            // Sem horário marcado, fica no menu e conta como não entendida: "para remarcar ou cancelar, ligue" é resposta de robô.
            if (snapshot?.kind == "MAIN" && db.dao().upcoming(clientId, now).isEmpty()) {
                return Transition(
                    current,
                    joinBlocks("Você ainda não tem próximos horários marcados.", MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER),
                    unrecognizedInput = true,
                    menuRebuilt = menuUndelivered,
                )
            }
            // Um número junto na rajada ainda é da lista de antes, não desta.
            return appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone).let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
        }
        if (snapshot?.kind == "APPOINTMENTS") {
            if (input == "voltar") return null
            if (menusOnly && optionNumber == 0) return mainMenu(conversationId, now, engine)
            if (menuUndelivered) {
                return appointmentsMenu(conversationId, clientId, now, menusOnly, page = snapshot.page, zone = zone)
                    .let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
            }
            val canSelectFromMenu = !menuUndelivered
            if (canSelectFromMenu) {
                if (snapshot.hasMore && snapshot.isMoreChoice(text)) {
                    return appointmentsMenu(conversationId, clientId, now, menusOnly, page = snapshot.page + 1, zone = zone)
                        .let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
                }
                if (snapshot.hasPrevious && snapshot.isPreviousChoice(text)) {
                    return appointmentsMenu(conversationId, clientId, now, menusOnly, page = (snapshot.page - 1).coerceAtLeast(0), zone = zone)
                        .let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
                }
                val choice = snapshot.choice(text)
                if (choice != null) {
                    val booking = db.dao().appointment(choice.id)
                    if (booking == null || !validBooking(booking, clientId, now) || !bookingMatchesChoice(booking, choice)) {
                        return staleAppointment(conversationId, menusOnly)
                    }
                    return actionCard(conversationId, now, bookingChoice(booking, zone), menusOnly)
                }
            }
            if (menusOnly || (!input.startsWith("cancelar") && !input.startsWith("reagendar"))) {
                if (zone == null) {
                    return appointmentsMenu(conversationId, clientId, now, menusOnly, page = snapshot.page, zone = zone)
                }
                val bookings = db.dao().upcoming(clientId, now)
                val bookingsById = bookings.associateBy { it.id }
                val displayedStillValid = snapshot.items.isNotEmpty() && snapshot.items.all { item ->
                    val booking = bookingsById[item.id]
                    booking != null &&
                        validBooking(booking, clientId, now) &&
                        bookingMatchesChoice(booking, item) &&
                        bookingChoice(booking, zone).label == item.label
                }
                val expectedPages = if (displayedStillValid) paginateMenuItems(bookings.take(20)) else emptyList()
                val paginationStillValid = displayedStillValid &&
                    snapshot.page <= expectedPages.lastIndex &&
                    snapshot.hasMore == (snapshot.page < expectedPages.lastIndex) &&
                    snapshot.hasPrevious == (snapshot.page > 0)
                var rebuiltChanged = false
                val effectiveMenu = if (paginationStillValid) {
                    snapshot
                } else {
                    val rebuilt = buildAppointmentsSnapshot(bookings, page = snapshot.page, zone = zone)
                    if (rebuilt.items.isEmpty()) {
                        return appointmentsMenu(conversationId, clientId, now, menusOnly, page = snapshot.page, zone = zone)
                    }
                    if (!menuSnapshotsIdentical(snapshot, rebuilt)) {
                        saveMenu(conversationId, now, rebuilt)
                        rebuiltChanged = true
                    }
                    rebuilt
                }
                return Transition(
                    Session(step = Step.SERVICE),
                    joinBlocks(
                        "Escolha um *número* da lista:",
                        effectiveMenu.lines(),
                        if (menusOnly) "0️⃣ Menu principal" else "Ou digite *menu* para sair.",
                    ),
                    unrecognizedInput = true,
                    menuRebuilt = rebuiltChanged || !canSelectFromMenu,
                )
            }
        }
        if (snapshot?.kind == "ACTION") {
            if (input == "voltar" || (!menuUndelivered && snapshot.isBackChoice(text))) return appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone)
                .let { it.copy(menuRebuilt = it.session.step == Step.SERVICE) }
            if (menusOnly && optionNumber == 0) return mainMenu(conversationId, now, engine)
            // Cartão ACTION não chegou ao cliente: reenvia sem escolher ação nem contar inválida.
            if (menuUndelivered) {
                val target = snapshot.target
                val booking = target?.let { db.dao().appointment(it.id) }
                if (target == null || booking == null || !validBooking(booking, clientId, now) || !bookingMatchesChoice(booking, target)) {
                    return staleAppointment(conversationId, menusOnly)
                }
                return actionCard(conversationId, now, bookingChoice(booking, zone), menusOnly).copy(menuRebuilt = true)
            }
            // Exact words stay accepted (they are unambiguous); only extra text after them asks for the number.
            val action = when {
                optionNumber == 1 || input == "reagendar" -> "reagendar"
                optionNumber == 2 || input == "cancelar" -> "cancelar"
                else -> null
            }
            if (action != null) {
                val target = snapshot.target
                val booking = target?.let { db.dao().appointment(it.id) }
                if (target == null || booking == null || !validBooking(booking, clientId, now) || !bookingMatchesChoice(booking, target)) {
                    return staleAppointment(conversationId, menusOnly)
                }
                val freshTarget = bookingChoice(booking, zone)
                saveMenu(conversationId, now, snapshot.copy(kind = "ACTIVE", target = freshTarget, hasBack = false, rebuiltOutboxId = null, outboxId = null))
                return beginAction(conversationId, action, booking, freshTarget, menusOnly)
            }
            if (menusOnly || (!input.startsWith("cancelar ") && !input.startsWith("reagendar "))) return Transition(current,
                if (menusOnly && snapshot.hasBack) "Responda *1* para reagendar, *2* para cancelar, *3* para voltar ou *0* para o menu principal."
                else if (menusOnly) "Responda *1* para reagendar, *2* para cancelar ou *0* para o menu principal." else "Responda *1* para reagendar, *2* para cancelar ou *voltar* para consultar a lista.", unrecognizedInput = true)
        }
        if (menusOnly) return null
        val parts = text.trim().split(Regex("\\s+"), limit = 2)
        val action = normalize(parts.first())
        if (action !in setOf("cancelar", "reagendar")) return null
        val id = parts.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: return appointmentsMenu(conversationId, clientId, now, menusOnly, zone = zone)
        val booking = db.dao().appointment(id)
        if (!validBooking(booking, clientId, now)) return staleAppointment(conversationId, menusOnly)
        val target = bookingChoice(booking!!, zone)
        saveMenu(conversationId, now, MenuSnapshot("ACTIVE", target = target))
        return beginAction(conversationId, action, booking, target, menusOnly)
    }

    /** O cartão de um agendamento: reagendar ou cancelar. */
    private suspend fun actionCard(conversationId: String, now: Long, target: MenuChoice, menusOnly: Boolean): Transition {
        saveMenu(conversationId, now, MenuSnapshot("ACTION", target = target, hasBack = menusOnly))
        val cta = text(if (menusOnly) "action_cta_menus" else "action_cta_hybrid")
        return Transition(Session(step = Step.SERVICE), joinBlocks(whatsappBold(target.label), "1️⃣ *Reagendar*\n2️⃣ *Cancelar*", cta))
    }

    private suspend fun inactiveRescheduleRefusal(
        conversationId: String,
        serviceId: String,
        professionalId: String,
        menusOnly: Boolean,
    ): Transition? {
        val serviceActive = db.dao().service(serviceId)?.active == true
        val professionalActive = db.dao().professional(professionalId)?.active == true
        if (serviceActive && professionalActive) return null
        db.menus().delete(conversationId)
        val reason = when {
            !serviceActive && !professionalActive -> "o serviço e o profissional não estão mais disponíveis"
            !serviceActive -> "o serviço não está mais disponível"
            else -> "o profissional não está mais disponível"
        }
        return Transition(
            Session(step = Step.START),
            "Não é possível remarcar este agendamento porque $reason. " +
                (if (menusOnly) "Volte ao menu principal: escolha *2* para cancelar o horário ou *3* para falar com a barbearia."
                else "Você pode cancelar o horário pelo menu ou digitar *atendente* para falar com a barbearia.") +
                menusFooter(menusOnly),
        )
    }

    private suspend fun staleServiceTransition(
        conversationId: String,
        now: Long,
        menusOnly: Boolean,
    ): Transition = servicesMenu(conversationId, now, menusOnly).let {
        val notice = if (it.session.step == Step.START) {
            "Esse serviço mudou ou não está disponível."
        } else {
            "Esse serviço mudou ou não está disponível. Confira a lista atualizada."
        }
        it.copy(
            reply = joinBlocks(notice, it.reply),
            messageKey = null,
            menuRebuilt = it.session.step == Step.SERVICE,
        )
    }

    private suspend fun invalidRescheduleTargetTransition(
        conversationId: String,
        clientId: String,
        now: Long,
        current: Session,
        menuSnapshot: MenuSnapshot?,
        menusOnly: Boolean,
    ): Transition? {
        if (current.mode != ConversationMode.RESCHEDULE) return null
        val target = current.targetAppointmentId?.let { db.dao().appointment(it) }
        val expected = menuSnapshot?.target
        if (expected == null || target == null || !validBooking(target, clientId, now) || !bookingMatchesChoice(target, expected)) {
            return staleAppointment(conversationId, menusOnly)
        }
        return null
    }

    private suspend fun invalidSelectedServiceTransition(
        conversationId: String,
        clientId: String,
        now: Long,
        current: Session,
        menuSnapshot: MenuSnapshot?,
        menusOnly: Boolean,
    ): Transition? {
        if (current.mode == ConversationMode.RESCHEDULE) {
            invalidRescheduleTargetTransition(conversationId, clientId, now, current, menuSnapshot, menusOnly)?.let { return it }
            return inactiveRescheduleRefusal(
                conversationId,
                current.service.orEmpty(),
                current.professional.orEmpty(),
                menusOnly,
            )
        }
        if (current.mode != ConversationMode.BOOK) return null
        val service = current.service?.let { db.dao().service(it) }
        val expectedService = menuSnapshot?.service
        if (service == null || !service.active || (expectedService != null && serviceChoice(service) != expectedService)) {
            return staleServiceTransition(conversationId, now, menusOnly)
        }
        return null
    }

    private suspend fun inactiveSelectedProfessionalId(session: Session): String? {
        val selectedProfessionalId = session.professional?.takeIf { it.isNotBlank() } ?: return null
        if (selectedProfessionalId == "qualquer") {
            return "qualquer".takeIf { db.dao().activeProfessionals().isEmpty() }
        }
        return selectedProfessionalId.takeIf { db.dao().professional(it)?.active != true }
    }

    private suspend fun inactiveProfessionalTransition(
        conversationId: String,
        now: Long,
        current: Session,
        menuSnapshot: MenuSnapshot?,
        professionalId: String,
        menusOnly: Boolean,
        withEmojis: Boolean,
        zone: ZoneId?,
    ): Transition =
        if (current.mode == ConversationMode.RESCHEDULE) {
            inactiveRescheduleRefusal(conversationId, current.service.orEmpty(), professionalId, menusOnly)
                ?: if (current.step == Step.TIME) {
                    timeMenu(
                        conversationId,
                        now,
                        current,
                        text("occupied_time_warning"),
                        menusOnly,
                        page = menuSnapshot?.page ?: 0,
                        withEmojis = withEmojis,
                        fallbackPrefix = text("occupied_time_confirm"),
                        zone = zone,
                    ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.TIME) }
                } else {
                    dateMenu(
                        conversationId,
                        now,
                        current,
                        text("unavailable_day_warning"),
                        menusOnly,
                        emptyPrefix = UNAVAILABLE_DAY_REASON,
                        zone = zone,
                    ).let { it.copy(menuRebuilt = it.session.step == Step.DATE) }
                }
        } else {
            val selectedService = menuSnapshot?.service ?: current.service?.let { db.dao().service(it) }?.let(::serviceChoice)
            professionalsMenu(conversationId, now, current, selectedService, menusOnly).let {
                val notice = if (it.session.step == Step.START) {
                    "Esse profissional não está mais disponível."
                } else {
                    text("unavailable_professional_warning")
                }
                it.copy(
                    reply = joinBlocks(notice, it.reply),
                    messageKey = null,
                    menuRebuilt = it.session.step == Step.PROFESSIONAL,
                )
            }
        }

    private suspend fun beginAction(
        conversationId: String,
        action: String,
        booking: AppointmentEntity,
        target: MenuChoice,
        menusOnly: Boolean,
    ): Transition {
        if (action == "cancelar") {
            val cta = text(if (menusOnly) "cancel_review_cta_menus" else "cancel_review_cta_hybrid")
            return Transition(
                Session(step = Step.REVIEW, mode = ConversationMode.CANCEL, targetAppointmentId = booking.id),
                joinBlocks("Cancelar ${whatsappBold(target.label)}?", cta),
                messageKey = "review",
                menuRebuilt = true,
            )
        }
        inactiveRescheduleRefusal(conversationId, booking.serviceId, booking.professionalId, menusOnly)?.let { return it }
        return Transition(Session(step = Step.DATE, service = booking.serviceId, professional = booking.professionalId,
            mode = ConversationMode.RESCHEDULE, targetAppointmentId = booking.id), "")
    }

    private suspend fun confirmExisting(
        transition: Transition,
        current: Session,
        clientId: String,
        operationId: String,
        now: Long,
        conversationId: String,
        menusOnly: Boolean,
        preferences: ConversationPreferencesEntity,
        zone: ZoneId?,
    ): Transition {
        val session = transition.session
        val target = session.targetAppointmentId?.let { db.dao().appointment(it) }
        val expected = MenuSnapshot.read(db.menus().get(conversationId))?.target
        if (expected == null || target == null || !bookingMatchesChoice(target, expected)) return staleAppointment(conversationId, menusOnly)
        if (target.clientId != clientId ||
            (target.status != "CONFIRMED" && !(session.mode == ConversationMode.CANCEL && target.status == "CANCELLED")) ||
            (target.status == "CONFIRMED" && target.startsAtEpochMs < now)) {
            db.menus().delete(conversationId)
            return Transition(Session(step = Step.START),
                if (menusOnly) "Agendamento não encontrado ou indisponível.${menusFooter(true)}" else "Agendamento não encontrado ou indisponível. Digite *agendamentos* para consultar.")
        }
        if (session.mode == ConversationMode.CANCEL) {
            if (BookingStore(db).cancel(target.id)) {
                val values = buildMap {
                    confirmedClientName(clientId)?.let { fullName ->
                        sanitizeTemplateValue(fullName).takeIf { it.isNotEmpty() }?.let { put("client", it) }
                        extractFirstName(fullName)?.let(::sanitizeTemplateValue)?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
                    }
                }
                return Transition(session.copy(step = Step.COMPLETE), styledText(if (menusOnly) "cancelled_details_menus" else "cancelled_details", preferences, values), messageKey = "cancelled")
            }
            db.menus().delete(conversationId)
            return Transition(
                Session(step = Step.START),
                (if (menusOnly) "Não foi possível cancelar. Para consultar seus agendamentos, escolha *2* no menu principal."
                else "Não foi possível cancelar. Consulte seus agendamentos.") + menusFooter(menusOnly),
            )
        }
        inactiveRescheduleRefusal(conversationId, target.serviceId, target.professionalId, menusOnly)?.let { return it }
        if (zone == null) {
            return Transition(
                current,
                "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}",
            )
        }
        val startsAt = slot(session.date, session.time, zone)
        if (startsAt == null || startsAt <= now) {
            return Transition(
                session.copy(step = Step.TIME, time = null),
                "",
                menuPrefix = "Esse horário já passou. O agendamento original foi mantido.",
                menuRebuilt = true,
            )
        }
        val endsAt = startsAt + (target.endsAtEpochMs - target.startsAtEpochMs)
        if (startsAt == target.startsAtEpochMs) {
            return Transition(
                session.copy(step = Step.TIME, time = null),
                "",
                menuPrefix = "Esse já é o horário do seu agendamento. Escolha outro horário.",
                menuRebuilt = true,
            )
        }
        if (!BookingStore(db).reschedule(target.id, startsAt, endsAt, operationId)) {
            return Transition(
                session.copy(step = Step.TIME, time = null),
                "",
                menuPrefix = "O agendamento original foi mantido. Esse horário ficou indisponível.",
                menuRebuilt = true,
            )
        }
        val service = db.dao().service(target.serviceId)
        val serviceName = truncateWithEllipsis(
            sanitizeTemplateValue(service?.name.orEmpty()).ifEmpty { "Serviço" },
            MAX_CATALOG_NAME_DISPLAY_LENGTH,
        )
        val profName = truncateWithEllipsis(
            sanitizeTemplateValue(db.dao().professional(target.professionalId)?.name.orEmpty()).ifEmpty { "Profissional" },
            MAX_CATALOG_NAME_DISPLAY_LENGTH,
        )
        val detailsValues = buildMap {
            confirmedClientName(clientId)?.let { fullName ->
                sanitizeTemplateValue(fullName).takeIf { it.isNotEmpty() }?.let { put("client", it) }
                extractFirstName(fullName)?.let(::sanitizeTemplateValue)?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
            }
            put("service", serviceName)
            formatServicePrice(effectivePriceCents(target, service))?.let { put("price", it) }
            put("professional", profName)
            put("date", displayDate(session.date))
            put("time", session.time.orEmpty())
            // Remarcar mantém a janela reservada do agendamento original; a duração mostrada é a dessa janela.
            formatServiceDuration(((target.endsAtEpochMs - target.startsAtEpochMs) / 60_000L).toInt(), session.time)?.let { put("duration", it) }
        }
        return Transition(
            session.copy(step = Step.COMPLETE),
            styledText("rescheduled_details", preferences, detailsValues) + menusFooter(menusOnly),
            messageKey = "rescheduled",
        )
    }

    private suspend fun confirm(
        transition: Transition,
        current: Session,
        clientId: String,
        bookingKey: String,
        now: Long,
        conversationId: String,
        menusOnly: Boolean,
        preferences: ConversationPreferencesEntity,
        zone: ZoneId?,
    ): Transition {
        val session = transition.session
        if (bookingLimitReached(clientId, now, exceptId = bookingKey)) {
            return bookingLimitRefusal(conversationId, now, menusOnly)
        }
        val service = db.dao().service(session.service.orEmpty())
        val expected = MenuSnapshot.read(db.menus().get(conversationId))
        val expectedService = expected?.service
        val expectedProfessional = expected?.professional
        if (expectedService == null || expectedProfessional == null || expectedProfessional.id != session.professional) {
            return servicesMenu(conversationId, now, menusOnly).let {
                val notice = if (it.session.step == Step.START) {
                    "Não foi possível confirmar suas escolhas."
                } else {
                    "Vamos conferir suas escolhas novamente antes de confirmar."
                }
                it.copy(
                    reply = joinBlocks(notice, it.reply),
                    messageKey = null,
                    menuRebuilt = it.session.step == Step.SERVICE,
                )
            }
        }
        if (service == null || !service.active || serviceChoice(service) != expectedService) {
            return servicesMenu(conversationId, now, menusOnly).let {
                val notice = if (it.session.step == Step.START) {
                    "O serviço mudou ou não está mais disponível."
                } else {
                    "O serviço mudou. Confira novamente antes de confirmar."
                }
                it.copy(
                    reply = joinBlocks(notice, it.reply),
                    messageKey = null,
                    menuRebuilt = it.session.step == Step.SERVICE,
                )
            }
        }
        val professionals = if (expectedProfessional.id == "qualquer") {
            db.dao().activeProfessionals()
        } else {
            val professional = db.dao().professional(expectedProfessional.id)
            // Mesmo profissional (mesmo id) ainda ativo: renomear durante DATE/TIME/REVIEW não descarta dia e hora escolhidos.
            if (professional != null && professional.active) {
                listOf(professional)
            } else {
                emptyList()
            }
        }
        if (professionals.isEmpty()) {
            return professionalsMenu(
                conversationId,
                now,
                session.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null),
                expectedService,
                menusOnly,
            ).let {
                val notice = if (it.session.step == Step.START) {
                    "O profissional mudou ou não está mais disponível."
                } else {
                    "O profissional mudou ou não está mais disponível. Escolha novamente antes de confirmar."
                }
                it.copy(
                    reply = joinBlocks(
                        notice,
                        it.reply,
                    ),
                    messageKey = null,
                    menuRebuilt = it.session.step == Step.PROFESSIONAL,
                )
            }
        }
        val resolvedZone = zone ?: return Transition(
            current,
            "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}",
        )
        val startsAt = slot(session.date, session.time, resolvedZone)
        if (startsAt == null || startsAt <= now) {
            val prefix = if (startsAt == null) UNAVAILABLE_TIME_REASON else PAST_TIME_REASON
            return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = prefix, menuRebuilt = true)
        }
        val durationMs = service.durationMinutes * 60_000L
        // Em "qualquer", tenta primeiro quem oferece esse início na própria grade (mantendo ordem alfabética como desempate);
        // ordena sem filtrar para preservar o fallback se a reserva do preferido falhar.
        val candidates = if (expectedProfessional.id == "qualquer" && professionals.size >= 2) {
            if (durationMs > 0L) {
                val chosen = Instant.ofEpochMilli(startsAt).atZone(resolvedZone)
                val date = chosen.toLocalDate()
                val time = chosen.toLocalTime()
                val snapshot = slotSnapshot(session, date, date, resolvedZone)
                val (preferred, others) = professionals.partition {
                    snapshot.offers(it.id, date, time, durationMs, now, resolvedZone)
                }
                // Início solto (fim de uma marcação, próxima meia hora) só fica com quem não o tem na grade se ninguém tiver.
                val (onGrid, loose) = preferred.partition { snapshot.isGridStart(it.id, date, time, durationMs, resolvedZone) }
                onGrid + loose + others
            } else {
                professionals
            }
        } else {
            professionals
        }
        for (professional in candidates) {
            val booking = AppointmentEntity(
                bookingKey,
                clientId,
                professional.id,
                service.id,
                startsAt,
                startsAt + durationMs,
                "CONFIRMED",
                priceCents = service.priceCents,
            )
            if (BookingStore(db).reserve(booking)) {
                val detailsValues = buildMap {
                    confirmedClientName(clientId)?.let { fullName ->
                        sanitizeTemplateValue(fullName).takeIf { it.isNotEmpty() }?.let { put("client", it) }
                        extractFirstName(fullName)?.let(::sanitizeTemplateValue)?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
                    }
                    put(
                        "service",
                        truncateWithEllipsis(
                            sanitizeTemplateValue(service.name).ifEmpty { "Serviço" },
                            MAX_CATALOG_NAME_DISPLAY_LENGTH,
                        ),
                    )
                    formatServicePrice(service.priceCents)?.let { put("price", it) }
                    put(
                        "professional",
                        truncateWithEllipsis(
                            sanitizeTemplateValue(professional.name).ifEmpty { "Profissional" },
                            MAX_CATALOG_NAME_DISPLAY_LENGTH,
                        ),
                    )
                    put("date", displayDate(session.date))
                    put("time", session.time.orEmpty())
                    formatServiceDuration(service.durationMinutes, session.time)?.let { put("duration", it) }
                    if (preferences.paymentMode == "PIX" && preferences.pixKey.isNotBlank()) {
                        put("pix", preferences.pixKey.trim())
                    }
                }
                val details = styledText(if (menusOnly) "confirmed_details_menus" else "confirmed_details", preferences, detailsValues)
                return Transition(session.copy(step = Step.COMPLETE, professional = professional.id), details, messageKey = "confirmed")
            }
        }
        val reason = if (slotAvailabilityFor(session, startsAt, resolvedZone) == SlotAvailability.OCCUPIED) {
            text("occupied_time_confirm")
        } else {
            UNAVAILABLE_TIME_REASON
        }
        return Transition(session.copy(step = Step.TIME, time = null), "", menuPrefix = reason, menuRebuilt = true)
    }

    private suspend fun bookingLimitReached(clientId: String, now: Long, exceptId: String? = null): Boolean {
        val client = db.dao().client(clientId)
        if (client?.source != "whatsapp") return false
        return db.dao().upcoming(clientId, now).count { exceptId == null || it.id != exceptId } >= 2
    }

    private suspend fun bookingLimitRefusal(conversationId: String, now: Long, menusOnly: Boolean): Transition {
        saveMenu(conversationId, now, MenuSnapshot("MAIN"))
        val reply = if (menusOnly) {
            joinBlocks(
                "Você já tem 2 horários marcados com a gente. Para marcar mais, fale direto com a barbearia.",
                MenuCopy.BOOKING_LIMIT_OPTIONS + MenuCopy.menusFooter(true),
            )
        } else {
            joinBlocks(
                "Você já tem 2 horários marcados com a gente. Para marcar mais, fale direto com a barbearia.",
                MenuCopy.BOOKING_LIMIT_OPTIONS,
                "Responda com o *número* da opção ou digite *menu* para voltar.",
            )
        }
        return Transition(Session(step = Step.SERVICE), reply, menuRebuilt = true)
    }

    private suspend fun confirmedClientName(clientId: String): String? =
        db.dao().client(clientId)?.takeIf { it.nameConfirmed }?.name
    private suspend fun saveMenu(id: String, now: Long, menu: MenuSnapshot) = db.menus().save(menu.entity(id, now))
    private fun menusFooter(menusOnly: Boolean, menu: MenuSnapshot? = null) = MenuCopy.menusFooter(menusOnly, menu?.backOptionNumber())

    /** Factory wording for structural prompts and summaries; saved edits in message_templates are ignored. */
    private fun text(key: String, values: Map<String, String> = emptyMap()): String =
        MessageTemplates.render(key, overrideBody = null, values = values)
    private fun styledText(key: String, preferences: ConversationPreferencesEntity, values: Map<String, String> = emptyMap()): String {
        val styleBody = ConversationStyles.body(
            key = key,
            presetId = preferences.stylePresetId,
            emojis = preferences.styleEmojis,
            formal = preferences.styleFormal,
            concise = preferences.styleConcise,
            withClientName = !values["name"].isNullOrBlank(),
        )
        return MessageTemplates.render(key, overrideBody = null, values = values, fallback = null, styleBody = styleBody)
    }
    private suspend fun mainMenu(id: String, now: Long, engine: ConversationEngine): Transition {
        saveMenu(id, now, MenuSnapshot("MAIN"))
        return engine.handle(Session(), "menu").let { it.copy(reply = joinBlocks(it.reply, MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER), messageKey = "greeting") }
    }
    /** Reimpressão por entrada inválida: só bloqueia números se a lista salva agora difere da que o cliente viu. */
    private suspend fun reprintChangedMenu(conversationId: String, shown: MenuSnapshot?): Boolean {
        val saved = MenuSnapshot.read(db.menus().get(conversationId)) ?: return true
        return shown == null || !menuSnapshotsIdentical(shown, saved)
    }

    private fun menuSnapshotsIdentical(first: MenuSnapshot, second: MenuSnapshot): Boolean =
        first.copy(rebuiltOutboxId = null, outboxId = null) == second.copy(rebuiltOutboxId = null, outboxId = null) &&
            first.items.map { it.detail } == second.items.map { it.detail }

    private fun buildServicesSnapshot(services: List<ServiceEntity>, page: Int = 0): MenuSnapshot? {
        val allChoices = services.map(::serviceChoice)
        if (allChoices.isEmpty()) return null
        val pages = paginateMenuItems(allChoices)
        val effectivePage = page.coerceIn(0, pages.lastIndex)
        return MenuSnapshot(
            kind = "SERVICES",
            items = pages[effectivePage],
            page = effectivePage,
            hasMore = effectivePage < pages.lastIndex,
            hasPrevious = effectivePage > 0,
        )
    }

    private fun buildProfessionalsSnapshot(
        professionals: List<ProfessionalEntity>,
        service: MenuChoice?,
        page: Int = 0,
        withBack: Boolean = false,
    ): MenuSnapshot? {
        val choices = professionals.map(::professionalChoice)
        if (choices.isEmpty()) return null
        val allChoices = choices + listOf(ANY_PROFESSIONAL_CHOICE)
        val pages = paginateMenuItems(allChoices, withBack)
        val effectivePage = page.coerceIn(0, pages.lastIndex)
        return MenuSnapshot(
            kind = "PROFESSIONALS",
            items = pages[effectivePage],
            service = service,
            page = effectivePage,
            hasMore = effectivePage < pages.lastIndex,
            hasPrevious = effectivePage > 0,
            hasBack = withBack,
        )
    }

    private suspend fun buildAppointmentsSnapshot(
        bookings: List<AppointmentEntity>,
        page: Int = 0,
        zone: ZoneId?,
    ): MenuSnapshot {
        val allChoices = bookings.take(20).map { bookingChoice(it, zone) }
        val pages = paginateMenuItems(allChoices)
        val effectivePage = if (pages.isEmpty()) 0 else page.coerceIn(0, pages.lastIndex)
        return MenuSnapshot(
            kind = "APPOINTMENTS",
            items = pages.getOrNull(effectivePage).orEmpty(),
            page = effectivePage,
            hasMore = effectivePage < pages.lastIndex,
            hasPrevious = effectivePage > 0,
        )
    }

    /** Nada a oferecer: a propria mensagem traz as saidas, e o menu salvo faz valer so os numeros mostrados nela. */
    private suspend fun noAvailability(id: String, now: Long, notice: String, menusOnly: Boolean): Transition {
        if (!menusOnly) {
            db.menus().delete(id)
            return Transition(Session(step = Step.START), "$notice ${MenuCopy.helpHint(false)}")
        }
        saveMenu(id, now, MenuSnapshot(NO_AVAILABILITY_MENU))
        return Transition(Session(step = Step.START), joinBlocks(notice, MenuCopy.BOOKING_LIMIT_OPTIONS + menusFooter(true)))
    }

    private fun professionalChoices(professionals: List<ProfessionalEntity>): List<MenuChoice> =
        if (professionals.isEmpty()) emptyList() else professionals.map(::professionalChoice) + ANY_PROFESSIONAL_CHOICE

    private suspend fun searchServices(text: String): CatalogMatch? =
        searchCatalog(text, db.dao().activeServices().map { it.id to it.name }, SERVICE_EQUIVALENTS)

    /** "Mudar meu corte" só fala de um horário para quem tem um; para os outros continua sendo busca de serviço. */
    private suspend fun asksToMove(text: String, clientId: String, now: Long): Boolean =
        asksToMoveBooking(text) { service ->
            val found = searchServices(service)
            if (db.dao().upcoming(clientId, now).isEmpty()) found?.copy(ids = emptyList()) else found
        }

    private suspend fun asksToMoveOwnBooking(text: String, clientId: String, now: Long): Boolean =
        asksToMove(text, clientId, now) && db.dao().upcoming(clientId, now).isNotEmpty()

    /** "Quero cancelar", "mudar meu horário", de quem tem horário marcado. Só abre a lista. */
    private suspend fun asksAboutOwnBooking(text: String, clientId: String, now: Long): Boolean =
        (isAppointmentCommand(text) || asksToMove(text, clientId, now)) && db.dao().upcoming(clientId, now).isNotEmpty()

    private suspend fun searchProfessionals(text: String): CatalogMatch? =
        searchCatalog(text, professionalChoices(db.dao().activeProfessionals()).map { it.id to it.label }, nicknames = searchServices(text)?.ids.isNullOrEmpty())

    /** O cumprimento a devolver quando [text] só puxa conversa. Serviço ou barbeiro com nome parecido ganha. */
    private suspend fun smallTalk(current: Session, menu: MenuSnapshot?, text: String): String? = smallTalkReply(text)?.takeIf {
        when {
            menu?.kind == "MAIN" || current.step == Step.SERVICE && menu?.kind == "SERVICES" -> searchServices(text)
            current.step == Step.PROFESSIONAL && menu?.kind == "PROFESSIONALS" -> searchProfessionals(text)
            else -> null
        }?.ids.isNullOrEmpty()
    }

    /** Tira o "não entendi" e deixa a pergunta do passo. */
    private fun repeatQuestion(transition: Transition): Transition {
        if (transition.messageKey != "invalid") return transition
        val question = transition.reply.removePrefix(ConversationPreferencesEntity().invalidInput).trimStart()
        return when {
            transition.session.step == Step.DATE -> transition.copy(reply = question, messageKey = "choose_date")
            transition.session.step == Step.TIME -> transition.copy(reply = question, messageKey = "choose_time")
            question.startsWith(MenuCopy.MAIN_LINES) -> transition.copy(reply = joinBlocks(text("menu_question"), question), messageKey = null)
            else -> transition.copy(reply = question, messageKey = null)
        }
    }

    private fun notFound(current: Session, notice: String, instructions: String) =
        Transition(current, joinBlocks(notice, instructions), unrecognizedInput = true)

    /** Refaz a busca a cada página: o catálogo pode ter mudado. Nulo = nada mais combina. */
    private suspend fun serviceSearchMenu(id: String, now: Long, query: String, page: Int): Transition? {
        val services = db.dao().activeServices().associateBy { it.id }
        val choices = searchServices(query)?.ids.orEmpty().mapNotNull { services[it]?.let(::serviceChoice) }
        val menu = searchSnapshot("SERVICES", choices, query, page) ?: return null
        return searchMenu(id, now, menu, Session(step = Step.SERVICE), "Encontrei estes serviços:", "Responda com o *número* do serviço.", "Ver todos os serviços")
    }

    private suspend fun professionalSearchMenu(
        id: String,
        now: Long,
        current: Session,
        service: MenuChoice?,
        query: String,
        page: Int,
    ): Transition? {
        val professionals = professionalChoices(db.dao().activeProfessionals()).associateBy { it.id }
        val choices = searchProfessionals(query)?.ids.orEmpty().mapNotNull { professionals[it] }
        val menu = searchSnapshot("PROFESSIONALS", choices, query, page)?.copy(service = service) ?: return null
        return searchMenu(
            id,
            now,
            menu,
            current.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null),
            "Encontrei estes profissionais:",
            "Responda com o *número* do profissional.",
            "Ver todos os profissionais",
        )
    }

    private fun searchSnapshot(kind: String, choices: List<MenuChoice>, query: String, page: Int): MenuSnapshot? {
        if (choices.isEmpty()) return null
        val pages = paginateMenuItems(choices, withBack = true)
        val effectivePage = page.coerceIn(0, pages.lastIndex)
        return MenuSnapshot(
            kind = kind,
            items = pages[effectivePage],
            page = effectivePage,
            hasMore = effectivePage < pages.lastIndex,
            hasPrevious = effectivePage > 0,
            hasBack = true,
            query = query,
        )
    }

    /** Os números mudam de sentido na lista curta: `menuRebuilt` faz valer só a resposta a ela, nunca à lista anterior. */
    private suspend fun searchMenu(
        id: String,
        now: Long,
        menu: MenuSnapshot,
        session: Session,
        title: String,
        instruction: String,
        showAll: String,
    ): Transition {
        saveMenu(id, now, menu)
        val exits = "${MenuCopy.numberPrefix(requireNotNull(menu.backOptionNumber()))} $showAll\n0️⃣ Menu principal"
        val body = menu.suggestion?.let { joinBlocks("Você quis dizer ${whatsappBold(it.label, "este")}?", "1️⃣ Sim\n$exits") }
            ?: joinBlocks(title, menu.lines(), "$instruction\n$exits")
        return Transition(session, body, menuRebuilt = true)
    }

    private suspend fun servicesMenu(id: String, now: Long, menusOnly: Boolean, page: Int = 0): Transition {
        val menu = buildServicesSnapshot(db.dao().activeServices(), page)
        if (menu == null) {
            return noAvailability(id, now, "Nenhum serviço disponível no momento.", menusOnly)
        }
        saveMenu(id, now, menu)
        val lines = menu.lines()
        val instruction = if (menusOnly) {
            MenuCopy.SERVICE_INSTRUCTION + menusFooter(true)
        } else {
            "Responda com o *número* ou digite *menu* para voltar."
        }
        val body = joinBlocks(text("service_question"), lines, instruction)
        return Transition(Session(step = Step.SERVICE), body, messageKey = "choose_service")
    }
    private suspend fun professionalsMenu(
        id: String,
        now: Long,
        current: Session,
        service: MenuChoice?,
        menusOnly: Boolean,
        page: Int = 0,
        header: String? = null,
    ): Transition {
        val menu = buildProfessionalsSnapshot(db.dao().activeProfessionals(), service, page, withBack = menusOnly)
        if (menu == null) {
            return noAvailability(id, now, "Nenhum profissional disponível no momento.", menusOnly)
        }
        saveMenu(id, now, menu)
        val lines = menu.lines()
        val instruction = if (menusOnly) {
            MenuCopy.PROFESSIONAL_INSTRUCTION + menusFooter(true, menu)
        } else {
            "Responda com o *número* ou digite *voltar*."
        }
        val body = joinBlocks(header ?: text("professional_question"), lines, instruction)
        return Transition(
            current.copy(step = Step.PROFESSIONAL, professional = null, date = null, time = null),
            body,
            messageKey = if (header == null) "choose_professional" else null,
            menuRendered = header != null,
        )
    }
    private suspend fun onlyActiveProfessional(): MenuChoice? =
        db.dao().activeProfessionals().singleOrNull()?.let(::professionalChoice)

    private suspend fun dayHasHours(professionalId: String, date: LocalDate): Boolean {
        val dao = db.dao()
        val professionals = if (professionalId == "qualquer") dao.activeProfessionals().map { it.id }
        else listOfNotNull(dao.professional(professionalId)?.takeIf { it.active }?.id)
        return professionals.any { dao.workingHoursFor(it, date.dayOfWeek.value).isNotEmpty() }
    }
    private suspend fun availableDaysFor(
        session: Session,
        week: List<LocalDate>,
        durationMs: Long,
        now: Long,
        zone: ZoneId,
    ): List<LocalDate> = if (durationMs > 0L) {
        val snapshot = slotSnapshot(session, week.first(), week.last(), zone)
        week.filter { day -> snapshot.hasAnySlotFor(day, durationMs, now, zone) }
    } else {
        week.filter { dayHasHours(session.professional.orEmpty(), it) }
    }
    private suspend fun dateMenu(
        id: String,
        now: Long,
        session: Session,
        prefix: String? = null,
        menusOnly: Boolean = false,
        nonEmptyNotice: String? = null,
        emptyPrefix: String? = prefix,
        zone: ZoneId?,
    ): Transition {
        val resolvedZone = zone ?: return Transition(session, "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}", menuRendered = true)
        val today = Instant.ofEpochMilli(now).atZone(resolvedZone).toLocalDate()
        // Only offer days that still have a free slot: "Hoje" after the last slot of the day (or a fully
        // booked day) would lead the client straight to "no times available".
        val durationMs = sessionDurationMs(session)
        val week = (0..6L).map { today.plusDays(it) }
        val days = availableDaysFor(session, week, durationMs, now, resolvedZone)
        if (days.isEmpty()) {
            val specificProfessionalId = session.professional?.takeIf { it.isNotBlank() && it != "qualquer" }
            if (session.mode == ConversationMode.BOOK &&
                specificProfessionalId != null &&
                availableDaysFor(session.copy(professional = "qualquer"), week, durationMs, now, resolvedZone).isNotEmpty()
            ) {
                val expected = MenuSnapshot.read(db.menus().get(id))
                val selectedService = expected?.service ?: session.service?.let { db.dao().service(it) }?.let(::serviceChoice)
                val rawName = db.dao().professional(specificProfessionalId)?.name
                    ?: expected?.professional?.takeIf { it.id == specificProfessionalId }?.label
                val boldName = whatsappBold(truncateWithEllipsis(rawName.orEmpty(), MAX_CATALOG_NAME_DISPLAY_LENGTH))
                val noDaysNotice = if (boldName.isNotEmpty()) {
                    "$boldName não tem horário livre nos próximos 7 dias. Escolha outro profissional:"
                } else {
                    "Esse profissional não tem horário livre nos próximos 7 dias. Escolha outro profissional:"
                }
                return professionalsMenu(
                    id = id,
                    now = now,
                    current = session,
                    service = selectedService,
                    menusOnly = menusOnly,
                    header = joinBlocks(emptyPrefix.orEmpty(), noDaysNotice),
                ).let { it.copy(menuRendered = true, menuRebuilt = it.session.step == Step.PROFESSIONAL) }
            }
            return noAvailability(id, now, "Nenhum dia disponível nos próximos 7 dias.", menusOnly).let {
                it.copy(reply = joinBlocks(emptyPrefix.orEmpty(), it.reply), menuRendered = true)
            }
        }
        val expected = MenuSnapshot.read(db.menus().get(id))
        val menu = MenuSnapshot("DATE", days.map { day ->
            val base = when (day) {
                today -> "Hoje "
                today.plusDays(1) -> "Amanhã "
                else -> day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale("pt", "BR")) + " "
            }
            MenuChoice(day.toString(), base + day.format(DateTimeFormatter.ofPattern("dd/MM")), day.toString())
        }, expected?.service, expected?.professional, expected?.target, hasBack = menusOnly)
        saveMenu(id, now, menu)
        val hasNotice = !prefix.isNullOrBlank() || !nonEmptyNotice.isNullOrBlank()
        val body = joinBlocks(
            prefix.orEmpty(),
            nonEmptyNotice.orEmpty(),
            menu.lines(),
            text(if (menusOnly) "date_instruction_menus" else "date_instruction_hybrid") + menusFooter(menusOnly, menu),
        )
        // Com aviso no topo, omite o título da pergunta para não brigar com o motivo.
        return Transition(
            session.copy(step = Step.DATE, date = null, time = null),
            body,
            messageKey = if (hasNotice) null else "choose_date",
            menuRendered = true,
        )
    }
    private suspend fun timeMenu(
        id: String,
        now: Long,
        session: Session,
        prefix: String? = null,
        menusOnly: Boolean = false,
        page: Int = 0,
        afterSlot: String? = null,
        beforeSlot: String? = null,
        withEmojis: Boolean = true,
        fallbackPrefix: String? = prefix,
        zone: ZoneId?,
    ): Transition {
        val resolvedZone = zone ?: return Transition(session, "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}", menuRendered = true)
        val date = session.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val service = session.service?.let { db.dao().service(it) }
        val durationMs = sessionDurationMs(session)
        val allSlots = if (date == null || durationMs <= 0L) emptyList() else availableSlots(session, date, durationMs, now, resolvedZone)
        if (allSlots.isEmpty()) {
            return dateMenu(
                id = id,
                now = now,
                session = session.copy(step = Step.DATE, date = null, time = null),
                prefix = fallbackPrefix,
                menusOnly = menusOnly,
                nonEmptyNotice = text("no_slots_warning"),
                zone = resolvedZone,
            ).let { it.copy(menuRebuilt = it.menuRebuilt || it.session.step == Step.DATE) }
        }
        val pages = paginateTimeSlots(allSlots, withBack = menusOnly)
        var noFurtherSlots = false
        val effectivePage = when {
            afterSlot != null -> {
                val firstAfter = allSlots.firstOrNull { it > afterSlot }
                if (firstAfter != null) {
                    pages.indexOfFirst { firstAfter in it }.coerceAtLeast(0)
                } else {
                    noFurtherSlots = true
                    pages.lastIndex
                }
            }
            beforeSlot != null -> {
                val lastBefore = allSlots.lastOrNull { it < beforeSlot }
                if (lastBefore != null) {
                    pages.indexOfFirst { lastBefore in it }.coerceAtLeast(0)
                } else {
                    0
                }
            }
            else -> page.coerceIn(0, pages.lastIndex)
        }
        val pageSlots = pages[effectivePage]
        val hasMore = effectivePage < pages.lastIndex
        val hasPrevious = effectivePage > 0
        val effectivePrefix = if (noFurtherSlots) prefix ?: text("no_more_times_warning") else prefix
        val expected = MenuSnapshot.read(db.menus().get(id))
        val menu = MenuSnapshot(
            kind = "TIME",
            items = pageSlots.map { MenuChoice(it, it, session.date.orEmpty()) },
            service = expected?.service ?: service?.let(::serviceChoice),
            professional = expected?.professional,
            target = expected?.target,
            page = effectivePage,
            hasMore = hasMore,
            hasPrevious = hasPrevious,
            hasBack = menusOnly,
        )
        saveMenu(id, now, menu)
        val body = joinBlocks(
            effectivePrefix.orEmpty(),
            menu.timeLines(withEmojis = withEmojis),
            text(if (menusOnly) "time_instruction_menus" else "time_instruction_hybrid") + menusFooter(menusOnly, menu),
        )
        return Transition(
            session.copy(step = Step.TIME, time = null),
            body,
            messageKey = if (effectivePrefix.isNullOrBlank()) "choose_time" else null,
            menuRendered = true,
        )
    }
    private suspend fun availableSlots(session: Session, date: LocalDate, durationMs: Long, now: Long, zone: ZoneId): List<String> {
        val formatter = DateTimeFormatter.ofPattern("HH:mm")
        return slotSnapshot(session, date, date, zone).slotsFor(date, durationMs, now, zone).map { it.format(formatter) }
    }

    /** Agenda data read once for the requested date window, pre-indexed by professional and weekday. */
    private class SlotSnapshot(
        val professionals: List<String>,
        private val index: FreeSlotsIndex?,
        val excludedStartEpochMs: Long? = null,
    ) {
        fun hasAnySlotFor(date: LocalDate, durationMs: Long, now: Long, zone: ZoneId): Boolean {
            val slotIndex = index ?: return false
            if (professionals.isEmpty() || durationMs <= 0L) return false
            return professionals.any { pid ->
                slotIndex.hasAnyFreeSlot(date, durationMs, now, zone, pid, excludedStartEpochMs)
            }
        }

        fun slotsFor(date: LocalDate, durationMs: Long, now: Long, zone: ZoneId): List<LocalTime> {
            val slotIndex = index ?: return emptyList()
            if (professionals.isEmpty() || durationMs <= 0L) return emptyList()
            if (professionals.size == 1) {
                return slotIndex.freeSlots(date, durationMs, now, zone, professionals.single(), excludedStartEpochMs)
            }
            return professionals.flatMapTo(sortedSetOf<LocalTime>()) { pid ->
                slotIndex.freeSlots(date, durationMs, now, zone, pid, excludedStartEpochMs)
            }.toList()
        }

        fun offers(
            professionalId: String,
            date: LocalDate,
            time: LocalTime,
            durationMs: Long,
            now: Long,
            zone: ZoneId,
        ): Boolean {
            val slotIndex = index ?: return false
            if (durationMs <= 0L) return false
            return time in slotIndex.freeSlots(date, durationMs, now, zone, professionalId, excludedStartEpochMs)
        }

        fun isGridStart(professionalId: String, date: LocalDate, time: LocalTime, durationMs: Long, zone: ZoneId): Boolean =
            index?.isGridStart(date, time, durationMs, zone, professionalId) == true
    }

    private suspend fun slotSnapshot(
        session: Session,
        firstDate: LocalDate,
        lastDate: LocalDate,
        zone: ZoneId,
    ): SlotSnapshot {
        val dao = db.dao()
        val professionalId = session.professional.orEmpty()
        val professionals = if (professionalId == "qualquer") dao.activeProfessionals().map { it.id }
        else listOfNotNull(dao.professional(professionalId)?.takeIf { it.active }?.id)
        if (professionals.isEmpty()) return SlotSnapshot(emptyList(), null)
        val professionalSet = professionals.toSet()
        val daysOfWeek = buildSet {
            var current = firstDate
            while (!current.isAfter(lastDate) && size < 7) {
                add(current.dayOfWeek.value)
                current = current.plusDays(1)
            }
        }
        val relevantHours = dao.allWorkingHours()
            .filter { it.professionalId in professionalSet && it.dayOfWeek in daysOfWeek }
        if (relevantHours.isEmpty()) return SlotSnapshot(professionals, null)
        // Folga de 1 dia em cada ponta para cobrir troca de fuso e transições de horário de verão.
        val windowStart = firstDate.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val windowEnd = lastDate.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val excludeId = if (session.mode == ConversationMode.RESCHEDULE) session.targetAppointmentId else null
        val target = excludeId?.let { dao.appointment(it) }
        val overlappingAppointments = dao.confirmedAppointmentsOverlapping(windowStart, windowEnd)
        val appointments = if (excludeId != null) {
            overlappingAppointments.filter { it.id != excludeId }
        } else {
            overlappingAppointments
        }
        val blocks = dao.timeBlocksOverlapping(windowStart, windowEnd)
        val index = FreeSlotsIndex(
            workingHours = relevantHours,
            blocks = blocks,
            appointments = appointments,
        )
        return SlotSnapshot(
            professionals = professionals,
            index = index,
            excludedStartEpochMs = target?.startsAtEpochMs,
        )
    }
    private suspend fun sessionDurationMs(session: Session): Long {
        val dao = db.dao()
        if (session.mode == ConversationMode.RESCHEDULE) {
            val target = session.targetAppointmentId?.let { dao.appointment(it) }
            if (target != null) return (target.endsAtEpochMs - target.startsAtEpochMs).coerceAtLeast(0L)
        }
        val service = session.service?.let { dao.service(it) }
        return service?.durationMinutes?.toLong()?.times(60_000L)
            ?: session.targetAppointmentId?.let { dao.appointment(it) }?.let { (it.endsAtEpochMs - it.startsAtEpochMs).coerceAtLeast(0L) }
            ?: 0L
    }
    private enum class SlotAvailability { FREE, OCCUPIED, UNAVAILABLE }

    private fun unavailableTimePrefixes(availability: SlotAvailability): Pair<String, String> =
        if (availability == SlotAvailability.OCCUPIED) {
            text("occupied_time_warning") to text("occupied_time_confirm")
        } else {
            UNAVAILABLE_TIME_WARNING to UNAVAILABLE_TIME_REASON
        }

    private suspend fun slotAvailabilityFor(current: Session, start: Long, zone: ZoneId?): SlotAvailability {
        val dao = db.dao()
        val durationMs = sessionDurationMs(current)
        if (durationMs <= 0L) return SlotAvailability.UNAVAILABLE
        val end = start + durationMs
        val resolvedZone = zone ?: return SlotAvailability.UNAVAILABLE
        val date = Instant.ofEpochMilli(start).atZone(resolvedZone).toLocalDate()
        val professionals = if (current.professional == "qualquer") {
            dao.activeProfessionals().map { it.id }
        } else {
            listOfNotNull(dao.professional(current.professional.orEmpty())?.takeIf { it.active }?.id)
        }
        val exceptId = if (current.mode == ConversationMode.RESCHEDULE) current.targetAppointmentId else null
        var occupiedByBooking = false
        for (professionalId in professionals) {
            // Expediente partido em faixas contíguas (09-12 + 12-18) conta como uma janela só, igual à agenda e ao BookingStore.
            val fitsWorkingHours = com.barberflow.app.agenda.mergedWorkingHourEpochRanges(
                dao.workingHoursFor(professionalId, date.dayOfWeek.value), professionalId, date, resolvedZone,
            ).any { (from, until) -> start >= from && end <= until }
            if (!fitsWorkingHours || dao.blocked(professionalId, start, end) > 0) continue
            val conflicts = if (exceptId != null) {
                dao.conflicting(professionalId, start, end, exceptId)
            } else {
                dao.overlapCount(professionalId, start, end)
            }
            if (conflicts == 0) return SlotAvailability.FREE
            occupiedByBooking = true
        }
        return if (occupiedByBooking) SlotAvailability.OCCUPIED else SlotAvailability.UNAVAILABLE
    }
    /** No resumo de um horário novo ou de uma remarcação: nada foi feito ainda, e como sair. Os números são os do menu principal ([MenuCopy.MAIN_LINES]). */
    private suspend fun nothingDoneYet(current: Session, clientId: String, now: Long): String =
        if (current.mode == ConversationMode.RESCHEDULE) {
            joinBlocks(
                "*Ainda não mudei o horário.*",
                "Para deixar como estava, responda *0*.\nPara cancelar o agendamento, responda *0* e, no menu principal, *2*.",
            )
        } else {
            val booked = db.dao().upcoming(clientId, now).isNotEmpty()
            joinBlocks(
                "*Ainda não marquei este horário.*",
                "Para desistir, responda *0*." +
                    if (booked) "\nPara cancelar um horário que já estava marcado, responda *0* e, no menu principal, *2*." else "",
            )
        }

    /** O que ainda não foi feito, como sair e o que o 1 faz, antes das opções do resumo. */
    private suspend fun explainedChoices(current: Session, clientId: String, now: Long, reviewCta: String): String = joinBlocks(
        nothingDoneYet(current, clientId, now),
        (if (current.mode == ConversationMode.RESCHEDULE) "Para ficar com o novo horário:" else "Para marcar este horário:") + "\n$reviewCta",
    )

    private suspend fun reviewFor(engine: ConversationEngine, current: Session, time: String, menusOnly: Boolean): Transition =
        engine.handle(current, time).let { result ->
            if (result.session.step != Step.REVIEW) result
            else {
                val serviceName = truncateWithEllipsis(
                    sanitizeTemplateValue(db.dao().service(current.service.orEmpty())?.name.orEmpty()).ifEmpty { "Serviço" },
                    MAX_CATALOG_NAME_DISPLAY_LENGTH,
                )
                val profName = if (current.professional == "qualquer") "Qualquer disponível"
                else truncateWithEllipsis(
                    sanitizeTemplateValue(db.dao().professional(current.professional.orEmpty())?.name.orEmpty()).ifEmpty { "Profissional" },
                    MAX_CATALOG_NAME_DISPLAY_LENGTH,
                )
                val header = if (current.mode == ConversationMode.RESCHEDULE) "*Novo horário:*" else ""
                val summary = listOfNotNull(
                    header.takeIf { it.isNotBlank() },
                    "*Serviço:* $serviceName",
                    "*Profissional:* $profName",
                    "*Dia:* ${displayDate(current.date)}",
                    "*Hora:* $time",
                ).joinToString("\n")
                val cta = text(if (menusOnly) "review_cta_menus" else "review_cta_hybrid")
                result.copy(reply = joinBlocks(summary, cta), messageKey = "review", menuRebuilt = true)
            }
        }
    private suspend fun appointmentsMenu(
        id: String,
        clientId: String,
        now: Long,
        menusOnly: Boolean,
        page: Int = 0,
        zone: ZoneId?,
    ): Transition {
        if (zone == null) {
            db.menus().delete(id)
            return Transition(Session(), "Não consegui consultar os horários agora. ${MenuCopy.helpHint(menusOnly)}${menusFooter(menusOnly)}")
        }
        val bookings = db.dao().upcoming(clientId, now)
        val menu = buildAppointmentsSnapshot(bookings, page, zone)
        if (menusOnly && menu.items.isEmpty()) {
            saveMenu(id, now, MenuSnapshot(NO_APPOINTMENTS_MENU))
            return Transition(
                Session(step = Step.START),
                joinBlocks("Você ainda não tem próximos horários marcados.", MenuCopy.BOOK_OPTION + menusFooter(true)),
            )
        }
        if (menu.items.isEmpty()) db.menus().delete(id) else saveMenu(id, now, menu)
        val listing = if (menu.items.isEmpty()) {
            "Você ainda não tem próximos horários marcados.\n\nResponda *menu* para agendar."
        } else {
            val instruction = if (menusOnly) {
                "Responda com o *número* para reagendar ou cancelar."
            } else {
                "Responda com o *número* para reagendar ou cancelar, ou digite *menu* para voltar."
            }
            joinBlocks(
                menu.lines(),
                instruction +
                    (if (bookings.size <= 20) "" else if (menusOnly) "\nExibindo os primeiros 20. Para consultar os demais, fale com o atendente: mande *0* e depois *3*."
                    else "\nExibindo os primeiros 20. Fale com o atendente para consultar os demais.") +
                    menusFooter(menusOnly),
            )
        }
        val empty = menu.items.isEmpty()
        return Transition(
            Session(step = if (empty) Step.START else Step.SERVICE),
            listing,
            messageKey = if (empty) null else "appointments",
        )
    }
    private fun validBooking(booking: AppointmentEntity?, clientId: String, now: Long) =
        booking != null && booking.clientId == clientId && booking.status == "CONFIRMED" && booking.startsAtEpochMs >= now
    private suspend fun staleAppointment(id: String, menusOnly: Boolean): Transition {
        db.menus().delete(id)
        return Transition(
            Session(step = Step.START),
            (if (menusOnly) "Esse agendamento mudou ou não está disponível. Para ver a lista atualizada, escolha *2* no menu principal."
            else "Esse agendamento mudou ou não está disponível. Digite *agendamentos* para consultar a lista atualizada.") + menusFooter(menusOnly),
        )
    }
    private fun serviceChoice(value: ServiceEntity) = MenuChoice(
        value.id,
        value.name,
        org.json.JSONArray(listOf(value.id, value.name, value.durationMinutes, value.priceCents, value.active)).toString(),
        formatServiceDetail(value.priceCents, value.durationMinutes),
    )
    private fun professionalChoice(value: ProfessionalEntity) = MenuChoice(value.id, value.name,
        org.json.JSONArray(listOf(value.id, value.name, value.active)).toString())
    private fun bookingRevision(value: AppointmentEntity): String =
        org.json.JSONArray(listOf(value.id, value.clientId, value.serviceId, value.professionalId, value.startsAtEpochMs, value.endsAtEpochMs, value.status)).toString()
    private fun bookingMatchesChoice(booking: AppointmentEntity, expected: MenuChoice): Boolean =
        booking.id == expected.id && bookingRevision(booking) == expected.revision
    private suspend fun bookingChoice(value: AppointmentEntity, zone: ZoneId?): MenuChoice {
        val at = Instant.ofEpochMilli(value.startsAtEpochMs).atZone(zone ?: ZoneId.of("America/Sao_Paulo"))
        val service = truncateWithEllipsis(db.dao().service(value.serviceId)?.name ?: "Serviço", 28)
        val professional = truncateWithEllipsis(db.dao().professional(value.professionalId)?.name ?: "Profissional", 20)
        fun label(day: String) = "$service com $professional, $day às ${at.format(DateTimeFormatter.ofPattern("HH:mm"))}"
        // Nomes compridos: sai o dia da semana, nunca o horário (a linha do menu é cortada no fim).
        val full = label(dateWithWeekday(at.toLocalDate()))
        val fits = full.length <= MAX_MENU_LINE_LENGTH - MENU_NUMBER_PREFIX_LENGTH
        return MenuChoice(
            value.id,
            if (fits) full else label(at.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))),
            bookingRevision(value),
        )
    }
    private fun displayDate(date: String?): String = try {
        dateWithWeekday(LocalDate.parse(date))
    } catch (_: java.time.DateTimeException) { "data a conferir" }
    private fun parseDate(input: String, today: LocalDate): LocalDate? =
        parseStrictDate(input, today.year, today)
    private suspend fun businessZone(): ZoneId? = try { ZoneId.of(db.dao().settingsValue()?.timezone ?: "America/Sao_Paulo") } catch (_: java.time.DateTimeException) { null }
    private fun slot(date: String?, time: String?, zone: ZoneId?): Long? {
        if (date == null || time == null || !Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(time)) return null
        val resolvedZone = zone ?: return null
        return try {
            val local = LocalDate.parse(date).atTime(LocalTime.parse(time))
            val offsets = resolvedZone.rules.getValidOffsets(local)
            if (offsets.size != 1) null else local.toInstant(offsets.single()).toEpochMilli()
        } catch (_: java.time.DateTimeException) { null }
    }
    private fun normalize(value: String): String = Normalizer.normalize(
        stripInvisibleChars(normalizeUnicodeSpaces(value)).trim().lowercase(Locale.ROOT),
        Normalizer.Form.NFD,
    ).replace(Regex("\\p{M}+"), "").replace(Regex("\\s+"), " ")
    private fun attendantCommand(normalized: String): String? =
        trimNonLetterOrDigitCodePoints(normalized).takeIf { it in ATTENDANT_COMMANDS }
    private fun Session.completedAppointmentId(bookingKey: String): String? = if (step != Step.COMPLETE) null else if (mode == ConversationMode.BOOK) bookingKey else targetAppointmentId
    private fun ConversationSessionEntity.toSession() = Session(Step.valueOf(step), service, professional, date, time, paused, ConversationMode.valueOf(mode), targetAppointmentId)
    private fun Session.toEntity(conversationId: String, clientId: String, now: Long, bookingKey: String) =
        ConversationSessionEntity(conversationId, clientId, step.name, service, professional, date, time, paused, now, bookingKey, mode.name, targetAppointmentId)

    companion object {
        internal const val MAX_CATALOG_NAME_DISPLAY_LENGTH = 120
        internal const val CONFIRMATION_DEDUP_PREFIX = "confirm:"
        internal const val CONFIRMATION_APPOINTMENT_MARKER = "|a:"
        internal const val ASK_NAME_DEDUP_PREFIX = "askname:"
        internal fun askNamePrefix(clientId: String, bookingKey: String): String =
            "$ASK_NAME_DEDUP_PREFIX${clientId.length}:$clientId:${bookingKey.length}:$bookingKey:"
        internal fun askNameKey(clientId: String, bookingKey: String, eventId: String): String =
            "${askNamePrefix(clientId, bookingKey)}$eventId"
        private val ATTENDANT_COMMANDS = setOf(
            "atendente",
            "falar com atendente",
            "falar com o atendente",
            "falar com a atendente",
            "falar com um atendente",
        )
        private val APPOINTMENTS_COMMANDS = setOf("agendamentos", "meus agendamentos", "consultar")
        /** Etapas cuja lista mostra o número de "Voltar". */
        private val BACK_MENU_KINDS = mapOf(Step.PROFESSIONAL to "PROFESSIONALS", Step.DATE to "DATE", Step.TIME to "TIME")
        private const val NO_AVAILABILITY_MENU = "NO_AVAILABILITY"
        private const val NO_APPOINTMENTS_MENU = "NO_APPOINTMENTS"
        private val TRACKED_MENU_KINDS = setOf(
            "MAIN", "SERVICES", "PROFESSIONALS", "DATE", "TIME", "APPOINTMENTS", "ACTION", NO_AVAILABILITY_MENU, NO_APPOINTMENTS_MENU,
        )
        private val ANY_PROFESSIONAL_CHOICE = MenuChoice("qualquer", "Qualquer disponível", "any")
        private const val UNAVAILABLE_TIME_REASON = "Esse horário não está mais disponível."
        private const val UNAVAILABLE_TIME_WARNING = "Esse horário não está mais disponível. Escolha outro:"
        private const val PAST_TIME_REASON = "Esse horário já passou."
        private const val UNAVAILABLE_DAY_REASON = "Esse dia não está mais disponível."
    }
}
