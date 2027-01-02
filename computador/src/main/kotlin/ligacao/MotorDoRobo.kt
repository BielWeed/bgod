// O robô dentro da janela do computador: liga e desliga o [Robo] no mesmo processo e no mesmo banco das telas, com a ponte
// como filha, e conta o estado de verdade. "Respondendo" só com a ponte pronta, o robô rodando e sem pausa.
package ligacao

import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Os dois arquivos do robô na pasta de dados: o que ele lembra das mensagens e o que a dona escolheu. */
internal const val ARQUIVO_DA_LIGACAO = "ligacao"
internal const val ARQUIVO_DAS_ESCOLHAS = "robo_do_computador"

internal enum class MotivoDoProblema { SEM_VER_O_WHATSAPP, SEM_PERMISSAO, PAUSOU_SOZINHO, LIMITE_DA_HORA, PONTE_RECUSOU, NAO_LIGADO }

/**
 * Por que o robô que a dona pediu não está respondendo. [desistiu]: ele parou de tentar sozinho. [voltaSozinho]: não está
 * ligado agora, mas o computador vai tentar ligar de novo sem ninguém clicar.
 */
internal data class Parada(
    val motivo: MotivoDoProblema,
    val desde: Long,
    val desistiu: Boolean = false,
    val detalhe: String? = null,
    val voltaSozinho: Boolean = false,
)

/** A resposta da ativação a "pode ligar o robô?". [motivo] é a frase para a dona. */
internal data class Licenca(
    val pode: Boolean,
    val motivo: String? = null,
    /** A recusa passa sozinha (data suspeita, ativação que não deu para ler): tenta de novo em vez de desistir. */
    val tentarDeNovoSozinho: Boolean = false,
)

/**
 * O encaixe da ativação. As duas perguntas podem ser chamadas de qualquer linha de execução.
 */
internal class Ativacao(
    /** A conferência completa, que pode ler arquivo: ao ligar, ao religar e de tempos em tempos com o robô ligado. */
    val podeLigar: suspend () -> Licenca,
    /** Com o robô ligado, antes de cada lote e de cada envio: rápida, sem arquivo. Só vale depois de [podeLigar]. */
    val podeResponderAgora: () -> Boolean,
)

/** Um aviso à dona, sem nome nem texto de cliente. */
internal data class AvisoGuardado(val quando: Long, val frase: String)

internal data class EstadoDoMotor(
    /** A dona pediu o robô neste computador e ninguém desligou desde então. Não quer dizer que ele está respondendo. */
    val pedido: Boolean = false,
    val respondendo: Boolean = false,
    val parada: Parada? = null,
    val semDormirPedido: Boolean = false,
    /** O Windows aceitou o pedido de não dormir, e ele está valendo agora. */
    val acordado: Boolean = false,
    /** Quando chegou o último aviso do WhatsApp nesta execução. Não prova que ele continua conectado. */
    val ultimaMensagem: Long? = null,
    val avisos: List<AvisoGuardado> = emptyList(),
    /** Este programa não pode ligar o robô de jeito nenhum (a trava do WhatsApp de verdade): mandar ligar é beco sem saída. */
    val travado: Boolean = false,
    /** A versão de teste: o robô só responde a um contato, que a pessoa escreve na tela. */
    val soUmContato: Boolean = false,
    /** Na versão de teste, o contato em uso ou o guardado; nulo sem nenhum. */
    val contato: String? = null,
    /** Estava ligado noutra forma do programa: ficou desligado e só um clique em Ligar volta a ligar. */
    val desligadoPelaTroca: Boolean = false,
)

/** O que a janela pede ao robô. Cada ação devolve a frase a mostrar quando não fez o que se pediu, ou nulo quando fez. */
internal interface RoboDaJanela {
    val estado: StateFlow<EstadoDoMotor>

    suspend fun ligar(): String?

    /** Só na versão de teste: liga respondendo apenas a [contato]. */
    suspend fun ligarSo(contato: String): String? = ROBO_NAO_DEU

    suspend fun desligar(): String?

    /**
     * Desliga (como [desligar]) e só volta com o robô parado e a ponte fechada: para quem vai mexer no banco, como a
     * restauração de uma cópia. Falso: ele ainda não acabou, não mexa.
     */
    suspend fun pararEEsperar(): Boolean

    /**
     * Daqui até o `close`, nada liga o robô: Ligar e Tentar de novo respondem [ROBO_RESTAURANDO]. Não para o robô que está
     * ligado: quem vai trocar o banco chama isto primeiro e [pararEEsperar] depois.
     */
    fun segurarOLigar(): AutoCloseable

