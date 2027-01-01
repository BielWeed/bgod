// O robô dentro da janela do computador: liga e desliga o [Robo] no mesmo processo e no mesmo banco das telas, com a ponte
// como filha, e conta o estado de verdade. "Respondendo" só com a ponte pronta, o robô rodando e sem pausa.
package ligacao

import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingSettings
import java.util.concurrent.TimeUnit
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

internal enum class MotivoDoProblema { SEM_VER_O_WHATSAPP, SEM_PERMISSAO, PAUSOU_SOZINHO, LIMITE_DA_HORA, PONTE_RECUSOU, NAO_LIGADO }

/** Por que o robô que a dona pediu não está respondendo. [desistiu]: ele parou de tentar sozinho. */
internal data class Parada(val motivo: MotivoDoProblema, val desde: Long, val desistiu: Boolean = false, val detalhe: String? = null)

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
)

/** O que a janela pede ao robô. Cada ação devolve a frase a mostrar quando não fez o que se pediu, ou nulo quando fez. */
internal interface RoboDaJanela {
    val estado: StateFlow<EstadoDoMotor>

    suspend fun ligar(): String?

    suspend fun desligar(): String?

    /**
     * Desliga (como [desligar]) e só volta com o robô parado e a ponte fechada: para quem vai mexer no banco, como a
     * restauração de uma cópia. Falso: ele ainda não acabou, não mexa.
     */
    suspend fun pararEEsperar(): Boolean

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
internal const val ROBO_NAO_DEU = "Não deu para ligar o robô neste computador. Ele continua desligado."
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
    val conferirAtivacaoMs: Long = 60_000,
)

private const val DEIXAR_LIGADO = "deixar_ligado"
private const val NAO_DORMIR = "nao_dormir"
private const val AVISOS = "avisos"
private const val AVISOS_GUARDADOS = 20

/**
 * Um por pasta de dados e por programa. Nunca há dois [Robo] ao mesmo tempo: as ações passam uma por vez por [operacao] e
 * um robô novo só nasce depois de o anterior acabar, com a ponte dele fechada.
 */
