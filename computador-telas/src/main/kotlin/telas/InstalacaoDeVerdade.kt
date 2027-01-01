// A Instalação de verdade: traduz o estado do robô desta janela para o que a tela pode afirmar.
package telas

import com.barberflow.app.messaging.ROBO_DESLIGADO_LIGUE_NA_INSTALACAO
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import ligacao.EstadoDoMotor
import ligacao.RoboDaJanela

/** A ponte só lê os avisos do Windows: não sabe se o WhatsApp está aberto, conectado ou com avisos ligados. */
internal const val WHATSAPP_SEM_CONFERIR = "Não dá para conferir daqui. Abra e veja se as conversas aparecem."
internal const val NAO_ABRIU_O_WHATSAPP = "Não deu para abrir o WhatsApp. Abra pelo menu Iniciar."

internal fun interface AbrirOWhatsApp {
    /** Falso quando nem o pedido ao Windows saiu. */
    fun abrir(): Boolean
}

/** Pede ao Windows o endereço `whatsapp:`, que abre o aplicativo instalado. */
internal class WhatsAppDoWindows(private val iniciar: (List<String>) -> Unit = { ProcessBuilder(it).start() }) : AbrirOWhatsApp {
    override fun abrir(): Boolean = try {
        iniciar(listOf("rundll32", "url.dll,FileProtocolHandler", "whatsapp:"))
        true
    } catch (_: Exception) {
        false
    }
}

private val HORA = DateTimeFormatter.ofPattern("HH:mm")
private val HORA_E_DIA = DateTimeFormatter.ofPattern("HH:mm 'de' dd/MM")

/** "09:12" no dia de hoje; em outro dia, com o dia. */
internal fun horaEscrita(quando: Long, agora: Long, zona: ZoneId): String {
    val momento = Instant.ofEpochMilli(quando).atZone(zona)
    val hoje = Instant.ofEpochMilli(agora).atZone(zona).toLocalDate()
    return momento.format(if (momento.toLocalDate() == hoje) HORA else HORA_E_DIA)
}

internal class InstalacaoDeVerdade(
    private val robo: RoboDaJanela,
    private val whatsApp: AbrirOWhatsApp,
    private val zona: ZoneId = ZoneId.systemDefault(),
    private val agora: () -> Long = System::currentTimeMillis,
) : ControleDaInstalacao {
    override val estado: Flow<EstadoDaInstalacao> = robo.estado.map(::paraATela)

    override val textoDoRoboDesligado: String get() = ROBO_DESLIGADO_LIGUE_NA_INSTALACAO

    override val acoes = AcoesDaInstalacao()

    override fun encerramento(): (suspend () -> Boolean)? = if (robo.estado.value.pedido) ({ robo.encerrar() }) else null

    private fun paraATela(motor: EstadoDoMotor): EstadoDaInstalacao {
        val hoje = agora()
        fun hora(quando: Long) = horaEscrita(quando, hoje, zona)
        val ultima = motor.ultimaMensagem?.let { " Última mensagem que chegou: ${hora(it)}." }.orEmpty()
        return EstadoDaInstalacao(
            whatsapp = SituacaoDoWhatsApp.NAO_VERIFICADO,
            roboLigado = motor.respondendo,
            semDormir = motor.acordado,
            problema = motor.parada?.let { ProblemaDoRobo(hora(it.desde), it.motivo, it.desistiu, it.detalhe, it.voltaSozinho) },
            notaDoWhatsApp = WHATSAPP_SEM_CONFERIR + ultima,
            tentando = motor.pedido && !motor.respondendo,
            avisos = motor.avisos.asReversed().map { aviso ->
                "${hora(aviso.quando)}: ${aviso.frase.replaceFirstChar { it.uppercase() }}."
            },
        )
    }

    override suspend fun abrirWhatsApp(): String? =
        withContext(Dispatchers.IO) { if (whatsApp.abrir()) null else NAO_ABRIU_O_WHATSAPP }

    override suspend fun ligar(): String? = robo.ligar()

    override suspend fun desligar(): String? = robo.desligar()

    override suspend fun tentarDeNovo(): String? = robo.tentarDeNovo()

    override suspend fun naoDeixarDormir(): String? = robo.naoDeixarDormir()
}
