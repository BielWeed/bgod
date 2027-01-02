package com.barberflow.app.conversation

/*
 * Busca por nome de serviço e de profissional. Regra do dono (29/12/2026): procurar é flexível, decidir é exato. Só estas
 * duas telas chamam [searchCatalog]; dia, horário, resumo e cancelamento nunca comparam nomes parecidos.
 */

/** Quem combina com o texto, na ordem para mostrar. Vazio = procurou e não achou. [straight] = nome escrito igual e nada mais parecido. */
internal data class CatalogMatch(val ids: List<String>, val straight: Boolean = false)

private const val MAX_SEARCH_WORDS = 5
private const val MIN_SEARCH_LETTERS = 3

/** Saudação e pergunta: com elas o texto nunca escolhe sozinho, mesmo sem ponto de interrogação ("quanto custa a barba"). */
private val ASKING_WORDS = setOf(
    "oi", "ola", "bom dia", "boa tarde", "boa noite", "tem", "teria", "faz", "fazem", "voce", "voces", "vc", "vcs", "posso", "quer",
    "quanto", "custa", "qual", "valor", "preco", "disponivel",
)
private val SUPPORT_WORDS = ASKING_WORDS + setOf(
    "eu", "me", "quero", "queria", "gostaria", "preciso", "vou", "ser", "pode ser", "fazer", "agendar", "marcar", "um", "uma", "uns", "umas",
    "meu", "minha", "horario", "agendamento", "por favor", "favor", "pfv", "servico", "barbeiro", "barbeira", "profissional",
)
internal val SERVICE_EQUIVALENTS = listOf(setOf("corte", "cabelo", "cortar"), setOf("degrade", "fade"))
private val MOVE_COMMANDS = setOf("remarcar", "remarca", "remarque", "reagendar", "reagenda", "reagende", "adiar", "adia", "adie")
private val CANCEL_COMMANDS = setOf("cancelar", "cancela", "desmarcar", "desmarca")
private val APPOINTMENT_COMMANDS = CANCEL_COMMANDS + MOVE_COMMANDS

/** Sozinhos não dizem nada ("trocar o corte por barba", "mudar meu nome"): ver [asksToMoveBooking]. */
private val CHANGE_VERBS = setOf("mudar", "muda", "mude", "trocar", "troca", "troque", "alterar", "altera", "altere")
private val PASS_VERBS = setOf("passar", "passa", "passe")
private val MINE = setOf("meu", "minha", "meus", "minhas")
private val BOOKING_WORDS = setOf("horario", "horarios", "hora", "agendamento", "agendamentos", "marcacao", "reserva", "data", "dia")
private val WHEN_WORDS = BOOKING_WORDS + setOf(
    "hoje", "amanha", "depois", "segunda", "terca", "quarta", "quinta", "sexta", "sabado", "domingo", "manha", "tarde", "noite", "cedo", "semana", "mes",
)
private val TO = setOf("para", "pra", "pro", "pras", "pros")
private val INSTEAD_OF = setOf("por", "pelo", "pela")
private val SMALL_WORDS = setOf("o", "a", "os", "as", "ao", "um", "uma", "de", "do", "da", "outro", "outra", "proximo", "proxima", "mais", "essa", "esse", "esta", "este")
/** O que pode vir entre o verbo e a coisa: "muda pra mim por favor o meu corte". */
private val BEFORE_SUBJECT = SMALL_WORDS + MINE + TO + setOf("mim", "por", "favor", "so", "somente", "apenas", "ai", "nosso", "nossa", "aquele", "aquela")
private val SERVICE_ENDS = setOf("de", "do", "da", "com", "no", "na", "as")
private val HOUR_UNITS = setOf("h", "hr", "hrs", "hora", "horas")
private val CLAUSE_END = Regex("[;!?\\n]|[.,](?!\\d)|\\bmas\\b", RegexOption.IGNORE_CASE)
/** "Não quero mais mudar": a recusa fica a até três palavras antes do verbo, ou fecha a frase ("mudar não"). O resto é o motivo: "mudar porque não vou poder ir". */
private const val REFUSAL_REACH = 3
private val GIVING_UP_WORDS = listOf("cancel", "desmarc", "desmarq", "desist")
private val GIVING_UP_PHRASES = listOf(
    "deixa pra la", "deixa para la", "deixa quieto", "esquece", "nao vou", "nao quero", "nao posso", "nao consigo", "nao da", "nao vai dar",
    "nao poderei", "nao irei", "nao preciso",
)
private val REFUSALS = setOf("nao", "nem", "nunca", "menos", "exceto")
/** "Não vou poder ir, preciso remarcar": este "não" é o motivo, desde que ele também peça a mudança com todas as letras. */
private val CANNOT_COME = setOf("vou", "vai", "posso", "poderei", "consigo", "conseguirei", "da", "deu")
private val ASKING_FOR_IT = setOf("preciso", "precisava", "quero", "queria", "gostaria", "vou", "posso", "pode")
private val COMING = setOf("ir", "vir", "comparecer", "chegar")
/** Até onde o "ir" pode ficar: "não vai dar pra eu ir". */
private const val COMING_REACH = 4
private val ORDERS = setOf("cancela", "desmarca", "remarca", "remarque", "reagenda", "reagende", "adia", "adie")
private val DOUBTS = setOf("se", "que")
internal val REFUSAL_SIGNS = listOf("👎", "❌", "🚫", "🙅")
private const val EITHER = "ou"
private val WITH = Regex("\\s+com\\s+", RegexOption.IGNORE_CASE)
private val NOT_LETTERS = Regex("[^a-z0-9]+")

