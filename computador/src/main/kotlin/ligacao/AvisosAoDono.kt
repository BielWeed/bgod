package ligacao

import com.barberflow.app.messaging.AlertSignal
import com.barberflow.app.messaging.OwnerNotice

/**
 * O que o dono precisa saber. Ainda não há tela: tudo sai por este ponto único. Nenhum aviso leva nome ou texto de
 * cliente; quem for mostrar busca o nome no banco pela conversa.
 */
internal sealed interface AvisoDoDono {
    /** O que o celular também avisa: pediu o barbeiro, horário marcado, cancelado ou remarcado. */
    data class DoRobo(val aviso: OwnerNotice) : AvisoDoDono

    /** Um horário está gravado na agenda e o cliente não recebeu a confirmação, ou não há prova de que recebeu. */
    data class ConfirmacaoNaoEntregue(val conversa: String, val podeTerChegado: Boolean) : AvisoDoDono

    data class SemResposta(val motivo: MotivoSemResposta, val quantas: Int = 1) : AvisoDoDono

    /** O robô se pausou (falhas seguidas ou limite da hora). */
    data class RoboParou(val alerta: AlertSignal) : AvisoDoDono

    data class PonteParou(val motivo: FimDoRobo) : AvisoDoDono
}

internal enum class MotivoSemResposta { NAO_APARECEU, PASSOU_DA_HORA, ILEGIVEL, PERDIDA, ANTES_DA_PERGUNTA, NAO_ENTREGUE, PODE_NAO_TER_CHEGADO, LIMITE_DA_CONVERSA, SUMIU_SEM_LEITURA, ERRO_NO_ROBO, LIDA_DEPOIS_DO_HORARIO, PODE_SER_FOTO, SUMIU_SEM_APARECER, OUTRA_BLOQUEADA }

internal enum class FimDoRobo { SEM_PERMISSAO, PONTE_CAIU, PONTE_RECUSOU }

internal fun interface AvisosAoDono {
    fun avisar(aviso: AvisoDoDono)
}

internal val AvisosNoTerminal = AvisosAoDono { aviso ->
    val frase = fraseDoAviso(aviso)
    if (frase != null) {
        println("AVISO AO DONO: $frase")
        System.out.flush()
    }
}

/** A frase de cada aviso, sem nome nem texto de cliente; nulo quando não há o que dizer. */
internal fun fraseDoAviso(aviso: AvisoDoDono): String? = when (aviso) {
    is AvisoDoDono.DoRobo -> when (aviso.aviso) {
        is OwnerNotice.BarberRequested -> "um cliente precisa falar com você"
        is OwnerNotice.BookingChanged -> "um horário foi marcado, cancelado ou remarcado"
        is OwnerNotice.LeftWaiting -> null
    }
    is AvisoDoDono.ConfirmacaoNaoEntregue -> if (aviso.podeTerChegado) {
        "uma confirmação de horário pode não ter chegado; confira a conversa no WhatsApp"
    } else {
        "uma confirmação de horário não foi enviada; confira a conversa no WhatsApp"
    }
    is AvisoDoDono.SemResposta -> when (aviso.motivo) {
        MotivoSemResposta.NAO_APARECEU -> "chegou mensagem que o robô não conseguiu responder (o aviso não apareceu na tela)"
        MotivoSemResposta.PASSOU_DA_HORA -> "chegou mensagem que o robô não respondeu a tempo; confira o WhatsApp"
        MotivoSemResposta.ILEGIVEL -> "chegou um aviso que o robô não conseguiu ler; confira o WhatsApp"
        MotivoSemResposta.PERDIDA -> (if (aviso.quantas == 1) "uma mensagem pode ter" else "${aviso.quantas} mensagens podem ter") +
            " ficado sem resposta enquanto o robô estava fora do ar; confira o WhatsApp"
        MotivoSemResposta.NAO_ENTREGUE -> "a resposta a um cliente não saiu; confira o WhatsApp"
        MotivoSemResposta.PODE_NAO_TER_CHEGADO -> "a resposta a um cliente pode não ter chegado; confira o WhatsApp"
        MotivoSemResposta.LIMITE_DA_CONVERSA ->
            "um cliente mandou mensagens demais em pouco tempo e o robô parou de responder essa conversa; confira o WhatsApp"
        MotivoSemResposta.SUMIU_SEM_LEITURA -> "uma mensagem sumiu antes de o robô ler; confira o WhatsApp"
        MotivoSemResposta.ERRO_NO_ROBO -> "o robô teve um erro ao tratar uma mensagem; confira o WhatsApp"
        MotivoSemResposta.LIDA_DEPOIS_DO_HORARIO ->
            "um cliente escreveu antes de confirmar e o robô só leu depois; o horário não mudou; confira o WhatsApp"
        MotivoSemResposta.PODE_SER_FOTO ->
            "um cliente mandou foto, figurinha ou arquivo (ou escreveu só o nome de um), e o robô não respondeu; confira o WhatsApp"
        MotivoSemResposta.SUMIU_SEM_APARECER ->
            (if (aviso.quantas == 1) "um cliente escreveu e ficou" else "${aviso.quantas} clientes escreveram e ficaram") +
                " sem resposta: o aviso sumiu sem aparecer na tela; confira o WhatsApp"
        MotivoSemResposta.ANTES_DA_PERGUNTA -> "um cliente mandou um número antes de ver a pergunta e o robô não usou; confira o WhatsApp"
        MotivoSemResposta.OUTRA_BLOQUEADA -> "um cliente escreveu e o robô não respondeu: há outra conversa " +
            "bloqueada com o mesmo nome; se quiser que ele responda, em Clientes abra Bloqueados e desbloqueie essa também"
    }
    is AvisoDoDono.RoboParou -> "o robô se pausou por segurança; confira o WhatsApp"
    is AvisoDoDono.PonteParou -> when (aviso.motivo) {
        FimDoRobo.SEM_PERMISSAO -> "o Windows não deixa ler os avisos; o robô parou"
        FimDoRobo.PONTE_CAIU -> "a ligação com o Windows caiu várias vezes; o robô parou"
        FimDoRobo.PONTE_RECUSOU -> "o programa não está liberado para este WhatsApp; o robô não ligou"
    }
}