internal class MotorDoRobo(
    private val db: AppDatabase,
    context: Context,
    /** O comando inteiro da ponte, já com o aplicativo vigiado; nulo quando falta a peça. */
    private val ponte: List<String>?,
    /** A ativação: verdadeiro quando o robô pode ligar neste computador. */
    private val podeLigar: () -> Boolean,
    private val energia: Energia,
    /** Frase quando este programa não pode ligar o robô de jeito nenhum (a trava do WhatsApp de verdade). */
    private val recusa: String? = null,
    private val somente: String? = null,
    private val pegarTrava: () -> AutoCloseable? = TravaDoComputador::pegar,
    private val tempos: Tempos = Tempos(batimentoMs = 5_000),
    private val prazos: PrazosDoMotor = PrazosDoMotor(),
    private val agora: () -> Long = System::currentTimeMillis,
    private val medir: (String) -> Unit = {},
) : RoboDaJanela {
    private val ajustes = MessagingSettings(context)
    private val memoria = context.getSharedPreferences("ligacao", Context.MODE_PRIVATE)
    private val escolhas = context.getSharedPreferences("robo_do_computador", Context.MODE_PRIVATE)
    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Uma ação de ligar ou desligar por vez. */
    private val operacao = Mutex()

    /** Protege tudo o que segue. Nada que espere roda dentro dele. */
    private val estadoInterno = Any()
    private var rodada: Rodada? = null
    private var trava: AutoCloseable? = null
    private var encerrado = false
    private var recusado: String? = null
    private var paradaDesde: Long? = null
    private var acordado = false
    private var ultimaMensagem: Long? = null
    private var avisos = lerAvisos()

    private val publicado = MutableStateFlow(EstadoDoMotor())
    override val estado: StateFlow<EstadoDoMotor> = publicado.asStateFlow()

    init {
        publicar()
    }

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
    }

    override suspend fun ligar(): String? = emOrdem { ligarAgora() }

    override suspend fun desligar(): String? = emOrdem { desligarAgora() }

    override suspend fun pararEEsperar(): Boolean = emOrdem {
        desligarAgora()
        synchronized(estadoInterno) { rodada == null }
    }

    override fun pedirParaDesligar() {
        calarJa()
        escopo.launch { operacao.withLock { desligarAgora() } }
    }

    override suspend fun tentarDeNovo(): String? = emOrdem {
        val r = synchronized(estadoInterno) { rodada }
        if (r != null && r.fim == null && r.trabalho.isActive && !ajustes.isPausedAsStored()) ROBO_JA_TENTANDO else ligarAgora()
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
    suspend fun religarSeEscolhido(): Unit = emOrdem {
        if (encerrado || !escolhas.getBoolean(DEIXAR_LIGADO, false) || synchronized(estadoInterno) { rodada } != null) return@emOrdem
        if (!ajustes.operationalEnabled || (ajustes.paused && !ajustes.pausedOnlyForHourlyLimit())) {
            publicar()
            return@emOrdem
        }
        // Abrir o programa não pode quebrar por causa do robô.
        val motivo = try {
            impedimento() ?: pegarATrava()
        } catch (erro: Exception) {
            registrar(erro)
            ROBO_NAO_DEU
        }
        if (motivo == null) iniciar() else synchronized(estadoInterno) { recusado = motivo }
        publicar()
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

    private suspend fun ligarAgora(): String? {
        if (encerrado) return ROBO_FECHANDO
        impedimento()?.let { return it }
        val atual = synchronized(estadoInterno) { rodada }
        if (atual != null && atual.trabalho.isActive && atual.fim == null) {
            // Já está rodando: só falta tirar a pausa que a dona está mandando tirar.
            if (ajustes.isPausedAsStored() && !gravando { ajustes.paused = false }) return ROBO_NAO_GRAVOU
            publicar()
            return null
        }
        // Sobra de um robô que parou de tentar.
        if (!pararRodada()) return ROBO_AINDA_PARANDO
        pegarATrava()?.let { return it }
        val gravou = gravando {
            ajustes.operationalEnabled = true
            ajustes.paused = false
            check(escolhas.edit().putBoolean(DEIXAR_LIGADO, true).commit())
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
        synchronized(estadoInterno) { recusado = null }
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

    private fun impedimento(): String? = when {
        recusa != null -> recusa
        ponte == null -> ROBO_FALTA_PONTE
        !ativado() -> ROBO_SEM_ATIVACAO
        else -> null
    }

    /** Na dúvida, não. */
    private fun ativado(): Boolean = try {
        podeLigar()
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
        nova.robo = Robo(
            db, ajustes, memoria, checkNotNull(ponte), ::guardar, tempos, somente, medir,
            sinal = { receber(nova, it) },
            permitido = { ativado().also { pode -> if (!pode) escopo.launch { pararPorAtivacao(nova) } } },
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
            synchronized(estadoInterno) { nova.fim = fim }
            soltarTrava()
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
            if (withTimeoutOrNull(prazos.pararMs) { r.trabalho.join() } == null) return false
        }
        synchronized(estadoInterno) { rodada = null }
        ajustarEnergia()
        return true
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
            if (!ativado()) escopo.launch { pararPorAtivacao(r) }
        }
    }

    private suspend fun pararPorAtivacao(r: Rodada) = operacao.withLock {
        if (synchronized(estadoInterno) { rodada !== r } || !pararRodada()) return@withLock
        soltarTrava()
        synchronized(estadoInterno) { recusado = ROBO_SEM_ATIVACAO }
        publicar()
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
        val pedido = escolhas.getBoolean(DEIXAR_LIGADO, false)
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
            respondendo = pedido && rodando() && r?.pronta == true && !pausado && ajustes.operationalEnabled,
            parada = motivo?.let {
                Parada(it, checkNotNull(paradaDesde), desistiu = r?.fim != null, detalhe = recusado)
            },
            semDormirPedido = escolhas.getBoolean(NAO_DORMIR, false),
            acordado = acordado,
            ultimaMensagem = ultimaMensagem,
            avisos = avisos,
        )
    }

    /** O ponto único dos avisos à dona. Se não gravar, lança: o robô então não os dá por entregues. */
    private fun guardar(aviso: AvisoDoDono) {
        val frase = fraseDoAviso(aviso) ?: return
        synchronized(estadoInterno) {
            val novos = (avisos + AvisoGuardado(agora(), frase)).takeLast(AVISOS_GUARDADOS)
            check(escolhas.edit().putString(AVISOS, novos.joinToString("\n") { "${it.quando} ${it.frase}" }).commit())
            avisos = novos
        }
        publicar()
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
