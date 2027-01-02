// Tudo o que a tela Instalação sabe e pede ao computador passa por aqui. Há duas implementações: a de exemplo, abaixo, que
// não liga a ponte, não abre o WhatsApp e não muda nada no Windows; e a de verdade, em InstalacaoDeVerdade.kt.
package telas

import com.barberflow.app.messaging.ROBO_DESLIGADO_NA_FICHA
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.update
import ligacao.MotivoDoProblema
import plataforma.AoLigar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOf

internal enum class SituacaoDoWhatsApp { NAO_VERIFICADO, CONECTADO, NAO_CONECTADO }

/**
 * O robô pedido não está respondendo. [desde] é a hora já escrita, como "09:12". [desistiu]: o computador parou de tentar
 * sozinho. [detalhe]: a frase de por que não está ligado.
 */
internal data class ProblemaDoRobo(
    val desde: String,
    val motivo: MotivoDoProblema = MotivoDoProblema.SEM_VER_O_WHATSAPP,
    val desistiu: Boolean = false,
    val detalhe: String? = null,
    /** O computador vai tentar ligar de novo sem ninguém clicar. */
    val voltaSozinho: Boolean = false,
)

/** O que a tela pode afirmar. Ela não diz "feito", "ligado" nem "conectado" sem que esteja aqui. */
internal data class EstadoDaInstalacao(
    val whatsapp: SituacaoDoWhatsApp,
    val roboLigado: Boolean,
    val semDormir: Boolean,
    val problema: ProblemaDoRobo? = null,
    /** Uma frase sobre o WhatsApp no lugar da frase padrão da situação. */
    val notaDoWhatsApp: String? = null,
    /** A dona pediu o robô aqui e ele não está respondendo (ligando, ou com problema): dá para desligar. */
    val tentando: Boolean = false,
    /** Avisos do robô, do mais novo para o mais velho, já com a hora. */
    val avisos: List<String> = emptyList(),
    /** O Windows não achou o WhatsApp da loja: o passo, se não estiver conectado, oferece instalar junto do de abrir. */
    val semWhatsApp: Boolean = false,
    /** "Abrir junto com o Windows", como o Windows diz que está. Nulo: não há o que oferecer (fora do programa instalado). */
    val comOWindows: AoLigar? = null,
    /** Conversas de contatos novos com o mesmo nome de um cliente já cadastrado, para o dono conferir. */
    val mesmoNome: List<String> = emptyList(),
    /** Versão de teste: o robô só responde a um contato, e a tela pede o nome dele. */
    val soUmContato: Boolean = false,
    /** O nome em uso ou o guardado, para a tela mostrar. */
    val contato: String? = null,
    /** O teste dos avisos do Windows. Nulo: este controle não testa (a janela de exemplo). */
    val avisosDoWindows: SituacaoDosAvisos? = null,
    /** O robô estava ligado noutra forma do programa e ficou desligado: só um clique em Ligar o volta a ligar. */
    val desligadoPelaTroca: Boolean = false,
)

internal const val ESPERE_UM_INSTANTE = "Espere um instante: o pedido anterior ainda está sendo feito."

/**
 * Os cliques da tela rodam aqui, e não no escopo dela: trocar de tela não corta a ação no meio nem perde a frase de erro, e
 * o X da janela olha [ocupado] antes de fechar. Vive enquanto o controle viver.
 */
internal class AcoesDaInstalacao {
    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val emCurso = AtomicInteger()
    private val frase = MutableStateFlow<String?>(null)

    /** A frase da última ação que não fez o que o botão diz, até a dona dispensar ou pedir outra coisa. */
    val aviso: StateFlow<String?> get() = frase
    val ocupado: Boolean get() = emCurso.get() > 0

    /** Uma de cada vez: o clique durante outra ação não a repete, e a tela diz para esperar. */
    fun fazer(acao: suspend () -> String?) {
        if (!emCurso.compareAndSet(0, 1)) {
            frase.value = ESPERE_UM_INSTANTE
            return
        }
        rodar(acao)
    }

