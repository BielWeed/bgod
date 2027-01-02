package ligacao

import com.barberflow.app.contatos.contactNameKey
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.marcadoEventKey
import com.barberflow.app.contatos.pareceRotuloDeTelefone
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.contatos.soltaEventKey
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.pauseExpired
import com.barberflow.app.messaging.safeTake
import com.barberflow.app.messaging.truncateDisplayLabel

/** Quantos dígitos do fim bastam para tratar dois rótulos com cara de telefone como o mesmo número. */
private const val DIGITOS_DO_FIM = 8

private fun chaveDoNome(nome: String) = contactNameKey(truncateDisplayLabel(safeTake(nome, 160))).removePrefix("~").trim()

internal fun finalDoTelefone(nome: String): String? =
    if (!pareceRotuloDeTelefone(nome)) null else nome.filter(Char::isDigit).takeIf { it.length >= DIGITOS_DO_FIM }?.takeLast(DIGITOS_DO_FIM)

/** Na dúvida é a mesma pessoa: aqui errar para o lado de calar custa uma resposta à mão, o contrário fura um bloqueio. */
internal fun podeSerAMesmaPessoa(rotulo: String, nome: String): Boolean {
    if (chaveDoNome(rotulo) == chaveDoNome(nome)) return true
    val telefone = finalDoTelefone(rotulo) ?: return false
    return telefone == finalDoTelefone(nome)
}

/**
 * O celular identifica a conversa pelo contato do WhatsApp; aqui só há o nome do aviso ([identidadeDoAviso]). Depois de
 * restaurar uma cópia do celular, o bloqueio (ou a conversa que o dono assumiu) fica num identificador que aqui nunca
 * aparece, e o robô responderia quem estava bloqueado. Verdadeiro: não responder.
 */
internal suspend fun seguradaPorOutroIdentificador(db: AppDatabase, nome: String, agora: Long = System.currentTimeMillis()): Boolean {
    val daqui = identidadeDoAviso(nome)
    // Aviso sem nome não diz quem é: havendo alguém segurado, não dá para garantir que não é essa pessoa.
    val semNome = chaveDoNome(nome).isEmpty()
    return db.clientesDao().allMessagingBindings().any {
        // A conversa daqui e o "bloquear antes de escrever" o motor já resolve sozinho.
        it.conversationId != daqui && !isContactPreBlock(it) &&
            (it.blocked || (it.paused && !pauseExpired(it, agora, db.dao().conversation(it.conversationId)))) &&
            (semNome || podeSerAMesmaPessoa(it.displayLabel, nome))
    }
}

/** O "bloquear antes de escrever" que este programa põe nas cópias, e onde fica a hora do bloqueio que voltou numa delas. */
internal fun marcadorPorNome(rotulo: String) = preBlockId("pc-nome:" + contactNameKey(rotulo))

/** Quando o bloqueio foi feito, pela mesma conta da cópia. Zero, sem hora guardada: conta como antigo. */
private suspend fun bloqueadaEm(db: AppDatabase, conversa: MessagingBindingEntity): Long {
    val propria = db.dao().inboundEventAt(marcadoEventKey(conversa.conversationId)) ?: 0L
    if (!nasceuNoComputador(conversa)) return propria
    return maxOf(propria, db.dao().inboundEventAt(marcadoEventKey(marcadorPorNome(conversa.displayLabel))) ?: 0L)
}

/**
 * Duas conversas deste nome, o dono desbloqueou uma e a outra segue bloqueada: o robô continua calado e, sem aviso, parece
 * defeito. Só conta o bloqueio anterior ao desbloqueio: o mais novo foi feito de propósito, e não se pede para desfazer.
 * Devolve a marca do desbloqueio mais novo (um aviso por desbloqueio), ou nulo.
 */
internal suspend fun desbloqueioPelaMetade(db: AppDatabase, nome: String): String? {
    val daqui = identidadeDoAviso(nome)
    val (bloqueadas, livres) = db.clientesDao().allMessagingBindings()
        .filter { !isContactPreBlock(it) && (it.conversationId == daqui || podeSerAMesmaPessoa(it.displayLabel, nome)) }
        .partition { it.blocked }
    val solta = livres.mapNotNull { db.dao().inboundEventAt(soltaEventKey(it.conversationId)) }.maxOrNull() ?: return null
    if (bloqueadas.none { bloqueadaEm(db, it) < solta }) return null
    return "$daqui $solta"
}
