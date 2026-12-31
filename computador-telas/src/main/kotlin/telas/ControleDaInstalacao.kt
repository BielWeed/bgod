// Tudo o que a tela Instalação sabe e pede ao computador passa por aqui. Nesta etapa só há a implementação de exemplo: ela não
// liga a ponte, não abre o WhatsApp e não muda nada no Windows.
package telas

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal enum class SituacaoDoWhatsApp { NAO_VERIFICADO, CONECTADO, NAO_CONECTADO }

/** O computador parou de ver o WhatsApp. [desde] é a hora já escrita, como "09:12". */
internal data class ProblemaDoRobo(val desde: String)

/** O que a tela pode afirmar. Ela não diz "feito", "ligado" nem "conectado" sem que esteja aqui. */
internal data class EstadoDaInstalacao(
    val whatsapp: SituacaoDoWhatsApp,
    val roboLigado: Boolean,
    val semDormir: Boolean,
    val problema: ProblemaDoRobo? = null,
    /** Uma frase sobre o WhatsApp no lugar da frase padrão da situação. */
    val notaDoWhatsApp: String? = null,
)

/**
 * O [estado] e as ações da Instalação. Cada ação devolve a frase a mostrar quando não fez o que o botão diz, ou nulo quando
 * fez (a tela então espera o [estado] mudar). O [estado] não pode falhar: erro vira estado.
 */
internal interface ControleDaInstalacao {
    val estado: Flow<EstadoDaInstalacao>

    suspend fun abrirWhatsApp(): String?

    suspend fun ligar(): String?

    suspend fun desligar(): String?

    suspend fun tentarDeNovo(): String?

    suspend fun naoDeixarDormir(): String?
}

internal const val EXEMPLO_WHATSAPP_NAO_VERIFICADO = "WhatsApp não verificado neste exemplo."
internal const val EXEMPLO_ABRIR_WHATSAPP = "Isto é um exemplo: o WhatsApp não foi aberto."
internal const val EXEMPLO_LIGAR = "Isto é um exemplo: o robô não foi ligado e ninguém recebe resposta."
internal const val EXEMPLO_DESLIGAR = "Isto é um exemplo: o robô já está desligado."
internal const val EXEMPLO_TENTAR_DE_NOVO = "Isto é um exemplo: não há ligação para tentar de novo."
internal const val EXEMPLO_NAO_DORMIR = "Isto é um exemplo: nada mudou no Windows e o computador ainda pode dormir."

internal class InstalacaoDeExemplo : ControleDaInstalacao {
    override val estado: Flow<EstadoDaInstalacao> = flowOf(
        EstadoDaInstalacao(
            whatsapp = SituacaoDoWhatsApp.NAO_VERIFICADO,
            roboLigado = false,
            semDormir = false,
            notaDoWhatsApp = EXEMPLO_WHATSAPP_NAO_VERIFICADO,
        ),
    )

    override suspend fun abrirWhatsApp(): String = EXEMPLO_ABRIR_WHATSAPP

    override suspend fun ligar(): String = EXEMPLO_LIGAR

    override suspend fun desligar(): String = EXEMPLO_DESLIGAR

    override suspend fun tentarDeNovo(): String = EXEMPLO_TENTAR_DE_NOVO

    override suspend fun naoDeixarDormir(): String = EXEMPLO_NAO_DORMIR
}
