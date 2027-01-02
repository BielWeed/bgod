// A Instalação de verdade: traduz o estado do robô desta janela para o que a tela pode afirmar.
package telas

import com.barberflow.app.messaging.ROBO_DESLIGADO_LIGUE_NA_INSTALACAO
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ligacao.AvisoDeMesmoNome
import ligacao.EstadoDoMotor
import ligacao.MotivoDoProblema
import ligacao.RoboDaJanela
import plataforma.AbrirComOWindows
import plataforma.AoLigar
import plataforma.abrirPaginaDoWhatsApp
import plataforma.pacoteInstalado

/** A ponte só lê os avisos do Windows: não sabe se o WhatsApp está aberto, conectado ou com avisos ligados. */
internal const val WHATSAPP_SEM_CONFERIR = "Não dá para conferir daqui. Abra e veja se as conversas aparecem."
internal const val NAO_ABRIU_O_WHATSAPP = "Não deu para abrir o WhatsApp. Abra pelo menu Iniciar."
internal const val WHATSAPP_NAO_ACHADO = "Não achei o WhatsApp da Microsoft Store. Se ele não abriu, instale por aqui."
internal const val NAO_ABRIU_A_LOJA = "Não deu para abrir a loja. Procure por WhatsApp na Microsoft Store."
internal const val NAO_LIGOU_COM_O_WINDOWS = "Não deu para o Barber abrir junto com o Windows."
internal const val NAO_DESLIGOU_COM_O_WINDOWS = "Não deu para desligar. O Barber continua abrindo junto com o Windows."
internal const val DESLIGADO_NO_GERENCIADOR =
    "O Windows está com isso desligado. Ligue no Gerenciador de Tarefas, em Aplicativos de inicialização."

/** De quanto em quanto se pergunta de novo ao Windows o que muda por fora do programa. */
private const val OLHAR_O_WINDOWS_MS = 3_000L

internal fun interface AbrirOWhatsApp {
    /** Falso quando nem o pedido ao Windows saiu. */
    fun abrir(): Boolean

    /** Só pergunta: não abre nem lê o WhatsApp. Nulo: não dá para saber, e a tela fica como se ele estivesse lá. */
    fun instalado(): Boolean? = null

    /** Abre a página dele na loja. Falso quando nem o pedido saiu. */
    fun instalar(): Boolean = false
}

