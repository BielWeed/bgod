package com.barberflow.app.medida

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.clientesconversas.FiltroClientes
import com.barberflow.app.clientesconversas.montarClientes
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatoReconhecido
import com.barberflow.app.contatos.ContatosEscolhas
import com.barberflow.app.contatos.ContatosFonte
import com.barberflow.app.contatos.ContatosImportacao
import com.barberflow.app.contatos.FonteDeContatos
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.MarcaContato
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.OrigemCliente
import com.barberflow.app.contatos.Reconhecimento
import com.barberflow.app.contatos.ResultadoGravacao
import com.barberflow.app.contatos.TipoEscolha
import com.barberflow.app.contatos.buscarContatos
import com.barberflow.app.contatos.contactNameKey
import com.barberflow.app.contatos.contagensContatos
import com.barberflow.app.contatos.encodeOrigem
import com.barberflow.app.contatos.escolhasValidas
import com.barberflow.app.contatos.preBlockId
import com.barberflow.app.contatos.reconhecerContatos
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.SendResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.Collator
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Mede tempo real (sem asserções de tempo) nos portes PEQUENO, MEDIO e GRANDE, imprimindo linhas `MEDIDA|...`.
 * Usa Room em memória e inserção em lote numa única transação para a preparação não dominar o tempo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MedidaLentidaoTest {

    // -----------------------------------------------------------------------------------------------------------------
    // 1. ClientesModelo.kt — montarClientes(...)
    // -----------------------------------------------------------------------------------------------------------------

    @Test fun montarClientes_semBusca_pequeno() = medirMontarClientes(Porte.PEQUENO, modo = "semBusca") { "" }
    @Test fun montarClientes_semBusca_medio() = medirMontarClientes(Porte.MEDIO, modo = "semBusca") { "" }
    @Test fun montarClientes_semBusca_grande() = medirMontarClientes(Porte.GRANDE, modo = "semBusca") { "" }

    @Test fun montarClientes_buscaUmaLetra_pequeno() = medirMontarClientes(Porte.PEQUENO, modo = "buscaUmaLetra") { "a" }
    @Test fun montarClientes_buscaUmaLetra_medio() = medirMontarClientes(Porte.MEDIO, modo = "buscaUmaLetra") { "a" }
    @Test fun montarClientes_buscaUmaLetra_grande() = medirMontarClientes(Porte.GRANDE, modo = "buscaUmaLetra") { "a" }

    @Test fun montarClientes_buscaNomeInteiro_pequeno() = medirMontarClientes(Porte.PEQUENO, modo = "buscaNomeInteiro") { it.nomeClienteBusca }
    @Test fun montarClientes_buscaNomeInteiro_medio() = medirMontarClientes(Porte.MEDIO, modo = "buscaNomeInteiro") { it.nomeClienteBusca }
    @Test fun montarClientes_buscaNomeInteiro_grande() = medirMontarClientes(Porte.GRANDE, modo = "buscaNomeInteiro") { it.nomeClienteBusca }

    private fun medirMontarClientes(porte: Porte, modo: String, buscaDe: (MassaDeTeste) -> String) {
        medirSincrona("montarClientes_$modo", porte) { massa ->
            val modelo = montarClientes(
                clients = massa.clientes,
                bindings = massa.conversas,
                sessions = massa.sessoes,
                appointments = massa.horarios,
                now = AGORA_MS,
                zone = ZONA,
                filtro = FiltroClientes.TODOS,
                busca = buscaDe(massa),
            )
            modelo.linhas.size + modelo.queEscreveram.size
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 2. ContatosReconhecimento.kt e ContatosListaTela.kt
    // -----------------------------------------------------------------------------------------------------------------

    @Test fun reconhecerContatos_pequeno() = medirReconhecerContatos(Porte.PEQUENO)
    @Test fun reconhecerContatos_medio() = medirReconhecerContatos(Porte.MEDIO)
    @Test fun reconhecerContatos_grande() = medirReconhecerContatos(Porte.GRANDE)

    private fun medirReconhecerContatos(porte: Porte) {
        medirSincrona("reconhecerContatos", porte) { massa ->
            reconhecerContatos(massa.contatos, massa.clientes, massa.conversas).size
        }
    }

    @Test fun buscarContatos_umaLetra_pequeno() = medirBuscarContatos(Porte.PEQUENO, modo = "umaLetra") { "a" }
    @Test fun buscarContatos_umaLetra_medio() = medirBuscarContatos(Porte.MEDIO, modo = "umaLetra") { "a" }
    @Test fun buscarContatos_umaLetra_grande() = medirBuscarContatos(Porte.GRANDE, modo = "umaLetra") { "a" }

    @Test fun buscarContatos_nomeInteiro_pequeno() = medirBuscarContatos(Porte.PEQUENO, modo = "nomeInteiro") { it.nomeContatoBusca }
    @Test fun buscarContatos_nomeInteiro_medio() = medirBuscarContatos(Porte.MEDIO, modo = "nomeInteiro") { it.nomeContatoBusca }
    @Test fun buscarContatos_nomeInteiro_grande() = medirBuscarContatos(Porte.GRANDE, modo = "nomeInteiro") { it.nomeContatoBusca }

    private fun medirBuscarContatos(porte: Porte, modo: String, buscaDe: (MassaDeTeste) -> String) {
        medirSincrona("buscarContatos_$modo", porte) { massa ->
            buscarContatos(massa.contatosReconhecidos, buscaDe(massa)).size
        }
    }

    @Test fun contagensContatos_pequeno() = medirContagensContatos(Porte.PEQUENO)
    @Test fun contagensContatos_medio() = medirContagensContatos(Porte.MEDIO)
    @Test fun contagensContatos_grande() = medirContagensContatos(Porte.GRANDE)

    private fun medirContagensContatos(porte: Porte) {
        medirSincrona("contagensContatos", porte) { massa ->
            val c = contagensContatos(massa.contatosReconhecidos, "a", massa.chavesEscolhidasImportacao)
            c.todos + c.jaConversaram + c.escolhidos
        }
    }

    @Test fun escolhasValidas_pequeno() = medirEscolhasValidas(Porte.PEQUENO)
    @Test fun escolhasValidas_medio() = medirEscolhasValidas(Porte.MEDIO)
    @Test fun escolhasValidas_grande() = medirEscolhasValidas(Porte.GRANDE)

    private fun medirEscolhasValidas(porte: Porte) {
        medirSincrona("escolhasValidas", porte) { massa ->
            escolhasValidas(massa.contatosReconhecidos, massa.marcasImportacao).size
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 3. ContatosImportacao.kt — gravação da importação e do bloqueio em lote (tempo total e dentro da trava)
    // -----------------------------------------------------------------------------------------------------------------

    @Test fun importacaoEmLote_pequeno() = medirLoteContatos("ContatosImportacao.gravar_importacao", Porte.PEQUENO, TipoEscolha.CLIENTE)
    @Test fun importacaoEmLote_medio() = medirLoteContatos("ContatosImportacao.gravar_importacao", Porte.MEDIO, TipoEscolha.CLIENTE)
    @Test fun importacaoEmLote_grande() = medirLoteContatos("ContatosImportacao.gravar_importacao", Porte.GRANDE, TipoEscolha.CLIENTE)

    @Test fun bloqueioEmLote_pequeno() = medirLoteContatos("ContatosImportacao.gravar_bloqueio", Porte.PEQUENO, TipoEscolha.BLOQUEAR)
    @Test fun bloqueioEmLote_medio() = medirLoteContatos("ContatosImportacao.gravar_bloqueio", Porte.MEDIO, TipoEscolha.BLOQUEAR)
    @Test fun bloqueioEmLote_grande() = medirLoteContatos("ContatosImportacao.gravar_bloqueio", Porte.GRANDE, TipoEscolha.BLOQUEAR)

    private fun medirLoteContatos(nomeBase: String, porte: Porte, tipo: TipoEscolha) = runBlocking {
        if (nomeBase !in aquecidas) {
            val massaPequena = obterMassa(Porte.PEQUENO)
            repeat(AQUECIMENTO) {
                val amostra = executarUmaGravacaoLote(massaPequena, tipo)
                if (amostra == null || amostra.totalMs > LIMITE_MEDIDA_MS) {
                    imprimirEstouro("${nomeBase}_total", porte)
                    imprimirEstouro("${nomeBase}_trava", porte)
                    return@runBlocking
                }
            }
            aquecidas += nomeBase
        }
        val massa = obterMassa(porte)
        val totais = DoubleArray(MEDIDAS)
        val travas = DoubleArray(MEDIDAS)
        var ultimoDetalhe = ""
        for (i in 0 until MEDIDAS) {
            val amostra = executarUmaGravacaoLote(massa, tipo)
            if (amostra == null || amostra.totalMs > LIMITE_MEDIDA_MS) {
                imprimirEstouro("${nomeBase}_total", porte)
                imprimirEstouro("${nomeBase}_trava", porte)
                return@runBlocking
            }
            totais[i] = amostra.totalMs
            travas[i] = amostra.travaMs
            ultimoDetalhe = amostra.detalhe
        }
        imprimirMedida("${nomeBase}_total", porte, totais, ultimoDetalhe)
        imprimirMedida("${nomeBase}_trava", porte, travas, ultimoDetalhe)
    }

    private data class AmostraLote(val totalMs: Double, val travaMs: Double, val detalhe: String)

    private suspend fun executarUmaGravacaoLote(massa: MassaDeTeste, tipo: TipoEscolha): AmostraLote? {
        val db = abrirBancoEmMemoria()
        try {
            popularBancoCompleto(db, massa, totalOutbox = massa.porte.outbox, incluirPendentesDaAlvo = true)
            val escolhas = if (tipo == TipoEscolha.CLIENTE) massa.escolhasImportacao else massa.escolhasBloqueio
            var sequencia = 0
            val tEntradaTravaNs = AtomicLong(0L)
            val tPrimeiroAvisoNs = AtomicLong(0L)
            val entrouEmAgora = CompletableDeferred<Unit>()
            val gravacaoTerminou = AtomicBoolean(false)
            val tTravaSoltouNs = AtomicLong(0L)

            val fonte = object : ContatosFonte {
                override suspend fun ler(): LeituraContatos = LeituraContatos.Lidos(massa.contatos, truncado = false)
            }
            // `agora()` roda logo antes de `DataMaintenanceLock.withProcessingIfIdle`; a sonda mede quando o mesmo Mutex libera.
            val importacao = ContatosImportacao(
                db = db,
                fonte = fonte,
                agora = {
                    tEntradaTravaNs.set(System.nanoTime())
                    entrouEmAgora.complete(Unit)
                    AGORA_MS
                },
                novoId = { "med-imp-${++sequencia}" },
                onLeftWaiting = {
                    tPrimeiroAvisoNs.compareAndSet(0L, System.nanoTime())
                },
                io = Dispatchers.IO,
            )

            return coroutineScope {
                val sonda = async(Dispatchers.Default) {
                    entrouEmAgora.await()
                    while (!DataMaintenanceLock.processingMutex.isLocked && !gravacaoTerminou.get()) {
                        Thread.yield()
                    }
                    if (!gravacaoTerminou.get()) {
                        DataMaintenanceLock.processingMutex.withLock {
                            tTravaSoltouNs.set(System.nanoTime())
                        }
                    }
                }
                var tFimNs = 0L
                val tInicioNs = System.nanoTime()
                val resultado = try {
                    withTimeoutOrNull(LIMITE_MEDIDA_MS) {
                        val r = importacao.gravar(escolhas)
                        tFimNs = System.nanoTime()
                        r
                    }
                } finally {
                    gravacaoTerminou.set(true)
                    entrouEmAgora.complete(Unit)
                    sonda.await()
                }
                if (resultado == null) return@coroutineScope null
                val totalMs = nanosParaMs(tFimNs - tInicioNs)
                val entradaNs = tEntradaTravaNs.get()
                val primeiroAvisoNs = tPrimeiroAvisoNs.get()
                val travaSoltouNs = tTravaSoltouNs.get()
                val tFimLimite = if (primeiroAvisoNs > 0L) minOf(primeiroAvisoNs, tFimNs) else tFimNs
                val tSaidaTravaNs = when {
                    travaSoltouNs in entradaNs..tFimLimite -> travaSoltouNs
                    else -> tFimLimite
                }
                val travaMs = if (entradaNs > 0L) {
                    nanosParaMs((tSaidaTravaNs - entradaNs).coerceAtLeast(0L)).coerceAtMost(totalMs)
                } else {
                    0.0
                }
                val detalhe = when (resultado) {
                    is ResultadoGravacao.Gravado -> {
                        val r = resultado.recibo
                        consumidor += r.linhas.size
                        "novos=${r.clientesNovos},completados=${r.telefonesCompletados},bloqueados=${r.bloqueados},pulados=${r.pulados}"
                    }
                    else -> "resultado=${resultado::class.simpleName}"
                }
                AmostraLote(totalMs, travaMs, detalhe)
            }
        } finally {
            db.close()
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // 4. Mensagem do robô com outbox cheia — consultas do BarberDao uma por uma (+ fluxo completo do processador)
    // -----------------------------------------------------------------------------------------------------------------

    @Test fun outboxForConversation_pequeno() = medirConsultaOutbox("BarberDao.outboxForConversation", Porte.PEQUENO) { db, massa ->
        db.dao().outboxForConversation(massa.conversaAlvoId, 30).size
    }

    @Test fun outboxForConversation_medio() = medirConsultaOutbox("BarberDao.outboxForConversation", Porte.MEDIO) { db, massa ->
        db.dao().outboxForConversation(massa.conversaAlvoId, 30).size
    }

    @Test fun outboxForConversation_grande() = medirConsultaOutbox("BarberDao.outboxForConversation", Porte.GRANDE) { db, massa ->
        db.dao().outboxForConversation(massa.conversaAlvoId, 30).size
    }

    @Test fun pendingConfirmations_pequeno() = medirConsultaOutbox("BarberDao.pendingConfirmations", Porte.PEQUENO) { db, massa ->
        db.dao().pendingConfirmations(massa.conversaAlvoId).size
    }

    @Test fun pendingConfirmations_medio() = medirConsultaOutbox("BarberDao.pendingConfirmations", Porte.MEDIO) { db, massa ->
        db.dao().pendingConfirmations(massa.conversaAlvoId).size
    }

    @Test fun pendingConfirmations_grande() = medirConsultaOutbox("BarberDao.pendingConfirmations", Porte.GRANDE) { db, massa ->
        db.dao().pendingConfirmations(massa.conversaAlvoId).size
    }

    @Test fun pendingOutboxForConversation_pequeno() = medirConsultaOutbox("BarberDao.pendingOutboxForConversation", Porte.PEQUENO) { db, massa ->
        db.dao().pendingOutboxForConversation(massa.conversaAlvoId).size
    }

    @Test fun pendingOutboxForConversation_medio() = medirConsultaOutbox("BarberDao.pendingOutboxForConversation", Porte.MEDIO) { db, massa ->
        db.dao().pendingOutboxForConversation(massa.conversaAlvoId).size
    }

    @Test fun pendingOutboxForConversation_grande() = medirConsultaOutbox("BarberDao.pendingOutboxForConversation", Porte.GRANDE) { db, massa ->
        db.dao().pendingOutboxForConversation(massa.conversaAlvoId).size
    }

    @Test fun cancelSupersededOutbox_pequeno() = medirCancelSuperseded(Porte.PEQUENO)
    @Test fun cancelSupersededOutbox_medio() = medirCancelSuperseded(Porte.MEDIO)
    @Test fun cancelSupersededOutbox_grande() = medirCancelSuperseded(Porte.GRANDE)

    private fun medirCancelSuperseded(porte: Porte) = medirConsultaOutbox(
        nome = "BarberDao.cancelSupersededOutbox",
        porte = porte,
        antesDeCada = { db ->
            // Recoloca a linha em PENDING pela PK (O(1)) para todas as execuções gravarem de fato.
            db.openHelper.writableDatabase.execSQL(
                "UPDATE outbox SET state = 'PENDING' WHERE id = ?",
                arrayOf<Any>(ID_OUTBOX_PROMPT_ALVO),
            )
        },
    ) { db, massa ->
        db.dao().cancelSupersededOutbox(massa.conversaAlvoId)
        1
    }

    @Test fun confirmedAppointmentsOverlapping_pequeno() = medirConfirmedOverlapping(Porte.PEQUENO)
    @Test fun confirmedAppointmentsOverlapping_medio() = medirConfirmedOverlapping(Porte.MEDIO)
    @Test fun confirmedAppointmentsOverlapping_grande() = medirConfirmedOverlapping(Porte.GRANDE)

    private fun medirConfirmedOverlapping(porte: Porte) {
        val inicioJanela = HOJE.minusDays(1).atStartOfDay(ZONA).toInstant().toEpochMilli()
        val fimJanela = HOJE.plusDays(8).atStartOfDay(ZONA).toInstant().toEpochMilli()
        medirConsultaOutbox("BarberDao.confirmedAppointmentsOverlapping", porte) { db, _ ->
            db.dao().confirmedAppointmentsOverlapping(inicioJanela, fimJanela).size
        }
    }

    @Test fun mensagemRobo_process_pequeno() = medirMensagemRobo(Porte.PEQUENO)
    @Test fun mensagemRobo_process_medio() = medirMensagemRobo(Porte.MEDIO)
    @Test fun mensagemRobo_process_grande() = medirMensagemRobo(Porte.GRANDE)

    private fun medirConsultaOutbox(
        nome: String,
        porte: Porte,
        antesDeCada: (AppDatabase) -> Unit = {},
        consulta: suspend (AppDatabase, MassaDeTeste) -> Int,
    ) = runBlocking {
        if (nome !in aquecidas) {
            val massaPequena = obterMassa(Porte.PEQUENO)
            val dbAq = abrirBancoEmMemoria()
            try {
                popularBancoCompleto(dbAq, massaPequena, totalOutbox = Porte.PEQUENO.outbox, incluirPendentesDaAlvo = true)
                repeat(AQUECIMENTO) {
                    antesDeCada(dbAq)
                    val t0 = System.nanoTime()
                    val r = withTimeoutOrNull(LIMITE_MEDIDA_MS) { consulta(dbAq, massaPequena) }
                    val ms = nanosParaMs(System.nanoTime() - t0)
                    if (r == null || ms > LIMITE_MEDIDA_MS) {
                        imprimirEstouro(nome, porte)
                        return@runBlocking
                    }
                    consumidor += r
                }
            } finally {
                dbAq.close()
            }
            aquecidas += nome
        }

        val massa = obterMassa(porte)
        val db = abrirBancoEmMemoria()
        try {
            popularBancoCompleto(db, massa, totalOutbox = porte.outbox, incluirPendentesDaAlvo = true)
            val amostras = DoubleArray(MEDIDAS)
            var ultimoRetorno = 0
            for (i in 0 until MEDIDAS) {
                antesDeCada(db)
                val t0 = System.nanoTime()
                val r = withTimeoutOrNull(LIMITE_MEDIDA_MS) { consulta(db, massa) }
                val t1 = System.nanoTime()
                val ms = nanosParaMs(t1 - t0)
                if (r == null || ms > LIMITE_MEDIDA_MS) {
                    imprimirEstouro(nome, porte)
                    return@runBlocking
                }
                consumidor += r
                ultimoRetorno = r
                amostras[i] = ms
            }
            imprimirMedida(nome, porte, amostras, "itens=$ultimoRetorno")
        } finally {
            db.close()
        }
    }

    /**
     * Mede uma mensagem real do robô (eco da resposta anterior + cliente escolhendo profissional "1" para abrir o menu de datas),
     * que percorre outboxForConversation, pendingOutboxForConversation, cancelSupersededOutbox, confirmedAppointmentsOverlapping e pendingConfirmations.
     */
    private fun medirMensagemRobo(porte: Porte) = runBlocking {
        val nome = "OperationalMessageProcessor.process"
        val fonteAnterior = FonteDeContatos.atual
        FonteDeContatos.atual = null
        try {
            if (nome !in aquecidas) {
                val ok = executarBlocoMensagemRobo(Porte.PEQUENO, AQUECIMENTO, registrar = false)
                if (!ok) {
                    imprimirEstouro(nome, porte)
                    return@runBlocking
                }
                aquecidas += nome
            }
            executarBlocoMensagemRobo(porte, MEDIDAS, registrar = true)
        } finally {
            FonteDeContatos.atual = fonteAnterior
        }
    }

    private suspend fun executarBlocoMensagemRobo(porte: Porte, repeticoes: Int, registrar: Boolean): Boolean {
        val massa = obterMassa(porte)
        val db = abrirBancoEmMemoria()
        try {
            popularTabelasBase(db, massa)
            // Avança 5 conversas distintas até Step.PROFESSIONAL antes de encher o outbox, para medir 5 mensagens independentes.
            val corposEco = ArrayList<String>(repeticoes)
            val adaptadorSetup = FakeMessagingAdapter()
            for (k in 0 until repeticoes) {
                val chat = massa.conversasRoboIds[k]
                val rotulo = massa.clientes[k].name
                val proc = OperationalMessageProcessor(db, adaptadorSetup, enabled = { true }, now = { AGORA_MS - 30_000L })
                proc.process(OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, rotulo, listOf(OperationalEvent("setup-oi-$k", "oi", AGORA_MS - 40_000L, own = false))))
                proc.process(OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, rotulo, listOf(OperationalEvent("setup-svc-$k", "1", AGORA_MS - 35_000L, own = false))))
                proc.process(OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, rotulo, listOf(OperationalEvent("setup-pro-$k", "1", AGORA_MS - 30_000L, own = false))))
                corposEco += adaptadorSetup.sent.lastOrNull()?.second ?: ""
            }
            val jaCriadas = adaptadorSetup.sent.size
            popularOutboxEmLote(
                sqlDb = db.openHelper.writableDatabase,
                massa = massa,
                totalDesejado = (porte.outbox - jaCriadas).coerceAtLeast(0),
                incluirPendentesDaAlvo = false,
            )

            val amostras = DoubleArray(repeticoes)
            var enviadas = 0
            for (k in 0 until repeticoes) {
                val chat = massa.conversasRoboIds[k]
                val rotulo = massa.clientes[k].name
                val adaptador = FakeMessagingAdapter()
                val proc = OperationalMessageProcessor(db, adaptador, enabled = { true }, now = { AGORA_MS })
                val batch = OperationalBatch(
                    identityHash = chat,
                    identitySource = OperationalIdentitySource.SHORTCUT,
                    displayLabel = rotulo,
                    events = listOf(
                        OperationalEvent("med-own-$k", corposEco[k], AGORA_MS - 25_000L, own = true),
                        OperationalEvent("med-cli-$k", "1", AGORA_MS - 5_000L, own = false),
                    ),
                )
                val t0 = System.nanoTime()
                val envolto = withTimeoutOrNull(LIMITE_MEDIDA_MS) {
                    // Embrulha em Pair não-nulo para distinguir timeout (null) de retorno null de process().
                    proc.process(batch) to true
                }
                val t1 = System.nanoTime()
                val ms = nanosParaMs(t1 - t0)
                if (envolto == null || ms > LIMITE_MEDIDA_MS) {
                    if (registrar) imprimirEstouro("OperationalMessageProcessor.process", porte)
                    return false
                }
                if (envolto.first == SendResult.Sent) enviadas++
                consumidor += adaptador.sent.size
                amostras[k] = ms
            }
            if (registrar) imprimirMedida("OperationalMessageProcessor.process", porte, amostras, "sent=$enviadas/$repeticoes")
            return true
        } finally {
            db.close()
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Infraestrutura de medição, aquecimento e impressão
    // -----------------------------------------------------------------------------------------------------------------

    private fun medirSincrona(nome: String, porte: Porte, executar: (MassaDeTeste) -> Int) {
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "medida-sync").apply { isDaemon = true } }
        try {
            if (nome !in aquecidas) {
                val massaPequena = obterMassa(Porte.PEQUENO)
                repeat(AQUECIMENTO) {
                    val medido = rodarComLimiteSincrono(executor) { executar(massaPequena) }
                    if (medido == null || medido.second > LIMITE_MEDIDA_MS) {
                        imprimirEstouro(nome, porte)
                        return
                    }
                }
                aquecidas += nome
            }
            val massa = obterMassa(porte)
            val amostras = DoubleArray(MEDIDAS)
            var ultimo = 0
            for (i in 0 until MEDIDAS) {
                val medido = rodarComLimiteSincrono(executor) { executar(massa) }
                if (medido == null || medido.second > LIMITE_MEDIDA_MS) {
                    imprimirEstouro(nome, porte)
                    return
                }
                ultimo = medido.first
                consumidor += ultimo
                amostras[i] = medido.second
            }
            imprimirMedida(nome, porte, amostras, "itens=$ultimo")
        } finally {
            executor.shutdownNow()
        }
    }

    private fun rodarComLimiteSincrono(
        executor: ExecutorService,
        acao: () -> Int,
    ): Pair<Int, Double>? {
        val future = executor.submit(
            Callable {
                val t0 = System.nanoTime()
                val resultado = acao()
                val t1 = System.nanoTime()
                resultado to nanosParaMs(t1 - t0)
            },
        )
        return try {
            future.get(LIMITE_MEDIDA_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            null
        }
    }

    private fun imprimirMedida(nome: String, porte: Porte, amostras: DoubleArray, detalhe: String) {
        val ordenadas = amostras.sortedArray()
        val mediana = ordenadas[ordenadas.size / 2]
        val maximo = ordenadas.last()
        val lista = ordenadas.joinToString(",") { formatarMs(it) }
        println("MEDIDA|$nome|${porte.rotulo}|mediana_ms=${formatarMs(mediana)}|max_ms=${formatarMs(maximo)}|amostras_ms=$lista|$detalhe")
        System.out.flush()
    }

    private fun imprimirEstouro(nome: String, porte: Porte) {
        println("MEDIDA|$nome|${porte.rotulo}|>60000")
        System.out.flush()
    }

    private fun abrirBancoEmMemoria(): AppDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()

    // -----------------------------------------------------------------------------------------------------------------
    // População em lote numa única transação SQLite
    // -----------------------------------------------------------------------------------------------------------------

    private fun popularBancoCompleto(
        db: AppDatabase,
        massa: MassaDeTeste,
        totalOutbox: Int,
        incluirPendentesDaAlvo: Boolean,
    ) {
        val sqlDb = db.openHelper.writableDatabase
        sqlDb.beginTransaction()
        try {
            inserirTabelasBaseNaTransacao(sqlDb, massa)
            inserirOutboxNaTransacao(sqlDb, massa, totalOutbox, incluirPendentesDaAlvo)
            sqlDb.setTransactionSuccessful()
        } finally {
            sqlDb.endTransaction()
        }
    }

    private fun popularTabelasBase(db: AppDatabase, massa: MassaDeTeste) {
        val sqlDb = db.openHelper.writableDatabase
        sqlDb.beginTransaction()
        try {
            inserirTabelasBaseNaTransacao(sqlDb, massa)
            sqlDb.setTransactionSuccessful()
        } finally {
            sqlDb.endTransaction()
        }
    }

    private fun popularOutboxEmLote(
        sqlDb: SupportSQLiteDatabase,
        massa: MassaDeTeste,
        totalDesejado: Int,
        incluirPendentesDaAlvo: Boolean,
    ) {
        sqlDb.beginTransaction()
        try {
            inserirOutboxNaTransacao(sqlDb, massa, totalDesejado, incluirPendentesDaAlvo)
            sqlDb.setTransactionSuccessful()
        } finally {
            sqlDb.endTransaction()
        }
    }

    private fun inserirTabelasBaseNaTransacao(sqlDb: SupportSQLiteDatabase, massa: MassaDeTeste) {
        sqlDb.execSQL(
            "INSERT OR REPLACE INTO bot_settings (singleton, paused, timezone) VALUES (1, 0, ?)",
            arrayOf<Any>(ZONA.id),
        )
        sqlDb.compileStatement(
            "INSERT INTO services (id, name, durationMinutes, priceCents, active) VALUES (?, ?, ?, ?, 1)",
        ).use { stmt ->
            val servicos = listOf(
                Triple("svc-1", "Corte", 30 to 3500L),
                Triple("svc-2", "Barba", 30 to 2500L),
                Triple("svc-3", "Corte e Barba", 60 to 5500L),
            )
            for ((id, nome, durPreco) in servicos) {
                stmt.clearBindings()
                stmt.bindString(1, id)
                stmt.bindString(2, nome)
                stmt.bindLong(3, durPreco.first.toLong())
                stmt.bindLong(4, durPreco.second)
                stmt.executeInsert()
            }
        }
        sqlDb.compileStatement(
            "INSERT INTO professionals (id, name, active) VALUES (?, ?, 1)",
        ).use { stmt ->
            for ((idx, nome) in NOMES_PROFISSIONAIS.withIndex()) {
                stmt.clearBindings()
                stmt.bindString(1, "pro-${idx + 1}")
                stmt.bindString(2, nome)
                stmt.executeInsert()
            }
        }
        sqlDb.compileStatement(
            "INSERT INTO working_hours (id, professionalId, dayOfWeek, startMinute, endMinute) VALUES (?, ?, ?, ?, ?)",
        ).use { stmt ->
            for (p in 1..NOMES_PROFISSIONAIS.size) {
                for (dow in 1..6) {
                    stmt.clearBindings()
                    stmt.bindString(1, "wh-$p-$dow")
                    stmt.bindString(2, "pro-$p")
                    stmt.bindLong(3, dow.toLong())
                    stmt.bindLong(4, 9L * 60L)
                    stmt.bindLong(5, 18L * 60L)
                    stmt.executeInsert()
                }
            }
        }
        sqlDb.compileStatement(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed) VALUES (?, ?, ?, ?, ?)",
        ).use { stmt ->
            for (c in massa.clientes) {
                stmt.clearBindings()
                stmt.bindString(1, c.id)
                stmt.bindString(2, c.name)
                stmt.bindString(3, c.phone)
                if (c.source == null) stmt.bindNull(4) else stmt.bindString(4, c.source)
                stmt.bindLong(5, if (c.nameConfirmed) 1L else 0L)
                stmt.executeInsert()
            }
        }
        sqlDb.compileStatement(
            "INSERT INTO appointments (id, clientId, professionalId, serviceId, startsAtEpochMs, endsAtEpochMs, status, priceCents) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { stmt ->
            for (a in massa.horarios) {
                stmt.clearBindings()
                stmt.bindString(1, a.id)
                stmt.bindString(2, a.clientId)
                stmt.bindString(3, a.professionalId)
                stmt.bindString(4, a.serviceId)
                stmt.bindLong(5, a.startsAtEpochMs)
                stmt.bindLong(6, a.endsAtEpochMs)
                stmt.bindString(7, a.status)
                stmt.bindLong(8, a.priceCents)
                stmt.executeInsert()
            }
        }
        sqlDb.compileStatement(
            "INSERT INTO messaging_bindings (conversationId, displayLabel, clientId, paused, lastSeenAt, automationSince, lastProcessedAt, blocked, invalidStreak, pausedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { stmt ->
            for (b in massa.conversas) {
                stmt.clearBindings()
                stmt.bindString(1, b.conversationId)
                stmt.bindString(2, b.displayLabel)
                if (b.clientId == null) stmt.bindNull(3) else stmt.bindString(3, b.clientId)
                stmt.bindLong(4, if (b.paused) 1L else 0L)
                stmt.bindLong(5, b.lastSeenAt)
                stmt.bindLong(6, b.automationSince)
                stmt.bindLong(7, b.lastProcessedAt)
                stmt.bindLong(8, if (b.blocked) 1L else 0L)
                stmt.bindLong(9, b.invalidStreak.toLong())
                stmt.bindLong(10, b.pausedAt)
                stmt.executeInsert()
            }
        }
        sqlDb.compileStatement(
            "INSERT INTO conversation_sessions (conversationId, clientId, step, service, professional, date, time, paused, updatedAt, bookingKey, mode, targetAppointmentId) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).use { stmt ->
            for (s in massa.sessoes) {
                stmt.clearBindings()
                stmt.bindString(1, s.conversationId)
                stmt.bindString(2, s.clientId)
                stmt.bindString(3, s.step)
                if (s.service == null) stmt.bindNull(4) else stmt.bindString(4, s.service)
                if (s.professional == null) stmt.bindNull(5) else stmt.bindString(5, s.professional)
                if (s.date == null) stmt.bindNull(6) else stmt.bindString(6, s.date)
                if (s.time == null) stmt.bindNull(7) else stmt.bindString(7, s.time)
                stmt.bindLong(8, if (s.paused) 1L else 0L)
                stmt.bindLong(9, s.updatedAt)
                stmt.bindString(10, s.bookingKey)
                stmt.bindString(11, s.mode)
                if (s.targetAppointmentId == null) stmt.bindNull(12) else stmt.bindString(12, s.targetAppointmentId)
                stmt.executeInsert()
            }
        }
    }

    private fun inserirOutboxNaTransacao(
        sqlDb: SupportSQLiteDatabase,
        massa: MassaDeTeste,
        totalDesejado: Int,
        incluirPendentesDaAlvo: Boolean,
    ) {
        if (totalDesejado <= 0) return
        val conversasReais = massa.conversasReaisIds
        val reservadas = massa.conversasRoboIds.toHashSet()
        val outrasConversas = conversasReais.filter { it !in reservadas }.ifEmpty { conversasReais }
        val corpos = arrayOf(
            "Olá! Como posso ajudar?\n1️⃣ Agendar horário\n2️⃣ Meus agendamentos\n3️⃣ Falar com o barbeiro",
            "Escolha o serviço pelo número:\n1️⃣ Corte — R$ 35 · 30 min\n2️⃣ Barba — R$ 25 · 30 min\n3️⃣ Corte e Barba — R$ 55 · 1 h",
            "Horário confirmado! Corte com André em 23/12/2026 às 10:00. Te esperamos na barbearia.",
            "Escolha o dia pelo número:\n1️⃣ Hoje 22/12\n2️⃣ Amanhã 23/12\n3️⃣ Qui 24/12",
            "Perfeito! Qual horário fica melhor para você?\n1️⃣ 09:00\n2️⃣ 09:30\n3️⃣ 10:00",
        )
        var gravadas = 0
        sqlDb.compileStatement(
            "INSERT INTO outbox (id, conversationId, body, deduplicationKey, state, attempts, nextAttemptAt) VALUES (?, ?, ?, ?, ?, ?, ?)",
        ).use { stmt ->
            fun inserir(id: String, convId: String, body: String, dedup: String, state: String, attempts: Long) {
                stmt.clearBindings()
                stmt.bindString(1, id)
                stmt.bindString(2, convId)
                stmt.bindString(3, body)
                stmt.bindString(4, dedup)
                stmt.bindString(5, state)
                stmt.bindLong(6, attempts)
                stmt.bindLong(7, 0L)
                stmt.executeInsert()
                gravadas++
            }

            // Mantém <= 18 linhas por conversa reservada (abaixo do LIMIT 30 de outboxForConversation) para o scan percorrer a tabela toda.
            val passoReservada = (totalDesejado / (reservadas.size * 14).coerceAtLeast(1)).coerceAtLeast(1)
            val contagemReservada = IntArray(massa.conversasRoboIds.size)
            val pendentesFixas = if (incluirPendentesDaAlvo) 2 else 0
            val limiteComuns = (totalDesejado - pendentesFixas).coerceAtLeast(0)

            var seq = 0
            while (gravadas < limiteComuns) {
                val usarReservada = seq % passoReservada == 0
                val idxRes = (seq / passoReservada) % massa.conversasRoboIds.size
                val convId = if (usarReservada && contagemReservada[idxRes] < 14) {
                    contagemReservada[idxRes]++
                    massa.conversasRoboIds[idxRes]
                } else {
                    outrasConversas[seq % outrasConversas.size]
                }
                val isReservada = convId in reservadas
                val mod = seq % 200
                val (state, attempts, dedup) = when {
                    !isReservada && mod == 0 -> Triple("PENDING", 0L, "reply:med-out-$seq")
                    !isReservada && mod == 1 -> Triple("PENDING", 0L, "confirm:med-out-$seq|a:a-${seq % massa.horarios.size}")
                    mod in 2..4 -> Triple("FAILED", 3L, "reply:med-out-$seq")
                    mod in 5..24 -> Triple("CANCELLED", 0L, "reply:med-out-$seq")
                    mod in 25..44 -> Triple("SENT", 1L, "confirm:med-out-$seq|a:a-${seq % massa.horarios.size}")
                    else -> Triple("SENT", 1L, "reply:med-out-$seq")
                }
                inserir("med-out-$seq", convId, corpos[seq % corpos.size], dedup, state, attempts)
                seq++
            }
            if (incluirPendentesDaAlvo && gravadas < totalDesejado) {
                inserir(
                    ID_OUTBOX_PROMPT_ALVO,
                    massa.conversaAlvoId,
                    corpos[1],
                    "reply:med-alvo-prompt",
                    "PENDING",
                    0L,
                )
            }
            if (incluirPendentesDaAlvo && gravadas < totalDesejado) {
                inserir(
                    ID_OUTBOX_CONFIRM_ALVO,
                    massa.conversaAlvoId,
                    corpos[2],
                    "confirm:med-alvo-confirm|a:${massa.horarios.first().id}",
                    "PENDING",
                    0L,
                )
            }
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Gerador de massa determinístico e variado por porte
    // -----------------------------------------------------------------------------------------------------------------

    private enum class Porte(
        val rotulo: String,
        val clientes: Int,
        val horarios: Int,
        val contatos: Int,
        val conversas: Int,
        val outbox: Int,
        val importar: Int,
        val diasHistorico: Long,
    ) {
        PEQUENO("PEQUENO", clientes = 300, horarios = 1_500, contatos = 500, conversas = 200, outbox = 5_000, importar = 100, diasHistorico = 180L),
        MEDIO("MEDIO", clientes = 1_000, horarios = 8_000, contatos = 1_500, conversas = 600, outbox = 30_000, importar = 300, diasHistorico = 730L),
        GRANDE("GRANDE", clientes = 3_000, horarios = 20_000, contatos = 5_000, conversas = 1_500, outbox = 70_000, importar = 1_000, diasHistorico = 1_095L),
    }

    private class MassaDeTeste(
        val porte: Porte,
        val clientes: List<ClientEntity>,
        val conversas: List<MessagingBindingEntity>,
        val sessoes: List<ConversationSessionEntity>,
        val horarios: List<AppointmentEntity>,
        val contatos: List<ContatoCelular>,
        val contatosReconhecidos: List<ContatoReconhecido>,
        val escolhasImportacao: ContatosEscolhas,
        val escolhasBloqueio: ContatosEscolhas,
        val marcasImportacao: Map<String, MarcaContato>,
        val chavesEscolhidasImportacao: Set<String>,
        val conversasRoboIds: List<String>,
        val conversasReaisIds: List<String>,
        val nomeClienteBusca: String,
        val nomeContatoBusca: String,
    ) {
        val conversaAlvoId: String get() = conversasRoboIds.first()
    }

    private companion object {
        const val AQUECIMENTO = 5
        const val MEDIDAS = 5
        const val LIMITE_MEDIDA_MS = 60_000L
        const val ID_OUTBOX_PROMPT_ALVO = "med-out-alvo-prompt"
        const val ID_OUTBOX_CONFIRM_ALVO = "med-out-alvo-confirm"

        val ZONA: ZoneId = ZoneId.of("America/Sao_Paulo")
        val LOCALE_PT_BR: Locale = Locale.forLanguageTag("pt-BR")
        val HOJE: LocalDate = LocalDate.of(2026, 12, 22)
        val AGORA_MS: Long = LocalDateTime.of(HOJE, LocalTime.of(9, 0)).atZone(ZONA).toInstant().toEpochMilli()

        val NOMES_PROFISSIONAIS = listOf("André", "Bruno", "Caio", "Diego")
        val DDDS = listOf("34", "11", "21", "31", "41", "51", "61", "71", "81", "85")

        val PRENOMES = listOf(
            "André", "João", "José", "Antônio", "Vinícius", "Mário", "Sérgio", "Rogério", "Fábio", "César",
            "Lúcio", "Márcio", "Tássio", "Érico", "Ícaro", "Óscar", "Júlio", "Flávio", "Cláudio", "Luís",
            "Théo", "Otávio", "Cauã", "Cícero", "Sebastião", "Mateus", "Gabriel", "Lucas", "Pedro", "Rafael",
            "Bruno", "Felipe", "Diego", "Carlos", "Marcos", "Renato", "Rodrigo", "Paulo", "Thiago", "Gustavo",
            "Leonardo", "Eduardo", "Henrique", "Danilo", "Murilo", "Breno", "Igor", "Davi", "Luan", "Valdir",
        )
        val SOBRENOMES = listOf(
            "Silva", "Souza", "Oliveira", "Pereira", "Costa", "Rodrigues", "Almeida", "Nascimento", "Lima", "Araújo",
            "Fernandes", "Carvalho", "Gomes", "Martins", "Rocha", "Ribeiro", "Alves", "Monteiro", "Mendes", "Barros",
            "Freitas", "Barbosa", "Mendonça", "Moura", "Cavalcanti", "Dias", "Castro", "Campos", "Cardoso", "Teixeira",
            "Nogueira", "Farias", "Guedes", "Tavares", "Peixoto", "Siqueira", "Borges", "Azevedo", "Ferreira", "Machado",
            "Gonçalves", "Correia", "Macedo", "Ramos", "Nunes", "Sá", "Lopes", "Dantas", "Rezende", "Guimarães",
        )
        val SUFIXOS_SOBRENOME = listOf(
            "", "Júnior", "Filho", "Neto", "Brandão", "Galvão", "Simões", "Assunção", "Aragão", "Magalhães",
        )

        @Volatile
        var consumidor: Int = 0

        val aquecidas = HashSet<String>()
        val cacheMassas = EnumMap<Porte, MassaDeTeste>(Porte::class.java)

        fun nanosParaMs(nanos: Long): Double = nanos / 1_000_000.0
        fun formatarMs(ms: Double): String = String.format(Locale.ROOT, "%.2f", ms)

        fun obterMassa(porte: Porte): MassaDeTeste = cacheMassas.getOrPut(porte) { gerarMassa(porte) }

        fun gerarNomesUnicos(quantidade: Int, rng: Random): List<String> {
            val candidatos = ArrayList<String>(quantidade + 500)
            val vistos = HashSet<String>(quantidade * 2)
            for (suf in SUFIXOS_SOBRENOME) {
                for (p in PRENOMES) {
                    for (s in SOBRENOMES) {
                        if (suf == s) continue
                        val nome = if (suf.isEmpty()) "$p $s" else "$p $s $suf"
                        if (vistos.add(contactNameKey(nome))) {
                            candidatos += nome
                            if (candidatos.size >= quantidade + 500) break
                        }
                    }
                    if (candidatos.size >= quantidade + 500) break
                }
                if (candidatos.size >= quantidade + 500) break
            }
            candidatos.shuffle(rng)
            return candidatos.take(quantidade)
        }

        /** Gera telefones celulares brasileiros válidos (96..99) com sufixos de 8 dígitos estritamente únicos por [indice]. */
        fun gerarTelefone(indice: Int, variacao: Int = indice): Pair<String, String> {
            val ddd = DDDS[indice % DDDS.size]
            val assinante = (960_000_000L + indice.toLong() * 13L).toString()
            val normalizado = "+55$ddd$assinante"
            val formatado = when (variacao % 5) {
                0 -> "($ddd) ${assinante.substring(0, 5)}-${assinante.substring(5)}"
                1 -> "+55 $ddd ${assinante.substring(0, 5)}-${assinante.substring(5)}"
                2 -> "$ddd$assinante"
                3 -> "($ddd) ${assinante.substring(1, 5)}-${assinante.substring(5)}"
                else -> "0$ddd ${assinante.substring(0, 5)}-${assinante.substring(5)}"
            }
            return formatado to normalizado
        }

        fun conversaIdHex(indice: Int): String = String.format(Locale.ROOT, "wa:%064x", indice + 1)

        fun gerarMassa(porte: Porte): MassaDeTeste {
            val rng = Random(20261222L + porte.ordinal * 997L)
            val nomesPool = gerarNomesUnicos(porte.clientes + porte.contatos + porte.conversas + 200, rng)
            var cursorNome = 0
            fun proximoNome(): String = nomesPool[cursorNome++]
            var cursorTel = 1
            fun proximoTel(): Int = cursorTel++

            // Tamanhos das fatias de contatos e conversas ligadas a elas.
            val qtdRobo = 5
            val qtdFatiaA = porte.importar // já é cliente pelo telefone
            val qtdFatiaB = when (porte) { Porte.PEQUENO -> 10; Porte.MEDIO -> 30; Porte.GRANDE -> 50 } // JaEClientePeloWhatsApp
            val qtdFatiaC = porte.importar // escolhidos como CLIENTE
            val qtdFatiaD = porte.importar // escolhidos como BLOQUEAR
            val qtdFatiaE = porte.contatos - qtdFatiaA - qtdFatiaB - qtdFatiaC - qtdFatiaD

            val qtdConvFatiaC = when (porte) { Porte.PEQUENO -> 15; Porte.MEDIO -> 45; Porte.GRANDE -> 100 }
            val qtdConvFatiaCProvisorio = qtdConvFatiaC / 2
            val qtdConvFatiaDNome = when (porte) { Porte.PEQUENO -> 25; Porte.MEDIO -> 75; Porte.GRANDE -> 200 }
            val qtdConvFatiaDTelefone = when (porte) { Porte.PEQUENO -> 15; Porte.MEDIO -> 45; Porte.GRANDE -> 120 }
            val qtdMarcadoresPre = when (porte) { Porte.PEQUENO -> 10; Porte.MEDIO -> 25; Porte.GRANDE -> 60 }

            // ---- 1. Clientes ----
            val clientes = ArrayList<ClientEntity>(porte.clientes)
            val telefoneIndicePorCliente = HashMap<String, Int>(porte.clientes * 2)

            // 0..4: clientes confirmados das 5 conversas do robô (sem duplicidade).
            for (i in 0 until qtdRobo) {
                val id = String.format(Locale.ROOT, "c-%05d", i + 1)
                val telIdx = proximoTel()
                telefoneIndicePorCliente[id] = telIdx
                clientes += ClientEntity(id, proximoNome(), gerarTelefone(telIdx, 0).first, source = null, nameConfirmed = true)
            }
            // Clientes confirmados SEM telefone para Fatia B (JaEClientePeloWhatsApp).
            val clientesFatiaB = ArrayList<ClientEntity>(qtdFatiaB)
            for (i in 0 until qtdFatiaB) {
                val id = String.format(Locale.ROOT, "c-%05d", clientes.size + 1)
                val c = ClientEntity(id, proximoNome(), phone = "", source = "whatsapp", nameConfirmed = true)
                clientes += c
                clientesFatiaB += c
            }
            // Clientes provisórios do robô ligados a parte das conversas da Fatia C.
            val clientesProvisoriosC = ArrayList<ClientEntity>(qtdConvFatiaCProvisorio)
            for (i in 0 until qtdConvFatiaCProvisorio) {
                val id = String.format(Locale.ROOT, "c-%05d", clientes.size + 1)
                val c = ClientEntity(id, proximoNome(), phone = "", source = "whatsapp", nameConfirmed = false)
                clientes += c
                clientesProvisoriosC += c
            }
            // Clientes confirmados usados pela Fatia A (contatos que já são clientes pelo telefone).
            val clientesFatiaA = ArrayList<ClientEntity>(qtdFatiaA)
            for (i in 0 until qtdFatiaA) {
                val id = String.format(Locale.ROOT, "c-%05d", clientes.size + 1)
                val telIdx = proximoTel()
                telefoneIndicePorCliente[id] = telIdx
                val nome = proximoNome()
                val source = if (i % 3 == 0) {
                    encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = null, apelido = null, chaveHash = preBlockId("cli-$id")))
                } else {
                    null
                }
                val c = ClientEntity(id, nome, gerarTelefone(telIdx, i).first, source = source, nameConfirmed = true)
                clientes += c
                clientesFatiaA += c
            }
            // Demais clientes: mistura de origens (inclusive Contatos com nome pendente) e ~5% de nomes repetidos.
            val inicioRestoClientes = clientes.size
            val alvoRepetidosClientes = (porte.clientes * 5) / 100
            var repetidosClientesFeitos = 0
            while (clientes.size < porte.clientes) {
                val idx = clientes.size
                val id = String.format(Locale.ROOT, "c-%05d", idx + 1)
                val telIdx = proximoTel()
                telefoneIndicePorCliente[id] = telIdx
                val repetir = repetidosClientesFeitos < alvoRepetidosClientes && idx > inicioRestoClientes + 2 && idx % 10 == 0
                val nome = if (repetir) {
                    repetidosClientesFeitos++
                    clientes[idx - 3].name
                } else {
                    proximoNome()
                }
                val source = when (idx % 10) {
                    0, 1, 2 -> encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = nome, apelido = null, chaveHash = preBlockId("cli-$id")))
                    3, 4 -> "whatsapp"
                    else -> null
                }
                val telefone = if (idx % 10 == 4) "" else gerarTelefone(telIdx, idx).first
                clientes += ClientEntity(id, nome, telefone, source = source, nameConfirmed = true)
            }

            // ---- 2. Contatos do celular (K = 500 / 1.500 / 5.000) ----
            val contatosLista = ArrayList<ContatoCelular>(porte.contatos)
            val chavesImportar = HashSet<String>(qtdFatiaC * 2)
            val chavesBloquear = HashSet<String>(qtdFatiaD * 2)
            val contatosFatiaC = ArrayList<ContatoCelular>(qtdFatiaC)
            val contatosFatiaD = ArrayList<ContatoCelular>(qtdFatiaD)
            val contatosFatiaE = ArrayList<ContatoCelular>(qtdFatiaE)
            var nextContactId = 1L

            // Fatia A: já são clientes pelo telefone (variação de máscara/DDI/9º dígito).
            for ((i, cli) in clientesFatiaA.withIndex()) {
                val telIdx = telefoneIndicePorCliente.getValue(cli.id)
                val (numStr, norm) = gerarTelefone(telIdx, i + 1)
                val numeros = if (i % 8 == 0) {
                    val (extra, extraNorm) = gerarTelefone(proximoTel(), i)
                    listOf(NumeroContato(extra, extraNorm, Phone.TYPE_HOME, null), NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null))
                } else {
                    listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null))
                }
                val id = nextContactId++
                contatosLista += ContatoCelular(id, "lk-a-$i", if (i % 4 == 0) proximoNome() else cli.name, numeros)
            }
            // Fatia B: JaEClientePeloWhatsApp (mesmo nome do cliente sem telefone, 1 número inédito).
            for ((i, cli) in clientesFatiaB.withIndex()) {
                val (numStr, norm) = gerarTelefone(proximoTel(), i)
                val id = nextContactId++
                contatosLista += ContatoCelular(id, "lk-b-$i", cli.name, listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null)))
            }
            // Fatia C: escolhidos para importar como CLIENTE (parte com nome dos provisórios do robô, parte com conversa solta, parte livres).
            for (i in 0 until qtdFatiaC) {
                val nome = if (i < qtdConvFatiaCProvisorio) clientesProvisoriosC[i].name else proximoNome()
                val (numStr, norm) = gerarTelefone(proximoTel(), i)
                val numeros = if (i % 10 == 0) {
                    val (extra, extraNorm) = gerarTelefone(proximoTel(), i + 2)
                    listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null), NumeroContato(extra, extraNorm, Phone.TYPE_WORK, null))
                } else {
                    listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null))
                }
                val id = nextContactId++
                val chave = "lk-c-$i"
                val c = ContatoCelular(id, chave, nome, numeros)
                contatosLista += c
                contatosFatiaC += c
                chavesImportar += chave
            }
            // Fatia D: escolhidos para BLOQUEAR em lote (nomes únicos, parte com conversa pelo nome, parte pelo telefone, parte marcadores).
            val telIdxFatiaD = IntArray(qtdFatiaD)
            for (i in 0 until qtdFatiaD) {
                val nome = proximoNome()
                val telIdx = proximoTel()
                telIdxFatiaD[i] = telIdx
                val (numStr, norm) = gerarTelefone(telIdx, i)
                val numeros = if (i % 10 == 0) {
                    val (extra, extraNorm) = gerarTelefone(proximoTel(), i + 3)
                    listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null), NumeroContato(extra, extraNorm, Phone.TYPE_WORK, null))
                } else {
                    listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null))
                }
                val id = nextContactId++
                val chave = "lk-d-$i"
                val c = ContatoCelular(id, chave, nome, numeros)
                contatosLista += c
                contatosFatiaD += c
                chavesBloquear += chave
            }
            // Fatia E: contatos extras, contendo ~5% do total de contatos com nomes repetidos (homônimos com telefones diferentes).
            val paresHomonimos = ((porte.contatos * 5) / 100 / 2).coerceAtMost(qtdFatiaE / 2)
            for (i in 0 until qtdFatiaE) {
                val nome = if (i < paresHomonimos * 2) {
                    if (i % 2 == 0) proximoNome() else contatosFatiaE[i - 1].nome
                } else {
                    proximoNome()
                }
                val (numStr, norm) = gerarTelefone(proximoTel(), i)
                val id = nextContactId++
                val c = ContatoCelular(id, "lk-e-$i", nome, listOf(NumeroContato(numStr, norm, Phone.TYPE_MOBILE, null)))
                contatosLista += c
                contatosFatiaE += c
            }

            // Ordena os contatos pelo collator pt-BR igual ao AndroidContatosFonte.
            val collator = Collator.getInstance(LOCALE_PT_BR).apply {
                strength = Collator.SECONDARY
                decomposition = Collator.CANONICAL_DECOMPOSITION
            }
            contatosLista.sortWith { a, b ->
                collator.compare(a.nome, b.nome).takeIf { it != 0 }
                    ?: a.nome.compareTo(b.nome).takeIf { it != 0 }
                    ?: a.chave.compareTo(b.chave)
            }

            // ---- 3. Conversas (M = 200 / 600 / 1.500; exatamente 30% com rótulo de telefone) ----
            val conversas = ArrayList<MessagingBindingEntity>(porte.conversas)
            val sessoes = ArrayList<ConversationSessionEntity>(porte.conversas / 2)
            val conversasRoboIds = ArrayList<String>(qtdRobo)
            val alvoRotuloTelefone = (porte.conversas * 30) / 100
            var rotulosTelefoneUsados = 0
            var seqConv = 0

            fun novaConversaReal(
                rotulo: String,
                clientId: String?,
                paused: Boolean = false,
                blocked: Boolean = false,
                lastSeenAt: Long = AGORA_MS - 3_600_000L,
                pausedAt: Long = 0L,
                invalidStreak: Int = 0,
                automationSince: Long = AGORA_MS - 7_200_000L,
                lastProcessedAt: Long = lastSeenAt,
            ): MessagingBindingEntity {
                val id = conversaIdHex(seqConv++)
                return MessagingBindingEntity(
                    conversationId = id,
                    displayLabel = rotulo,
                    clientId = clientId,
                    paused = paused,
                    lastSeenAt = lastSeenAt,
                    automationSince = automationSince,
                    lastProcessedAt = lastProcessedAt,
                    blocked = blocked,
                    invalidStreak = invalidStreak,
                    pausedAt = pausedAt,
                )
            }

            // 3a. As 5 conversas ativas do robô (índices 0..4), ligadas a clientes confirmados exclusivos.
            for (k in 0 until qtdRobo) {
                val cli = clientes[k]
                val b = novaConversaReal(
                    rotulo = cli.name,
                    clientId = cli.id,
                    lastSeenAt = AGORA_MS - 120_000L,
                    automationSince = AGORA_MS - 3_600_000L,
                    lastProcessedAt = AGORA_MS - 120_000L,
                )
                conversas += b
                conversasRoboIds += b.conversationId
            }
            // 3b. Conversas da Fatia B (clientes confirmados sem telefone -> JaEClientePeloWhatsApp).
            for (cli in clientesFatiaB) {
                val b = novaConversaReal(cli.name, cli.id, lastSeenAt = AGORA_MS - 86_400_000L)
                conversas += b
            }
            // 3c. Conversas da Fatia C: metade ligadas a provisórios do robô, metade sem cliente.
            for (i in 0 until qtdConvFatiaC) {
                val contato = contatosFatiaC[i]
                val clientId = if (i < qtdConvFatiaCProvisorio) clientesProvisoriosC[i].id else null
                val b = novaConversaReal(contato.nome, clientId, lastSeenAt = AGORA_MS - (i + 1) * 60_000L)
                conversas += b
            }
            // 3d. Conversas reais da Fatia D: parte pelo nome, parte pelo rótulo de telefone (exercita conversasPorTelefone).
            for (i in 0 until qtdConvFatiaDNome) {
                val contato = contatosFatiaD[i]
                val b = novaConversaReal(contato.nome, clientId = null, lastSeenAt = AGORA_MS - (i + 5) * 60_000L)
                conversas += b
            }
            for (i in 0 until qtdConvFatiaDTelefone) {
                val idxD = qtdConvFatiaDNome + i
                val rotuloTel = gerarTelefone(telIdxFatiaD[idxD], 1).first // "+55 DD 9XXXX-XXXX"
                val b = novaConversaReal(rotuloTel, clientId = null, lastSeenAt = AGORA_MS - (i + 10) * 60_000L)
                conversas += b
                rotulosTelefoneUsados++
            }
            // 3e. Marcadores de pré-bloqueio para contatos da Fatia E (fora dos homônimos).
            val inicioMarcadoresE = paresHomonimos * 2
            for (i in 0 until qtdMarcadoresPre) {
                val contato = contatosFatiaE[inicioMarcadoresE + i]
                conversas += MessagingBindingEntity(
                    conversationId = preBlockId(contato.chave),
                    displayLabel = contato.nome,
                    clientId = null,
                    paused = true,
                    lastSeenAt = 0L,
                    blocked = true,
                    pausedAt = 0L,
                )
            }
            // 3f. Demais conversas até completar `porte.conversas`, cumprindo 30% exatos com rótulo de telefone e variedade de estados.
            var cursorClienteConv = qtdRobo + qtdFatiaB + qtdConvFatiaCProvisorio
            var restoIdx = 0
            while (conversas.size < porte.conversas) {
                val usarTelefone = rotulosTelefoneUsados < alvoRotuloTelefone
                val cli = if (restoIdx % 5 != 0 && cursorClienteConv < clientes.size) {
                    clientes[cursorClienteConv++]
                } else {
                    null
                }
                val rotulo = if (usarTelefone) {
                    rotulosTelefoneUsados++
                    val telIdx = cli?.let { telefoneIndicePorCliente[it.id] } ?: proximoTel()
                    gerarTelefone(telIdx, 1).first
                } else {
                    cli?.name ?: proximoNome()
                }
                val mod = restoIdx % 10
                val lastSeen = when (mod) {
                    0, 1 -> AGORA_MS - (5L + restoIdx % 20) * 60_000L // últimos 30 min (atendendoAgora)
                    2, 3 -> AGORA_MS - 86_400_000L // ontem
                    else -> AGORA_MS - (3L + restoIdx % 60) * 86_400_000L
                }
                val paused = mod in listOf(4, 5, 6, 8)
                val blocked = mod == 8
                val pausedAt = when (mod) {
                    4 -> AGORA_MS - 20 * 60_000L // pausa de 1h ativa
                    5 -> 0L // pausa sem prazo
                    6 -> AGORA_MS - 15 * 60_000L // anti-loop
                    else -> 0L
                }
                val streak = if (mod == 6) 3 else 0
                val b = novaConversaReal(
                    rotulo = rotulo,
                    clientId = cli?.id,
                    paused = paused,
                    blocked = blocked,
                    lastSeenAt = lastSeen,
                    pausedAt = pausedAt,
                    invalidStreak = streak,
                )
                conversas += b
                if (cli != null && !blocked) {
                    when (mod) {
                        7 -> sessoes += ConversationSessionEntity(b.conversationId, cli.id, "HUMAN", null, null, null, null, false, lastSeen, "bk-$restoIdx")
                        0, 1 -> sessoes += ConversationSessionEntity(b.conversationId, cli.id, "SERVICE", "svc-1", null, null, null, false, lastSeen, "bk-$restoIdx")
                        2 -> sessoes += ConversationSessionEntity(b.conversationId, cli.id, "COMPLETE", "svc-1", "pro-1", HOJE.toString(), "10:00", false, lastSeen, "bk-$restoIdx")
                    }
                }
                restoIdx++
            }
            val conversasReaisIds = conversas.filter { it.lastSeenAt > 0L }.map { it.conversationId }

            // ---- 4. Horários (A = 1.500 / 8.000 / 20.000) ----
            val horarios = ArrayList<AppointmentEntity>(porte.horarios)
            val inicioPassadoMs = LocalDateTime.of(HOJE.minusDays(porte.diasHistorico), LocalTime.of(8, 0))
                .atZone(ZONA).toInstant().toEpochMilli()
            val fimPassadoMs = LocalDateTime.of(HOJE.minusDays(1), LocalTime.of(19, 0))
                .atZone(ZONA).toInstant().toEpochMilli()
            val qtdFuturos = minOf((porte.horarios * 5) / 100, 180)
            val qtdPassados = porte.horarios - qtdFuturos
            val passoPassado = ((fimPassadoMs - inicioPassadoMs) / qtdPassados.coerceAtLeast(1)).coerceAtLeast(60_000L)
            val duracao30 = 30 * 60_000L

            for (i in 0 until qtdPassados) {
                val start = inicioPassadoMs + i.toLong() * passoPassado
                val cli = clientes[i % clientes.size]
                val proId = "pro-${(i % NOMES_PROFISSIONAIS.size) + 1}"
                val svcId = "svc-${(i % 3) + 1}"
                val status = if (i % 10 == 0) "CANCELLED" else "CONFIRMED"
                horarios += AppointmentEntity(
                    id = "a-$i",
                    clientId = cli.id,
                    professionalId = proId,
                    serviceId = svcId,
                    startsAtEpochMs = start,
                    endsAtEpochMs = start + duracao30,
                    status = status,
                    priceCents = 3500L,
                )
            }
            // Futuros espalhados em hoje + próximos 13 dias, mantendo vários horários livres por dia para o dateMenu.
            val horasFuturas = listOf(LocalTime.of(10, 0), LocalTime.of(11, 30), LocalTime.of(14, 0), LocalTime.of(16, 0))
            for (j in 0 until qtdFuturos) {
                val dia = HOJE.plusDays((j % 14).toLong())
                val hora = horasFuturas[(j / 14) % horasFuturas.size]
                val start = LocalDateTime.of(dia, hora).atZone(ZONA).toInstant().toEpochMilli()
                val idx = qtdPassados + j
                val cli = clientes[(j * 7) % clientes.size]
                val proId = "pro-${(j % NOMES_PROFISSIONAIS.size) + 1}"
                val status = if (j % 12 == 0) "CANCELLED" else "CONFIRMED"
                horarios += AppointmentEntity(
                    id = "a-$idx",
                    clientId = cli.id,
                    professionalId = proId,
                    serviceId = "svc-1",
                    startsAtEpochMs = start,
                    endsAtEpochMs = start + duracao30,
                    status = status,
                    priceCents = 3500L,
                )
            }

            // ---- 5. Pré-computação para buscas e escolhas da tela Contatos ----
            val reconhecidos = reconhecerContatos(contatosLista, clientes, conversas)
            val marcasImportacao = chavesImportar.associateWith { MarcaContato(TipoEscolha.CLIENTE, 0) }
            val marcasBloqueio = chavesBloquear.associateWith { MarcaContato(TipoEscolha.BLOQUEAR, 0) }
            val escolhasImportacao = ContatosEscolhas(
                escolhas = escolhasValidas(reconhecidos, marcasImportacao),
                completarTelefone = reconhecidos.filter { it.reconhecimento is Reconhecimento.JaEClientePeloWhatsApp },
            )
            val escolhasBloqueio = ContatosEscolhas(
                escolhas = escolhasValidas(reconhecidos, marcasBloqueio),
                completarTelefone = emptyList(),
            )

            // Escolhe nomes reais com acento no meio das listas para as buscas de nome inteiro.
            val nomeClienteBusca = clientes.drop(clientes.size / 2).firstOrNull { it.name.any { ch -> ch.code > 127 } }?.name
                ?: clientes[clientes.size / 2].name
            val nomeContatoBusca = contatosLista.drop(contatosLista.size / 2).firstOrNull { it.nome.any { ch -> ch.code > 127 } }?.nome
                ?: contatosLista[contatosLista.size / 2].nome

            return MassaDeTeste(
                porte = porte,
                clientes = clientes,
                conversas = conversas,
                sessoes = sessoes,
                horarios = horarios,
                contatos = contatosLista,
                contatosReconhecidos = reconhecidos,
                escolhasImportacao = escolhasImportacao,
                escolhasBloqueio = escolhasBloqueio,
                marcasImportacao = marcasImportacao,
                chavesEscolhidasImportacao = chavesImportar,
                conversasRoboIds = conversasRoboIds,
                conversasReaisIds = conversasReaisIds,
                nomeClienteBusca = nomeClienteBusca,
                nomeContatoBusca = nomeContatoBusca,
            )
        }
    }
}
