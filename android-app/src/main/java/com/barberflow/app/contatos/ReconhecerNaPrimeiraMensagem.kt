package com.barberflow.app.contatos

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.MessagingBindingEntity

private const val ROTULO_MAX = 120

/**
 * O robô reconhece quem o dono já trouxe dos contatos na PRIMEIRA mensagem (ver `ConversationBindings.observe`).
 *
 * Só roda para uma conversa que o app ainda não conhece. O WhatsApp mostra ao robô apenas o NOME (o número nunca chega),
 * e para contato salvo esse nome é o dos contatos do celular. Por isso só reconhece com a chave de nome ([contactNameKey]),
 * nunca com número, e nunca com rótulo que não serve para reconhecer ([isMatchableLabel]: vazio, "Conversa", "~nome", número).
 *
 * Na ordem, a primeira que valer:
 *  1. Há marcador de "bloquear antes de escrever" com a mesma chave de nome: a conversa NASCE bloqueada (mantém o cliente do
 *     marcador) e o marcador é apagado. Bloqueio vem primeiro: o dono mandou calar esse nome.
 *  2. Há UM cliente trazido dos contatos cujo nome no WhatsApp ou apelido tem a mesma chave, e ele ainda não tem conversa
 *     nenhuma: a conversa nasce ligada a ele, com o robô ligado, e o nome pendente dele some (o apelido fica).
 *  3. Nada disso: devolve falso e quem chamou faz o que sempre fez (conversa sem cliente; o robô cadastra o cliente).
 *
 * PRECISA rodar dentro da transação de quem chama: a conversa nova e a baixa do marcador/nome pendente são um passo só.
 * Devolve verdadeiro quando já gravou a conversa [id] (quem chamou não grava mais nada).
 */
internal suspend fun reconhecerNaPrimeiraMensagem(db: AppDatabase, id: String, label: String, now: Long): Boolean {
    if (!isMatchableLabel(label)) return false
    val chave = contactNameKey(label)
    val dao = db.dao()
    val clientes = db.clientesDao()
    val mostrado = label.take(ROTULO_MAX)

    val marcadores = clientes.contactPreBlocks().filter { contactNameKey(it.displayLabel) == chave }
    if (marcadores.isNotEmpty()) {
        // Mais de um marcador com o mesmo nome (homônimos): não dá para saber de quem é; nasce bloqueada SEM cliente, e só um
        // marcador é consumido. Cliente apagado enquanto o marcador esperava também não vira vínculo.
        val dono = marcadores.map { it.clientId }.distinct().singleOrNull()?.takeIf { dao.client(it) != null }
        // Todos apontam para o mesmo cliente que existe: são o mesmo bloqueio gravado por dois caminhos (contato e cliente), saem juntos.
        val consumidos = if (dono != null) marcadores else marcadores.take(1)
        consumidos.forEach { clientes.deleteMessagingBinding(it.conversationId) }
        dao.saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = id,
                displayLabel = mostrado,
                clientId = dono,
                paused = true,
                // Conversa de verdade sempre tem hora (hora zero é o que marca um marcador).
                lastSeenAt = now.coerceAtLeast(1L),
                automationSince = 0,
                lastProcessedAt = 0,
                blocked = true,
                invalidStreak = 0,
                pausedAt = 0,
            ),
        )
        return true
    }

    val candidatos = clientes.clientsFromContacts().mapNotNull { cliente ->
        val origem = decodeOrigem(cliente.source) as? OrigemCliente.Contatos ?: return@mapNotNull null
        if (listOfNotNull(origem.nomeNoWhatsApp, origem.apelido).none { contactNameKey(it) == chave }) return@mapNotNull null
        cliente to origem
    }
    // Dois clientes com o mesmo nome (ou o nome de um é o apelido do outro): ligar errado mostraria o horário de um ao outro.
    val (cliente, origem) = candidatos.singleOrNull() ?: return false
    // Quem já tem conversa (ativa, bloqueada ou marcador de bloqueio) não é "primeira mensagem": não se liga a segunda.
    if (clientes.bindingsOfClientAll(cliente.id).isNotEmpty()) return false

    dao.saveClient(cliente.copy(source = encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = null, apelido = origem.apelido))))
    dao.saveMessagingBinding(
        MessagingBindingEntity(
            conversationId = id,
            displayLabel = mostrado,
            clientId = cliente.id,
            paused = false,
            lastSeenAt = now,
            automationSince = 0,
            lastProcessedAt = 0,
            blocked = false,
            invalidStreak = 0,
            pausedAt = 0,
        ),
    )
    return true
}