    /** Para de responder na hora e termina de desligar em segundo plano, para quem não pode esperar. */
    fun pedirParaDesligar()

    suspend fun tentarDeNovo(): String?

    suspend fun naoDeixarDormir(): String?

    /** O programa está fechando: para o robô e a ponte sem mexer na escolha da dona. Falso: ele não acabou no prazo. */
    suspend fun encerrar(): Boolean
}

internal const val ROBO_OUTRO_LIGADO = "Já há um robô do Barber ligado neste computador. Feche o outro antes de ligar este."
internal const val ROBO_FALTA_PONTE = "Falta uma parte do programa. Instale o Barber de novo. O robô continua desligado."
internal const val ROBO_SEM_ATIVACAO = "A ativação deste computador não está valendo. O robô continua desligado."
internal const val ROBO_NAO_GRAVOU = "Não deu para gravar neste computador. O robô continua desligado."
internal const val ROBO_DESLIGOU_SEM_GRAVAR = "Desliguei o robô, mas não deu para gravar isso. Ao abrir de novo, confira aqui."
internal const val ROBO_AINDA_PARANDO = "O robô ainda está terminando. Espere um instante e tente de novo."
internal const val ROBO_JA_TENTANDO = "O computador já está tentando de novo. Espere um instante."
internal const val ROBO_FECHANDO = "O programa está fechando."
internal const val ROBO_RESTAURANDO = "Uma cópia está sendo restaurada. Espere terminar para ligar o robô."
internal const val ROBO_NAO_DEU = "Não deu para ligar o robô neste computador. Ele continua desligado."
internal const val ROBO_FALTA_CONTATO =
    "Escreva o nome exato do contato de teste antes de ligar. O robô continua desligado."
internal const val ROBO_CONTATO_INVALIDO =
    "Esse nome não serve: escreva como aparece no aviso, sem aspas. O robô continua desligado."
internal const val ROBO_TROQUE_DESLIGANDO = "Para trocar o contato de teste, desligue o robô primeiro."
internal const val DORMIR_QUANDO_LIGAR = "Anotado. Vale enquanto o robô estiver ligado neste computador."
internal const val DORMIR_RECUSADO = "O Windows não aceitou. O computador ainda pode dormir."

internal data class PrazosDoMotor(
    /** Ponte que não ficou pronta neste prazo aparece como problema. */
    val prontaMs: Long = 20_000,
    /**
     * Quanto desligar ou fechar espera o que está com o motor, e depois o robô acabar. A ponte leva até 12 s para provar um
     * envio depois do aperto.
     */
    val pararMs: Long = 20_000,
    /** Passado isto, o pedido que ainda está na ponte é cancelado. */
    val cancelarMs: Long = 5_000,
    val olharMs: Long = 500,
    /** De quanto em quanto se confere a ativação com o robô ligado e, parado por recusa que passa, se tenta religar. */
    val conferirAtivacaoMs: Long = 60_000,
)

private const val DEIXAR_LIGADO = "deixar_ligado"
/** A [MotorDoRobo.forma] de quando a dona clicou em Ligar. Versões anteriores gravavam "forma|versão|hora". */
private const val LIGADO_COM = "ligado_com"
private const val DESLIGADO_PELA_TROCA = "desligado_pela_troca_de_forma"
private const val CONTATO = "contato_de_teste"
private const val MAIOR_NOME = 80
private const val NAO_DORMIR = "nao_dormir"
private const val AVISOS = "avisos"
private const val AVISOS_GUARDADOS = 20

/**
 * O nome do contato de teste como vai para a ponte (`--so`), que o compara com o título do aviso; nulo quando não serve.
 * Aspas e barra no fim quebrariam a linha de comando.
 */
internal fun nomeDoContato(texto: String): String? = texto.trim().takeIf {
    it.isNotEmpty() && it.length <= MAIOR_NOME && '"' !in it && !it.endsWith('\\') && it.none(Char::isISOControl)
}

/**
 * Os avisos que o robô repete quando não gravam, e cuja nova tentativa troca a linha que a tela já mostra. Ficam fora
 * [MotivoSemResposta.PERDIDA], que também sai por caminhos que não repetem, e [MotivoSemResposta.OUTRA_BLOQUEADA], igual
 * para qualquer cliente: uma linha repetida é melhor que a de outro cliente apagada.
 */
