package ligacao

import android.content.SharedPreferences
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.OutboxSend
import com.barberflow.app.conversation.isClearYes
import com.barberflow.app.conversation.menuOptionNumber
import com.barberflow.app.conversation.smallTalkReply
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.messaging.AlertSignal
import com.barberflow.app.messaging.ConversationBinding
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.OPERATIONAL_MAX_RETRY_DELAY_MS
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.OperationalQuotaResult
import com.barberflow.app.messaging.OwnerNotice
import com.barberflow.app.messaging.SendResult
import com.barberflow.app.messaging.deliverOperationalReply
import com.barberflow.app.messaging.hasVisibleContent
import com.barberflow.app.messaging.isNonTextBody
import com.barberflow.app.messaging.safeTake
import com.barberflow.app.messaging.sha256Hex
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Depois do aperto o cliente ainda tem de receber, ler e responder: um número (ou um "sim") escrito antes disso respondia
 * à lista anterior, não ao que o robô acabou de mandar. Um segundo é menos do que uma pessoa leva e mais que o toque dobrado.
 */
private const val FOLGA_DEPOIS_DO_APERTO_MS = 1_000L

internal data class Tempos(
    /** Espera pelas outras mensagens da mesma pessoa depois que a primeira aparece. Sai da janela de 5,5 s do aviso. */
    val juntarMs: Long = 250,
    /** Um aviso por vez fica na tela: quanto uma mensagem espera a vez dela antes de o robô desistir. */
    val aparecerMs: Long = 60_000,
    /** O aviso fica uns 6 s na tela: passado isto desde que apareceu, não dá mais tempo de escrever a resposta nele. */
    val janelaMs: Long = 5_000,
    /** A ponte sempre responde um pedido; passado isto, o resultado é incerto. */
    val resultadoMs: Long = 90_000,
    /** Aviso que já existia quando a ponte ligou e é mais velho que isto não é respondido. */
    val antigaMs: Long = 5_000,
    /** De quanto em quanto o robô confere, com o pedido na ponte, se ele ainda pode sair. */
    val conferirMs: Long = 100,
    /** Espera antes de religar a ponte; o tamanho da lista é o limite de quedas seguidas. */
    val reiniciosMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 16_000),
    /** Ponte que ficou pronta por este tempo zera a contagem de quedas. */
    val estavelMs: Long = 60_000,
    /** Ver [FOLGA_DEPOIS_DO_APERTO_MS]. */
    val folgaDoApertoMs: Long = FOLGA_DEPOIS_DO_APERTO_MS,
    /** Mensagens perdidas chegam uma atrás da outra: passado isto sem outra, viram um aviso só ao dono. */
    val juntarVelhasMs: Long = 1_000,
    /**
     * Aviso que some sem outro mais novo da mesma pessoa: quanto o robô espera pelo novo antes de concluir que o dono
     * assumiu. O WhatsApp troca o aviso, e a leitura da lista do Windows leva de 2 a 4 s.
     */
    val trocaMs: Long = 6_000,
    /** Mensagem não lida que some a esta distância de uma resposta nossa à pessoa: pode ter ido junto, o dono é avisado. */
    val juntoDaRespostaMs: Long = 5_000,
    /** Por quanto tempo outro sumiço sem aparecer da mesma pessoa não gera aviso, se ela não aparecer na tela antes. */
    val sumidaAvisadaValeMs: Long = 30 * 60_000L,
    /**
     * De quanto em quanto se pergunta à ponte se ela ainda lê pedidos; zero não pergunta (o programa de linha de comando).
     * Ver [LigacaoComAPonte].
     */
    val batimentoMs: Long = 0,
    /** Perguntas seguidas sem nenhuma linha de volta até a ponte ser dada por travada. */
    val batimentosPerdidos: Int = 4,
)

/** O que o robô conta de si a quem mostra o estado na tela. [MENSAGEM]: chegou um aviso do WhatsApp agora. */
internal enum class SinalDaPonte { PRONTA, CAIU, SEM_PERMISSAO, MENSAGEM }

/**
 * Os dois relógios da marca de "já avisada". O de parede pode ser acertado a qualquer hora; o corrido só anda. A marca só
 * vale com o prazo aberto nos dois: na dúvida, o dono é avisado de novo.
 */
internal class Relogios(
    val parede: () -> Long = System::currentTimeMillis,
    val corrido: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
)

/**
 * Quem é a pessoa: o aviso do Windows só traz o nome. Duas pessoas com o mesmo nome viram a mesma conversa; isso é um
 * risco conhecido, sem solução decidida.
 */
internal fun identidadeDoAviso(nome: String): String = "wa:" + sha256Hex(nome)

/** Uma mensagem que a ponte contou, enquanto o `id` dela não terminou. */
internal class Aviso(val id: Int, val win: Long, val quando: Long, val de: String, val texto: String) {
    /** Zero = ainda não apareceu na tela; senão, a ordem em que apareceu. */
    var apareceuEm = 0
    var apareceuAs = 0L
    var emLote = false
    var prazo: Job? = null

    /** Já passou pelo descarte antes de o motor rodar: não passa de novo, para não desfazer a pergunta que ele repetir. */
    var jaLargada = false

    /** O mesmo aviso, mesmo que a ponte reinicie (o `id` não serve para isso). */
    val chave = "$win|$quando"

    /** O pedido desta pessoa teve um fim que já foi contado a quem precisava saber. */
    var atendida = false

    @Volatile var sumiu = false
    var sumiuEm = 0L

    /** Há aviso mais novo da mesma pessoa na tela ou na fila: este, se sumir, foi trocado por ele, não abandonado. */
    @Volatile var substituido = false

    /** O prazo para aparecer o aviso novo que explique o sumiço. */
    var espera: Job? = null

    /** Já teve `resp` ou `ignorar` (ou sumiu): nada mais se pede sobre este `id`. */
    @Volatile var fechado = false
}

/**
 * "Mais novo" num lugar só: pelo número que o Windows dá a cada aviso, nunca pela ordem em que a ponte leu (`id`), porque o
 * Windows às vezes mostra um número antes do anterior. [este] só é certamente mais velho que [que] com número menor E hora
 * não posterior. Sem número, com número repetido, ou com número e hora discordando (o Windows recomeçou a contar), fica a
 * dúvida, e a dúvida conta como mais novo: o robô pergunta de novo, não marca.
 */
internal fun podeSerMaisNovo(este: Aviso, que: Aviso): Boolean =
    este !== que && !(este.win > 0 && que.win > 0 && este.win < que.win && este.quando <= que.quando)

/** "1" ou "sim": o que confirma um resumo, e o que não muda nada do combinado quando se perde. */
private fun umOuSim(texto: String) = menuOptionNumber(texto) == 1 || isClearYes(texto)

/**
 * O que não conta como pedido quando se perde junto: o "obrigado" e a figurinha que a pessoa mandou DEPOIS do próprio "1" ou
 * "sim" (a mesma regra do celular, em `forgetSentBeforeUnanswered`). Antes dele, ou sem ele, contam.
 */
internal fun cortesiasDepoisDoSim(soltos: Collection<Aviso>): Set<Aviso> = soltos.groupBy { it.de }.values.flatMap { dele ->
    val emOrdem = dele.sortedWith(compareBy<Aviso> { it.quando }.thenBy { it.win })
    val sim = emOrdem.indexOfLast { umOuSim(it.texto) }
    if (sim < 0) emptyList() else emOrdem.drop(sim + 1).filter { it.texto == "Figurinha" || smallTalkReply(it.texto) != null }
}.toSet()

/** Para escolher o último entre vários avisos: o número do Windows; a hora desempata quando ele falta. */
private val POR_CHEGADA = compareBy<Aviso>({ it.win }, { it.quando })

/**
 * [numerosDescartados]: números que o robô não usou porque o cliente os escreveu sem ter visto a pergunta.
 * [repetirPergunta]: há número ou "sim" cedo demais, que o motor deve responder repetindo o resumo em vez de marcar.
 */
internal class Escolhidos(val eventos: List<OperationalEvent>, val numerosDescartados: Int, val repetirPergunta: Boolean)

