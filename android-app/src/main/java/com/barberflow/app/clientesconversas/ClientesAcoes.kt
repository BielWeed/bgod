package com.barberflow.app.clientesconversas

import androidx.room.withTransaction
import com.barberflow.app.contatos.contactDisplayName
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.contatos.isMatchableLabel
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.nextGeneration

/**
 * O que o dono tinha antes de bloquear, guardado SÓ em memória para "Desfazer" (a faixa de 03d some em segundos).
 * Nunca vai para o disco: quem fecha o app perde o desfazer, e isso é o certo.
 */
internal class FotoBloqueio(val binding: MessagingBindingEntity, val session: ConversationSessionEntity?)

/** Por que um cliente pode ou não ser removido (D4: qualquer linha de horário, de qualquer estado, impede). */
internal sealed interface PodeRemover {
    object Pode : PodeRemover

    /** Tem horário no passado ou cancelado. A linha continua no banco, então não dá para remover. */
    object TemHistorico : PodeRemover

    /** Tem horário confirmado daqui para a frente: [startsAtEpochMs] é o primeiro. */
    data class TemFuturo(val startsAtEpochMs: Long) : PodeRemover

    /** Já foi removido (outra tela, outro toque) ou nunca existiu. */
    object NaoExiste : PodeRemover
}

internal sealed interface ResultadoRemocao {
    object Removido : ResultadoRemocao
    data class Recusado(val motivo: PodeRemover) : ResultadoRemocao
}

/**
 * As ações de dados da tela Clientes com conversas. Mesmo desenho do [ConversationBindings]: cada ação é UMA transação
 * e [onLeftWaiting] roda DEPOIS dela, para tirar do celular o aviso de "pediu o barbeiro" de quem deixou de esperar.
 *
 * Não cria tabela nem coluna e não mexe no robô: só chama o que o [ConversationBindings] já faz e escreve nas tabelas
 * que existem. Fica de fora de propósito: bloquear, desbloquear, devolver e separar (já existem em [ConversationBindings]).
 */