/** Pede ao Windows o endereço `whatsapp:`, que abre o aplicativo instalado. */
internal class WhatsAppDoWindows(
    private val consultar: () -> Boolean? = { pacoteInstalado() },
    private val abrirALoja: () -> Boolean = { abrirPaginaDoWhatsApp() },
    private val iniciar: (List<String>) -> Unit = { ProcessBuilder(it).start() },
) : AbrirOWhatsApp {
    override fun instalado(): Boolean? = consultar()

    override fun instalar(): Boolean = abrirALoja()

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

/** O que só se sabe perguntando ao Windows. Nulo: não dá para saber, ou não há o que oferecer. */
private data class DoWindows(val temWhatsApp: Boolean?, val inicio: AoLigar?)

internal class InstalacaoDeVerdade(
    private val robo: RoboDaJanela,
    private val whatsApp: AbrirOWhatsApp,
    private val zona: ZoneId = ZoneId.systemDefault(),
    /** Nulo: sem a chave de abrir junto. Só a entrada de verdade entrega a que mexe no Windows. */
    private val comOWindows: AbrirComOWindows? = null,
    /** Nulo: sem o aviso de mesmo nome (os testes das outras partes). */
    private val mesmoNome: AvisoDeMesmoNome? = null,
    private val agora: () -> Long = System::currentTimeMillis,
    /** Nulo: sem o teste dos avisos (os testes das outras partes). */
    private val conferencia: ConferenciaDosAvisos? = null,
) : ControleDaInstalacao {
    /** Sobe quando o próprio programa muda algo no Windows, para a tela não esperar a próxima volta. */
    private val mudei = MutableStateFlow(0)

    /** Relido de tempos em tempos: muda por fora do programa (a loja, o Gerenciador de Tarefas). */
    private val doWindows: Flow<DoWindows> = flow {
        while (true) {
            val vez = mudei.value
            emit(
                DoWindows(
                    runCatching { whatsApp.instalado() }.getOrNull(),
                    runCatching { comOWindows?.takeIf { it.disponivel }?.estado() }.getOrNull(),
                ),
            )
            withTimeoutOrNull(OLHAR_O_WINDOWS_MS) { mudei.first { it != vez } }
        }
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    /** Começa vazio e, sem banco que responda, fica vazio: o resto da tela não espera por ele. */
    private val comMesmoNome: Flow<List<String>> =
        mesmoNome?.pendentes?.catch { emit(emptyList()) }?.onStart { emit(emptyList()) } ?: flowOf(emptyList())

    private val doTeste: Flow<SituacaoDosAvisos?> = conferencia?.situacao ?: flowOf(null)

    override val estado: Flow<EstadoDaInstalacao> =
        combine(robo.estado, doWindows, comMesmoNome, doTeste) { motor, windows, nomes, teste ->
            // A permissão tirada depois do teste derruba a prova.
            val perdeu = teste == SituacaoDosAvisos.FUNCIONANDO && motor.parada?.motivo == MotivoDoProblema.SEM_PERMISSAO
            paraATela(motor, windows).copy(
                mesmoNome = nomes,
                avisosDoWindows = if (perdeu) SituacaoDosAvisos.NAO_TESTADOS else teste,
            )
        }

    override val textoDoRoboDesligado: String get() = ROBO_DESLIGADO_LIGUE_NA_INSTALACAO

    override val acoes = AcoesDaInstalacao()

    override val faixa: Flow<String?> =
        robo.estado.map { faixaDeTeste(it.soUmContato, it.contato) }.distinctUntilChanged()

    override val cartaoDeDesligado: Flow<String?> =
        robo.estado.map { if (it.desligadoPelaTroca) DESLIGADO_APOS_ATUALIZAR else null }.distinctUntilChanged()

    override fun encerramento(): (suspend () -> Boolean)? = if (robo.estado.value.pedido) ({ robo.encerrar() }) else null

    private fun paraATela(motor: EstadoDoMotor, windows: DoWindows): EstadoDaInstalacao {
        val hoje = agora()
        fun hora(quando: Long) = horaEscrita(quando, hoje, zona)
        val ultima = motor.ultimaMensagem?.let { " Última mensagem que chegou: ${hora(it)}." }.orEmpty()
        return EstadoDaInstalacao(
            whatsapp = SituacaoDoWhatsApp.NAO_VERIFICADO,
            roboLigado = motor.respondendo,
            semDormir = motor.acordado,
            problema = motor.parada?.let { ProblemaDoRobo(hora(it.desde), it.motivo, it.desistiu, it.detalhe, it.voltaSozinho) },
            notaDoWhatsApp = if (windows.temWhatsApp == false) WHATSAPP_NAO_ACHADO else WHATSAPP_SEM_CONFERIR + ultima,
            semWhatsApp = windows.temWhatsApp == false,
            comOWindows = windows.inicio,
            tentando = motor.pedido && !motor.respondendo,
            soUmContato = motor.soUmContato,
            contato = motor.contato,
            desligadoPelaTroca = motor.desligadoPelaTroca,
            avisos = motor.avisos.asReversed().map { aviso ->
                "${hora(aviso.quando)}: ${aviso.frase.replaceFirstChar { it.uppercase() }}."
            },
        )
    }

    override suspend fun abrirWhatsApp(): String? = withContext(Dispatchers.IO) {
        // O pedido sai sempre: a consulta só conhece o da loja, e outro (Beta, cópia antiga) abre mesmo assim.
        val pediu = whatsApp.abrir()
        when {
            // Sem nenhum WhatsApp o pedido ao Windows sai sem erro e nada aparece.
            whatsApp.instalado() == false -> WHATSAPP_NAO_ACHADO
            pediu -> null
            else -> NAO_ABRIU_O_WHATSAPP
        }
    }

    override suspend fun testarAvisos(): String? {
        conferencia?.testar()
        return null
    }

    override suspend fun abrirAjustesDosAvisos(): String? =
        withContext(Dispatchers.IO) { if (conferencia?.abrirAjustes() == false) NAO_ABRIU_OS_AJUSTES else null }

    override suspend fun instalarWhatsApp(): String? =
        withContext(Dispatchers.IO) { if (whatsApp.instalar()) null else NAO_ABRIU_A_LOJA }

    override suspend fun abrirComOWindows(ligar: Boolean): String? = withContext(Dispatchers.IO) {
        val inicio = comOWindows ?: return@withContext null
        val ficou = if (ligar) inicio.ligar() else inicio.desligar()
        mudei.update { it + 1 }
        when {
            ligar && ficou == AoLigar.DESLIGADO_PELO_WINDOWS -> DESLIGADO_NO_GERENCIADOR
            ligar && ficou != AoLigar.LIGADO -> NAO_LIGOU_COM_O_WINDOWS
            !ligar && ficou != AoLigar.DESLIGADO -> NAO_DESLIGOU_COM_O_WINDOWS
            else -> null
        }
    }

    override suspend fun ligar(): String? = robo.ligar()

    override suspend fun ligarSo(contato: String): String? = robo.ligarSo(contato)

    override suspend fun desligar(): String? = robo.desligar()

    override suspend fun tentarDeNovo(): String? = robo.tentarDeNovo()

    override suspend fun naoDeixarDormir(): String? = robo.naoDeixarDormir()

    override suspend fun conferirMesmoNome(conversas: List<String>): String? =
        withContext(Dispatchers.IO) { if (mesmoNome?.dispensar(conversas) == false) NAO_DEU else null }
}