/**
 * Quais mensagens da pessoa vão para o motor. [respondidoEm] é a hora do aperto do botão na última resposta que saiu para
 * ela: um número escrito antes disso (ou atrás de outro texto ainda sem resposta) escolheria numa lista que o cliente não
 * viu. Número dentro da folga depois do aperto, e "sim" até a prova do envio ([provaEm], a hora que o motor compara),
 * pedem a pergunta de novo. [noResumo]: a conversa espera a confirmação. [resumoSemProva]: o resumo pode ter saído, mas o
 * motor não tem como repeti-lo para um número.
 */
internal fun eventosDoLote(
    lote: List<Aviso>,
    respondidoEm: Long,
    provaEm: Long = 0,
    folgaMs: Long = 0,
    resumoSemProva: Boolean = false,
    noResumo: Boolean = false,
): Escolhidos {
    var haTextoSemResposta = false
    var descartados = 0
    var repetir = false
    val fimDaFolga = respondidoEm + folgaMs
    val eventos = lote.mapNotNull { aviso ->
        val corpo = aviso.texto
        if (!hasVisibleContent(corpo) || corpo.length > MAIOR_MENSAGEM) return@mapNotNull null
        val midia = isNonTextBody(corpo, own = false) || midiaDoWindows(corpo) != null
        var entregue = corpo
        if (!midia) {
            val opcao = menuOptionNumber(corpo)
            val numero = opcao != null
            val cedo = numero && aviso.quando <= fimDaFolga
            if (numero && (haTextoSemResposta || aviso.quando <= respondidoEm || (cedo && resumoSemProva))) {
                descartados++
                return@mapNotNull null
            }
            // Empate no mesmo milésimo da prova: pergunta de novo.
            if (cedo || (isClearYes(corpo) && aviso.quando <= maxOf(provaEm, fimDaFolga))) repetir = true
            // Só o "1" o motor sabe repetir sem agir; outro número no resumo voltaria ou sairia dele. Ver [PEDE_A_ESCOLHA_DE_NOVO].
            if (cedo && noResumo && opcao != 1) entregue = PEDE_A_ESCOLHA_DE_NOVO
            haTextoSemResposta = true
        }
        OperationalEvent("pc:${aviso.chave}", entregue, aviso.quando, own = false, media = midia)
    }.takeLast(MAIOR_LOTE)
    return Escolhidos(eventos, descartados, repetir)
}

/**
 * Vai para o motor no lugar de um número cedo demais no resumo (o toque dobrado em "2"): não é número nem "sim", então ele
 * pede a escolha de novo e não marca, não volta e não sai do resumo. O texto de cliente não é gravado pelo motor.
 */
private const val PEDE_A_ESCOLHA_DE_NOVO = "?"

/** No aviso de grupo o texto começa com quem escreveu: "autor", um caractere invisível (U+200E) e dois pontos. */
private val AUTOR_DE_GRUPO = Regex("^[^\\n\\r]{1,80}?\u200E: ")

private const val MAIOR_MENSAGEM = 4096
private const val MAIOR_LOTE = 25
private const val MAIOR_MEMORIA = 500

/** O motivo que o motor reconhece como corrida normal: não conta como defeito e não pausa o robô. */
private const val NOTIFICACAO_INDISPONIVEL = "Notificação indisponível"

/** Motivos de `nao_enviado` de aviso vencido, que saiu da tela, que o dono está usando ou cujo pedido o robô cancelou. */
private val AVISO_VENCIDO = setOf(
    "o aviso saiu da lista antes da resposta",
    "o aviso saiu da tela antes da resposta",
    "o aviso nao existe mais",
    "o aviso nao apareceu na tela",
    "alguem esta escrevendo no aviso",
    "cancelado",
)

/** `nao_enviado` que pode ser o WhatsApp trocando o aviso: vale uma tentativa no mais novo da mesma pessoa. */
private val PODE_SER_TROCA = setOf(
    "o aviso saiu da lista antes da resposta",
    "o aviso saiu da tela antes da resposta",
    "o aviso nao existe mais",
)

private class EnvioIncerto : RuntimeException("envio incerto")