/** Todas as palavras escritas, sem acento: [recognizedQuery] tira "ou" e "nem", que mudam o sentido. */
internal fun writtenWords(text: String): List<String> =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        .lowercase(java.util.Locale.ROOT).split(NOT_LETTERS).filter { it.isNotEmpty() }

/** "Não", "não!": só isso, sem mais nada. */
internal fun isPlainNo(text: String): Boolean = writtenWords(text) == listOf("nao")

/** "Quero cancelar meu corte": vem antes da busca e só abre a lista de agendamentos; nada é cancelado aqui. */
internal fun isAppointmentCommand(text: String): Boolean {
    if (writtenWords(text).any { it in REFUSALS }) return cancelsBecauseCannotCome(text)
    val words = recognizedQuery(text, SUPPORT_WORDS).split(' ')
    return words.size <= MAX_SEARCH_WORDS && words.any { it in APPOINTMENT_COMMANDS }
}

/** "Não vou poder ir, quero cancelar": todo "não" da mensagem é o motivo, e uma das frases pede o cancelamento. */
private fun cancelsBecauseCannotCome(text: String): Boolean = onlyRefusesToCome(writtenWords(text)) && text.split(CLAUSE_END).any { clause ->
    val words = writtenWords(clause)
    val verb = words.indexOfFirst { it in CANCEL_COMMANDS }
    verb >= 0 && refusalIsTheReason(words, verb)
}

/**
 * "Quero mudar o horário do meu corte", "trocar meu corte pra sexta", "adiar": o cliente quer mexer num horário que já tem. Como
 * em [isAppointmentCommand], só abre a lista de agendamentos. [search] procura um serviço da casa; nulo ou vazio = não é serviço.
 * "Trocar meu corte por barba" e "mudar meu corte pra barba" não são isso: ele quer outro serviço.
 */
internal suspend fun asksToMoveBooking(text: String, search: suspend (String) -> CatalogMatch?): Boolean =
    text.split(CLAUSE_END).any { clauseAsksToMove(it, search) }

private suspend fun clauseAsksToMove(clause: String, search: suspend (String) -> CatalogMatch?): Boolean {
    val words = writtenWords(clause)
    val verb = words.indexOfFirst { it in MOVE_COMMANDS || it in CHANGE_VERBS || it in PASS_VERBS }
    if (verb < 0) return false
    val rest = words.drop(verb + 1)
    if (words.take(verb).takeLast(REFUSAL_REACH).any { it in REFUSALS } || rest.lastOrNull() in REFUSALS) return false
    if (words[verb] in MOVE_COMMANDS) {
        return isAppointmentCommand(clause) || rest.any { it in MINE || it in BOOKING_WORDS } || refusalIsTheReason(words, verb)
    }
    val turn = rest.indices.firstOrNull { i ->
        val next = rest.getOrNull(i + 1)
        rest[i] in TO && next != "mim" || rest[i] in INSTEAD_OF && next != "favor"
    } ?: rest.size
    val subject = rest.take(turn)
    val target = rest.drop(turn + 1)
    val toAnotherTime = rest.getOrNull(turn) in TO && saysWhen(rest.drop(turn)) && search(target.joinToString(" "))?.straight != true
    val head = subject.indexOfFirst { it !in BEFORE_SUBJECT }
    val mine = subject.any { it in MINE }
    // "Me passa o horário" pergunta; só "passar o meu ... para sexta" muda.
    if (words[verb] in PASS_VERBS && (!mine || !toAnotherTime)) return false
    if (head < 0) return toAnotherTime
    if (subject[head] in BOOKING_WORDS) return "funcionamento" !in subject
    if (!toAnotherTime && (turn < rest.size || subject.take(head).none { it in MINE })) return false
    return !search(subject.drop(head).takeWhile { it !in SERVICE_ENDS }.joinToString(" "))?.ids.isNullOrEmpty()
}

/** "Não vou poder ir" é motivo; "não vai ser preciso remarcar", "remarcar não dá" e "não sei se quero remarcar" não pedem nada. */
private fun refusalIsTheReason(words: List<String>, verb: Int): Boolean {
    val before = words.take(verb).dropLastWhile { it == "de" }
    val asks = words[verb] in ORDERS || before.isEmpty() || before.last() in ASKING_FOR_IT && before.takeLast(REFUSAL_REACH).none { it in DOUBTS }
    return asks && onlyRefusesToCome(words)
}

