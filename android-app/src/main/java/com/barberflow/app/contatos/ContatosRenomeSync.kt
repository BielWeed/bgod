package com.barberflow.app.contatos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.barberflow.app.barbearia.phoneComparisonKey
import com.barberflow.app.barbearia.phonesMatchForComparison
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Como terminou uma sincronização de nomes. Nenhum caso é erro para a tela: ela só segue em frente. */
internal sealed interface ResultadoRenomeSync {
    /** A permissão de contatos não existe (ou foi tirada): nada foi lido e nada mudou. */
    object SemPermissao : ResultadoRenomeSync

    /** Os contatos não responderam, ou o banco recusou uma gravação (e então NADA foi gravado). */
    object Falhou : ResultadoRenomeSync

    /** [clientesAtualizados]: clientes que aprenderam o nome novo. [marcadoresAtualizados]: bloqueios "antes de escrever" que acompanharam o nome. */
    data class Concluido(val clientesAtualizados: Int, val marcadoresAtualizados: Int) : ResultadoRenomeSync
}

/** Só um telefone com DDD (10 dígitos ou mais na chave de comparação) identifica a pessoa sem risco de pegar a de outra cidade. */
private const val DIGITOS_COM_DDD = 10

private const val SUFIXO = 8

/** O que os contatos lidos sabem dizer, indexado para não comparar cada cliente com os 5000 contatos. */
private class IndiceContatos(contatos: List<ContatoCelular>) {
    private val contagemPorNome: Map<String, Int> = contatos.groupingBy { contactNameKey(it.nome) }.eachCount()

    private val porSufixo: Map<String, List<ContatoCelular>> = HashMap<String, MutableList<ContatoCelular>>().also { mapa ->
        for (contato in contatos) for (numero in contato.numeros) for (forma in numero.formasParaComparar()) {
            val chave = phoneComparisonKey(forma)
            if (chave.length < DIGITOS_COM_DDD) continue
            val lista = mapa.getOrPut(chave.takeLast(SUFIXO)) { ArrayList() }
            if (lista.lastOrNull() !== contato) lista += contato
        }
    }

    /** A identidade do marcador de bloqueio (hash da chave do contato) -> o contato. Só é montada se houver marcador. */
    private val porIdDoMarcador: Map<String, ContatoCelular> by lazy { contatos.associateBy { preBlockId(it.chave) } }

    fun contatoDoMarcador(id: String): ContatoCelular? = porIdDoMarcador[id]

    /** Algum contato tem este nome (a chave de [contactNameKey])? */
    fun temNome(chaveDoNome: String): Boolean = chaveDoNome in contagemPorNome

    /** Mais de um contato com este nome? Então ele não identifica ninguém sozinho. */
    fun nomeRepetido(chaveDoNome: String): Boolean = (contagemPorNome[chaveDoNome] ?: 0) > 1

    /** Os contatos que têm este telefone (com DDD dos dois lados; a comparação é a do app, [phonesMatchForComparison]). */
    fun comTelefone(telefone: String): List<ContatoCelular> {
        val chave = phoneComparisonKey(telefone)
        if (chave.length < DIGITOS_COM_DDD) return emptyList()
        return porSufixo[chave.takeLast(SUFIXO)].orEmpty().filter { contato ->
            contato.numeros.any { numero ->
                numero.formasParaComparar().any { forma ->
                    phoneComparisonKey(forma).length >= DIGITOS_COM_DDD && phonesMatchForComparison(telefone, forma)
                }
            }
        }
    }
}

/**
 * Aprende o nome novo de quem foi renomeado nos contatos do celular. SÓ LEITURA nos contatos (e nunca pede permissão);
 * escreve só em `clients.source` e nos marcadores de "bloquear antes de escrever". Nunca muda o nome, o telefone, a conversa
 * ou a sessão de ninguém, e não anota nada em registro (nome e telefone são do cliente).
 *
 * - Cliente trazido dos contatos COM nome pendente: acha o contato pelo telefone; o nome mudou, o nome novo vira o pendente
 *   e o antigo vira apelido. Quem já escreveu (nome pendente já limpo, ou conversa de verdade) nunca é tocado.
 * - Marcador de bloqueio: acha o contato pela chave (a identidade do marcador) ou, se a chave mudou, pelo telefone do
 *   cliente a que ele está ligado; troca o rótulo (e a identidade, se a chave que a gerou mudou). Continua bloqueado.
 *
 * Dúvida nunca renomeia: telefone sem DDD, dois contatos com o mesmo telefone, o nome antigo ainda nos contatos (outra
 * pessoa com o mesmo telefone), lista cortada em 5000 (o contato antigo pode estar no pedaço não lido), nome novo que não
 * serve para reconhecer ninguém, ou que outro contato também tem (para o cliente; o marcador acompanha mesmo assim: o lado
 * seguro de um bloqueio é bloquear, regra (d) do plano).
 *
 * Tudo numa transação: lê de novo o banco lá dentro (o robô pode ter gravado desde a leitura dos contatos), e se uma gravação
 * falhar nada fica pela metade. Repetir é seguro: depois da primeira vez o nome pendente já é o novo e nada mais muda.
 */