/** O motor do Barber Flow ligado à ponte. Uma instância por pasta de dados, rodada uma vez. */
internal class Robo(
    private val db: AppDatabase,
    private val ajustes: MessagingSettings,
    /** O que o programa lembra entre execuções (só identificadores). */
    private val memoria: SharedPreferences,
    private val comando: List<String>,
    private val avisos: AvisosAoDono,
    private val tempos: Tempos = Tempos(),
    /** Contato de teste: com ele, tudo o que não for exatamente deste nome é ignorado antes do motor. */
    private val somente: String? = null,
    /**
     * Uma linha por resposta, "tempo resultado": do aperto à prova, só números e o tipo, sem nome nem texto.
     * Antes dela, "longo letras" quando a resposta passou de 768.
     */
    private val medir: (String) -> Unit = {},
    private val relogios: Relogios = Relogios(),
    /** Chamado na fila do robô: não pode demorar nem lançar. */
    private val sinal: (SinalDaPonte) -> Unit = {},
    /**
     * A ativação, conferida antes de cada lote ir ao motor e antes de cada pedido de resposta, com o robô já ligado. Falso:
     * nada entra na agenda e nada sai. Chamada com frequência e de linhas diferentes: tem de ser rápida e não lançar.
     */
    private val permitido: () -> Boolean = { true },
) {
    /** Tudo o que mexe no estado desta classe roda numa fila só. */
    private val fila = Dispatchers.Default.limitedParallelism(1)

    /** Uma pessoa por vez no motor, na ordem em que os avisos apareceram. */
    private val vez = Mutex()
    private val inicio = System.currentTimeMillis()

    /** Ver [pararDeAtender]. */
    @Volatile private var parando = false

    /** O pedido que está na ponte passou do tempo de espera de quem está parando: pede-se para não apertar. */
    @Volatile private var desistindo = false
    private val respondidoEm = HashMap<String, Long>()

    /** Por conversa, o "1" ou "sim" que mexeu na agenda; e as chaves que já não devem aviso de "lida depois". Só na memória. */
    private val mexeuNaAgenda = HashMap<String, Aviso>()
    private val semAvisoDeAtraso = HashSet<String>()

    /** Mensagens que o robô calou por parecerem foto e de que o dono já foi avisado. Só na memória. */
    private val avisadasComoFoto = HashSet<String>()

    /** Confirmações de que o dono já foi avisado. */
    private val avisadas = MemoriaCurta(memoria, "confirmacoes_avisadas_em_ordem", MAIOR_MEMORIA)

    /** Ver [desbloqueioPelaMetade]: "conversa hora-do-desbloqueio" de que o dono já foi avisado. */
    private val avisadasPelaMetade = MemoriaCurta(memoria, "desbloqueios_pela_metade", MAIOR_MEMORIA)

    /** Mensagens que já tiveram um fim: relidas depois de um reinício, não viram aviso nem resposta. */
    private val tratadas = MemoriaCurta(memoria, "mensagens_tratadas", MAIOR_MEMORIA)

    /** Mensagens abertas quando a ponte caiu, à espera de a próxima dizer se ainda estão na lista do Windows. */
    private val perdidas = LinkedHashSet<String>()

    /** Lotes que estão com o motor ("conversa chave"): o que sobrar aqui ao abrir foi o programa que morreu no meio. */
    private val emAndamento = MemoriaCurta(memoria, "mensagens_em_andamento", MAIOR_MEMORIA)

    /** Marcas de [emAndamento] que o motor já tinha visto: ele não responde de novo, o dono precisa saber. */
    private val interrompidas = LinkedHashSet<String>()
    private var aJuntar: Job? = null

    /**
     * "conversa parede corrido": de quem o dono já soube que sumiu sem aparecer, e quando. Sai no prazo, quando uma mensagem
     * da pessoa aparece na tela ou quando o robô consegue responder a ela.
     */
    private val avisadasSemResposta = MemoriaCurta(memoria, "sumidas_ja_avisadas", MAIOR_MEMORIA)

    /** As que ainda esperam o aviso, que sai um só para todas: Central limpa ou WhatsApp fechado tiram tudo de uma vez. */
    private val sumidasAAvisar = MemoriaCurta(memoria, "sumidas_a_avisar", MAIOR_MEMORIA)
    private var aJuntarSumidas: Job? = null

    /** Pessoas com resposta comum que não saiu (ou sem prova), até sair outra ou não restar aviso delas. */
    private val semEntrega = LinkedHashMap<String, MotivoSemResposta>()

    /** A mesma lista no disco, "conversa MOTIVO", sem nome nem texto: é o aviso do programa que morrer antes de dá-lo. */
    private val semEntregaGravada = MemoriaCurta(memoria, "respostas_sem_entrega", MAIOR_MEMORIA)

    /** Só para mexer na fila de saída: nunca envia. */
    private val motorParado = OperationalMessageProcessor(
        db = db,
        adapter = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                SendResult.Unavailable(NOTIFICACAO_INDISPONIVEL)
        },
        enabled = { false },
        settings = ajustes,
    )

    private fun agora() = System.currentTimeMillis()

    /**
     * Antes de cancelar o robô: nenhum lote novo vai ao motor, e só volta quando o que está com ele termina (a gravação e o
     * pedido na ponte). Cancelar no meio desfaria a gravação. Sem volta: depois disto este robô não atende mais.
     *
     * Passados [cancelarDepoisMs] com o pedido ainda na ponte, manda `cancelar`: antes do aperto nada sai (e o dono é
     * avisado); depois do aperto a ponte dá a prova em poucos segundos.
     */
    suspend fun pararDeAtender(cancelarDepoisMs: Long) {
        parando = true
        if (withTimeoutOrNull(cancelarDepoisMs) { vez.withLock {} } != null) return
        desistindo = true
        vez.withLock {}
    }

    /** Roda até ser cancelado ou até não dar mais para continuar. */
    suspend fun rodar(): FimDoRobo = withContext(fila) {
        var quedas = 0
        ajustes.setListenerConnected(false)
        recuperarInterrompidas()
        while (true) {
            recolherPendentes()
            val ponte = umaPonte()
            if (ponte.semPermissao) return@withContext parar(FimDoRobo.SEM_PERMISSAO)
            // Recusa de partida (nome do aplicativo sem o contato de teste): tentar de novo daria a mesma resposta.
            if (ponte.recusada) return@withContext parar(FimDoRobo.PONTE_RECUSOU)
            if (ponte.prontaPorMs >= tempos.estavelMs) quedas = 0
            if (quedas >= tempos.reiniciosMs.size) return@withContext parar(FimDoRobo.PONTE_CAIU)
            delay(tempos.reiniciosMs[quedas++])
        }
        @Suppress("UNREACHABLE_CODE")
        error("inalcançável")
    }

    private suspend fun recuperarInterrompidas() {
        // Primeiro os avisos que já se sabem devidos: cada um leva junto a marca da mensagem da mesma conversa.
        recolherPendentes()
        avisarSemEntregaGravada()
        avisarSumidas()
        for (marca in emAndamento.todos()) {
            val chave = marca.substringAfter(' ')
            if (db.dao().inboundEventCount("pc:$chave") > 0) {
                interrompidas.add(marca)
            } else {
                // O motor nem viu: segue como as que estavam abertas numa queda da ponte.
                perdidas.add(chave)
                // Só se guardou o número dela: o texto é desconhecido.
                largouSemLer(marca.substringBefore(' '), chave, null)
                emAndamento.tirar(listOf(marca))
            }
        }
    }

    /** Resposta que falhou numa execução anterior, e o programa fechou antes de o aviso sair. */
    private suspend fun avisarSemEntregaGravada() {
        for (item in semEntregaGravada.todos()) {
            val motivo = enumValues<MotivoSemResposta>().firstOrNull { it.name == item.substringAfter(' ') }
            if (motivo != null && !avisar(AvisoDoDono.SemResposta(motivo))) continue
            semEntregaGravada.tirar(listOf(item))
            largarMarcas(item.substringBefore(' '))
        }
    }

    private fun lembrarSemEntrega(de: String, motivo: MotivoSemResposta) {
        esquecerSemEntrega(de)
        semEntrega[de] = motivo
        semEntregaGravada.guardar(listOf("${identidadeDoAviso(de)} ${motivo.name}"))
    }

    private fun esquecerSemEntrega(de: String) {
        semEntrega.remove(de)
        val conversa = identidadeDoAviso(de)
        semEntregaGravada.tirar(semEntregaGravada.todos().filter { it.substringBefore(' ') == conversa })
    }

    /** Só sai da memória e do disco depois de o aviso sair de verdade: recusado agora, é tentado de novo. */
    private fun avisarSemEntrega(de: String) {
        val motivo = semEntrega[de] ?: return
        if (avisar(AvisoDoDono.SemResposta(motivo))) esquecerSemEntrega(de)
    }

    private fun interrompida(chave: String) = interrompidas.any { it.substringAfter(' ') == chave }

    private suspend fun parar(motivo: FimDoRobo): FimDoRobo {
        recolherPendentes()
        avisarPerdidas()
        avisarSumidas()
        avisar(AvisoDoDono.PonteParou(motivo))
        return motivo
    }

    private class FimDaPonte(val semPermissao: Boolean, val prontaPorMs: Long, val recusada: Boolean = false)

    /** Uma execução da ponte, do começo ao fim. Os `id` dela só valem aqui. */
    private inner class Sessao(val ligacao: LigacaoComAPonte, val escopo: CoroutineScope) {
        @Volatile var viva = true
        var semPermissao = false
        var prontaDesde: Long? = null
        var ordem = 0
        val avisosAbertos = LinkedHashMap<Int, Aviso>()
        val atendendo = HashSet<String>()
        val pedidos = ConcurrentHashMap<Int, CompletableDeferred<DaPonte.Resultado>>()

        fun pedir(aviso: Aviso, texto: String): CompletableDeferred<DaPonte.Resultado> {
            val resposta = CompletableDeferred<DaPonte.Resultado>()
            aviso.fechado = true
            pedidos[aviso.id] = resposta
            ligacao.responder(aviso.id, texto)
            // A ponte pode ter caído entre o portão e este registro.
            if (!viva) resposta.complete(caiu(aviso.id))
            return resposta
        }

        fun encerrar() {
            if (!viva) return
            viva = false
            aJuntar?.cancel()
            aJuntarSumidas?.cancel()
            // Antes de soltar quem espera: com o ouvinte desligado o motor não queima mensagem nenhuma.
            ajustes.setListenerConnected(false)
            sinal(SinalDaPonte.CAIU)
            val cortesias = cortesiasDepoisDoSim(avisosAbertos.values.filter { !it.emLote })
            avisosAbertos.values.forEach {
                it.prazo?.cancel()
                it.espera?.cancel()
                // As que já estão com o motor se resolvem quando ele largar.
                if (!it.emLote) {
                    perdidas.add(it.chave)
                    if (it !in cortesias) largar(this, it)
                }
            }
            pedidos.forEach { (id, resposta) -> resposta.complete(caiu(id)) }
        }
    }

    private fun caiu(id: Int) = DaPonte.Resultado(id, "caiu")

    private suspend fun umaPonte(): FimDaPonte {
        val ligacao = try {
            LigacaoComAPonte(comando, tempos.batimentoMs, tempos.batimentosPerdidos)
        } catch (erro: IOException) {
            registrar(erro)
            return FimDaPonte(semPermissao = false, prontaPorMs = 0)
        }
        var sessao: Sessao? = null
        var codigo = -1
        try {
            coroutineScope {
                val atual = Sessao(ligacao, this).also { sessao = it }
                for (acontecimento in ligacao.chegaram) tratar(atual, acontecimento)
                atual.encerrar()
            }
        } finally {
            sessao?.encerrar()
            semEntrega.keys.toList().forEach { avisarSemEntrega(it) }
            withContext(NonCancellable + Dispatchers.IO) { codigo = ligacao.fechar() }
        }
        val desde = sessao?.prontaDesde
        return FimDaPonte(
            semPermissao = sessao?.semPermissao == true || codigo == CODIGO_SEM_PERMISSAO,
            prontaPorMs = if (desde == null) 0 else TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - desde),
            recusada = desde == null && codigo == CODIGO_RECUSA,
        )
    }

    private fun tratar(sessao: Sessao, acontecimento: DaPonte) {
        when (acontecimento) {
            DaPonte.Pronto -> {
                sessao.prontaDesde = System.nanoTime()
                ajustes.setListenerConnected(true)
                sinal(SinalDaPonte.PRONTA)
                // A ponte já releu a lista inteira: o que não voltou foi lido ou apagado sem o robô saber o que era.
                juntarPerdidas(sessao)
                juntarSumidas(sessao)
            }
            DaPonte.SemPermissao -> {
                sessao.semPermissao = true
                sinal(SinalDaPonte.SEM_PERMISSAO)
            }
            is DaPonte.Mensagem -> chegou(sessao, acontecimento)
            is DaPonte.Apareceu -> sessao.avisosAbertos[acontecimento.id]?.let {
                if (it.apareceuEm == 0) {
                    it.apareceuEm = ++sessao.ordem
                    it.apareceuAs = agora()
                    // O dono pode tê-la visto e respondido à mão: o próximo sumiço dela volta a avisar.
                    esquecerAvisada(listOf(identidadeDoAviso(it.de)))
                    atender(sessao, it.de)
                }
            }
            is DaPonte.Sumiu -> sessao.avisosAbertos[acontecimento.id]?.let { sumiu(sessao, it) }
            is DaPonte.Resultado -> sessao.pedidos.remove(acontecimento.id)?.complete(acontecimento)
            is DaPonte.Ilegivel -> ilegivel(sessao, acontecimento)
            is DaPonte.Longo -> registrarLongo(acontecimento.letras)
        }
    }

    private fun chegou(sessao: Sessao, m: DaPonte.Mensagem) {
        // Fora do contato de teste, e grupo: saem antes de qualquer registro de nome ou texto.
        if ((somente != null && m.de != somente) || AUTOR_DE_GRUPO.containsMatchIn(m.texto)) {
            sessao.ligacao.ignorar(m.id)
            return
        }
        if (!m.antiga) sinal(SinalDaPonte.MENSAGEM)
        val aviso = Aviso(m.id, m.win, m.quando, m.de, m.texto)
        sessao.avisosAbertos[m.id] = aviso
        perdidas.remove(aviso.chave)
        if (interrompida(aviso.chave)) {
            fechar(sessao, aviso)
            return
        }
        if (m.antiga) {
            val tratada = tratadas.contem(aviso.chave)
            // Chegou com o programa fechado ou a ponte caída, e já passou da hora de responder.
            if (tratada || agora() - m.quando > tempos.antigaMs) {
                if (!tratada) {
                    perdidas.add(aviso.chave)
                    juntarPerdidas(sessao)
                    largar(sessao, aviso)
                }
                fechar(sessao, aviso)
                return
            }
        }
        rever(sessao, aviso.de)
        aviso.prazo = sessao.escopo.launch {
            delay(tempos.aparecerMs)
            // Na vez do motor: um resumo saindo agora gravaria a hora dele depois do descarte e o desfaria.
            vez.withLock {
                if (!aviso.emLote && aviso.apareceuEm == 0) {
                    largouSemLer(aviso)
                    fechar(sessao, aviso)
                    ajustes.diagnostic("Mensagem não apareceu na tela; o robô não respondeu")
                    avisar(AvisoDoDono.SemResposta(MotivoSemResposta.NAO_APARECEU))
                    conferirSemResposta(sessao, aviso.de)
                }
            }
        }
    }

    private fun marca(aviso: Aviso) = "${identidadeDoAviso(aviso.de)} ${aviso.chave}"

    private fun sumiu(sessao: Sessao, aviso: Aviso) {
        if (aviso.sumiu) return
        aviso.sumiu = true
        aviso.fechado = true
        aviso.sumiuEm = agora()
        aviso.prazo?.cancel()
        // Se o programa morrer antes de se saber se foi troca, a próxima abertura avisa o dono.
        emAndamento.guardar(listOf(marca(aviso)))
        rever(sessao, aviso.de)
    }

    /**
     * O WhatsApp troca o aviso: tira o antigo quando chega o novo. Com um mais novo da pessoa, o texto do que sumiu segue
     * no lote dela (só não serve para responder). Sem nenhum, espera um pouco pelo novo antes de dar por abandonado.
     */
    private fun rever(sessao: Sessao, de: String) {
        if (!sessao.viva) return
        val dela = sessao.avisosAbertos.values.filter { it.de == de }
        dela.forEach { aviso ->
            aviso.substituido = dela.any { !it.sumiu && podeSerMaisNovo(it, aviso) }
            if (!aviso.sumiu || aviso.substituido || aviso.emLote) {
                aviso.espera?.cancel()
                aviso.espera = null
            } else if (aviso.espera == null) {
                aviso.espera = sessao.escopo.launch {
                    delay((aviso.sumiuEm + tempos.trocaMs - agora()).coerceAtLeast(0))
                    vez.withLock { abandonar(sessao, de, aviso.sumiuEm) }
                }
            }
        }
    }

    /** Passou o prazo sem mensagem mais nova: o dono assumiu a conversa. Chamado com a vez do motor. */
    private suspend fun abandonar(sessao: Sessao, de: String, desde: Long) {
        if (!sessao.viva) return
        fun mortos() = sessao.avisosAbertos.values.filter { it.de == de && it.sumiu && !it.substituido && !it.emLote }
        val candidatos = mortos()
        // Um sumiço mais recente tem o próprio prazo, que resolve todos juntos.
        if (candidatos.isEmpty() || candidatos.any { it.sumiuEm > desde }) return
        val conversa = identidadeDoAviso(de)
        val naoLidos = candidatos.filter { db.dao().inboundEventCount("pc:${it.chave}") == 0 }
        // Durante as consultas pode ter chegado o aviso novo.
        if (!sessao.viva || candidatos.any { it.substituido }) return
        naoLidos.forEach { largouSemLer(it) }
        // A lida depois do horário tem aviso próprio: não conta duas vezes.
        val juntoDaNossa = respondidoEm[conversa]
            ?.let { apertou -> naoLidos.filter { !lidaDepois(it) && abs(it.sumiuEm - apertou) <= tempos.juntoDaRespostaMs } }
            .orEmpty()
        val comNossaResposta = juntoDaNossa.size
        // O que nunca apareceu na tela o dono não viu por aqui: ninguém "leu e assumiu". Sem os que já têm aviso próprio.
        val nuncaApareceu = naoLidos.any { it.apareceuEm == 0 && !lidaDepois(it) && it !in juntoDaNossa }
        naoLidos.forEach { avisarSeLidaDepois(it) }
        // Parado pelo dono, é ele quem está cuidando.
        val devido = nuncaApareceu && ajustes.operationalEnabled && !ajustes.isPausedAsStored() && !avisadaHaPouco(conversa)
        // Os dois antes de dar a mensagem como tratada: o programa morto no meio repete o aviso, nunca o perde.
        if (devido) sumidasAAvisar.guardar(listOf(conversa))
        if (comNossaResposta > 0) {
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.SUMIU_SEM_LEITURA, comNossaResposta))
        }
        candidatos.forEach {
            it.espera = null
            tratadas.guardar(listOf(it.chave))
            fechar(sessao, it)
        }
        if (devido) juntarSumidas(sessao)
        conferirSemResposta(sessao, de)
    }

    /**
     * Mensagem largada sem o motor ler: com a conversa no resumo e um texto que não é "1" nem "sim", o "1" seguinte só
     * repete a pergunta. Conversa ou texto desconhecidos (aviso ilegível, programa fechado no meio) contam como outro
     * texto. TODO caminho de descarte passa por aqui.
     */
    private suspend fun largouSemLer(conversa: String?, chave: String, texto: String?) {
        if (texto != null && umOuSim(texto)) return
        try {
            if (db.dao().inboundEventCount("pc:$chave") > 0) return
            val conversas = conversa?.let { listOf(it) } ?: db.dao().conversations().first().map { it.conversationId }
            conversas.forEach { resumoDeixaDeValer(it) }
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (erro: Exception) {
            registrar(erro)
        }
    }

    /**
     * Com a conversa no resumo, faz o "1" seguinte só repetir a pergunta. Resumo que saiu: esquece a hora do envio. Resumo
     * que ficou "sem prova": o motor o conta como recebido sem olhar a hora, então a linha passa a "falhou".
     * Confirmação de horário já marcado fica como está.
     */
    private suspend fun resumoDeixaDeValer(conversa: String) {
        if (db.dao().conversation(conversa)?.step != "REVIEW") return
        db.dao().forgetOutboxSentAt(conversa)
        db.dao().outboxForConversation(conversa, 100)
            .filter { it.state == "UNCERTAIN" && !HumanWaiting.isBookingConfirmation(it.deduplicationKey) }
            .forEach { db.dao().finishOutbox(it.id, "FAILED") }
    }

    /** Escrita antes do "1" que mexeu na agenda, e lida só depois: o motor já não a usa. */
    private fun lidaDepois(aviso: Aviso): Boolean {
        val um = mexeuNaAgenda[identidadeDoAviso(aviso.de)] ?: return false
        return aviso.chave !in semAvisoDeAtraso && !umOuSim(aviso.texto) && !podeSerMaisNovo(aviso, um)
    }

    /** O horário fica como está; o dono confere. Uma vez por mensagem. */
    private fun avisarSeLidaDepois(aviso: Aviso) {
        if (lidaDepois(aviso) && avisar(AvisoDoDono.SemResposta(MotivoSemResposta.LIDA_DEPOIS_DO_HORARIO))) {
            semAvisoDeAtraso.add(aviso.chave)
        }
    }

    private suspend fun largouSemLer(aviso: Aviso) = largouSemLer(identidadeDoAviso(aviso.de), aviso.chave, aviso.texto)

    /** O mesmo, de onde não se pode esperar o banco: entra na fila da vez do motor, antes de qualquer lote seguinte. */
    private fun largar(sessao: Sessao, aviso: Aviso) {
        sessao.escopo.launch { vez.withLock { largouSemLer(aviso) } }
    }

    /** Todo `id` termina com `resp` ou `ignorar`. Com o programa [parando], o que não teve fim volta a ser lido ao abrir. */
    private fun fechar(sessao: Sessao, aviso: Aviso, parando: Boolean = false) {
        sessao.avisosAbertos.remove(aviso.id)
        aviso.prazo?.cancel()
        aviso.espera?.cancel()
        if (!aviso.fechado) {
            aviso.fechado = true
            if (sessao.viva) sessao.ligacao.ignorar(aviso.id)
        }
        when {
            // Ainda falta avisar o dono: só conta como tratada depois do aviso.
            aviso.chave in perdidas || interrompida(aviso.chave) || tratadas.contem(aviso.chave) -> Unit
            aviso.atendida || (sessao.viva && !parando) -> tratadas.guardar(listOf(aviso.chave))
            !sessao.viva -> perdidas.add(aviso.chave)
        }
        // Teve fim com o programa de pé: a marca de quando sumiu já não é precisa.
        if (sessao.viva && !parando && aviso.chave !in perdidas && !interrompida(aviso.chave)) {
            emAndamento.tirar(listOf(marca(aviso)))
        }
        rever(sessao, aviso.de)
    }

    private fun ilegivel(sessao: Sessao, aviso: DaPonte.Ilegivel) {
        val chave = "ilegivel|${aviso.win}|${aviso.quando}"
        if (chave in perdidas || tratadas.contem(chave)) return
        ajustes.diagnostic("Chegou um aviso que não deu para ler; confira o WhatsApp")
        if (agora() - aviso.quando > tempos.antigaMs) {
            perdidas.add(chave)
            juntarPerdidas(sessao)
        } else {
            tratadas.guardar(listOf(chave))
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.ILEGIVEL))
        }
        // Não se sabe de quem é nem o que diz: nenhum resumo à espera continua valendo.
        sessao.escopo.launch { vez.withLock { largouSemLer(null, chave, null) } }
    }

    private fun juntarSumidas(sessao: Sessao) {
        aJuntarSumidas?.cancel()
        aJuntarSumidas = sessao.escopo.launch {
            delay(tempos.juntarVelhasMs)
            avisarSumidas()
        }
    }

    /** Um aviso só, com quantas pessoas. A lista está no disco: se o programa fechar antes, sai na abertura seguinte. */
    private fun avisarSumidas() {
        val devidas = sumidasAAvisar.todos()
        if (devidas.isEmpty()) return
        if (!avisar(AvisoDoDono.SemResposta(MotivoSemResposta.SUMIU_SEM_APARECER, devidas.size))) return
        esquecerAvisada(devidas)
        avisadasSemResposta.guardar(devidas.map { "$it ${relogios.parede()} ${relogios.corrido()}" })
        sumidasAAvisar.tirar(devidas)
    }

    private fun esquecerAvisada(conversas: Collection<String>) =
        avisadasSemResposta.tirar(avisadasSemResposta.todos().filter { it.substringBefore(' ') in conversas })

    /** Falso quando a hora não se lê, o prazo passou ou um dos relógios andou para trás. */
    private fun avisadaHaPouco(conversa: String): Boolean {
        val marca = avisadasSemResposta.todos().lastOrNull { it.substringBefore(' ') == conversa }?.split(' ') ?: return false
        val naParede = marca.getOrNull(1)?.toLongOrNull() ?: return false
        val noCorrido = marca.getOrNull(2)?.toLongOrNull() ?: return false
        val prazo = 0 until tempos.sumidaAvisadaValeMs
        return relogios.parede() - naParede in prazo && relogios.corrido() - noCorrido in prazo
    }

    private fun juntarPerdidas(sessao: Sessao) {
        aJuntar?.cancel()
        aJuntar = sessao.escopo.launch {
            delay(tempos.juntarVelhasMs)
            avisarPerdidas()
        }
    }

    /** Tudo o que se perdeu até aqui vira um aviso só, com a contagem. */
    private fun avisarPerdidas() {
        val quantas = perdidas.size + interrompidas.size
        if (quantas == 0) return
        if (!avisar(AvisoDoDono.SemResposta(MotivoSemResposta.PERDIDA, quantas))) return
        tratadas.guardar(perdidas + interrompidas.map { it.substringAfter(' ') })
        emAndamento.tirar(interrompidas)
        perdidas.clear()
        interrompidas.clear()
    }

    /** Resposta que não saiu só vira aviso quando não há mais por onde a pessoa receber outra. */
    private fun conferirSemResposta(sessao: Sessao, de: String) {
        if (sessao.avisosAbertos.values.any { it.de == de }) return
        avisarSemEntrega(de)
    }

    private fun atender(sessao: Sessao, de: String) {
        if (!sessao.atendendo.add(de)) return
        sessao.escopo.launch {
            try {
                delay(tempos.juntarMs)
                while (vez.withLock { atenderLote(sessao, de) }) Unit
            } finally {
                sessao.atendendo.remove(de)
            }
        }
    }

    /** Junta o que já chegou desta pessoa e entrega ao motor. Falso quando não há aviso dela na tela. */
    private suspend fun atenderLote(sessao: Sessao, de: String): Boolean {
        if (!sessao.viva || parando) return false
        // O trocado entra pelo texto; o que sumiu sem aviso mais novo fica fora, esperando.
        val lote = sessao.avisosAbertos.values.filter { it.de == de && (!it.sumiu || it.substituido) }
            .sortedWith(compareBy<Aviso> { it.quando }.thenBy { it.win })
        if (lote.none { it.apareceuEm != 0 && !it.sumiu }) return false
        // Sem ativação o motor nem vê a mensagem (não marca horário); o dono precisa saber que ela ficou sem resposta.
        if (!permitido()) {
            lote.forEach {
                largouSemLer(it)
                fechar(sessao, it)
            }
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.PERDIDA, lote.size))
            return true
        }
        lote.forEach {
            it.emLote = true
            it.prazo?.cancel()
            it.espera?.cancel()
            it.espera = null
        }
        // Esperou a vez além do tempo do aviso na tela: não entra no motor, para a agenda não gravar o que não dá para responder.
        if (agora() - lote.maxOf { it.apareceuAs } > tempos.janelaMs) {
            lote.forEach {
                largouSemLer(it)
                fechar(sessao, it)
            }
            ajustes.diagnostic("Mensagem ficou esperando mais que o aviso na tela; o robô não respondeu")
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.PASSOU_DA_HORA))
            conferirSemResposta(sessao, de)
            return true
        }
        try {
            processar(sessao, de, lote)
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (erro: Exception) {
            registrar(erro)
            // A mensagem não vai ter outra chance: o dono precisa saber já.
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.ERRO_NO_ROBO))
            emAndamento.tirar(lote.map { "${identidadeDoAviso(de)} ${it.chave}" })
        } finally {
            val parando = !currentCoroutineContext().isActive
            // Sumiu com o motor trabalhando e ele não gravou (desfez tudo): volta a esperar pelo aviso novo.
            val retidos = if (parando || !sessao.viva) {
                emptyList()
            } else {
                lote.filter { it.sumiu && !it.atendida && db.dao().inboundEventCount("pc:${it.chave}") == 0 }
            }
            lote.filter { it !in retidos }.forEach {
                // O que o motor não gravou (erro, número cedo demais, grande demais) é descarte. Fechando, fica a marca.
                if (!parando && !it.jaLargada) largouSemLer(it)
                if (!parando) avisarSeLidaDepois(it)
                fechar(sessao, it, parando)
            }
            retidos.forEach { it.emLote = false }
            emAndamento.guardar(retidos.map { marca(it) })
            rever(sessao, de)
        }
        conferirSemResposta(sessao, de)
        return true
    }

    /** Abandono só quando nenhum aviso do lote continua vivo nem foi trocado por um mais novo. */
    private fun abandonado(lote: List<Aviso>) = lote.all { it.sumiu && !it.substituido }

    private suspend fun processar(sessao: Sessao, de: String, lote: List<Aviso>) {
        avisarSeFaltaDesbloquear(de)
        // Bloqueada ou assumida pelo dono noutro aparelho (cópia do celular restaurada aqui): nem entra no motor.
        if (seguradaPorOutroIdentificador(db, de, agora())) return
        val conversa = identidadeDoAviso(de)
        val linhas = db.dao().outboxForConversation(conversa, 100)
        val noResumo = db.dao().conversation(conversa)?.step == "REVIEW"
        val resumoSemProva = noResumo && linhas.firstOrNull { it.state != "CANCELLED" }?.state == "UNCERTAIN"
        val provaEm = linhas.filter { it.state == "SENT" }.maxOfOrNull { it.nextAttemptAt } ?: 0L
        val aperto = ultimaResposta(conversa, linhas)
        val escolhidos = eventosDoLote(lote, aperto, provaEm, tempos.folgaDoApertoMs, resumoSemProva, noResumo)
        val eventos = escolhidos.eventos
        // O que o motor não vai ver (grande demais, sem conteúdo, além do lote, número escrito antes da pergunta) é descarte
        // já: um "1" do mesmo lote não pode valer o resumo de antes. O "1" e o "sim" descartados não desfazem nada.
        if (noResumo) {
            val vaoAoMotor = eventos.mapTo(HashSet()) { it.eventKey }
            lote.filter { "pc:${it.chave}" !in vaoAoMotor }.forEach {
                largouSemLer(it)
                it.jaLargada = true
            }
        }
        avisarSePodeSerFoto(lote)
        if (eventos.isEmpty()) {
            avisarNumeroDescartado(escolhidos)
            return
        }
        // O jeito do motor de dizer "isto não responde ao que mandei": esquecer a hora do envio faz o resumo ser repetido.
        // Resumo sem prova (o cliente pode nunca ter visto), ou ordem que não dá para saber neste lote (o Windows recomeçou a
        // contar): nenhum "1" vale sem perguntar de novo.
        val emDuvida = lote.any { a -> lote.any { b -> podeSerMaisNovo(a, b) && podeSerMaisNovo(b, a) } }
        if (emDuvida || resumoSemProva) resumoDeixaDeValer(conversa) else if (escolhidos.repetirPergunta) db.dao().forgetOutboxSentAt(conversa)
        val marcas = lote.map { "$conversa ${it.chave}" }
        var vinculo: ConversationBinding? = null
        val envio = Envio(sessao, lote, marcas) { vinculo }
        val motor = OperationalMessageProcessor(
            db = db,
            adapter = envio,
            enabled = { !ajustes.paused && ajustes.operationalEnabled && ajustes.listenerConnected && permitido() },
            onDispatch = { vinculo = it },
            settings = ajustes,
            snapshotCurrent = { !abandonado(lote) },
            notificationDismissed = { abandonado(lote) },
            onOwnerNotice = { avisar(AvisoDoDono.DoRobo(it)) },
            allowOutboxRetry = false,
            // A ativação também aqui: vencida com o lote no motor, a agenda não grava.
            enabledInTransaction = {
                !ajustes.isPausedAsStored() && ajustes.operationalEnabled && ajustes.listenerConnected && permitido()
            },
        )
        val entrada = OperationalBatch(conversa, OperationalIdentitySource.SHORTCUT, safeTake(de, 160), eventos)
        val antesDoMotor = db.dao().messagingBinding(conversa)
        val pausadaAntes = antesDoMotor?.paused == true
        // Quem ainda não tem cadastro pode ganhar um agora (ver [provarNascimento]).
        val jaExistiam = if (antesDoMotor?.clientId != null) null else db.clientesDao().allClients().mapTo(HashSet()) { it.id }
        emAndamento.guardar(marcas)
        try {
            var resultado = motor.process(entrada)
            var tentativas = 0
            // Relógio do aviso um pouco adiantado em relação ao deste programa: o motor diz quando tentar de novo.
            while (resultado == null && tentativas++ < TENTATIVAS_DE_RELOGIO) {
                val quando = motor.futureSkewRetryAt ?: break
                delay((quando - agora()).coerceIn(0, OPERATIONAL_MAX_RETRY_DELAY_MS + 100))
                resultado = motor.process(entrada)
            }
            if (resultado == null && motor.futureSkewRetryAt != null) motor.recordFutureSkewSilence(entrada)
            // Só o resultado final conta; o "enviado" provisório de quem entrega o pedido não chega aqui.
            if (resultado != null) ajustes.recordOperationalResult(resultado)
        } finally {
            avisarSePausou()
            // Confirmação que o motor gravou e não chegou a entregar (o aviso sumiu, o robô foi desligado) não tem mais por onde sair.
            recolher(conversa)
            jaExistiam?.let { provarNascimento(db, conversa, it, agora()) }
        }
        // Só chega aqui se o programa não está fechando: fechado no meio, a marca fica para a próxima abertura.
        // Mexeu na agenda: o que foi escrito antes deste "1" e ainda não chegou avisa o dono quando chegar.
        val antes = linhas.mapTo(HashSet()) { it.id }
        val mexeu = db.dao().outboxForConversation(conversa, 100)
            .any { it.id !in antes && HumanWaiting.isBookingConfirmation(it.deduplicationKey) }
        // A ativação venceu com o lote no motor: a resposta é barrada antes de ir à ponte e ninguém mais avisaria. A de um
        // horário gravado já tem o aviso dela (ver [recolher]).
        val semAtivacao = !envio.pediu && !mexeu && !permitido()
        // A falha vai ao disco antes de a marca cair: nunca há um instante sem nenhuma das duas.
        if (envio.saiu) {
            esquecerSemEntrega(de)
        } else {
            (envio.falha ?: MotivoSemResposta.NAO_ENTREGUE.takeIf { semAtivacao })?.let { lembrarSemEntrega(de, it) }
        }
        emAndamento.tirar(marcas)
        val um = lote.lastOrNull { umOuSim(it.texto) }
        if (mexeu && um != null) {
            mexeuNaAgenda[conversa] = um
            semAvisoDeAtraso.addAll(lote.map { it.chave })
        }
        // Fora do "finally": uma consulta que falhe aqui não pode impedir o recolhimento da confirmação.
        avisarSeBateuNoLimite(conversa, pausadaAntes)
        // Se saiu alguma resposta, ela já é a pergunta de novo para o número que ficou de fora.
        if (!envio.pediu) avisarNumeroDescartado(escolhidos)
    }

    /** O dono desbloqueou uma conversa deste nome e outra segue bloqueada: sem este aviso o silêncio parece defeito. */
    private suspend fun avisarSeFaltaDesbloquear(de: String) {
        if (!ajustes.operationalEnabled || ajustes.isPausedAsStored()) return
        val marca = desbloqueioPelaMetade(db, de) ?: return
        if (!avisadasPelaMetade.contem(marca) && avisar(AvisoDoDono.SemResposta(MotivoSemResposta.OUTRA_BLOQUEADA))) {
            avisadasPelaMetade.guardar(listOf(marca))
        }
    }

    /** No limite de respostas da conversa o motor a pausa e cala, sem avisar ninguém: no computador quem avisa é aqui. */
    private suspend fun avisarSeBateuNoLimite(conversa: String, pausadaAntes: Boolean) {
        val vinculo = db.dao().messagingBinding(conversa) ?: return
        if (pausadaAntes || !vinculo.paused) return
        val cota = ajustes.checkOperationalQuota(conversa, agora(), vinculo.automationSince)
        if (cota == OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT || cota == OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT) {
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.LIMITE_DA_CONVERSA))
        }
    }

    /** O robô trata como mídia e não responde; se a pessoa tiver ESCRITO aquilo, só o dono pode responder. */
    private fun avisarSePodeSerFoto(lote: List<Aviso>) {
        if (!ajustes.operationalEnabled || ajustes.isPausedAsStored()) return
        lote.filter { midiaDoWindows(it.texto)?.podeSerDigitado == true && it.chave !in avisadasComoFoto }.forEach {
            if (avisar(AvisoDoDono.SemResposta(MotivoSemResposta.PODE_SER_FOTO))) avisadasComoFoto.add(it.chave)
        }
    }

    private fun avisarNumeroDescartado(escolhidos: Escolhidos) {
        if (escolhidos.numerosDescartados > 0 && ajustes.operationalEnabled && !ajustes.isPausedAsStored()) {
            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.ANTES_DA_PERGUNTA))
        }
    }

    private fun ultimaResposta(conversa: String, linhas: List<OutboxEntity>): Long {
        // Do banco só vale o que saiu antes de abrir: a hora gravada é a da prova, e a desta execução é a do aperto.
        val gravada = linhas.filter { it.state == "SENT" && it.nextAttemptAt < inicio }.maxOfOrNull { it.nextAttemptAt } ?: 0L
        // Resposta que pode ter saído numa execução anterior não tem hora: tudo o que veio antes de abrir é anterior a ela.
        val daAnterior = if (linhas.firstOrNull { it.state != "CANCELLED" }?.state == "UNCERTAIN") inicio else 0L
        return maxOf(gravada, daAnterior, respondidoEm[conversa] ?: 0L)
    }

    /** O adaptador de um lote: cada envio usa o `id` de um aviso dele, nunca dois no mesmo. */
    private inner class Envio(
        private val sessao: Sessao,
        private val lote: List<Aviso>,
        private val marcas: List<String>,
        private val vinculo: () -> ConversationBinding?,
    ) : MessagingAdapter {
        /** Algum pedido de resposta deste lote foi para a ponte. */
        var pediu = false
        var saiu = false
        /** A resposta comum que ficou sem prova de entrega, se ficou. */
        var falha: MotivoSemResposta? = null

        override suspend fun send(conversationId: String, body: String): SendResult {
            val linha = currentCoroutineContext()[OutboxSend]
            linha?.tracksSendStart?.set(true)
            val confirmacao = ehConfirmacao(linha)
            val alvo = escolher(linha) ?: run {
                // Sem aviso em que responder (usado numa segunda tentativa, por exemplo): é resposta que não saiu.
                if (!confirmacao) falha = MotivoSemResposta.NAO_ENTREGUE
                return SendResult.Unavailable(NOTIFICACAO_INDISPONIVEL)
            }
            val esperado = vinculo()
            val ligacoes = ConversationBindings(db, onLeftWaiting = { avisar(AvisoDoDono.DoRobo(OwnerNotice.LeftWaiting(it))) })
            var pedido: CompletableDeferred<DaPonte.Resultado>? = null
            val entrega = deliverOperationalReply(
                bindings = ligacoes,
                settings = ajustes,
                expected = esperado,
                conversationId = conversationId,
                now = ::agora,
                extraPermitted = { sessao.viva && !alvo.sumiu && !alvo.fechado && permitido() },
            ) {
                linha?.sendStarted?.set(true)
                pedido = sessao.pedir(alvo, body)
                SendResult.Sent // provisório: a resposta da ponte é esperada fora daqui, sem segurar o banco
            }
            val espera = pedido
            if (espera == null || esperado == null) return entrega
            pediu = true
            var resultado = acompanhar(sessao, alvo, espera) { aindaPodeSair(ligacoes, esperado) }
            // Não saiu porque o aviso foi trocado: uma tentativa no mais novo da pessoa. Nunca depois de "incerto".
            if (resultado?.tipo == "nao_enviado" && resultado?.motivo in PODE_SER_TROCA) {
                tentarNoMaisNovo(sessao, alvo, body, ligacoes, esperado)?.let { resultado = it }
            }
            lote.forEach { it.atendida = true }
            // Hora do aperto: daí em diante o cliente pode ter visto a resposta. Sem ela, a hora de agora.
            val apertou = resultado?.apertou?.takeIf { it > 0 } ?: agora()
            return when (resultado?.tipo) {
                "enviado" -> {
                    saiu = true
                    emAndamento.tirar(marcas)
                    respondidoEm[conversationId] = apertou
                    // Atendida: se uma mensagem dela voltar a se perder, o dono é avisado de novo. O aviso ainda devido fica.
                    esquecerAvisada(listOf(conversationId))
                    SendResult.Sent
                }
                "nao_enviado", "erro" -> {
                    // "cancelado" foi o dono parando o robô: ele já está cuidando. Fechando o programa ou com a ativação vencida
                    // no meio, não: ele é avisado.
                    if (!confirmacao && (resultado?.motivo != "cancelado" || desistindo || !permitido())) {
                        falha = MotivoSemResposta.NAO_ENTREGUE
                    }
                    SendResult.Unavailable(
                        if (resultado?.motivo in AVISO_VENCIDO) NOTIFICACAO_INDISPONIVEL else "O Windows não deixou responder o aviso",
                    )
                }
                // Pode ter saído: a exceção deixa a linha como incerta, e o motor nunca repete sozinho.
                else -> {
                    respondidoEm[conversationId] = apertou
                    // A ponte caiu ou calou: a confirmação de horário tem aviso próprio; o resto avisa aqui.
                    if (!confirmacao) {
                        if (resultado?.tipo == "incerto") {
                            falha = MotivoSemResposta.PODE_NAO_TER_CHEGADO
                        } else {
                            avisar(AvisoDoDono.SemResposta(MotivoSemResposta.PERDIDA))
                        }
                    }
                    throw EnvioIncerto()
                }
            }
        }

        private suspend fun escolher(linha: OutboxSend?): Aviso? {
            val livres = lote.filter { !it.fechado && !it.sumiu }
            livres.filter { it.apareceuEm != 0 }.maxByOrNull { it.apareceuEm }?.let { return it }
            // Sem aviso já mostrado sobrando: vale esperar o próximo aparecer para a confirmação de um horário, e para
            // qualquer resposta quando o mostrado foi trocado por ele.
            if (ehConfirmacao(linha)) return livres.firstOrNull()
            return if (lote.any { it.sumiu && it.substituido }) livres.maxWithOrNull(POR_CHEGADA) else null
        }

        private suspend fun tentarNoMaisNovo(
            sessao: Sessao,
            antigo: Aviso,
            texto: String,
            ligacoes: ConversationBindings,
            esperado: ConversationBinding,
        ): DaPonte.Resultado? {
            val novo = withContext(fila) {
                sessao.avisosAbertos.values
                    .filter { it.de == antigo.de && podeSerMaisNovo(it, antigo) && !it.sumiu && !it.fechado }
                    .maxWithOrNull(POR_CHEGADA)
            } ?: return null
            var pedido: CompletableDeferred<DaPonte.Resultado>? = null
            // Sem contar de novo nas cotas: é a mesma resposta, que não saiu.
            ligacoes.deliverIfCurrent(
                expected = esperado,
                permitted = {
                    ajustes.operationalEnabled && !ajustes.isPausedAsStored() && ajustes.listenerConnected &&
                        sessao.viva && !novo.sumiu && !novo.fechado && permitido()
                },
                effect = {
                    pedido = sessao.pedir(novo, texto)
                    SendResult.Sent
                },
            )
            val espera = pedido ?: return null
            return acompanhar(sessao, novo, espera) { aindaPodeSair(ligacoes, esperado) }
        }

        private suspend fun ehConfirmacao(linha: OutboxSend?): Boolean =
            linha != null && (listOf(linha.outboxId) + linha.partnerIds).any {
                HumanWaiting.isBookingConfirmation(db.dao().outboxMessage(it)?.deduplicationKey)
            }

        /** As mesmas conferências que liberaram o envio: pausa, bloqueio, vínculo e a linha ainda reivindicada. */
        private suspend fun aindaPodeSair(ligacoes: ConversationBindings, esperado: ConversationBinding): Boolean =
            ligacoes.deliverIfCurrent(
                expected = esperado,
                permitted = { ajustes.operationalEnabled && !ajustes.isPausedAsStored() && ajustes.listenerConnected },
                effect = { SendResult.Sent },
            ) == SendResult.Sent
    }

    /** Espera a ponte, fora do banco. Se o dono parar, bloquear ou cancelar o horário no meio, pede para não apertar. */
    private suspend fun acompanhar(
        sessao: Sessao,
        alvo: Aviso,
        espera: CompletableDeferred<DaPonte.Resultado>,
        aindaPodeSair: suspend () -> Boolean,
    ): DaPonte.Resultado? {
        val fim = withTimeoutOrNull(tempos.resultadoMs) {
            var cancelado = false
            var chegou: DaPonte.Resultado? = null
            while (chegou == null) {
                chegou = withTimeoutOrNull(tempos.conferirMs) { espera.await() }
                if (chegou == null && !cancelado && sessao.viva && (desistindo || !permitido() || !aindaPodeSair())) {
                    cancelado = true
                    sessao.ligacao.cancelar(alvo.id)
                }
            }
            chegou
        }
        // Do aperto até a prova chegar aqui, para medir no teste real: só o tempo e o tipo do resultado.
        val tempo = fim?.apertou?.takeIf { it > 0 }?.let { (agora() - it).toString() } ?: "-"
        try {
            medir("$tempo ${fim?.tipo ?: "sem_resultado"}")
        } catch (erro: Exception) {
            registrar(erro)
        }
        return fim
    }

    private fun avisarSePausou() {
        val alerta = ajustes.takeAlertSignal()
        if (alerta != null && alerta != AlertSignal.Clear) avisar(AvisoDoDono.RoboParou(alerta))
    }

    /**
     * Toda confirmação de horário que não chegou (ou pode não ter chegado) vira um aviso, uma vez só, também com a conversa
     * bloqueada ou o robô pausado: isso impede responder ao cliente, não avisar o dono. PENDENTE depois do recolhimento é a
     * da conversa bloqueada, que o motor não cancela.
     */
    private suspend fun naoAvisada(linha: OutboxEntity, canceladasAgora: Collection<String>): Boolean {
        if (!HumanWaiting.isBookingConfirmation(linha.deduplicationKey) || linha.state == "SENT") return false
        if (avisadas.contem(linha.id)) return false
        // Cancelada: o motor e o bloqueio cancelam sem registrar; só a que caiu junto com o horário não avisa.
        return linha.state != "CANCELLED" || linha.id in canceladasAgora ||
            ajustes.isConfirmationWarningRecorded(linha.id) || horarioContinuaMarcado(linha.deduplicationKey)
    }

    /** A chave da confirmação aponta o horário; sem o ponteiro não há como conferir e vale avisar (a regra do motor). */
    private suspend fun horarioContinuaMarcado(chave: String): Boolean {
        val horario = chave.substringAfter(PersistentConversationCoordinator.CONFIRMATION_APPOINTMENT_MARKER, "")
        return horario.isEmpty() || db.dao().appointment(horario)?.status == "CONFIRMED"
    }

    /**
     * Confirmação parada na fila da conversa: o aviso em que sairia já passou. Cancela e avisa o dono dela e das que
     * falharam ou ficaram incertas.
     */
    private suspend fun recolher(conversa: String) {
        val naFila = db.dao().outboxForConversation(conversa, 100)
            .filter { HumanWaiting.isBookingConfirmation(it.deduplicationKey) && it.state == "PENDING" }
            .map { it.id }
        if (naFila.isNotEmpty()) {
            motorParado.cancelPendingConfirmationsOfStaleBatch(
                OperationalBatch(conversa, OperationalIdentitySource.SHORTCUT, "Conversa", emptyList()),
                allInConversation = true,
            )
        }
        val novas = db.dao().outboxForConversation(conversa, 100).filter { naoAvisada(it, naFila) }
        val sairam = novas.filter { avisar(AvisoDoDono.ConfirmacaoNaoEntregue(conversa, podeTerChegado = it.state == "UNCERTAIN")) }
        avisadas.guardar(sairam.map { it.id })
        if (sairam.isNotEmpty()) largarMarcas(conversa)
    }

    /** O aviso da confirmação já saiu e aponta a conversa: a mensagem interrompida dela não gera um segundo. */
    private suspend fun largarMarcas(conversa: String) {
        val vistas = emAndamento.todos().filter {
            it.substringBefore(' ') == conversa && db.dao().inboundEventCount("pc:${it.substringAfter(' ')}") > 0
        }
        tratadas.guardar(vistas.map { it.substringAfter(' ') })
        emAndamento.tirar(vistas)
    }

    /** Confirmação que ficou pelo caminho numa execução anterior do programa ou da ponte. */
    private suspend fun recolherPendentes() {
        db.dao().outboxMessages()
            .filter { HumanWaiting.isBookingConfirmation(it.deduplicationKey) && it.state != "SENT" && !avisadas.contem(it.id) }
            .map { it.conversationId }
            .distinct()
            .forEach { recolher(it) }
    }

    /** Falso quando o aviso não saiu: quem depende dele para calar outro tem de saber. */
    private fun avisar(aviso: AvisoDoDono): Boolean = try {
        avisos.avisar(aviso)
        true
    } catch (erro: Exception) {
        registrar(erro)
        false
    }

    /** Não é para o dono agir: é para se saber que o WhatsApp pode ter escondido o fim em "Ler mais". Sem texto de cliente. */
    private fun registrarLongo(letras: Int) {
        System.err.println("Barber: resposta de $letras letras, mais que 768: o WhatsApp pode esconder o fim em \"Ler mais\"")
        try {
            medir("longo $letras")
        } catch (erro: Exception) {
            registrar(erro)
        }
    }

    /** Só o tipo do erro: a mensagem de uma exceção pode trazer texto de cliente. */
    private fun registrar(erro: Exception) {
        System.err.println("Barber: falha interna (${erro.javaClass.simpleName})")
    }

    private companion object {
        const val CODIGO_SEM_PERMISSAO = 3
        const val CODIGO_RECUSA = 2
        const val TENTATIVAS_DE_RELOGIO = 2
    }
}