    /** O Desligar nunca é descartado, nem durante outra ação: o robô põe os pedidos em fila. */
    fun fazerSempre(acao: suspend () -> String?) {
        emCurso.incrementAndGet()
        rodar(acao)
    }

    private fun rodar(acao: suspend () -> String?) {
        frase.value = null
        escopo.launch {
            try {
                val falha = acao()
                // Deu certo: não apaga a falha de outra ação, só o "espere" que já passou.
                frase.update { atual -> falha ?: atual.takeIf { it != ESPERE_UM_INSTANTE } }
            } catch (cancelada: CancellationException) {
                throw cancelada
            } catch (_: Exception) {
                frase.value = NAO_DEU
            } finally {
                emCurso.decrementAndGet()
            }
        }
    }

    fun dispensar() {
        frase.value = null
    }
}

/**
 * O [estado] e as ações da Instalação. Cada ação devolve a frase a mostrar quando não fez o que o botão diz, ou nulo quando
 * fez (a tela então espera o [estado] mudar). O [estado] não pode falhar: erro vira estado.
 */
internal interface ControleDaInstalacao {
    val estado: Flow<EstadoDaInstalacao>

    val acoes: AcoesDaInstalacao

    /** O que precisa parar antes de a janela sair; nulo quando nada está rodando. Devolve falso se não acabou. */
    fun encerramento(): (suspend () -> Boolean)? = null

    /** A frase da ficha do cliente quando o robô está desligado. */
    val textoDoRoboDesligado: String get() = ROBO_DESLIGADO_NA_FICHA

    suspend fun abrirWhatsApp(): String?

    /** Os dois só aparecem com [EstadoDaInstalacao.avisosDoWindows]. */
    suspend fun testarAvisos(): String? = null

    suspend fun abrirAjustesDosAvisos(): String? = null

    /** O botão só aparece com [EstadoDaInstalacao.semWhatsApp]. */
    suspend fun instalarWhatsApp(): String? = null

    /** A chave só aparece com [EstadoDaInstalacao.comOWindows]. */
    suspend fun abrirComOWindows(ligar: Boolean): String? = null

    suspend fun ligar(): String?

    /** Só na versão de teste: liga respondendo apenas a [contato]. */
    suspend fun ligarSo(contato: String): String? = ligar()

    /** Na versão de teste, a faixa que a janela mostra o tempo todo; nulo nas outras. */
    val faixa: Flow<String?> get() = flowOf(null)

    /** O cartão de que o robô ficou desligado, no alto de todas as telas; nulo quando não há o que dizer. */
    val cartaoDeDesligado: Flow<String?> get() = flowOf(null)

    suspend fun desligar(): String?

    suspend fun tentarDeNovo(): String?

    suspend fun naoDeixarDormir(): String?

    /** "Já conferi" no aviso de [EstadoDaInstalacao.mesmoNome]. */
    suspend fun conferirMesmoNome(conversas: List<String>): String? = null
}

internal const val EXEMPLO_WHATSAPP_NAO_VERIFICADO = "WhatsApp não verificado neste exemplo."
internal const val EXEMPLO_ABRIR_WHATSAPP = "Isto é um exemplo: o WhatsApp não foi aberto."
internal const val EXEMPLO_LIGAR = "Isto é um exemplo: o robô não foi ligado e ninguém recebe resposta."
internal const val EXEMPLO_DESLIGAR = "Isto é um exemplo: o robô já está desligado."
internal const val EXEMPLO_TENTAR_DE_NOVO = "Isto é um exemplo: não há ligação para tentar de novo."
internal const val EXEMPLO_NAO_DORMIR = "Isto é um exemplo: nada mudou no Windows e o computador ainda pode dormir."

internal class InstalacaoDeExemplo : ControleDaInstalacao {
    override val acoes = AcoesDaInstalacao()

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