internal class ContatosRenomeSync(
    private val db: AppDatabase,
    private val fonte: ContatosFonte,
    private val temPermissao: () -> Boolean = { true },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val dao get() = db.dao()
    private val clientes get() = db.clientesDao()

    suspend fun sincronizar(): ResultadoRenomeSync = withContext(io) {
        if (!temPermissao()) return@withContext ResultadoRenomeSync.SemPermissao
        try {
            // Nada a aprender (nenhum cliente com nome pendente, nenhum bloqueio antes de escrever): nem lê os contatos.
            if (!haOQueAprender()) return@withContext ResultadoRenomeSync.Concluido(0, 0)
            val lidos = when (val leitura = fonte.ler()) {
                is LeituraContatos.Lidos -> leitura
                LeituraContatos.SemPermissao -> return@withContext ResultadoRenomeSync.SemPermissao
                LeituraContatos.Falhou -> return@withContext ResultadoRenomeSync.Falhou
            }
            val indice = IndiceContatos(lidos.contatos)
            db.withTransaction {
                val atualizados = if (lidos.truncado) 0 else aprenderClientes(indice)
                ResultadoRenomeSync.Concluido(atualizados, aprenderMarcadores(indice, lidos.truncado))
            }
        } catch (cancelado: CancellationException) {
            throw cancelado
        } catch (_: RuntimeException) {
            ResultadoRenomeSync.Falhou
        }
    }

    /** Só vale ler os contatos se há um cliente com nome pendente (e telefone para achá-lo) ou um bloqueio antes de escrever. */
    private suspend fun haOQueAprender(): Boolean =
        clientes.contactPreBlocks().isNotEmpty() ||
            clientes.clientsFromContacts().any { cliente ->
                cliente.phone.isNotBlank() && (decodeOrigem(cliente.source) as? OrigemCliente.Contatos)?.nomeNoWhatsApp != null
            }

    /** O contato que mudou de nome: o único com o telefone, e só se o nome antigo não existe mais nos contatos. */
    private fun contatoRenomeado(indice: IndiceContatos, telefone: String, nomeAntigo: String): ContatoCelular? {
        val contato = indice.comTelefone(telefone).singleOrNull() ?: return null
        if (!isMatchableLabel(contato.nome)) return null
        if (indice.temNome(contactNameKey(nomeAntigo))) return null
        return contato
    }

    private suspend fun aprenderClientes(indice: IndiceContatos): Int {
        var atualizados = 0
        for (cliente in clientes.clientsFromContacts()) {
            val origem = decodeOrigem(cliente.source) as? OrigemCliente.Contatos ?: continue
            val nomeAntigo = origem.nomeNoWhatsApp ?: continue
            if (cliente.phone.isBlank()) continue
            // Quem já tem conversa de verdade já foi reconhecido (o robô limpa o nome pendente nessa hora): não se mexe.
            if (clientes.bindingsOfClientAll(cliente.id).any { !isContactPreBlock(it) }) continue
            val contato = contatoRenomeado(indice, cliente.phone, nomeAntigo) ?: continue
            val chaveNova = contactNameKey(contato.nome)
            if (indice.nomeRepetido(chaveNova)) continue
            val novaOrigem = OrigemCliente.Contatos(nomeNoWhatsApp = contactDisplayName(contato.nome), apelido = nomeAntigo)
            if (clientes.updateClientSource(cliente.id, encodeOrigem(novaOrigem)) == 1) atualizados++
        }
        return atualizados
    }

    private suspend fun aprenderMarcadores(indice: IndiceContatos, listaCortada: Boolean): Int {
        var atualizados = 0
        for (marcador in clientes.contactPreBlocks()) {
            val chaveDoRotulo = contactNameKey(marcador.displayLabel)
            val porChave = indice.contatoDoMarcador(marcador.conversationId)
            val contato: ContatoCelular
            var novoId = marcador.conversationId
            if (porChave != null) {
                // A identidade do marcador é o hash da chave deste contato: é ele, com o nome que tiver agora.
                contato = porChave
                if (!isMatchableLabel(contato.nome) || contactNameKey(contato.nome) == chaveDoRotulo) continue
            } else {
                if (listaCortada) continue
                val clientId = marcador.clientId ?: continue
                val cliente = dao.client(clientId) ?: continue
                if (cliente.phone.isBlank()) continue
                contato = indice.comTelefone(cliente.phone).singleOrNull() ?: continue
                if (!isMatchableLabel(contato.nome)) continue
                val mesmoNome = contactNameKey(contato.nome) == chaveDoRotulo
                // Outra pessoa com o mesmo telefone (a Mãe continua nos contatos e o Pai tem o fixo de casa) não é renomeio.
                if (!mesmoNome && indice.temNome(chaveDoRotulo)) continue
                if (!rotuloCombinaComOCliente(cliente, chaveDoRotulo)) continue
                val semente = preBlockId(contato.chave)
                val identidadeAtual = marcador.conversationId == semente || marcador.conversationId == preBlockId("cliente:$clientId")
                if (!identidadeAtual) novoId = semente
                if (mesmoNome && novoId == marcador.conversationId) continue
            }
            val rotulo = if (contactNameKey(contato.nome) == chaveDoRotulo) marcador.displayLabel else contactDisplayName(contato.nome).take(120)
            if (gravarMarcador(marcador, novoId, rotulo)) atualizados++
        }
        return atualizados
    }

    /**
     * O cliente trazido dos contatos guarda o nome que o robô conhece (e o apelido): o rótulo do marcador tem de ser um deles.
     * Cliente sem nome guardado (cadastrado à mão, ou que já escreveu) não tem com que comparar: vale o telefone.
     */
    private fun rotuloCombinaComOCliente(cliente: ClientEntity, chaveDoRotulo: String): Boolean {
        val origem = decodeOrigem(cliente.source) as? OrigemCliente.Contatos ?: return true
        val conhecidos = listOfNotNull(origem.nomeNoWhatsApp, origem.apelido).map { contactNameKey(it) }
        return conhecidos.isEmpty() || chaveDoRotulo in conhecidos
    }

    /** Grava o rótulo novo, e a identidade nova se mudou (apaga a linha velha na mesma transação). Falso: nada mudou. */
    private suspend fun gravarMarcador(marcador: MessagingBindingEntity, novoId: String, rotulo: String): Boolean {
        if (novoId == marcador.conversationId) {
            dao.saveMessagingBinding(marcador.copy(displayLabel = rotulo))
            return true
        }
        val existente = dao.messagingBinding(novoId)
        when {
            existente == null -> {
                clientes.deleteMessagingBinding(marcador.conversationId)
                dao.saveMessagingBinding(marcador.copy(conversationId = novoId, displayLabel = rotulo))
            }
            // Já há um marcador com a identidade nova (a mesma pessoa bloqueada duas vezes): fica um só, ainda bloqueado.
            isContactPreBlock(existente) -> {
                clientes.deleteMessagingBinding(marcador.conversationId)
                dao.saveMessagingBinding(existente.copy(displayLabel = rotulo, clientId = existente.clientId ?: marcador.clientId))
            }
            // A identidade nova é de uma conversa de verdade: nunca se mexe nela. O marcador só acompanha o nome.
            else -> dao.saveMessagingBinding(marcador.copy(displayLabel = rotulo))
        }
        return true
    }
}

/** A permissão de contatos que o dono já deu em outra tela. Nunca a pede. */
internal fun temPermissaoDeContatos(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

/**
 * A entrada para a tela Clientes: um `LaunchedEffect(Unit) { sincronizarNomesDosContatos(context, db) }` basta (roda uma vez
 * a cada volta à tela, e sair da tela cancela a corrida sem deixar nada pela metade).
 *
 * Só roda se a permissão de contatos JÁ existe (senão não lê nada, não pede nada e devolve [ResultadoRenomeSync.SemPermissao]).
 * Tudo em [io]: a leitura dos contatos e as gravações. Nunca lança erro por falha de leitura ou de banco (devolve
 * [ResultadoRenomeSync.Falhou]); só a ordem de cancelar passa. O resultado é para quem quiser atualizar a tela, e pode ser ignorado.
 */
internal suspend fun sincronizarNomesDosContatos(
    context: Context,
    db: AppDatabase,
    io: CoroutineDispatcher = Dispatchers.IO,
): ResultadoRenomeSync {
    val app = context.applicationContext
    return ContatosRenomeSync(db, AndroidContatosFonte(app.contentResolver, io), { temPermissaoDeContatos(app) }, io).sincronizar()
}
