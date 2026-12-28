package com.barberflow.app.contatos

import android.content.Context
import android.os.Looper
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.clientesconversas.FotoBloqueio
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.ui.ClientesHarness
import com.barberflow.app.ui.FreshSandboxRunner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regressões da fatia `porte-0580-dao-perf` em `contatos/`:
 * - `saoMesmaPessoa` O(k) (incluindo triângulo de 3 chaves, 4ª chave, estrangeiro vs BR, DDD);
 * - `ContatosImportacao`: `anotarOutrosQueEscreveram` indexado e `desfazerConversasPorGrupo` transitivo;
 * - `ContatosRenomeSync`: respeito a `DataMaintenanceLock` e `ManutencoesTerminadas`;
 * - `ContatosListaTela`: offloading > 64 itens fora da Main thread, `LISTA_CONFERINDO` e
 *   *stale-while-revalidate* pelo mesmo `lidos` preservando lista e `QualNumeroSheet`.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
internal class ContatosPerfLock0580Test : ClientesHarness() {
    private lateinit var db: AppDatabase
    private lateinit var fonte: FonteFalsa
    private lateinit var importacao: ContatosImportacao
    private val agora = 3_000_000L

    private val dao get() = db.dao()

    private class FonteFalsa(
        var leitura: LeituraContatos,
        var aoLer: (suspend () -> Unit)? = null,
    ) : ContatosFonte {
        override suspend fun ler(): LeituraContatos {
            aoLer?.invoke()
            return leitura
        }
    }

    /** Dispatcher manual de fila que executa cada bloco em thread worker dedicada (fora da Main thread). */
    private class DispatcherControlado : CoroutineDispatcher() {
        private val worker = Executors.newSingleThreadExecutor()
        private val fila = ArrayDeque<Runnable>()
        val threadsUsadas = mutableListOf<Thread>()
        val enfileirados: Int get() = synchronized(fila) { fila.size }

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(fila) { fila.addLast(block) }
        }

        fun drenarTudo() {
            while (true) {
                val next = synchronized(fila) { fila.removeFirstOrNull() } ?: break
                val erro = AtomicReference<Throwable?>(null)
                worker.submit {
                    synchronized(threadsUsadas) { threadsUsadas += Thread.currentThread() }
                    try {
                        next.run()
                    } catch (t: Throwable) {
                        erro.set(t)
                    }
                }.get()
                erro.get()?.let { throw it }
            }
        }