internal fun trocaALinha(aviso: AvisoDoDono) = when (aviso) {
    is AvisoDoDono.ConfirmacaoNaoEntregue -> true
    is AvisoDoDono.SemResposta -> aviso.motivo == MotivoSemResposta.NAO_ENTREGUE ||
        aviso.motivo == MotivoSemResposta.PODE_NAO_TER_CHEGADO ||
        aviso.motivo == MotivoSemResposta.SUMIU_SEM_APARECER
    else -> false
}

/**
 * Um por pasta de dados e por programa. Nunca há dois [Robo] ao mesmo tempo: as ações passam uma por vez por [operacao] e
 * um robô novo só nasce depois de o anterior acabar, com a ponte dele fechada.
 */
internal class MotorDoRobo(
    private val db: AppDatabase,
    context: Context,
    /** O comando inteiro da ponte, já com o aplicativo vigiado; nulo quando falta a peça. */
    private val ponte: List<String>?,
    private val ativacao: Ativacao,
    private val energia: Energia,
    /** Frase quando este programa não pode ligar o robô de jeito nenhum (a trava do WhatsApp de verdade). */
    private val recusa: String? = null,
    /** A versão de teste: só responde ao contato que a pessoa escreveu, que vai no `--so` da ponte. Sem ele, não liga. */
    private val soUmContato: Boolean = false,
    /**
     * A forma deste programa (travado, teste ou venda). Atualizar na mesma forma volta ligado como estava; o "deixar
     * ligado" gravado noutra não religa sozinho.
     */
    private val forma: String = "",
    private val pegarTrava: () -> AutoCloseable? = TravaDoComputador::pegar,
    private val tempos: Tempos = Tempos(batimentoMs = 5_000),
    private val prazos: PrazosDoMotor = PrazosDoMotor(),
    private val agora: () -> Long = System::currentTimeMillis,
    private val medir: (String) -> Unit = {},
) : RoboDaJanela {
    private val ajustes = MessagingSettings(context)
    private val memoria = context.getSharedPreferences(ARQUIVO_DA_LIGACAO, Context.MODE_PRIVATE)
    private val escolhas = context.getSharedPreferences(ARQUIVO_DAS_ESCOLHAS, Context.MODE_PRIVATE)
    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Uma ação de ligar ou desligar por vez. */
    private val operacao = Mutex()

    /** Protege tudo o que segue. Nada que espere roda dentro dele. */
    private val estadoInterno = Any()
    private var rodada: Rodada? = null
    private var trava: AutoCloseable? = null
    private var encerrado = false
    /** Por que não está ligado, com a frase preenchida. */
    private var recusado: Licenca? = null
    /** A próxima tentativa de religar, quando a recusa passa sozinha. */
    private var repeticao: Job? = null
    /** Quantos pedidos de [segurarOLigar] ainda não foram fechados. */
    private var segurando = 0
    /** Quantas vezes pediram para desligar. Um Ligar clicado antes do último pedido não tira a pausa. */
    private var pedidosDeDesligar = 0
    /** Quantos desses pedidos um Ligar mais novo já deixou para trás: o que ainda estava na fila não vale mais. */
    private var desligarSuperado = 0
    private var paradaDesde: Long? = null
    private var acordado = false
    private var ultimaMensagem: Long? = null
    private var avisos = lerAvisos()
    /** A linha que a tela já mostra e o disco recusou, só de aviso que o robô tenta de novo: a tentativa troca a linha. */
    private val soNaTela = HashMap<AvisoDoDono, AvisoGuardado>()

    private val publicado = MutableStateFlow(EstadoDoMotor())
    override val estado: StateFlow<EstadoDoMotor> = publicado.asStateFlow()

    init {
        anotarTrocaDeForma()
        publicar()
    }

    private fun formaDeQuandoLigou() = escolhas.getString(LIGADO_COM, "").orEmpty().substringBefore('|')

    private fun ligadoNoutraForma() = escolhas.getBoolean(DEIXAR_LIGADO, false) && formaDeQuandoLigou() != forma

    /**
     * Grava a troca: sem isto, voltar à forma anterior sem nenhum clique religaria sozinho. Se o disco recusar, [publicar]
     * avisa do mesmo jeito.
     */
    private fun anotarTrocaDeForma() {
        if (!ligadoNoutraForma()) return
        gravando {
            check(escolhas.edit().putBoolean(DEIXAR_LIGADO, false).putBoolean(DESLIGADO_PELA_TROCA, true).commit())
        }
    }

    /** O clique em Ligar: a escolha passa a ser desta forma, e o aviso da troca sai. */
    private fun gravarEscolha() = check(
        escolhas.edit().putBoolean(DEIXAR_LIGADO, true).putString(LIGADO_COM, forma)
            .putBoolean(DESLIGADO_PELA_TROCA, false).commit(),
    )

    /** Uma vida do [Robo]. */
    private class Rodada {
        val iniciada = System.nanoTime()
        lateinit var robo: Robo
        lateinit var trabalho: Job
        var pronta = false
        var jaEstevePronta = false
        /** A ponte disse que perdeu a permissão e ainda não saiu. */
        var semPermissao = false
        /** Preenchido quando o robô parou de tentar sozinho. */
        var fim: MotivoDoProblema? = null
        /** A ativação mandou parar este robô. */
        var semAtivacao = false
        /** O único contato a quem este robô responde; nulo: atende todos. */
        var contato: String? = null
        /** O prazo de parar estourou e já há quem espere o fim deste robô. Só se mexe dentro de [operacao]. */
        var aguardado = false
    }

    override suspend fun ligar(): String? {
        val desde = pedidosAteAqui()
        return emOrdem { ligarAgora(desde) }
    }

    override suspend fun ligarSo(contato: String): String? {
        val nome = nomeDoContato(contato)
            ?: return if (contato.isBlank()) ROBO_FALTA_CONTATO else ROBO_CONTATO_INVALIDO
        val desde = pedidosAteAqui()
        return emOrdem {
            // Fora da versão de teste ninguém escolhe para quem: nada liga por aqui.
            if (!soUmContato) return@emOrdem ROBO_NAO_DEU
            val r = synchronized(estadoInterno) { rodada }
            // A ponte que está aberta só conhece o nome com que nasceu.
            if (r != null && r.trabalho.isActive && r.fim == null && r.contato != nome) return@emOrdem ROBO_TROQUE_DESLIGANDO
            if (!gravando { check(escolhas.edit().putString(CONTATO, nome).commit()) }) return@emOrdem ROBO_NAO_GRAVOU
            ligarAgora(desde)
        }
    }

    private fun contatoGuardado(): String? = nomeDoContato(escolhas.getString(CONTATO, "").orEmpty())

    /** A dona deixou ligado, nesta forma do programa. */
    private fun escolhido(): Boolean = escolhas.getBoolean(DEIXAR_LIGADO, false) && formaDeQuandoLigou() == forma

    override suspend fun desligar(): String? {
        val pedido = anotarPedidoDeDesligar()
        // Cala antes de entrar na fila: outra ação demorada não deixa o robô respondendo depois do clique.
        calarJa()
        return emOrdem { if (superado(pedido)) null else desligarAgora() }
    }

    override fun segurarOLigar(): AutoCloseable {
        synchronized(estadoInterno) { segurando += 1 }
        val solto = AtomicBoolean()
        return AutoCloseable {
            if (solto.compareAndSet(false, true)) {
                synchronized(estadoInterno) { segurando -= 1 }
            }
        }
    }

    private fun seguradoPelaCopia() = synchronized(estadoInterno) { segurando > 0 }

    private fun pedidosAteAqui() = synchronized(estadoInterno) { pedidosDeDesligar }

    private fun anotarPedidoDeDesligar(): Int = synchronized(estadoInterno) { ++pedidosDeDesligar }

    private fun superado(pedido: Int) = synchronized(estadoInterno) { desligarSuperado >= pedido }

    /**
     * Grava só se ninguém pediu para desligar [desde] o clique; nulo quando pediu. Quem desliga anota o pedido antes de
     * calar: ou ele é visto aqui, ou cala depois desta gravação.
     */
    private fun <T : Any> seNinguemDesligou(desde: Int, gravar: () -> T): T? =
        synchronized(estadoInterno) { if (pedidosDeDesligar == desde) gravar() else null }

    override suspend fun pararEEsperar(): Boolean {
        anotarPedidoDeDesligar()
        return emOrdem {
            desligarAgora()
            synchronized(estadoInterno) { rodada == null }
        }
    }

    override fun pedirParaDesligar() {
        val pedido = anotarPedidoDeDesligar()
        calarJa()
        escopo.launch { operacao.withLock { if (!superado(pedido)) desligarAgora() } }
    }

    override suspend fun tentarDeNovo(): String? {
        val desde = pedidosAteAqui()
        return emOrdem {
            val r = synchronized(estadoInterno) { rodada }
            if (r != null && r.fim == null && r.trabalho.isActive && !ajustes.isPausedAsStored()) {
                ROBO_JA_TENTANDO
            } else {
                ligarAgora(desde)
            }
        }
    }

    override suspend fun naoDeixarDormir(): String? = emOrdem {
        if (!escolhas.edit().putBoolean(NAO_DORMIR, true).commit()) return@emOrdem DORMIR_RECUSADO
        ajustarEnergia()
        publicar()
        synchronized(estadoInterno) {
            when {
                !rodando() -> DORMIR_QUANDO_LIGAR
                !acordado -> DORMIR_RECUSADO
                else -> null
            }
        }
    }

    /**
     * Ao abrir o programa: religa só se a dona deixou ligado. Pausa de segurança não sai sozinha: só com o clique dela. A
     * do limite da hora volta no tempo dela, então o robô sobe e espera.
     */
    suspend fun religarSeEscolhido(): Unit = emOrdem { religarAgora() }

    /** Dentro de [operacao]: liga só o que a dona deixou ligado, sem gravar escolha nem tirar pausa. */
    private suspend fun religarAgora() {
        if (encerrado || !escolhido()) return
        if (seguradoPelaCopia()) {
            // A restauração pode falhar antes de parar o robô: a tentativa não se perde.
            repetirDepois()
            return
        }
        val sobra = synchronized(estadoInterno) { rodada }
        if (sobra != null) {
            // Só a sobra de uma parada pela ativação que ainda não tinha acabado.
            if (!sobra.semAtivacao) return
            if (!pararRodada()) {
                repetirDepois()
                return
            }
            soltarTrava()
        }
        if (!ajustes.operationalEnabled || (ajustes.paused && !ajustes.pausedOnlyForHourlyLimit())) {
            // Pausa de segurança é outro problema: aparece ela, e só o clique tira.
            synchronized(estadoInterno) { recusado = null }
            publicar()
            return
        }
        // Abrir o programa não pode quebrar por causa do robô.
        val impede = try {
            impedimento() ?: pegarATrava()?.let { Licenca(false, it) }
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (erro: Exception) {
            registrar(erro)
            Licenca(false, ROBO_NAO_DEU)
        }
        if (impede != null) {
            naoLigou(impede)
            return
        }
        iniciar()
        publicar()
    }

    /** Anota por que não ligou: com o robô escolhido, sem isto a tela ficaria em "Ligando o robô" para sempre. */
    private fun naoLigou(licenca: Licenca): String {
        val frase = licenca.motivo ?: ROBO_SEM_ATIVACAO
        // Com um robô rodando não há "não ligou" a mostrar; a conferência de tempo em tempos cuida dele.
        if (synchronized(estadoInterno) { !rodando() }) {
            synchronized(estadoInterno) {
                // Com uma tentativa já marcada o computador volta sozinho, seja qual for a recusa deste clique.
                val volta = licenca.tentarDeNovoSozinho || repeticao != null
                recusado = licenca.copy(motivo = frase, tentarDeNovoSozinho = volta)
            }
            publicar()
            // Só volta sozinho o que a dona já tinha deixado ligado.
            if (licenca.tentarDeNovoSozinho && escolhido()) repetirDepois()
        }
        return frase
    }

    /** Uma tentativa marcada por vez. Desligar a cancela, e [religarAgora] confere de novo a escolha da dona. */
    private fun repetirDepois() {
        synchronized(estadoInterno) {
            if (repeticao == null) {
                repeticao = escopo.launch {
                    delay(prazos.conferirAtivacaoMs)
                    synchronized(estadoInterno) { repeticao = null }
                    operacao.withLock { religarAgora() }
                }
            }
        }
    }

    /**
     * Fechar o programa: espera o que está com o motor, encerra o robô e a ponte, e não mexe na escolha da dona. Depois
     * disto nada liga mais. Falso quando o robô não acabou no prazo.
     */
    override suspend fun encerrar(): Boolean = emOrdem {
        synchronized(estadoInterno) { encerrado = true }
        val parou = pararRodada()
        if (parou) soltarTrava()
        publicar()
        parou
    }

    /** A ação roda no escopo do motor: a tela que sai (ou a janela que fecha) no meio não deixa o trabalho pela metade. */
    private suspend fun <T> emOrdem(acao: suspend () -> T): T = escopo.async { operacao.withLock { acao() } }.await()

    /** [desde]: quantos pedidos de desligar havia no clique. Se chegou outro, sai sem tirar a pausa. */
    private suspend fun ligarAgora(desde: Int): String? {
        if (encerrado) return ROBO_FECHANDO
        if (seguradoPelaCopia()) return ROBO_RESTAURANDO
        impedimento()?.let { return naoLigou(it) }
        val atual = synchronized(estadoInterno) { rodada }
        if (atual != null && atual.trabalho.isActive && atual.fim == null) {
            // Já está rodando: só falta tirar a pausa que a dona está mandando tirar.
            val tirou = seNinguemDesligou(desde) {
                gravando {
                    // Um Desligar clicado antes e ainda na fila já gravou "desligado": este Ligar é mais novo.
                    if (!escolhido()) gravarEscolha()
                    if (ajustes.isPausedAsStored()) ajustes.paused = false
                }.also { if (it) desligarSuperado = desde }
            } ?: return null
            if (!tirou) return ROBO_NAO_GRAVOU
            publicar()
            return null
        }
        // Sobra de um robô que parou de tentar, ou de um que ainda não acabou de parar.
        if (!pararRodada()) return naoLigou(Licenca(false, ROBO_AINDA_PARANDO))
        pegarATrava()?.let { return naoLigou(Licenca(false, it)) }
        val gravou = seNinguemDesligou(desde) {
            gravando {
                ajustes.operationalEnabled = true
                ajustes.paused = false
                gravarEscolha()
            }.also { if (it) desligarSuperado = desde }
        } ?: run {
            // Desligaram entre a trava e a gravação: este Ligar desiste e não fica com a trava.
            soltarTrava()
            return null
        }
        if (!gravou) {
            calarJa()
            soltarTrava()
            publicar()
            return ROBO_NAO_GRAVOU
        }
        iniciar()
        publicar()
        return null
    }

    private suspend fun desligarAgora(): String? {
        val gravou = calarJa()
        val parou = pararRodada()
        if (parou) soltarTrava()
        publicar()
        return when {
            !parou -> ROBO_AINDA_PARANDO
            !gravou -> ROBO_DESLIGOU_SEM_GRAVAR
            else -> null
        }
    }

    /** A escolha "desligado" e a pausa, cada uma no seu arquivo: ao reabrir basta uma delas para o robô não voltar. */
    private fun calarJa(): Boolean {
        val escolha = gravando { check(escolhas.edit().putBoolean(DEIXAR_LIGADO, false).commit()) }
        val pausa = gravando { ajustes.paused = true }
        synchronized(estadoInterno) {
            recusado = null
            repeticao?.cancel()
            repeticao = null
        }
        publicar()
        return escolha && pausa
    }

    private fun gravando(gravar: () -> Unit): Boolean = try {
        gravar()
        true
    } catch (erro: Exception) {
        registrar(erro)
        false
    }

    /** Nulo quando nada impede de ligar. */
    private suspend fun impedimento(): Licenca? = when {
        recusa != null -> Licenca(false, recusa)
        ponte == null -> Licenca(false, ROBO_FALTA_PONTE)
        soUmContato && contatoGuardado() == null -> Licenca(false, ROBO_FALTA_CONTATO)
        else -> licenca().takeIf { !it.pode }
    }

    /** Na dúvida, não. */
    private suspend fun licenca(): Licenca = try {
        ativacao.podeLigar()
    } catch (cancelada: CancellationException) {
        throw cancelada
    } catch (erro: Exception) {
        registrar(erro)
        Licenca(false)
    }

    /** Na dúvida, não. */
    private fun podeResponder(): Boolean = try {
        ativacao.podeResponderAgora()
    } catch (erro: Exception) {
        registrar(erro)
        false
    }

    private fun pegarATrava(): String? {
        if (synchronized(estadoInterno) { trava } != null) return null
        val nova = try {
            pegarTrava() ?: return ROBO_OUTRO_LIGADO
        } catch (erro: Exception) {
            registrar(erro)
            return ROBO_NAO_DEU
        }
        synchronized(estadoInterno) { trava = nova }
        return null
    }

    private fun soltarTrava() {
        val velha = synchronized(estadoInterno) { trava.also { trava = null } }
        velha?.close()
    }

    private fun iniciar() {
        val nova = Rodada()
        // Lido uma vez só: o `--so` da ponte e o filtro do robô são o mesmo nome. Na versão de teste sem nome, não nasce.
        val contato = if (soUmContato) checkNotNull(contatoGuardado()) else null
        nova.contato = contato
        val base = checkNotNull(ponte)
        val comando = if (contato == null) base else base + listOf("--so", contato)
        nova.robo = Robo(
            db, ajustes, memoria, comando, ::guardar, tempos, contato, medir,
            sinal = { receber(nova, it) },
            permitido = { podeResponder().also { pode -> if (!pode) escopo.launch { pararPorAtivacao(nova) } } },
        )
        nova.trabalho = escopo.launch(start = CoroutineStart.LAZY) {
            val vigia = launch { vigiar(nova) }
            val fim = try {
                when (nova.robo.rodar()) {
                    FimDoRobo.SEM_PERMISSAO -> MotivoDoProblema.SEM_PERMISSAO
                    FimDoRobo.PONTE_CAIU -> MotivoDoProblema.SEM_VER_O_WHATSAPP
                    FimDoRobo.PONTE_RECUSOU -> MotivoDoProblema.PONTE_RECUSOU
                }
            } catch (cancelada: CancellationException) {
                throw cancelada
            } catch (erro: Throwable) {
                // Robô morto por qualquer motivo tem de aparecer na tela.
                registrar(erro)
                MotivoDoProblema.SEM_VER_O_WHATSAPP
            }
            vigia.cancel()
            // Só solta a trava quem ainda é o robô da vez: a sobra de um antigo não tira a do novo.
            val velha = synchronized(estadoInterno) {
                nova.fim = fim
                if (rodada === nova) trava.also { trava = null } else null
            }
            velha?.close()
            ajustarEnergia()
            publicar()
        }
        synchronized(estadoInterno) {
            recusado = null
            paradaDesde = null
            rodada = nova
        }
        nova.trabalho.start()
        ajustarEnergia()
    }

    /** Só depois de o robô acabar (com a ponte fechada) a rodada é esquecida: até lá não nasce outro. */
    private suspend fun pararRodada(): Boolean {
        val r = synchronized(estadoInterno) { rodada } ?: return true
        if (r.trabalho.isActive) {
            withTimeoutOrNull(prazos.pararMs) { r.robo.pararDeAtender(prazos.cancelarMs) }
            r.trabalho.cancel()
        }
        // Cancelado não é acabado: depois do cancel o trabalho já não está "ativo", mas o robô e a ponte podem estar vivos.
        if (withTimeoutOrNull(prazos.pararMs) { r.trabalho.join() } == null) {
            soltarQuandoAcabar(r)
            ajustarEnergia()
            publicar()
            return false
        }
        synchronized(estadoInterno) { rodada = null }
        ajustarEnergia()
        return true
    }

    /** O prazo estourou. Quando o robô enfim acabar, a trava sai sem depender de outro clique. */
    private fun soltarQuandoAcabar(r: Rodada) {
        if (r.aguardado) return
        r.aguardado = true
        escopo.launch {
            r.trabalho.join()
            operacao.withLock {
                if (synchronized(estadoInterno) { rodada !== r }) return@withLock
                synchronized(estadoInterno) { rodada = null }
                soltarTrava()
                ajustarEnergia()
                publicar()
            }
        }
    }

    /** Enquanto o robô roda: a pausa que ele mesmo põe e tira, o prazo da ponte, o não dormir e a ativação. */
    private suspend fun vigiar(r: Rodada) {
        var conferida = System.nanoTime()
        while (true) {
            delay(prazos.olharMs)
            // Erro aqui não pode cancelar o robô junto: ele morreria sem a tela dizer.
            try {
                // A leitura solta a pausa do limite da hora que já venceu.
                ajustes.paused
                ajustarEnergia()
                publicar()
            } catch (erro: Exception) {
                registrar(erro)
            }
            if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - conferida) < prazos.conferirAtivacaoMs) continue
            conferida = System.nanoTime()
            if (!licenca().pode) escopo.launch { pararPorAtivacao(r) }
        }
    }

    /** A ativação deixou de valer com o robô ligado: ele para, em vez de descartar mensagens e avisar a dona de cada uma. */
    private suspend fun pararPorAtivacao(r: Rodada) {
        operacao.withLock {
            if (synchronized(estadoInterno) { rodada !== r } || r.semAtivacao) return@withLock
            val licenca = licenca()
            r.semAtivacao = true
            if (pararRodada()) soltarTrava()
            // "Pode" aqui é a pergunta rápida discordando da completa: tenta de novo em vez de ficar calado.
            val volta = licenca.pode || licenca.tentarDeNovoSozinho
            synchronized(estadoInterno) { recusado = Licenca(false, licenca.motivo ?: ROBO_SEM_ATIVACAO, volta) }
            publicar()
            if (volta) repetirDepois()
        }
    }

    private fun receber(r: Rodada, sinal: SinalDaPonte) {
        synchronized(estadoInterno) {
            if (rodada !== r) return
            when (sinal) {
                SinalDaPonte.PRONTA -> {
                    r.pronta = true
                    r.jaEstevePronta = true
                    r.semPermissao = false
                }
                SinalDaPonte.CAIU -> r.pronta = false
                SinalDaPonte.SEM_PERMISSAO -> {
                    r.pronta = false
                    r.semPermissao = true
                }
                SinalDaPonte.MENSAGEM -> ultimaMensagem = agora()
            }
        }
        publicar()
    }

    private fun rodando(): Boolean = rodada.let { it != null && it.fim == null && it.trabalho.isActive }

    private fun ajustarEnergia(): Unit = synchronized(estadoInterno) {
        val querer = escolhas.getBoolean(NAO_DORMIR, false) && rodando()
        if (querer && !acordado) {
            acordado = energia.manter()
        } else if (!querer && acordado) {
            energia.soltar()
            acordado = false
        }
    }

    private fun publicar(): Unit = synchronized(estadoInterno) {
        val pedido = escolhido()
        val r = rodada
        val pausado = ajustes.isPausedAsStored()
        val motivo = when {
            !pedido -> null
            r?.fim != null -> r.fim
            r?.semPermissao == true -> MotivoDoProblema.SEM_PERMISSAO
            recusado != null -> MotivoDoProblema.NAO_LIGADO
            pausado -> if (ajustes.pausedOnlyForHourlyLimit()) MotivoDoProblema.LIMITE_DA_HORA else MotivoDoProblema.PAUSOU_SOZINHO
            r == null || r.pronta -> null
            r.jaEstevePronta || TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - r.iniciada) >= prazos.prontaMs ->
                MotivoDoProblema.SEM_VER_O_WHATSAPP
            // Ainda está ligando.
            else -> null
        }
        paradaDesde = if (motivo == null) null else paradaDesde ?: agora()
        publicado.value = EstadoDoMotor(
            pedido = pedido,
            // O "ouvinte ligado" é um só no programa inteiro: sem ele o motor não responde, e a tela não diz que responde.
            respondendo = pedido && rodando() && r?.pronta == true && !pausado && ajustes.operationalEnabled &&
                ajustes.listenerConnected,
            parada = motivo?.let {
                Parada(
                    it,
                    checkNotNull(paradaDesde),
                    desistiu = r?.fim != null,
                    detalhe = recusado?.motivo,
                    voltaSozinho = it == MotivoDoProblema.NAO_LIGADO && recusado?.tentarDeNovoSozinho == true,
                )
            },
            semDormirPedido = escolhas.getBoolean(NAO_DORMIR, false),
            acordado = acordado,
            ultimaMensagem = ultimaMensagem,
            avisos = avisos,
            travado = recusa != null,
            soUmContato = soUmContato,
            contato = if (soUmContato) contatoGuardado() else null,
            // No programa travado não há Ligar: a tela dele já diz que o robô não liga.
            desligadoPelaTroca = recusa == null && (escolhas.getBoolean(DESLIGADO_PELA_TROCA, false) || ligadoNoutraForma()),
        )
    }

    /**
     * O ponto único dos avisos à dona. A tela mostra na hora, grave o disco ou não. Se não gravar, lança: o robô então não os
     * dá por entregues.
     */
    private fun guardar(aviso: AvisoDoDono) {
        val frase = fraseDoAviso(aviso) ?: return
        val volta = trocaALinha(aviso)
        val gravou = synchronized(estadoInterno) {
            val novo = AvisoGuardado(agora(), frase)
            val recusado = soNaTela.remove(aviso)
            avisos = (avisos.filter { it !== recusado } + novo).takeLast(AVISOS_GUARDADOS)
            val texto = avisos.joinToString("\n") { "${it.quando} ${it.frase}" }
            escolhas.edit().putString(AVISOS, texto).commit().also { if (!it && volta) soNaTela[aviso] = novo }
        }
        publicar()
        check(gravou)
    }

    private fun lerAvisos(): List<AvisoGuardado> = escolhas.getString(AVISOS, "").orEmpty().split('\n').mapNotNull { linha ->
        val quando = linha.substringBefore(' ').toLongOrNull() ?: return@mapNotNull null
        AvisoGuardado(quando, linha.substringAfter(' '))
    }

    /** Só o tipo do erro: a mensagem de uma exceção pode trazer texto de cliente. */
    private fun registrar(erro: Throwable) {
        System.err.println("Barber: falha no robô (${erro.javaClass.simpleName})")
    }
}
