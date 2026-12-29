package com.barberflow.app.contatos

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPanelViewModel
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationStore
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.activation.activationMessage
import com.barberflow.app.activation.activationPanelViewModelFactory
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Testes da Fatia 2 da onda 0.5.90:
 * - ActivationPanelViewModel: screenEpoch descarta resultado de visita anterior mesmo com reentrada antes do fim,
 *   mantem entrega em rotacao e libera inFlight/busy em falha sincrona antes de launch;
 * - ContatosResultadoTela.executarConfirmarDesfazer: AtomicBoolean cleaned por chamada e try/catch em volta de launch
 *   (Exception libera e sinaliza falha, Error e CancellationException liberam e repropagam);
 * - ContatosPermissao: abertura lazy de SharedPreferences e leitura de pediuAntes em Dispatchers.IO com guarda contra
 *   toque prematuro e resposta concorrente durante rotacao.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActivationContatos0590Test {
    private lateinit var context: Context
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ContatosPermissaoPrefs.ARQUIVO, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences(ContatosPermissaoPrefs.ARQUIVO, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun awaitCondition(description: String, timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
            Thread.sleep(15)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
        assertTrue(description, condition())
    }

    private fun novoRecibo() = ReciboImportacao(
        listOf(LinhaImportacao.Bloqueado("Contato Teste", jaEstava = false)),
    )

    private fun failingDispatcher(failure: Throwable): CoroutineDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            throw failure
        }
    }

    // ---- 1) ActivationPanelViewModel: screenEpoch e falha sincrona ----

    @Test(timeout = 30_000)
    fun `activation panel discards outcome when screen exits and reenters before activate finishes`() {
        val keysDir = File(context.cacheDir, "test-keys-0590-reenter-${System.nanoTime()}").apply { mkdirs() }
        val store = ViewModelStore()
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val blockFirstWrite = AtomicBoolean(true)
        try {
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val backing = MemoryActivationStore()
            val blockingStore = object : ActivationStore {
                override fun read(): String? = backing.read()
                override fun write(value: String) {
                    if (blockFirstWrite.compareAndSet(true, false)) {
                        writeStarted.countDown()
                        allowWrite.await()
                    }
                    backing.write(value)
                }
                override fun clear() = backing.clear()
            }
            val controller = ActivationController(blockingStore, keys.verifier, { deviceId }, MemoryClockStore())
            runBlocking { controller.initialize() }

            val vm = ViewModelProvider(store, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
            vm.onScreenEntered()
            vm.activate(context, controller, validToken, DEFAULT_STORE_ZONE)
            awaitCondition("activate deve alcancar write em disco") { writeStarted.count == 0L }

            // Saida real seguida de reentrada antes do fim da chamada da visita anterior.
            vm.onScreenExited()
            vm.onScreenEntered()
            allowWrite.countDown()
            awaitCondition("activate deve liberar busy e inFlight ao concluir") { !vm.busy && !vm.inFlight.get() }
            assertNull("resultado da visita anterior nao pode vazar para a tela reaberta", vm.pendingOutcome)

            // Uma nova chamada na visita atual deve publicar normalmente.
            vm.activate(context, controller, validToken, DEFAULT_STORE_ZONE)
            awaitCondition("nova ativacao na visita atual deve publicar resultado") {
                vm.pendingOutcome != null && !vm.busy && !vm.inFlight.get()
            }
            val outcome = requireNotNull(vm.pendingOutcome)
            assertFalse(outcome.isError)
            assertEquals(activationMessage(ActivationResult.ACTIVATED), outcome.feedback)
        } finally {
            allowWrite.countDown()
            store.clear()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `activation panel discards storage error after exit and reenter before completion`() {
        val keysDir = File(context.cacheDir, "test-keys-0590-err-${System.nanoTime()}").apply { mkdirs() }
        val store = ViewModelStore()
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        try {
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val failingStore = object : ActivationStore {
                override fun read(): String? = null
                override fun write(value: String) {
                    writeStarted.countDown()
                    allowWrite.await()
                    throw IOException("disco cheio")
                }
                override fun clear() = Unit
            }
            val controller = ActivationController(failingStore, keys.verifier, { deviceId }, MemoryClockStore())
            runBlocking { controller.initialize() }

            val vm = ViewModelProvider(store, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
            vm.onScreenEntered()
            vm.activate(context, controller, validToken, DEFAULT_STORE_ZONE)
            awaitCondition("activate deve alcancar write que falha") { writeStarted.count == 0L }

            vm.onScreenExited()
            vm.onScreenEntered()
            allowWrite.countDown()
            awaitCondition("activate deve liberar busy e inFlight apos falha") { !vm.busy && !vm.inFlight.get() }
            assertNull("erro da visita anterior nao pode aparecer apos reentrada", vm.pendingOutcome)
        } finally {
            allowWrite.countDown()
            store.clear()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `activation panel keeps outcome when screen reenters without exit such as rotation`() {
        val keysDir = File(context.cacheDir, "test-keys-0590-rot-${System.nanoTime()}").apply { mkdirs() }
        val store = ViewModelStore()
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        try {
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val backing = MemoryActivationStore()
            val blockingStore = object : ActivationStore {
                override fun read(): String? = backing.read()
                override fun write(value: String) {
                    writeStarted.countDown()
                    allowWrite.await()
                    backing.write(value)
                }
                override fun clear() = backing.clear()
            }
            val controller = ActivationController(blockingStore, keys.verifier, { deviceId }, MemoryClockStore())
            runBlocking { controller.initialize() }

            val vm = ViewModelProvider(store, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
            vm.onScreenEntered()
            vm.activate(context, controller, validToken, DEFAULT_STORE_ZONE)
            awaitCondition("activate deve alcancar write em disco") { writeStarted.count == 0L }

            // Rotacao nao chama onScreenExited(), apenas onScreenEntered() na tela recriada.
            vm.onScreenEntered()
            allowWrite.countDown()
            awaitCondition("activate deve publicar resultado na tela recriada") {
                vm.pendingOutcome != null && !vm.busy && !vm.inFlight.get()
            }
            assertNotNull(vm.pendingOutcome)
            assertFalse(requireNotNull(vm.pendingOutcome).isError)
        } finally {
            allowWrite.countDown()
            store.clear()
            keysDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test(timeout = 30_000)
    fun `activation panel releases inFlight and busy when launch throws synchronously`() {
        val boom = IllegalStateException("falha sincrona de dispatch")
        val failingMain = object : MainCoroutineDispatcher() {
            override val immediate: MainCoroutineDispatcher get() = this
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                throw boom
            }
        }
        val store = ViewModelStore()
        val keysDir = File(context.cacheDir, "test-keys-0590-sync-${System.nanoTime()}").apply { mkdirs() }
        Dispatchers.setMain(failingMain)
        try {
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val controller = ActivationController(MemoryActivationStore(), keys.verifier, { deviceId }, MemoryClockStore())
            val vm = ViewModelProvider(store, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]

            val thrown = runCatching {
                vm.activate(context, controller, validToken, DEFAULT_STORE_ZONE)
            }.exceptionOrNull()

            assertNotNull(thrown)
            assertTrue("esperava boom; veio $thrown", thrown === boom || thrown?.cause === boom)
            assertFalse("busy deve voltar para false apos falha sincrona", vm.busy)
            assertFalse("inFlight deve ser liberado apos falha sincrona", vm.inFlight.get())
            assertNull(vm.pendingOutcome)
        } finally {
            store.clear()
            Dispatchers.resetMain()
            keysDir.deleteRecursively()
        }
    }

    // ---- 2) ContatosResultadoTela: cleaned por chamada e try/catch em volta de launch ----

    @Test
    fun `executarConfirmarDesfazer unlocks and marks failure when launch throws Exception synchronously`() {
        val recibo = novoRecibo()
        val escopo = CoroutineScope(SupervisorJob() + failingDispatcher(IllegalStateException("dispatch falhou")))
        var chamado = false

        executarConfirmarDesfazer(escopo, recibo) {
            chamado = true
            ResultadoDesfazer.EmAndamento
        }

        assertFalse(chamado)
        assertFalse("desfazendo deve voltar para false", recibo.desfazendo)
        assertTrue("desfazerFalhou deve sinalizar a falha", recibo.desfazerFalhou)
    }

    @Test
    fun `executarConfirmarDesfazer unlocks and rethrows Error when launch throws Error synchronously`() {
        val recibo = novoRecibo()
        val erroGrave = AssertionError("erro grave de dispatch")
        val escopo = CoroutineScope(SupervisorJob() + failingDispatcher(erroGrave))

        val capturado = try {
            executarConfirmarDesfazer(escopo, recibo) { ResultadoDesfazer.EmAndamento }
            null
        } catch (erro: AssertionError) {
            erro
        }

        assertSame(erroGrave, capturado)
        assertFalse("desfazendo deve voltar para false mesmo em Error", recibo.desfazendo)
        assertFalse("Error repropagado nao deve mascarar como falha comum", recibo.desfazerFalhou)
    }

    @Test
    fun `executarConfirmarDesfazer unlocks and rethrows CancellationException without marking failure`() {
        val recibo = novoRecibo()
        val cancelamento = CancellationException("cancelado sincronamente")
        val escopo = CoroutineScope(SupervisorJob() + failingDispatcher(cancelamento))

        val capturado = try {
            executarConfirmarDesfazer(escopo, recibo) { ResultadoDesfazer.EmAndamento }
            null
        } catch (e: CancellationException) {
            e
        }

        assertSame(cancelamento, capturado)
        assertFalse(recibo.desfazendo)
        assertFalse(recibo.desfazerFalhou)
    }

    @Test
    fun `executarConfirmarDesfazer clears cancelled call and keeps next call locked until completion`() = runBlocking {
        val recibo = novoRecibo()
        val escopoCancelado = CoroutineScope(Job().apply { cancel() } + Dispatchers.Unconfined)
        var primeiroExecutou = false

        executarConfirmarDesfazer(escopoCancelado, recibo) {
            primeiroExecutou = true
            ResultadoDesfazer.Falhou
        }

        assertFalse(primeiroExecutou)
        assertFalse("invokeOnCompletion deve liberar chamada cancelada", recibo.desfazendo)
        assertFalse(recibo.desfazerFalhou)

        val portao = CompletableDeferred<Unit>()
        val efeito = EfeitoDesfazer(emptyList(), listOf("Contato Teste"), emptyList(), emptyList(), emptyList())
        val paiAtivo = SupervisorJob()
        val escopoAtivo = CoroutineScope(paiAtivo + Dispatchers.Unconfined)
        executarConfirmarDesfazer(escopoAtivo, recibo) {
            portao.await()
            ResultadoDesfazer.Desfeito(efeito)
        }

        assertTrue("segunda chamada deve seguir com desfazendo ativo", recibo.desfazendo)
        assertNull(recibo.desfeito)
        portao.complete(Unit)
        paiAtivo.children.toList().forEach { it.join() }

        assertFalse(recibo.desfazendo)
        assertFalse(recibo.desfazerFalhou)
        assertEquals(ResultadoDesfazer.Desfeito(efeito), recibo.desfeito)
    }

    @Test
    fun `executarConfirmarDesfazer guards every reset of desfazendo with per-call cleaned flag`() {
        val src = File(moduleDir, "src/main/java/com/barberflow/app/contatos/ContatosResultadoTela.kt")
            .readText()
            .replace("\r\n", "\n")
            .substringAfter("internal fun executarConfirmarDesfazer(")
            .substringBefore("/**\n * O resultado da importação")

        assertEquals(1, Regex("""val cleaned = AtomicBoolean\(false\)""").findAll(src).count())
        val resetCount = Regex("""recibo\.desfazendo = false""").findAll(src).count()
        val guardedCount = Regex("""if \(cleaned\.compareAndSet\(false, true\)\) \{\s*recibo\.desfazendo = false\s*\}""")
            .findAll(src)
            .count()
        assertEquals("todo reset de recibo.desfazendo deve estar protegido por cleaned", 5, resetCount)
        assertEquals("finally, 3 catches e invokeOnCompletion devem usar cleaned", resetCount, guardedCount)
    }

    // ---- 3) ContatosPermissao: lazy SharedPreferences e leitura em Dispatchers.IO ----

    @Test
    fun `ContatosPermissaoPrefs opens SharedPreferences lazily instead of in constructor`() {
        val chamadas = CopyOnWriteArrayList<String?>()
        val wrappedApp = object : ContextWrapper(context.applicationContext) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                chamadas += name
                return super.getSharedPreferences(name, mode)
            }
        }
        val wrappedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = wrappedApp
        }

        val prefs = ContatosPermissaoPrefs(wrappedContext)
        assertTrue("construtor nao pode abrir SharedPreferences", chamadas.isEmpty())

        assertFalse(prefs.pediuAntes)
        assertEquals(listOf(ContatosPermissaoPrefs.ARQUIVO), chamadas.toList())
    }

    @Test
    fun `ContatosPermissaoControle with aguardarMemoria blocks early request and applies IO result`() {
        var leituras = 0
        var pedidos = 0
        val memoria = object : PediuAntes {
            override var pediuAntes: Boolean
                get() {
                    leituras++
                    return true
                }
                set(_) = Unit
        }
        val controle = ContatosPermissaoControle(
            concedida = { false },
            podePerguntarDeNovo = { false },
            memoria = memoria,
            pedir = { pedidos++ },
            abrirConfiguracoes = { true },
            aguardarMemoria = true,
        )

        assertEquals("construtor nao pode ler pediuAntes na Main Thread", 0, leituras)
        assertTrue(controle.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.EXPLICACAO, controle.tela)

        controle.aoContinuar()
        assertEquals("nao pode abrir dialogo antes de saber pediuAntes", 0, pedidos)

        controle.aplicarPediuAntesInicial(true)
        assertFalse(controle.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.NEGOU_DE_VEZ, controle.tela)

        controle.aoContinuar()
        assertEquals(0, pedidos)
    }

    @Test
    fun `ContatosPermissaoControle with aguardarMemoria false result unlocks request`() {
        var pedidos = 0
        val controle = ContatosPermissaoControle(
            concedida = { false },
            podePerguntarDeNovo = { false },
            memoria = object : PediuAntes {
                override var pediuAntes: Boolean = false
            },
            pedir = { pedidos++ },
            abrirConfiguracoes = { true },
            aguardarMemoria = true,
        )

        assertTrue(controle.aguardandoPediuAntes)
        controle.aoContinuar()
        assertEquals(0, pedidos)

        controle.aplicarPediuAntesInicial(false)
        assertFalse(controle.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.EXPLICACAO, controle.tela)

        controle.aoContinuar()
        assertEquals(1, pedidos)
    }

    @Test
    fun `ContatosPermissaoControle skips memory wait when granted or rationale available and keeps newer answer`() {
        var leituras = 0
        val memoria = object : PediuAntes {
            override var pediuAntes: Boolean
                get() {
                    leituras++
                    return true
                }
                set(_) = Unit
        }

        val concedida = ContatosPermissaoControle(
            concedida = { true },
            podePerguntarDeNovo = { false },
            memoria = memoria,
            pedir = {},
            abrirConfiguracoes = { true },
            aguardarMemoria = true,
        )
        assertFalse(concedida.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.LIBERADA, concedida.tela)

        val comRationale = ContatosPermissaoControle(
            concedida = { false },
            podePerguntarDeNovo = { true },
            memoria = memoria,
            pedir = {},
            abrirConfiguracoes = { true },
            aguardarMemoria = true,
        )
        assertFalse(comRationale.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.EXPLICACAO, comRationale.tela)
        assertEquals(0, leituras)

        val pendente = ContatosPermissaoControle(
            pedido = PedidoDePermissao(negouUmaVez = true),
            concedida = { false },
            podePerguntarDeNovo = { false },
            memoria = memoria,
            pedir = {},
            abrirConfiguracoes = { true },
            aguardarMemoria = true,
        )
        assertTrue(pendente.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.NEGOU_UMA_VEZ, pendente.tela)
        // Resposta do Android chega antes da leitura inicial terminar: leitura antiga nao sobrescreve.
        pendente.aoResponder(concedida = false)
        assertFalse(pendente.aguardandoPediuAntes)
        assertEquals(ContatosPermissaoTela.NEGOU_UMA_VEZ, pendente.tela)
        pendente.aplicarPediuAntesInicial(true)
        assertEquals(ContatosPermissaoTela.NEGOU_UMA_VEZ, pendente.tela)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun textosDaTela(activity: ComponentActivity): List<String> {
        fun raizes(view: View): List<RootForTest> = when (view) {
            is RootForTest -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { raizes(view.getChildAt(it)) }
            else -> emptyList()
        }
        fun textos(no: SemanticsNode): List<String> =
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + no.children.flatMap { textos(it) }
        return raizes(activity.window.decorView).flatMap { textos(it.semanticsOwner.rootSemanticsNode) }
    }

    @Test(timeout = 30_000)
    fun `contacts screen stays blank until it knows the owner already refused for good`() {
        val controle = ContatosPermissaoControle(
            concedida = { false },
            podePerguntarDeNovo = { false },
            memoria = object : PediuAntes {
                override var pediuAntes: Boolean = true
            },
            pedir = {},
            abrirConfiguracoes = { true },
            aguardarMemoria = true,
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                BarberTheme { ContatosPermissaoConteudo(controle, ContatosCaminho.TRAZER, onLiberada = {}, onFechar = {}) }
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue(controle.aguardandoPediuAntes)
            assertEquals("nada para ler nem tocar enquanto nao se sabe a resposta", emptyList<String>(), textosDaTela(activity))

            controle.aplicarPediuAntesInicial(true)
            awaitCondition("deve abrir direto nos passos das configuracoes") {
                textosDaTela(activity).contains(ContatosTextos.DE_VEZ_TITULO)
            }
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test(timeout = 30_000)
    fun `rememberContatosPermissaoControle opens and reads prefs off the main thread`() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(PERMISSAO_CONTATOS)
        context.getSharedPreferences(ContatosPermissaoPrefs.ARQUIVO, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("pediu_antes", true)
            .commit()

        val aberturasNaMain = CopyOnWriteArrayList<Boolean>()
        val controller: ActivityController<ComponentActivity> = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var capturado: ContatosPermissaoControle? = null
        val contagemLeituras = AtomicInteger(0)
        try {
            val activity = controller.get()
            val wrappedApp = object : ContextWrapper(activity.applicationContext) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                    if (name == ContatosPermissaoPrefs.ARQUIVO) {
                        contagemLeituras.incrementAndGet()
                        aberturasNaMain += (Looper.myLooper() == Looper.getMainLooper())
                    }
                    return super.getSharedPreferences(name, mode)
                }
            }
            val wrappedContext = object : ContextWrapper(activity) {
                override fun getApplicationContext(): Context = wrappedApp
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                    if (name == ContatosPermissaoPrefs.ARQUIVO) {
                        contagemLeituras.incrementAndGet()
                        aberturasNaMain += (Looper.myLooper() == Looper.getMainLooper())
                    }
                    return super.getSharedPreferences(name, mode)
                }
            }

            activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides wrappedContext,
                    LocalActivityResultRegistryOwner provides activity,
                ) {
                    capturado = rememberContatosPermissaoControle()
                }
            }

            awaitCondition("rememberContatosPermissaoControle deve aplicar pediuAntes=true vindo de IO") {
                val atual = capturado
                atual != null && !atual.aguardandoPediuAntes && atual.tela == ContatosPermissaoTela.NEGOU_DE_VEZ
            }
            assertTrue("SharedPreferences precisa ser aberto ao menos uma vez", contagemLeituras.get() >= 1)
            assertTrue("nenhuma abertura pode acontecer na Main Thread; veio: $aberturasNaMain", aberturasNaMain.none { it })
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }
}
