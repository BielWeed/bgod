// Só no computador: ligar a conversa daqui ao cliente que veio do celular, quando o dono confirma.
package ligacao

import android.content.Context
import androidx.room.useReaderConnection
import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.NASCIDA_EVENT_PREFIX
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.TROCADA_EVENT_PREFIX
import com.barberflow.app.data.reminderClientIdFromRequestKey
import com.barberflow.app.data.reminderClientKeyRange
import com.barberflow.app.messaging.CLIENT_LINKED_ELSEWHERE_MESSAGE
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.pauseExpired
import com.barberflow.app.messaging.recordUnsentConfirmationWarning
import kotlinx.coroutines.CancellationException

private const val NAO_DEU = "Não deu para ligar a conversa. Nada mudou."
private const val MUDOU = "Os dados mudaram enquanto você confirmava. Confira e tente de novo. Nada mudou."
private const val NO_MEIO = "Essa pessoa está marcando um horário com o robô agora. Espere ela terminar e tente de novo. Nada mudou."
private const val PEDIU_VOCE =
    "Essa pessoa pediu para falar com você e está esperando. Responda, toque em \"Devolver ao robô\" e tente de novo. Nada mudou."
private const val COM_VOCE_NA_OUTRA =
    "Este cliente está esperando você em outra conversa. Abra o cliente, toque em \"Devolver ao robô\" e tente de novo. Nada mudou."
private const val COM_BLOQUEADA =
    "Este cliente tem uma conversa bloqueada. Abra o cliente, toque em \"Desbloquear\" e tente de novo. Nada mudou."
private const val MESMA_HORA =
    "Os dois cadastros têm horário marcado na mesma hora. Cancele um deles e tente de novo. Nada mudou."

/** Depois de escolher o serviço a pessoa está no meio de marcar (o menu principal e a lista de serviços ainda não). */
private val PASSOS_NO_MEIO = setOf("PROFESSIONAL", "DATE", "TIME", "REVIEW", "CONFIRMING")
private val PASSOS_PARADOS = setOf("START", "COMPLETE", "HUMAN")
private const val PRAZO_DE_FABRICA_MIN = 30

/** O que acontece se o dono quiser ligar esta conversa a este cliente. */
internal sealed interface Preparo {
    data object CaminhoDeSempre : Preparo
    data class Recusado(val motivo: String) : Preparo
    data class Pronto(val aviso: String, val conversa: String, val cliente: String, val retrato: RetratoDaLigacao) : Preparo
}

/** O que o dono viu ao confirmar. Se algo disto mudar até o sim, nada é feito. */
internal data class RetratoDaLigacao(
    /** O cadastro em que a conversa está hoje. Nulo: em nenhum. */
    val origem: ClientEntity?,
    val cliente: ClientEntity,
    val conversasDoCliente: List<Pair<String, Boolean>>,
    val horarios: List<AppointmentEntity>,
    /** Os horários da origem vão para o cliente. */
    val leva: Boolean,
    /** A origem, sem mais nada, sai da lista. */
    val sai: Boolean,
    val temLembrete: Boolean,
)

/** A conversa do celular que saiu daqui: o bastante para a cópia levada ao celular a devolver ao cliente. */
internal data class TrocaDeConversa(val conversa: String, val cliente: String, val rotulo: String)

private val FORMATO_DA_TROCA = Regex("trocada:(wa:[0-9a-f]{64}):((?:[0-9a-f]{2})+):((?:[0-9a-f]{2})*)")

private fun emHexa(texto: String) = texto.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }

