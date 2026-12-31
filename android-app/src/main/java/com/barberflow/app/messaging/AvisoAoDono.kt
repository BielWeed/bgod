package com.barberflow.app.messaging

import com.barberflow.app.conversation.BookingChange
import com.barberflow.app.conversation.BookingChangeKind

/**
 * O que o robô acabou de fazer e o dono precisa saber no celular. É recolhido DENTRO da transação do lote e só entregue
 * depois que ela gravou ([OperationalMessageProcessor]): lote desfeito não avisa, evento repetido não avisa.
 */
sealed interface OwnerNotice {
    /**
     * O cliente desta conversa pediu um atendente ou o robô desistiu na 3ª mensagem não entendida (a conversa foi para HUMAN).
     * [at] é a hora do lote, para o limite de 1 aviso por 30 min.
     */
    data class BarberRequested(
        val conversationId: String,
        val at: Long = System.currentTimeMillis(),
        val robotDidNotUnderstand: Boolean = false,
    ) : OwnerNotice

    /**
     * A conversa deixou de esperar o barbeiro (cliente mandou "0" ou a pausa de 1 hora expirou sozinha):
     * o aviso do pedido sai da bandeja só depois da gravação. Com [resetThrottle] (retomada automática após 1 h),
     * age igual ao "Devolver ao robô" (`ownerReturned`), limpando também a janela de som de 30 min.
     */
    data class LeftWaiting(val conversationId: String, val resetThrottle: Boolean = false) : OwnerNotice

    /** O robô criou, cancelou ou remarcou um horário de verdade. [at] é a hora do lote, para saber o ano atual no aviso. */
    data class BookingChanged(val change: BookingChange, val at: Long = 0L) : OwnerNotice
}

/**
 * Um lote do WhatsApp (várias mensagens seguidas) pode marcar e remarcar, ou remarcar duas vezes, o MESMO horário. Como o
 * aviso lê o horário final no banco, entregar cada evento solto avisaria duas vezes e com o horário errado. Aqui o lote vira
 * o que o dono precisa saber, no máximo UM aviso por agendamento, na posição do primeiro evento dele:
 * - marcado + remarcado -> marcado, no horário final;
 * - remarcado A->B + B->C -> remarcado A->C (o horário final vem do banco; se voltou ao A, [OwnerNoticeDelivery] não avisa);
 * - marcado + cancelado -> nada (o dono nunca soube desse horário);
 * - remarcado + cancelado -> cancelado, liberando o horário que o dono conhecia (o A).
 * Avisos que não são de horário passam como estão, na mesma ordem.
 */
internal fun consolidateOwnerNotices(notices: List<OwnerNotice>): List<OwnerNotice> {
    val folded = LinkedHashMap<String, BookingChange?>()
    val lastAt = HashMap<String, Long>()
    for (notice in notices) {
        if (notice !is OwnerNotice.BookingChanged) continue
        val change = notice.change
        folded[change.appointmentId] = if (change.appointmentId in folded) mergeBookingChange(folded[change.appointmentId], change) else change
        if (notice.at > 0L) lastAt[change.appointmentId] = notice.at
    }
    val emitted = HashSet<String>()
    val result = ArrayList<OwnerNotice>(notices.size)
    for (notice in notices) {
        if (notice !is OwnerNotice.BookingChanged) {
            result += notice
            continue
        }
        val id = notice.change.appointmentId
        if (!emitted.add(id)) continue
        folded[id]?.let { result += OwnerNotice.BookingChanged(it, lastAt[id] ?: 0L) }
    }
    return result
}

private fun mergeBookingChange(earlier: BookingChange?, next: BookingChange): BookingChange? {
    if (earlier == null) return next
    return when (earlier.kind) {
        BookingChangeKind.BOOKED -> when (next.kind) {
            BookingChangeKind.CANCELLED -> null
            else -> earlier
        }
        BookingChangeKind.RESCHEDULED -> when (next.kind) {
            BookingChangeKind.RESCHEDULED -> earlier
            BookingChangeKind.CANCELLED -> BookingChange(BookingChangeKind.CANCELLED, next.appointmentId, earlier.previousStartsAtEpochMs ?: next.previousStartsAtEpochMs)
            BookingChangeKind.BOOKED -> next
        }
        BookingChangeKind.CANCELLED -> next
    }
}