class ClientesAcoes(
    private val db: AppDatabase,
    private val onLeftWaiting: (String) -> Unit = {},
) {
    private val dao get() = db.dao()
    private val clientes get() = db.clientesDao()

    /** Guarda como a conversa está ANTES de bloquear. Nulo se ela não existe ou já está bloqueada (nada a desfazer). */
    internal suspend fun fotografarAntesDeBloquear(id: String): FotoBloqueio? = db.withTransaction {
        val binding = dao.messagingBinding(id) ?: return@withTransaction null
        if (binding.blocked) return@withTransaction null
        FotoBloqueio(binding, dao.conversation(id))
    }

    /**
     * Desfaz UM bloqueio, só se a conversa continua exatamente como o bloqueio a deixou: ainda bloqueada, mesma geração
     * de automação (desbloquear e bloquear de novo mudam a geração), mesmo cliente, cliente ainda existe e ninguém mais
     * ficou com ele. Qualquer dúvida recusa e não muda nada: o dono pode desbloquear à mão.
     *
     * O que NÃO volta: o aviso do celular que o bloqueio tirou, o menu e as mensagens pendentes canceladas (eram
     * respostas a uma conversa que o dono acabou de cortar; mandá-las agora seria o robô falando fora de hora).
     * A pausa de 1 hora volta com a hora ORIGINAL: se já passou, o robô retoma sozinho na próxima mensagem.
     */
    internal suspend fun desfazerBloqueio(foto: FotoBloqueio, now: Long): Boolean = db.withTransaction {
        require(now >= 0)
        val antes = foto.binding
        val atual = dao.messagingBinding(antes.conversationId) ?: return@withTransaction false
        if (!atual.blocked || atual.automationSince != antes.automationSince || atual.clientId != antes.clientId) {
            return@withTransaction false
        }
        val clientId = antes.clientId
        if (clientId != null) {
            if (dao.client(clientId) == null) return@withTransaction false
            // Enquanto estava bloqueada, outra conversa pode ter ficado com o cliente (bloqueada não conta como dona).
            if (dao.bindingsForClient(clientId).any { it.conversationId != atual.conversationId }) return@withTransaction false
        }
        dao.saveMessagingBinding(
            atual.copy(
                blocked = false,
                paused = antes.paused,
                invalidStreak = antes.invalidStreak,
                pausedAt = antes.pausedAt,
                automationSince = nextGeneration(atual.automationSince, now),
                lastProcessedAt = atual.lastProcessedAt.coerceAtMost(now),
            ),
        )
        val sessao = foto.session
        if (sessao != null) {
            val semSessao = dao.conversation(atual.conversationId) == null
            if (semSessao) {
                if (dao.client(sessao.clientId) != null) dao.saveConversation(sessao)
            }
        }
        true
    }

    /** Pode remover? Leitura só; [removerCliente] confere de novo dentro da transação. */
    internal suspend fun podeRemover(clientId: String, now: Long): PodeRemover = db.withTransaction { checar(clientId, now) }

    private suspend fun checar(clientId: String, now: Long): PodeRemover {
        if (dao.client(clientId) == null) return PodeRemover.NaoExiste
        if (clientes.appointmentRowCount(clientId) == 0) return PodeRemover.Pode
        val futuro = clientes.firstFutureConfirmed(clientId, now)
        return if (futuro != null) PodeRemover.TemFuturo(futuro.startsAtEpochMs) else PodeRemover.TemHistorico
    }

    /**
     * Remove o cliente que nunca teve horário. As conversas dele viram "não é cliente" (como em Separar): o robô
     * pergunta o nome na próxima mensagem. Conversa bloqueada continua bloqueada, só perde o cliente. Tudo numa transação:
     * se a última escrita falhar, nada mudou. O horário que aparecer entre a tela perguntar e o dono confirmar recusa.
     */
    internal suspend fun removerCliente(clientId: String, now: Long): ResultadoRemocao {
        require(now >= 0)
        val liberadas = mutableListOf<String>()
        val resultado = db.withTransaction {
            liberadas.clear()
            val motivo = checar(clientId, now)
            if (motivo != PodeRemover.Pode) return@withTransaction ResultadoRemocao.Recusado(motivo)
            for (conversa in clientes.bindingsOfClientAll(clientId)) {
                if (conversa.blocked) {
                    dao.saveMessagingBinding(conversa.copy(clientId = null))
                } else {
                    val id = conversa.conversationId
                    dao.cancelPendingOutbox(id)
                    dao.deleteConversation(id)
                    db.menus().delete(id)
                    dao.saveMessagingBinding(
                        conversa.copy(
                            clientId = null,
                            paused = false,
                            invalidStreak = 0,
                            pausedAt = 0L,
                            automationSince = nextGeneration(conversa.automationSince, now),
                            lastProcessedAt = conversa.lastProcessedAt.coerceAtMost(now),
                        ),
                    )
                    liberadas += id
                }
            }
            clientes.deleteSessionsOfClient(clientId)
            check(clientes.deleteClient(clientId) == 1)
            ResultadoRemocao.Removido
        }
        if (resultado == ResultadoRemocao.Removido) liberadas.forEach(onLeftWaiting)
        return resultado
    }

    /**
     * "Bloquear antes de escrever": grava o marcador que o robô lê como bloqueado (id = hash do cliente, `lastSeenAt = 0`).
     * Recusa cliente que não existe e nome que o robô nunca reconheceria (telefone, "~", "Conversa", vazio).
     * Repetir é seguro: o mesmo id grava a mesma linha.
     */
    internal suspend fun preBloquearCliente(clientId: String, nomeWhatsApp: String): Boolean {
        val rotulo = contactDisplayName(nomeWhatsApp).take(120)
        if (!isMatchableLabel(rotulo)) return false
        return db.withTransaction {
            if (dao.client(clientId) == null) return@withTransaction false
            val id = preBlockId("cliente:$clientId")
            val existente = dao.messagingBinding(id)
            if (existente != null && !isContactPreBlock(existente)) return@withTransaction false
            dao.saveMessagingBinding(
                MessagingBindingEntity(
                    conversationId = id, displayLabel = rotulo, clientId = clientId, paused = true, lastSeenAt = 0L,
                    blocked = true, pausedAt = 0L,
                ),
            )
            true
        }
    }

    /** Desfaz o marcador. Só apaga linha que É marcador; conversa de verdade (ou inexistente) volta falso e fica como está. */
    internal suspend fun desbloquearMarcador(id: String): Boolean = db.withTransaction {
        val binding = dao.messagingBinding(id) ?: return@withTransaction false
        if (!isContactPreBlock(binding)) return@withTransaction false
        clientes.deleteMessagingBinding(id) == 1
    }

    /**
     * "É um cliente que já tenho": liga a conversa ao cliente certo (o [ConversationBindings.relink] de sempre, com as
     * mesmas recusas) e, na MESMA transação, apaga o cliente provisório que o robô tinha criado e que sobrou sem nada:
     * só se foi o robô quem criou (`source = "whatsapp"`, nome não confirmado, sem telefone) e ninguém mais o usa (sem
     * horário, sem conversa, bloqueada ou não, sem sessão). Cadastro do dono nunca é apagado.
     */
    internal suspend fun religarELimpar(id: String, clientId: String, now: Long = System.currentTimeMillis()): Boolean {
        val (religou, anterior) = db.withTransaction {
            val anterior = dao.messagingBinding(id)?.clientId
            // O aviso do celular é nosso (depois da transação); o ConversationBindings interno não avisa ninguém.
            if (!ConversationBindings(db).relink(id, clientId, now)) return@withTransaction false to anterior
            if (anterior != null && anterior != clientId) {
                val antigo = dao.client(anterior)
                if (antigo != null && orfaoProvisorio(antigo)) clientes.deleteClient(anterior)
            }
            true to anterior
        }
        if (religou && anterior != clientId) onLeftWaiting(id)
        return religou
    }

    private suspend fun orfaoProvisorio(cliente: ClientEntity): Boolean {
        if (cliente.source != "whatsapp" || cliente.nameConfirmed || cliente.phone.isNotBlank()) return false
        return clientes.appointmentRowCount(cliente.id) == 0 &&
            clientes.bindingsOfClientAll(cliente.id).isEmpty() &&
            clientes.sessionCountOfClient(cliente.id) == 0
    }
}