private fun deHexa(hexa: String) =
    String(ByteArray(hexa.length / 2) { hexa.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.UTF_8)

internal fun chaveDaTroca(troca: TrocaDeConversa): String =
    "$TROCADA_EVENT_PREFIX${troca.conversa}:${emHexa(troca.cliente)}:${emHexa(troca.rotulo)}"

internal fun lerTroca(chave: String): TrocaDeConversa? = FORMATO_DA_TROCA.matchEntire(chave)?.destructured?.let { (conversa, cliente, rotulo) ->
    TrocaDeConversa(conversa, deHexa(cliente), deHexa(rotulo))
}

/** Todas as chaves que começam por [prefixo], que termina em ':'. */
private suspend fun AppDatabase.chavesComecadasPor(prefixo: String) = dao().chavesDeEventos(prefixo, prefixo.dropLast(1) + ";")

/** A prova de que o robô criou este cadastro para quem escreveu nesta conversa. O gatilho de `AberturaDoBanco` lê o fim dela. */
internal fun chaveDaProva(conversa: String, cliente: String): String = "$NASCIDA_EVENT_PREFIX$conversa:${emHexa(cliente)}"

/**
 * O robô chama depois do motor: se esta conversa ganhou um cadastro que não existia antes, ele nasceu dela. É essa anotação que
 * deixa os horários dele seguirem a pessoa; sem ela (cadastro antigo, queda no meio) nada é levado. O gatilho de
 * `AberturaDoBanco` a apaga quando o cadastro passa por outra conversa.
 */
internal suspend fun provarNascimento(db: AppDatabase, conversa: String, jaExistiam: Set<String>, agora: Long) {
    db.withTransaction<Unit> {
        val cadastro = db.dao().messagingBinding(conversa)?.clientId?.let { db.dao().client(it) }
        if (cadastro != null && cadastro.id !in jaExistiam && cadastro.source == "whatsapp") {
            db.dao().insertEvent(InboundEventEntity(chaveDaProva(conversa, cadastro.id), agora))
        }
    }
}

internal class LigarCliente(
    private val db: AppDatabase,
    private val context: Context,
    private val agora: () -> Long = System::currentTimeMillis,
    /** Só para teste: roda com tudo escrito e ainda não confirmado. */
    private val antesDeGravar: () -> Unit = {},
) {
    /** Só lê. */
    suspend fun preparar(conversa: String, cliente: String): Preparo = db.withTransaction<Preparo> { examinar(conversa, cliente) }

    /**
     * Numa transação só: desliga a conversa do celular (anotando de quem era), liga a daqui e, se houver prova de que o
     * cadastro de origem nasceu dela, leva os horários. Nulo quando ligou; senão o motivo, e nada mudou. Nenhum horário é
     * apagado.
     */
    suspend fun ligar(pronto: Preparo.Pronto): String? {
        val canceladas = mutableListOf<List<OutboxEntity>>()
        val motivo = try {
            db.withTransaction<String?> {
                canceladas.clear()
                val visto = examinar(pronto.conversa, pronto.cliente)
                if (visto is Preparo.Recusado) return@withTransaction visto.motivo
                if (visto !is Preparo.Pronto || visto.retrato != pronto.retrato) return@withTransaction MUDOU
                desligarDoCelular(pronto.cliente)
                val bindings = ConversationBindings(db, onLabelBlockedConfirmations = { _, lista -> canceladas.add(lista) })
                // Lançar desfaz o que já foi escrito.
                check(bindings.relink(pronto.conversa, pronto.cliente, agora())) { "a conversa não foi ligada" }
                val origem = visto.retrato.origem
                if (origem != null && visto.retrato.leva) levarHorarios(origem.id, pronto.cliente, visto.retrato.sai)
                antesDeGravar()
                null
            }
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (_: Exception) {
            NAO_DEU
        }
        if (motivo == null) {
            val ajustes = MessagingSettings(context)
            canceladas.forEach { recordUnsentConfirmationWarning(db, ajustes, pronto.cliente, it) }
        }
        return motivo
    }

    private suspend fun examinar(conversa: String, cliente: String): Preparo {
        val dao = db.dao()
        val daqui = dao.messagingBinding(conversa) ?: return Preparo.CaminhoDeSempre
        if (!nasceuNoComputador(daqui) || daqui.clientId == cliente) return Preparo.CaminhoDeSempre
        val alvo = dao.client(cliente) ?: return Preparo.CaminhoDeSempre
        val doAlvo = db.clientesDao().bindingsOfClientAll(cliente)
        // Uma conversa bloqueada que ficasse no cliente viraria a segunda no dia em que alguém a desbloqueasse.
        if (doAlvo.any { it.blocked }) return Preparo.Recusado(COM_BLOQUEADA)
        // Bloqueada, a conversa daqui segue o caminho de sempre, que recusa o cliente que já tem outra.
        if (daqui.blocked) return Preparo.CaminhoDeSempre
        if (doAlvo.any { nasceuNoComputador(it) }) return Preparo.Recusado(CLIENT_LINKED_ELSEWHERE_MESSAGE)
        val instante = agora()
        for (ela in doAlvo) {
            val sessao = dao.conversation(ela.conversationId)
            val comVoce = ela.paused && !pauseExpired(ela, instante, sessao)
            if (comVoce || pediuBarbeiro(ela, sessao, instante)) return Preparo.Recusado(COM_VOCE_NA_OUTRA)
        }
        val sessao = dao.conversation(conversa)
        // A pausa da conversa daqui fica ao ligar; o pedido de barbeiro seria apagado junto com a sessão.
        if (pediuBarbeiro(daqui, sessao, instante)) return Preparo.Recusado(PEDIU_VOCE)
        if (noMeio(sessao, instante)) return Preparo.Recusado(NO_MEIO)

        val origem = daqui.clientId?.let { dao.client(it) }
        val nascidaAqui = origem?.takeIf { nasceuSoDesta(it, conversa) }
        val daOrigem = origem?.let { horariosDe(it.id) }.orEmpty()
        val doCliente = horariosDe(cliente)
        fun List<AppointmentEntity>.porVir() = filter { it.status == "CONFIRMED" && it.endsAtEpochMs > instante }
        val cruzam = nascidaAqui != null && daOrigem.porVir().any { um ->
            doCliente.porVir().any { outro -> um.startsAtEpochMs < outro.endsAtEpochMs && outro.startsAtEpochMs < um.endsAtEpochMs }
        }
        if (cruzam) return Preparo.Recusado(MESMA_HORA)

        val temLembrete = nascidaAqui != null && temLembrete(nascidaAqui.id)
        val sai = nascidaAqui != null && !temLembrete && !temOutraSessao(nascidaAqui.id, conversa)
        val retrato = RetratoDaLigacao(
            origem = origem,
            cliente = alvo,
            conversasDoCliente = doAlvo.map { it.conversationId to it.blocked },
            horarios = (daOrigem + doCliente).sortedBy { it.id },
            leva = nascidaAqui != null,
            sai = sai,
            temLembrete = temLembrete,
        )
        return Preparo.Pronto(
            aviso = pergunta(daqui, retrato, daOrigem, instante),
            conversa = conversa,
            cliente = cliente,
            retrato = retrato,
        )
    }

    /** Tudo o que o sim vai fazer: de qual cadastro para qual, quantos horários vão ou ficam e o que sai. */
    private fun pergunta(daqui: MessagingBindingEntity, retrato: RetratoDaLigacao, daOrigem: List<AppointmentEntity>, instante: Long): String {
        val origem = retrato.origem
        val alvo = retrato.cliente
        // Com o mesmo nome nos dois, o telefone é o que separa um do outro.
        val destino = "“${alvo.name}”" + if (origem?.name == alvo.name && alvo.phone.isNotBlank()) " (${alvo.phone})" else ""
        val de = if (origem == null) {
            "A conversa “${daqui.displayLabel}”, que hoje não é de nenhum cadastro, passa para o cadastro $destino."
        } else {
            "A conversa “${daqui.displayLabel}” sai do cadastro “${origem.name}” e passa para o cadastro $destino."
        }
        val ve = " A pessoa passa a ver os horários de ${alvo.name} e pode remarcar ou cancelar."
        val horarios = when {
            origem == null -> " Nenhum horário muda de cadastro."
            retrato.leva -> {
                val vao = if (daOrigem.isEmpty()) {
                    " “${origem.name}” não tem horário para levar."
                } else {
                    " Vão junto ${contados(daOrigem, instante)} de “${origem.name}”."
                }
                val fica = when {
                    retrato.sai -> " O cadastro “${origem.name}” sai da lista."
                    retrato.temLembrete -> " O cadastro “${origem.name}” continua na lista, sem horários, porque há lembrete nele."
                    else -> " O cadastro “${origem.name}” continua na lista, sem horários."
                }
                vao + fica
            }
            daOrigem.isEmpty() -> " “${origem.name}” não tem horários, e o cadastro continua na lista."
            else -> " “${origem.name}” continua na lista com ${contados(daOrigem, instante)}: não dá para confirmar que " +
                "são desta pessoa, então não vão junto."
        }
        val doCelular = when (retrato.conversasDoCliente.size) {
            0 -> ""
            1 -> " A conversa de “${alvo.name}” no celular sai deste computador e volta na cópia levada ao celular."
            else -> " As conversas de “${alvo.name}” no celular saem deste computador e voltam na cópia levada ao celular."
        }
        return de + ve + horarios + doCelular
    }

    private fun contados(horarios: List<AppointmentEntity>, instante: Long): String {
        val porVir = horarios.count { it.status == "CONFIRMED" && it.endsAtEpochMs > instante }
        val passados = horarios.count { it.status == "CONFIRMED" && it.endsAtEpochMs <= instante }
        val cancelados = horarios.size - porVir - passados
        val partes = listOfNotNull(
            "$porVir por vir".takeIf { porVir > 0 },
            (if (passados == 1) "1 que já passou" else "$passados que já passaram").takeIf { passados > 0 },
            (if (cancelados == 1) "1 cancelado" else "$cancelados cancelados").takeIf { cancelados > 0 },
        )
        val quantos = if (horarios.size == 1) "1 horário" else "${horarios.size} horários"
        return "$quantos (${partes.joinToString(", ")})"
    }

    /**
     * O robô criou este cadastro para quem escreveu nesta conversa ([provarNascimento]) e ele nunca passou por outra: sem a
     * anotação, nada é levado. Com telefone, o dono já o completou e ele fica.
     */
    private suspend fun nasceuSoDesta(cadastro: ClientEntity, conversa: String): Boolean =
        cadastro.source == "whatsapp" && cadastro.phone.isBlank() &&
            db.dao().inboundEventAt(chaveDaProva(conversa, cadastro.id)) != null &&
            db.clientesDao().bindingsOfClientAll(cadastro.id).all { it.conversationId == conversa }

    private fun pediuBarbeiro(ligacao: MessagingBindingEntity, sessao: ConversationSessionEntity?, instante: Long) =
        sessao?.step == "HUMAN" && !pauseExpired(ligacao, instante, sessao)

    private suspend fun noMeio(sessao: ConversationSessionEntity?, instante: Long): Boolean {
        if (sessao == null) return false
        // Cancelando ou remarcando, qualquer passo aberto conta.
        val aberto = sessao.step in PASSOS_NO_MEIO || (sessao.mode != "BOOK" && sessao.step !in PASSOS_PARADOS)
        val prazo = (db.dao().conversationPreferences()?.timeoutMinutes ?: PRAZO_DE_FABRICA_MIN) * 60_000L
        return aberto && instante - sessao.updatedAt < prazo
    }

    private suspend fun horariosDe(cliente: String): List<AppointmentEntity> =
        db.dao().appointmentsByIds(db.clientesDao().appointmentIds(cliente))

    /** Lembrete guarda o nome do cadastro, e o Histórico mostra também os cancelados. */
    private suspend fun temLembrete(cliente: String): Boolean {
        val (de, ate) = reminderClientKeyRange(cliente) ?: return false
        return db.useReaderConnection { conexao ->
            conexao.usePrepared("SELECT requestKey FROM reminders WHERE requestKey >= ? AND requestKey < ?") { consulta ->
                consulta.bindText(1, de)
                consulta.bindText(2, ate)
                var achou = false
                while (!achou && consulta.step()) achou = reminderClientIdFromRequestKey(consulta.getText(0)) == cliente
                achou
            }
        }
    }

    /** Uma sessão de outra conversa ainda aponta para o cadastro. A desta é apagada ao ligar. */
    private suspend fun temOutraSessao(cliente: String, conversa: String): Boolean {
        val desta = if (db.dao().conversation(conversa)?.clientId == cliente) 1 else 0
        return db.clientesDao().sessionCountOfClient(cliente) > desta
    }

    private suspend fun desligarDoCelular(cliente: String) {
        val dao = db.dao()
        val doCelular = db.clientesDao().bindingsOfClientAll(cliente).filter { !nasceuNoComputador(it) }
        for (ela in doCelular) {
            db.chavesComecadasPor("$TROCADA_EVENT_PREFIX${ela.conversationId}:").forEach { dao.deleteInboundEvent(it) }
            val chave = chaveDaTroca(TrocaDeConversa(ela.conversationId, cliente, ela.displayLabel))
            // Sem conseguir ler a marca de volta, a conversa apagada aqui não voltaria na cópia.
            check(lerTroca(chave) != null) { "conversa que a marca não guarda" }
            dao.insertEvent(InboundEventEntity(chave, ela.lastSeenAt))
            dao.cancelPendingOutbox(ela.conversationId)
            dao.deleteConversation(ela.conversationId)
            db.menus().delete(ela.conversationId)
            db.clientesDao().deleteMessagingBinding(ela.conversationId)
        }
    }

    private suspend fun levarHorarios(de: String, para: String, sai: Boolean) {
        horariosDe(de).forEach { db.dao().updateAppointment(it.copy(clientId = para)) }
        if (sai) db.clientesDao().deleteClient(de)
    }
}

/** Há o que a cópia levada ao celular não pode levar como está: conversa trocada ou anotação de onde um cadastro nasceu. */
internal suspend fun temMarcaSoDaqui(db: AppDatabase): Boolean =
    db.chavesComecadasPor(TROCADA_EVENT_PREFIX).isNotEmpty() || db.chavesComecadasPor(NASCIDA_EVENT_PREFIX).isNotEmpty()

/**
 * Para o banco temporário da cópia levada ao celular, NUNCA o em uso. Cada conversa do celular volta ao cliente dela, as
 * daqui saem desse cliente (lá ele não pode ficar com duas; a bloqueada continua bloqueada, solta) e as marcas somem, para o
 * celular não depender delas. A anotação de onde o cadastro nasceu também: lá ninguém a apaga quando ele muda de conversa.
 */
internal suspend fun devolverConversasDoCelular(db: AppDatabase) {
    val dao = db.dao()
    val clientes = db.clientesDao()
    val chaves = db.chavesComecadasPor(TROCADA_EVENT_PREFIX)
    val trocas = chaves.mapNotNull { chave -> lerTroca(chave)?.let { it to (dao.inboundEventAt(chave) ?: 0L) } }
    for ((cliente, dele) in trocas.groupBy { it.first.cliente }) {
        if (dao.client(cliente) == null) continue
        val antes = clientes.bindingsOfClientAll(cliente)
        val daqui = antes.filter { nasceuNoComputador(it) }
        // Já há conversa de lá neste cliente (outra cópia a trouxe): devolver a antiga daria duas.
        if (antes.none { !it.blocked && !nasceuNoComputador(it) }) {
            val bloqueada = daqui.any { it.blocked }
            for ((troca, vistaEm) in dele) {
                if (dao.messagingBinding(troca.conversa) != null) continue
                dao.saveMessagingBinding(
                    MessagingBindingEntity(
                        conversationId = troca.conversa,
                        displayLabel = troca.rotulo,
                        clientId = cliente,
                        paused = bloqueada,
                        // Bloqueada com hora zero seria lida como o "bloquear antes de escrever".
                        lastSeenAt = maxOf(vistaEm, 1L),
                        blocked = bloqueada,
                        pausedAt = 0L,
                    ),
                )
            }
        }
        val deLa = clientes.bindingsOfClientAll(cliente).filter { !nasceuNoComputador(it) }
        if (deLa.isEmpty()) continue
        val fica = deLa.firstOrNull { !it.blocked }
        for (ela in daqui) {
            if (ela.blocked) {
                dao.saveMessagingBinding(ela.copy(clientId = null))
            } else {
                if (fica != null) passarOAtendimento(db, ela, fica.conversationId, cliente)
                clientes.deleteMessagingBinding(ela.conversationId)
            }
        }
    }
    (chaves + db.chavesComecadasPor(NASCIDA_EVENT_PREFIX)).forEach { dao.deleteInboundEvent(it) }
}

/** A pausa e o pedido de barbeiro da conversa que sai passam para a que fica: quem espera o dono continua esperando. */
private suspend fun passarOAtendimento(db: AppDatabase, sai: MessagingBindingEntity, para: String, cliente: String) {
    val dao = db.dao()
    val pedido = dao.conversation(sai.conversationId)?.takeIf { it.step == "HUMAN" }
    if (!sai.paused && pedido == null) return
    val fica = dao.messagingBinding(para) ?: return
    dao.saveMessagingBinding(
        fica.copy(paused = fica.paused || sai.paused, pausedAt = sai.pausedAt, invalidStreak = sai.invalidStreak),
    )
    if (pedido != null) {
        dao.saveConversation(pedido.copy(conversationId = para, clientId = cliente))
        dao.deleteConversation(sai.conversationId)
    }
}