/** O "ir" tem de vir antes de qualquer pedido: em "não vou cancelar vou ir" o "não" é do cancelar. */
private fun onlyRefusesToCome(words: List<String>): Boolean = words.indices.all { i ->
    words[i] !in REFUSALS || words[i] == "nao" && words.getOrNull(i + 1) in CANNOT_COME &&
        words.drop(i + 2).take(COMING_REACH).takeWhile { it !in APPOINTMENT_COMMANDS }.any { it in COMING }
}

/** [words] começa em "para": o destino é um dia ou uma hora? Número sozinho não é: na tela, "muda pra 2" é a opção 2. */
private fun saysWhen(words: List<String>): Boolean {
    val at = (1 until words.size).firstOrNull { words[it] !in SMALL_WORDS } ?: return false
    val word = words[at]
    if (!word[0].isDigit()) return word in WHEN_WORDS
    val next = words.getOrNull(at + 1).orEmpty()
    return !word.all(Char::isDigit) || words[at - 1] in setOf("as", "pras") || next in HOUR_UNITS || next.firstOrNull()?.isDigit() == true
}

/** Parece que o cliente quer desistir: "cancelar", "deixa pra lá", "não vou mais poder ir", "não". Só serve para explicar, nunca decide nada. */
internal fun givesUp(text: String): Boolean {
    val words = writtenWords(text)
    if (words.any { word -> GIVING_UP_WORDS.any(word::startsWith) } || isPlainNo(text)) return true
    val spoken = words.joinToString(" ", " ", " ")
    return GIVING_UP_PHRASES.any { " $it " in spoken }
}

/** Procura [text] em [names] (id e nome); com [nicknames], o começo do nome também serve. Nulo = o texto não é uma busca (número, "sim", recusa, frase longa, só palavras de apoio). */
internal fun searchCatalog(
    text: String,
    names: List<Pair<String, String>>,
    equivalents: List<Set<String>> = emptyList(),
    nicknames: Boolean = false,
): CatalogMatch? {
    if ('\n' in text.trim() || menuOptionNumber(text) != null || isClearYes(text)) return null
    val spoken = writtenWords(text)
    if (spoken.any { it in REFUSALS } || REFUSAL_SIGNS.any { it in text }) return null
    val query = recognizedQuery(text, SUPPORT_WORDS)
    val written = setOf(recognizedQuery(text), query) - ""
    val same = names.filter { (_, name) -> recognizedQuery(name) in written }.map { it.first }
    val words = query.split(' ')
    val searchable = words.size <= MAX_SEARCH_WORDS && words.any { word -> word.count(Char::isLetter) >= MIN_SEARCH_LETTERS }
    if (same.isEmpty() && !searchable) return null
    // "Corte com barba" oferece as duas coisas: para a busca, a barba vale tanto quanto o corte.
    val entries = names.map { (id, name) -> NameEntry(id, WITH.replace(name, " + "), group = "") }
    fun find(part: String) = findByName(part, entries, SUPPORT_WORDS, equivalents = equivalents)
    val match = find(text)
    val either = EITHER in spoken
    val found = if (words.size > 1 && smallTalkReply(text) == null && WITHOUT_WORD !in words && (either || match is NameMatch.Maybe || match == NameMatch.None)) {
        // "Cabelo e barba" sem combo, "corte ou barba": mostra tudo o que serve para cada palavra.
        val each = words.map(::find).filter { it !is NameMatch.Maybe }.flatMap { it.ids() } + match.ids()
        names.map { it.first }.filter { it in each }
    } else {
        match.ids()
    }
    val ids = (same + found).distinct().ifEmpty {
        // "Rafa" é Rafael: começo do nome só serve para perguntar, nunca para escolher.
        if (!nicknames || words.size > 1) emptyList() else names.filter { (_, name) -> writtenWords(name).any { it.startsWith(query) } }.map { it.first }
    }
    // Pergunta ("Rafael?", "e o corte"), saudação ("bom dia, Rafael") e alternativa nunca escolhem: o robô confirma antes.
    val wholeName = names.any { (id, name) -> id in same && recognizedQuery(name) == recognizedQuery(text) }
    val asking = '?' in text || spoken.first() == "e" || (!wholeName && query != recognizedQuery(text, SUPPORT_WORDS - ASKING_WORDS))
    val stated = !either && !asking
    return CatalogMatch(ids, straight = stated && same.size == 1 && ids.size == 1)
}

private const val WITHOUT_WORD = "sem"

private fun NameMatch.ids(): List<String> = when (this) {
    is NameMatch.Clear -> listOf(id)
    is NameMatch.Several -> ids
    is NameMatch.Maybe -> ids
    is NameMatch.Type -> ids
    is NameMatch.Related -> ids
    NameMatch.None -> emptyList()
}