        fun fechar() {
            worker.shutdownNow()
        }
    }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        fonte = FonteFalsa(LeituraContatos.Lidos(emptyList(), truncado = false))
        importacao = ContatosImportacao(db, fonte, agora = { agora })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun num(texto: String, norm: String? = null, tipo: Int = Phone.TYPE_MOBILE) =
        NumeroContato(texto, norm, tipo, null)

    private fun contato(chave: String, nome: String, vararg numeros: NumeroContato) =
        ContatoCelular(chave.hashCode().toLong(), chave, nome, numeros.toList())

    private fun cliente(id: String, nome: String, telefone: String, source: String? = null) =
        ClientEntity(id, nome, telefone, source, nameConfirmed = true)

    private fun conversa(
        id: String,
        rotulo: String,
        clientId: String? = null,
        bloqueada: Boolean = false,
        automationSince: Long = 10L,
    ) = MessagingBindingEntity(
        conversationId = id,
        displayLabel = rotulo,
        clientId = clientId,
        paused = false,
        lastSeenAt = agora - 10_000L,
        blocked = bloqueada,
        automationSince = automationSince,
    )

    @Test(timeout = 30_000)
    fun `saoMesmaPessoa preserves pairwise semantics including triangle of two-key contacts and DDD boundaries`() {
        val a = "+5534991112222"
        val b = "+5534993334444"
        val c = "+5534995556666"
        val d = "+5534997778888"

        val cAB = contato("k-ab", "Ana", num(a, b))
        val cBC = contato("k-bc", "Ana", num(b, c))
        val cAC = contato("k-ac", "Ana", num(a, c))
        val cAD = contato("k-ad", "Ana", num(a, d))
        val cAOnly = contato("k-a", "Ana", num(a))

        assertTrue(saoMesmaPessoa(listOf(cAB, cBC, cAC)))
        assertFalse(saoMesmaPessoa(listOf(cAB, cBC, cAC, cAD)))
        assertFalse(saoMesmaPessoa(listOf(cAB, cBC, cAOnly)))

        // Com DDD vs sem DDD é dúvida: falso.
        assertFalse(
            saoMesmaPessoa(
                listOf(
                    contato("k-1", "Bruno", num("(34) 99123-4567")),
                    contato("k-2", "Bruno", num("99123-4567")),
                ),
            ),
        )
        // Estrangeiro vs brasileiro com mesmos dígitos: falso.
        assertFalse(
            saoMesmaPessoa(
                listOf(
                    contato("k-e1", "Luca", num("+351912345678")),
                    contato("k-e2", "Luca", num("351912345678")),
                ),
            ),
        )
        // Mesma pessoa com e sem 9º dígito e +55: verdadeiro.
        assertTrue(
            saoMesmaPessoa(
                listOf(
                    contato("k-m1", "Maria", num("(34) 9912-3456")),
                    contato("k-m2", "Maria", num("+55 34 99912-3456")),
                ),
            ),
        )
        // Zero números ou dois números: falso.
        assertFalse(saoMesmaPessoa(listOf(contato("k-0", "Zero"), contato("k-0b", "Zero"))))
        assertFalse(saoMesmaPessoa(listOf(contato("k-2n", "Dois", num(a), num(b)), contato("k-1n", "Dois", num(a)))))
    }

    @Test(timeout = 30_000)
    fun `ContatosRenomeSync respects active maintenance and aborts when maintenance completes during read`() = runBlocking {
        val cid = "c-ren"
        val chaveContato = "k-ren"
        dao.saveClient(
            cliente(
                cid,
                "Antigo",
                "(34) 99123-4567",
                source = encodeOrigem(OrigemCliente.Contatos(nomeNoWhatsApp = "Antigo", apelido = null, chaveHash = preBlockId(chaveContato))),
            ),
        )
        val lidoNovo = LeituraContatos.Lidos(listOf(contato(chaveContato, "Novo Nome", num("(34) 99123-4567"))), truncado = false)
        fonte.leitura = lidoNovo

        val sync = ContatosRenomeSync(db, fonte, temPermissao = { true })

        // 1. Durante manutenção ativa, não lê nem grava.
        val leuDuranteManutencao = AtomicBoolean(false)
        fonte.aoLer = { leuDuranteManutencao.set(true) }
        val resAtiva = DataMaintenanceLock.withMaintenance {
            sync.sincronizar()
        }
        assertEquals(ResultadoRenomeSync.Falhou, resAtiva)
        assertFalse(leuDuranteManutencao.get())
        assertEquals("Antigo", decodeOrigem(dao.client(cid)?.source)?.let { (it as OrigemCliente.Contatos).nomeNoWhatsApp })

        // 2. Manutenção termina durante fonte.ler(): aborta sem gravar.
        fonte.aoLer = { DataMaintenanceLock.notifyMaintenanceReset() }
        val resTrocou = sync.sincronizar()
        assertEquals(ResultadoRenomeSync.Falhou, resTrocou)
        assertEquals("Antigo", decodeOrigem(dao.client(cid)?.source)?.let { (it as OrigemCliente.Contatos).nomeNoWhatsApp })

        // 3. Caminho limpo: atualiza normalmente.
        fonte.aoLer = null
        val resOk = sync.sincronizar()
        assertEquals(ResultadoRenomeSync.Concluido(1, 0), resOk)
        assertEquals("Novo Nome", decodeOrigem(dao.client(cid)?.source)?.let { (it as OrigemCliente.Contatos).nomeNoWhatsApp })
    }

    @Test(timeout = 30_000)
    fun `anotarOutrosQueEscreveram detects shared phones across DDD and foreign formats with indexed lookup`() = runBlocking {
        val bloqBr = contato("k-bloq-br", "Bloq BR", num("(34) 99111-2222"))
        val abertoSemDdd = contato("k-aberto-sem-ddd", "Amigo Sem DDD", num("99111-2222"))
        val bloqEst = contato("k-bloq-est", "Bloq Estrangeiro", num("+351 912 345 678"))
        val abertoEst = contato("k-aberto-est", "Gringo", num("+351912345678"))
        val ruidoBloq = (1..20).map { i ->
            contato("k-ruido-b-$i", "Ruido Bloq $i", num("(34) 99500-${1000 + i}"))
        }
        val ruidoAberto = (1..20).map { i ->
            contato("k-ruido-a-$i", "Ruido Aberto $i", num("(34) 99600-${1000 + i}"))
        }
        val todos = listOf(bloqBr, abertoSemDdd, bloqEst, abertoEst) + ruidoBloq + ruidoAberto
        fonte.leitura = LeituraContatos.Lidos(todos, truncado = false)

        dao.saveMessagingBinding(conversa("wa:sem-ddd", "Amigo Sem DDD"))
        dao.saveMessagingBinding(conversa("wa:est", "Gringo"))
        for (r in ruidoAberto) dao.saveMessagingBinding(conversa("wa:${r.chave}", r.nome))

        val reconhecidos = reconhecerContatos(todos, emptyList(), db.clientesDao().allMessagingBindings(), truncado = false)
            .associateBy { it.chave }
        val escolhas = (listOf(bloqBr, bloqEst) + ruidoBloq).map {
            EscolhaContato(reconhecidos.getValue(it.chave), TipoEscolha.BLOQUEAR, null)
        }
        val res = importacao.gravar(ContatosEscolhas(escolhas, emptyList()))
        assertTrue(res is ResultadoGravacao.Gravado)
        val linhasPorNome = (res as ResultadoGravacao.Gravado).recibo.linhas
            .filterIsInstance<LinhaImportacao.Bloqueado>()
            .associateBy { it.nome }
        assertEquals(listOf("Amigo Sem DDD"), linhasPorNome.getValue("Bloq BR").outrosQueEscreveram)
        assertEquals(listOf("Gringo"), linhasPorNome.getValue("Bloq Estrangeiro").outrosQueEscreveram)
        assertTrue(ruidoBloq.all { linhasPorNome.getValue(it.nome).outrosQueEscreveram.isEmpty() })
    }

    @Test(timeout = 30_000)
    fun `desfazerConversasPorGrupo merges transitive client and conversation chains and isolates independent groups`() = runBlocking {
        for (c in listOf(
            cliente("c-2", "Cli 2", "(34) 99100-0002"),
            cliente("c-3", "Cli 3", "(34) 99100-0003"),
            cliente("c-4", "Cli 4", "(34) 99100-0004"),
        )) {
            dao.saveClient(c)
        }

        val fotoWa1 = conversa("wa:1", "Nome A", clientId = null, bloqueada = false, automationSince = 10L)
        val fotoWa2 = conversa("wa:2", "Nome A", "c-2", bloqueada = false, automationSince = 10L)
        val fotoWa3 = conversa("wa:3", "Nome B", "c-2", bloqueada = false, automationSince = 10L)
        val fotoWa4 = conversa("wa:4", "Nome B", "c-3", bloqueada = false, automationSince = 10L)
        val fotoWa5 = conversa("wa:5", "Nome C", "c-3", bloqueada = false, automationSince = 10L)
        val fotoWa6 = conversa("wa:6", "Nome D", "c-4", bloqueada = false, automationSince = 10L)

        dao.saveMessagingBinding(fotoWa1.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa2.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa3.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa4.copy(blocked = true, paused = true))
        dao.saveMessagingBinding(fotoWa5.copy(blocked = true, paused = true, automationSince = 999L))
        dao.saveMessagingBinding(fotoWa6.copy(blocked = true, paused = true))

        val linhas = ArrayList<LinhaImportacao>()
        val bloqueios = ArrayList<BloqueioGravado>()
        for (n in listOf("Nome A", "Nome B", "Nome C", "Nome X", "Nome D")) {
            linhas += LinhaImportacao.Bloqueado(n, jaEstava = false)
        }
        bloqueios += BloqueioGravado("Nome A", FotoBloqueio(fotoWa1, null))
        bloqueios += BloqueioGravado("Nome A", FotoBloqueio(fotoWa2, null))
        bloqueios += BloqueioGravado("Nome B", FotoBloqueio(fotoWa3, null))
        bloqueios += BloqueioGravado("Nome B", FotoBloqueio(fotoWa4, null))
        bloqueios += BloqueioGravado("Nome C", FotoBloqueio(fotoWa5, null))
        bloqueios += BloqueioGravado("Nome X", FotoBloqueio(fotoWa1, null))
        bloqueios += BloqueioGravado("Nome D", FotoBloqueio(fotoWa6, null))

        val extrasNomes = ArrayList<String>(60)
        for (i in 1..60) {
            val cid = "c-extra-$i"
            val nome = "Extra $i"
            extrasNomes += nome
            dao.saveClient(cliente(cid, nome, "(34) 99200-${1000 + i}"))
            val foto = conversa("wa:extra-$i", nome, cid, bloqueada = false, automationSince = 10L)
            dao.saveMessagingBinding(foto.copy(blocked = true, paused = true))
            linhas += LinhaImportacao.Bloqueado(nome, jaEstava = false)
            bloqueios += BloqueioGravado(nome, FotoBloqueio(foto, null))
        }

        val recibo = ReciboImportacao(linhas = linhas, bloqueios = bloqueios)
        val previa = importacao.preverDesfazer(recibo)
        assertEquals(listOf("Nome A", "Nome B", "Nome C", "Nome X"), previa.seguemBloqueados)
        assertEquals(listOf("Nome D") + extrasNomes, previa.desbloqueados)

        val desfeito = (importacao.desfazer(recibo) as ResultadoDesfazer.Desfeito).efeito
        assertEquals(previa, desfeito)
        assertTrue(dao.messagingBinding("wa:1")!!.blocked)
        assertTrue(dao.messagingBinding("wa:2")!!.blocked)
        assertTrue(dao.messagingBinding("wa:3")!!.blocked)
        assertTrue(dao.messagingBinding("wa:4")!!.blocked)
        assertTrue(dao.messagingBinding("wa:5")!!.blocked)
        assertFalse(dao.messagingBinding("wa:6")!!.blocked)
        assertFalse(dao.messagingBinding("wa:extra-60")!!.blocked)
    }

    @Test(timeout = 30_000)
    fun `ContatosListaTela offloads large lists and preserves UI and QualNumeroSheet on stale-while-revalidate`() {
        val dispatcher = DispatcherControlado()
        try {
            val paulo = contato(
                "k-paulo",
                "Paulo Dois Numeros",
                num("(34) 99876-1122", tipo = Phone.TYPE_MOBILE),
                num("(34) 3214-5566", tipo = Phone.TYPE_WORK),
            )
            val extras = (1..66).map { i ->
                contato("k-big-$i", "Contato ${i.toString().padStart(2, '0')}", num("(34) 99300-${1000 + i}"))
            }
            val lidos1 = mutableStateOf(LeituraContatos.Lidos(listOf(paulo) + extras, truncado = false))
            val conversasState = mutableStateOf(emptyList<MessagingBindingEntity>())
            val mainThread = Looper.getMainLooper().thread

            mostrar {
                ContatosListaTela(
                    estado = rememberContatosListaEstado(),
                    leitura = lidos1.value,
                    clientes = emptyList(),
                    conversas = conversasState.value,
                    onSalvar = {},
                    onFechar = {},
                    calculoDispatcher = dispatcher,
                    limiarCalculoNaMain = 64,
                )
            }
            settle()
            // Enquanto aguarda o dispatcher (> 64 itens), exibe LISTA_CONFERINDO com LiveRegionMode.Polite.
            mostra(LISTA_CONFERINDO)
            assertEquals(
                LiveRegionMode.Polite,
                allNodes().first { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == LISTA_CONFERINDO } }
                    .config.getOrNull(SemanticsProperties.LiveRegion),
            )
            assertTrue(dispatcher.enfileirados > 0)

            dispatcher.drenarTudo()
            settle()
            assertTrue(dispatcher.threadsUsadas.isNotEmpty())
            assertTrue(dispatcher.threadsUsadas.all { it !== mainThread })
            assertNotEquals(mainThread, dispatcher.threadsUsadas.first())
            naoMostra(LISTA_CONFERINDO)
            mostra("Paulo Dois Numeros")

            // Abre QualNumeroSheet para Paulo.
            val seletorPaulo = allNodes().first {
                it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> d == "Cliente, Paulo Dois Numeros" }
            }
            tocar(seletorPaulo, "Cliente Paulo Dois Numeros")
            mostra(ContatosTextos.QUAL_NUMERO_TITULO)

            // Atualiza conversas mantendo o MESMO lidos -> stale-while-revalidate preserva lista e QualNumeroSheet.
            conversasState.value = listOf(conversa("wa:nova", "Contato 01"))
            settle()
            naoMostra(LISTA_CONFERINDO)
            mostra("Paulo Dois Numeros", ContatosTextos.QUAL_NUMERO_TITULO)
            dispatcher.drenarTudo()
            settle()
            mostra("Paulo Dois Numeros", ContatosTextos.QUAL_NUMERO_TITULO)

            // Novo lidos distinto volta para LISTA_CONFERINDO até o novo cálculo terminar.
            lidos1.value = LeituraContatos.Lidos(listOf(paulo) + extras.drop(1), truncado = false)
            settle()
            mostra(LISTA_CONFERINDO)
            dispatcher.drenarTudo()
            settle()
            naoMostra(LISTA_CONFERINDO)
        } finally {
            dispatcher.fechar()
        }
    }
}
