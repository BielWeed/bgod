package com.barberflow.app.contatos

import com.barberflow.app.data.MessagingBindingEntity
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

private val CONTATOS_LOCALE: Locale = Locale.forLanguageTag("pt-BR")

/** Separador invisível (U+2063) entre os campos que `clients.source` guarda quando o cliente veio dos contatos. */
private const val SEPARADOR_ORIGEM = '\u2063'
private const val ORIGEM_ROBO = "whatsapp"
private const val ORIGEM_CONTATOS = "contatos"
private const val NOME_MAX = 120

/** Marcas que o WhatsApp e o Android põem em volta de um nome e que ninguém enxerga (direção do texto, BOM). */
private fun marcaInvisivel(c: Char): Boolean =
    c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c == '\uFEFF'

/**
 * O nome como o WhatsApp o mostra, sem as marcas invisíveis, com qualquer espaço (inclusive o sem quebra) virando um só
 * e sem espaço nas pontas. Mantém maiúsculas e acentos, para poder ser mostrado ao dono.
 */
internal fun contactDisplayName(raw: String): String {
    val out = StringBuilder(raw.length)
    var espacoPendente = false
    for (c in raw) {
        when {
            marcaInvisivel(c) -> Unit
            c.isWhitespace() -> espacoPendente = out.isNotEmpty()
            else -> {
                if (espacoPendente) out.append(' ')
                espacoPendente = false
                out.append(c)
            }
        }
    }
    return Normalizer.normalize(out, Normalizer.Form.NFC)
}

/**
 * Chave para comparar o nome de um contato com o nome que o WhatsApp mostra: [contactDisplayName] em minúsculas pt-BR.
 * NÃO tira acento: "André" e "Andre" são pessoas diferentes.
 */
internal fun contactNameKey(raw: String): String =
    Normalizer.normalize(contactDisplayName(raw).lowercase(CONTATOS_LOCALE), Normalizer.Form.NFC)

/**
 * Se este nome serve para reconhecer alguém. Nunca serve: vazio, "Conversa" (o rótulo que o app inventa), um nome que
 * começa com "~" (o WhatsApp mostra assim quem NÃO está nos contatos) e um rótulo com cara de número de telefone.
 */
internal fun isMatchableLabel(raw: String): Boolean {
    val shown = contactDisplayName(raw)
    if (shown.isEmpty() || shown.startsWith("~")) return false
    if (shown.lowercase(CONTATOS_LOCALE) == "conversa") return false
    val pareceTelefone = shown.any { it.isDigit() } && shown.all { it.isDigit() || it in "+-(). " }
    return !pareceTelefone
}

/** De onde veio o cliente. Vive em `clients.source` (texto livre que já existe) e volta inteiro na cópia de segurança. */
internal sealed interface OrigemCliente {
    /** Cadastrado pelo dono (`source` nulo). */
    object Manual : OrigemCliente

    /** Cadastrado pelo robô (`source = "whatsapp"`): o limite de 2 horários vale só para ele. */
    object Robo : OrigemCliente

    /** Trazido dos contatos do celular, com o nome no WhatsApp e o apelido (o nome antigo) quando houver. */
    data class Contatos(val nomeNoWhatsApp: String? = null, val apelido: String? = null) : OrigemCliente
}

private fun campoOrigem(valor: String?): String? =
    valor?.filterNot { it == SEPARADOR_ORIGEM }?.trim()?.take(NOME_MAX)?.takeIf { it.isNotEmpty() }

/** O texto que vai em `clients.source`: `null`, "whatsapp", "contatos", "contatos⁣nome" ou "contatos⁣nome⁣apelido". */
internal fun encodeOrigem(origem: OrigemCliente): String? = when (origem) {
    OrigemCliente.Manual -> null
    OrigemCliente.Robo -> ORIGEM_ROBO
    is OrigemCliente.Contatos -> {
        val nome = campoOrigem(origem.nomeNoWhatsApp)
        val apelido = campoOrigem(origem.apelido)
        when {
            apelido != null -> "$ORIGEM_CONTATOS$SEPARADOR_ORIGEM${nome.orEmpty()}$SEPARADOR_ORIGEM$apelido"
            nome != null -> "$ORIGEM_CONTATOS$SEPARADOR_ORIGEM$nome"
            else -> ORIGEM_CONTATOS
        }
    }
}

/** Inverso de [encodeOrigem]. Texto que não é nosso cai em [OrigemCliente.Manual]: nunca vira "robô" por engano. */
internal fun decodeOrigem(source: String?): OrigemCliente = when {
    source == null -> OrigemCliente.Manual
    source == ORIGEM_ROBO -> OrigemCliente.Robo
    source == ORIGEM_CONTATOS -> OrigemCliente.Contatos()
    source.startsWith("$ORIGEM_CONTATOS$SEPARADOR_ORIGEM") -> {
        val partes = source.split(SEPARADOR_ORIGEM, limit = 3)
        OrigemCliente.Contatos(
            nomeNoWhatsApp = partes.getOrNull(1)?.takeIf { it.isNotBlank() },
            apelido = partes.getOrNull(2)?.takeIf { it.isNotBlank() },
        )
    }
    else -> OrigemCliente.Manual
}

/**
 * Identidade do marcador de "bloquear antes de escrever": `wa:` + SHA-256 de "bf-contato:" + semente (64 hex minúsculos,
 * o formato que o robô e a cópia de segurança aceitam). A semente é a chave do contato no celular, ou "cliente:" + id.
 * Esta conta nunca pode mudar: os marcadores já gravados deixariam de ser achados.
 */
internal fun preBlockId(semente: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("bf-contato:$semente".toByteArray(Charsets.UTF_8))
    return "wa:" + digest.joinToString("") { "%02x".format(it) }
}

/** Marcador de bloqueio: linha bloqueada com `lastSeenAt = 0`. Conversa de verdade sempre tem `lastSeenAt` maior que zero. */
internal fun isContactPreBlock(binding: MessagingBindingEntity): Boolean = binding.blocked && binding.lastSeenAt == 0L
