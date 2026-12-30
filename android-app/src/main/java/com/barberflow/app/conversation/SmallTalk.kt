package com.barberflow.app.conversation

/*
 * "Opa", "e aí", "bom dia", "valeu", "tá aí?": o cliente só puxou conversa. O robô cumprimenta e repete a pergunta do passo, em vez
 * de dizer que não achou. Lista fechada, nunca semelhança, e nunca decide nada. Kotlin puro, para os outros apps copiarem igual.
 */

private const val DAY_GREETING = "bom dia|boa tarde|boa noite"
private const val HOW_ARE_YOU =
    "(?:tudo|td) (?:bem|bom|certo|joia|tranquilo|beleza|blz)|como (?:vai|esta|ta|voce esta|voce ta|vc esta|vc ta)(?: voce| vc)?|e (?:voce|vc)"
private const val WITH_YOU = "(?: com (?:voce|vc|voces|vcs))?"
private const val ANYONE_THERE = "(?:(?:voce|vc|voces|vcs) )?(?:ta|tao|esta|estao) ai|(?:tem )?alguem ai"
private const val THANKS = "(?:muito )?(?:obrigad[oa]|brigad[oa]|brigadao|obrigadao|obg|agradecido|agradecida)|valeu(?: mesmo)?|vlw"
private const val BYE = "tchau|falou|flw|ate (?:mais|logo)"
private const val HELLO = "oi|oie|ola|hey|opa|alo|eai|eae|iae|iai|e (?:ai|ae)|fala ai|fala|salve|beleza|blz"
// Sem letra dobrada ("pesoal"): o texto do cliente perde as letras repetidas antes de comparar.
private const val PEOPLE = "mano|irmao|amigo|amiga|chefe|parceiro|meu|cara|galera|pesoal|gente|querido|querida"
private val ONLY_SMALL_TALK =
    Regex("(?:(?:$DAY_GREETING|(?:$HOW_ARE_YOU)$WITH_YOU|$ANYONE_THERE|$THANKS|$BYE|$HELLO)(?: (?:$PEOPLE))*(?: |$))+")
/** Cumprimento é curto. O limite também impede que um texto longo e repetido prenda o robô na comparação. */
private const val MAX_SMALL_TALK_WORDS = 12
private val STRETCHED = Regex("(.)\\1+")

private fun spoken(text: String): String = STRETCHED.replace(writtenWords(text).joinToString(" "), "$1")

/** A mensagem INTEIRA é só cumprimento ou agradecimento? Então o que o robô diz antes de repetir a pergunta. Nulo = não é. */
internal fun smallTalkReply(text: String): String? {
    if (isClearYes(text) || REFUSAL_SIGNS.any { it in text }) return null
    val words = spoken(text)
    if (words.count { it == ' ' } >= MAX_SMALL_TALK_WORDS) return null
    if (!ONLY_SMALL_TALK.matches(words)) return null
    fun says(phrases: String): Boolean = Regex("\\b(?:$phrases)\\b").containsMatchIn(words)
    val hello = Regex("\\b(?:$DAY_GREETING)\\b").find(words)?.let { it.value.replaceFirstChar(Char::uppercaseChar) + "!" }
    return when {
        says(ANYONE_THERE) -> "${hello ?: "Olá!"} Estou por aqui."
        says(HOW_ARE_YOU) -> "${hello ?: "Olá!"} Tudo bem por aqui."
        hello != null -> hello
        says(THANKS) -> "Por nada!"
        says(BYE) -> "Até mais!"
        else -> "Olá!"
    }
}
