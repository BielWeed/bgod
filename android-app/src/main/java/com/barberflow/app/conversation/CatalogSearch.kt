package com.barberflow.app.conversation

/*
 * Busca por nome de serviço e de profissional. Regra do dono (29/12/2026): procurar é flexível, decidir é exato. Só estas
 * duas telas chamam [searchCatalog]; dia, horário, resumo e cancelamento nunca comparam nomes parecidos.
 */

/** Quem combina com o texto, na ordem para mostrar. Vazio = procurou e não achou. [straight] = nome escrito igual e nada mais parecido. */
internal data class CatalogMatch(val ids: List<String>, val straight: Boolean = false)

private const val MAX_SEARCH_WORDS = 5
private const val MIN_SEARCH_LETTERS = 3

private val SUPPORT_WORDS = setOf(
    "oi", "ola", "bom dia", "boa tarde", "boa noite", "eu", "quero", "queria", "gostaria", "preciso", "vou", "quer", "ser", "pode ser",
    "fazer", "agendar", "marcar", "um", "uma", "uns", "umas", "meu", "minha", "horario", "agendamento", "por favor", "favor", "pfv",
    "servico", "barbeiro", "barbeira", "profissional",
)
internal val SERVICE_EQUIVALENTS = listOf(setOf("corte", "cabelo", "cortar"), setOf("degrade", "fade"))
private val APPOINTMENT_COMMANDS = setOf("cancelar", "desmarcar", "remarcar", "reagendar")
private val WITH = Regex("\\s+com\\s+", RegexOption.IGNORE_CASE)

/** "Quero cancelar meu horário": vem antes da busca e só abre a lista de agendamentos; nada é cancelado aqui. */
internal fun isAppointmentCommand(text: String): Boolean = recognizedQuery(text, SUPPORT_WORDS) in APPOINTMENT_COMMANDS

/** Procura [text] em [names] (id e nome). Nulo = o texto não é uma busca (número, "sim", frase longa, só palavras de apoio). */
internal fun searchCatalog(
    text: String,
    names: List<Pair<String, String>>,
    equivalents: List<Set<String>> = emptyList(),
): CatalogMatch? {
    if ('\n' in text.trim() || menuOptionNumber(text) != null || isClearYes(text)) return null
    val written = setOf(recognizedQuery(text), recognizedQuery(text, SUPPORT_WORDS)) - ""
    val same = names.filter { (_, name) -> recognizedQuery(name) in written }.map { it.first }
    val words = recognizedQuery(text, SUPPORT_WORDS).split(' ')
    val searchable = words.size <= MAX_SEARCH_WORDS && words.any { word -> word.count(Char::isLetter) >= MIN_SEARCH_LETTERS }
    if (same.isEmpty() && !searchable) return null
    // "Corte com barba" oferece as duas coisas: para a busca, a barba vale tanto quanto o corte.
    val entries = names.map { (id, name) -> NameEntry(id, WITH.replace(name, " + "), group = "") }
    val found = when (val match = findByName(text, entries, SUPPORT_WORDS, equivalents = equivalents)) {
        is NameMatch.Clear -> listOf(match.id)
        is NameMatch.Several -> match.ids
        is NameMatch.Maybe -> match.ids
        is NameMatch.Type -> match.ids
        is NameMatch.Related -> match.ids
        NameMatch.None -> emptyList()
    }
    val ids = (same + found).distinct()
    return CatalogMatch(ids, straight = same.size == 1 && ids.size == 1)
}
