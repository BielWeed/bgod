// Quem escreve no computador é identificado só pelo nome do aviso. Quando o robô cria um cadastro para um nome que já é de
// UM cliente, o dono é avisado para conferir. Nada é ligado aqui: nome não prova quem é a pessoa.
package ligacao

import android.content.Context
import android.content.SharedPreferences
import com.barberflow.app.clientesconversas.ehProvisorioDoRobo
import com.barberflow.app.contatos.OrigemCliente
import com.barberflow.app.contatos.contactNameKey
import com.barberflow.app.contatos.decodeOrigem
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.isMatchableLabel
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

private val ACENTOS = Regex("\\p{Mn}+")

/**
 * Nome E sobrenome, sem diferença de maiúscula, acento e espaço. Nulo quando o nome não serve para comparar pessoas: uma
 * palavra só, telefone, "~nome" (não está nos contatos) ou identificador técnico.
 */
private fun chaveDoNomeCompleto(nome: String): String? {
    if (!isMatchableLabel(nome)) return null
    val chave = Normalizer.normalize(contactNameKey(nome), Normalizer.Form.NFD).replace(ACENTOS, "")
    if (chave.startsWith("wa:")) return null
    return chave.takeIf { it.split(' ').count { parte -> parte.any(Char::isLetter) } >= 2 }
}

/** O nome do cadastro e, para quem veio dos contatos, o nome no WhatsApp e o apelido. */
private fun nomesDe(cliente: ClientEntity): List<String> {
    val dosContatos = decodeOrigem(cliente.source) as? OrigemCliente.Contatos
    return listOfNotNull(cliente.name, dosContatos?.nomeNoWhatsApp, dosContatos?.apelido)
}

/** A mesma conta da cópia de segurança: o identificador desta conversa saiu do nome, então ela nasceu no computador. */
internal fun nasceuNoComputador(conversa: MessagingBindingEntity) =
    conversa.conversationId == identidadeDoAviso(conversa.displayLabel)

/**
 * As conversas nascidas neste computador cujo cadastro o robô criou havendo UM outro cliente com o mesmo nome e sobrenome.
 * Na dúvida (dois com o nome, cliente que já tem conversa daqui), nada. Sai da lista sozinha quando o dono passa a
 * conversa para um cliente, separa, bloqueia ou completa o cadastro com o telefone.
 */
internal fun contatosComNomeDeCliente(clientes: List<ClientEntity>, conversas: List<MessagingBindingEntity>): List<String> {
    val porId = clientes.associateBy { it.id }
    val conversasDoCliente = conversas.filter { !isContactPreBlock(it) }.groupBy { it.clientId }
    val donosDoNome = HashMap<String, MutableSet<ClientEntity>>()
    for (cliente in clientes) {
        for (chave in nomesDe(cliente).mapNotNull(::chaveDoNomeCompleto)) donosDoNome.getOrPut(chave) { HashSet() }.add(cliente)
    }
    return conversas.filter { conversa ->
        if (conversa.blocked || !nasceuNoComputador(conversa)) return@filter false
        val novo = conversa.clientId?.let(porId::get) ?: return@filter false
        if (decodeOrigem(novo.source) != OrigemCliente.Robo || novo.phone.isNotBlank()) return@filter false
        // O cadastro que o robô do celular criou veio com a conversa de lá: não é um contato novo.
        if (conversasDoCliente[novo.id].orEmpty().any { !nasceuNoComputador(it) }) return@filter false
        val chave = chaveDoNomeCompleto(conversa.displayLabel) ?: return@filter false
        val outro = donosDoNome[chave]?.filter { it.id != novo.id }?.singleOrNull() ?: return@filter false
        val dele = conversasDoCliente[outro.id].orEmpty()
        // Provisório com conversa não aparece na lista de "É um cliente que já tenho": não há o que o dono resolver.
        dele.none(::nasceuNoComputador) && !(outro.ehProvisorioDoRobo() && dele.isNotEmpty())
    }.map { it.conversationId }.sorted()
}

private const val ARQUIVO_DO_MESMO_NOME = "mesmo_nome"
private const val CONFERIDAS = "conferidas"

/**
 * O aviso de mesmo nome para a janela. Nada vai para o banco: a lista sai do que está gravado, e o "Já conferi" fica num
 * arquivo próprio da pasta de dados.
 */
internal class AvisoDeMesmoNome(db: AppDatabase, context: Context) {
    // Arquivo que não abre não pode impedir a janela: o aviso só volta a aparecer.
    private val ajustes: SharedPreferences? =
        runCatching { context.getSharedPreferences(ARQUIVO_DO_MESMO_NOME, Context.MODE_PRIVATE) }.getOrNull()
    private val conferidas = MutableStateFlow(
        runCatching { ajustes?.getString(CONFERIDAS, "") }.getOrNull().orEmpty().split('\n').filter { it.isNotEmpty() }.toSet(),
    )

    /** As conversas que ainda pedem conferência, uma vez cada. */
    val pendentes: Flow<List<String>> =
        combine(db.dao().clients(), db.dao().messagingBindings(), conferidas) { clientes, conversas, vistas ->
            contatosComNomeDeCliente(clientes, conversas).filterNot { it in vistas }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** "Já conferi": destas conversas não se avisa mais. Falso: não deu para gravar, e o aviso fica. */
    @Synchronized
    fun dispensar(conversas: Collection<String>): Boolean {
        val arquivo = ajustes ?: return false
        val todas = conferidas.value + conversas
        val gravou = runCatching { arquivo.edit().putString(CONFERIDAS, todas.joinToString("\n")).commit() }.getOrDefault(false)
        if (gravou) conferidas.value = todas
        return gravou
    }
}
