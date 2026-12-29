package com.barberflow.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.instalacao.FuncionamentoPanel
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.messaging.rememberAskAlertsPermission
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ClientesTela
import com.barberflow.app.screens.InstalacaoScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.theme.BarberTheme
import java.io.File
import java.time.Duration
import java.time.ZoneId
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

class PrefsOffMainThread0590Activity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(body)
        setContent {
            BarberTheme { content(this) }
        }
    }

    companion object {
        var body: (@Composable (ComponentActivity) -> Unit)? = null
    }
}

private class TrackingSharedPreferences(
    private val delegate: SharedPreferences,
    private val onRegister: ((SharedPreferences.OnSharedPreferenceChangeListener?) -> Unit)? = null,
    private val onUnregister: ((SharedPreferences.OnSharedPreferenceChangeListener?) -> Unit)? = null,
    private val onGetInt: ((String?, Int) -> Unit)? = null,
    private val afterRegister: ((SharedPreferences.OnSharedPreferenceChangeListener?) -> Unit)? = null,
) : SharedPreferences by delegate {
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        onRegister?.invoke(listener)
        delegate.registerOnSharedPreferenceChangeListener(listener)
        afterRegister?.invoke(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        onUnregister?.invoke(listener)
        delegate.unregisterOnSharedPreferenceChangeListener(listener)
    }

    override fun getInt(key: String?, defValue: Int): Int {
        val value = delegate.getInt(key, defValue)
        onGetInt?.invoke(key, value)
        return value
    }
}

/**
 * Cobertura da Fatia 3 da 0.5.90 (fix-0590-prefs-off-mainthread):
 * - InstalacaoScreen abre messaging_safety e registra listener em Dispatchers.IO sem vazar ao sair no meio do registro;
 * - FuncionamentoPanel nao instancia MessagingSettings na composicao e carrega/limpa sob demanda fora da Main Thread;
 * - ClientesTela nao instancia MessagingSettings na composicao e protege onCancelledConfirmations com Dispatchers.IO + NonCancellable;
 * - AlertsPermissionUi pre-carrega robot_watch em Dispatchers.IO preservando contratos sincronos de CacaK4iTest e testes de clique.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class PrefsOffMainThread0590Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private lateinit var db: AppDatabase
    private var controller: ActivityController<PrefsOffMainThread0590Activity>? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preparaTrava(context, semAnimacao = true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        PrefsOffMainThread0590Activity.body = null
        db.close()
        confereTrava()
    }

    private fun readSource(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    private fun sampleAppData(clients: List<ClientEntity> = emptyList()): AppData = AppData(
        services = emptyList(),
        professionals = emptyList(),
        clients = clients,
        appointments = emptyList(),
        workingHours = emptyList(),
        timeBlocks = emptyList(),
        messagingBindings = emptyList(),
        botSettings = null,
        zone = ZoneId.of("America/Sao_Paulo"),
    )

    private fun idleHost(): ScreenHost = ScreenHost(
        busy = false,
        execute = {},
        navigate = {},
        onOpenAppointment = {},
    )

    private fun trackingContext(
        base: Context,
        watchedNames: Set<String>,
        mainThreadOpens: MutableList<String>,
        ioOpens: MutableList<String>,
        decorate: (String, SharedPreferences) -> SharedPreferences = { _, prefs -> prefs },
    ): ContextWrapper = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val prefs = super.getSharedPreferences(name, mode)
            if (name != null && name in watchedNames) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadOpens += name
                } else {
                    ioOpens += name
                }
                return decorate(name, prefs)
            }
            return prefs
        }
    }

    private fun registryOwner(): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) = Unit
            }
        }

    // ---------- Contratos estaticos ----------

    @Test
    fun `static contracts confirm prefs loading and instantiation stay off main thread composition`() {
        val instalacao = readSource("src/main/java/com/barberflow/app/screens/InstalacaoScreen.kt")
        assertTrue(
            "InstalacaoScreen deve carregar MESSAGING_SAFETY_PREFS em Dispatchers.IO",
            instalacao.contains("val registerJob = scope.launch") &&
                instalacao.contains("withContext(Dispatchers.IO)") &&
                instalacao.contains("appContext.getSharedPreferences(MESSAGING_SAFETY_PREFS, Context.MODE_PRIVATE)") &&
                instalacao.contains("registerJob.cancel()"),
        )
        assertFalse(
            "InstalacaoScreen nao pode abrir MESSAGING_SAFETY_PREFS direto no DisposableEffect",
            Regex("""DisposableEffect\(context, deviceRefresh\)\s*\{\s*val appContext = [^\n]+\n\s*val registered""").containsMatchIn(instalacao),
        )

        val funcionamento = readSource("src/main/java/com/barberflow/app/instalacao/FuncionamentoScreen.kt")
        assertFalse(
            "FuncionamentoPanel nao pode instanciar MessagingSettings na composicao",
            funcionamento.contains("val settings = remember(context) { MessagingSettings(context) }"),
        )
        assertEquals(
            "FuncionamentoPanel deve instanciar MessagingSettings nos blocos IO de leitura e limpeza",
            2,
            Regex("""val settings = MessagingSettings\(appContext\)""").findAll(funcionamento).count(),
        )

        val clientes = readSource("src/main/java/com/barberflow/app/screens/ClientesScreen.kt")
        assertFalse(
            "ClientesTela nao pode instanciar MessagingSettings na composicao",
            clientes.contains("val settings = remember(appContext) { MessagingSettings(appContext) }"),
        )
        assertTrue(
            "ClientesTela deve criar MessagingSettings em Dispatchers.IO + NonCancellable quando houver confirmacoes",
            clientes.contains("if (confirmations.isNotEmpty())") &&
                clientes.contains("withContext(Dispatchers.IO + NonCancellable)") &&
                clientes.contains("recordUnsentConfirmationWarning(db, MessagingSettings(appContext), clientId, confirmations)"),
        )

        val alerts = readSource("src/main/java/com/barberflow/app/messaging/AlertsPermissionUi.kt")
        assertTrue(
            "AlertsPermissionUi deve pre-carregar RobotWatchState em Dispatchers.IO sem quebrar o incremento sincrono",
            alerts.contains("LaunchedEffect(appContext)") &&
                alerts.contains("withContext(Dispatchers.IO)") &&
                alerts.contains("val watchState = preloadedWatchState.get() ?: RobotWatchState(context)") &&
                alerts.contains("watchState.permissionRequests = watchState.permissionRequests + 1"),
        )
    }

    // ---------- Runtime: InstalacaoScreen ----------

    @Test(timeout = 60_000L)
    fun `InstalacaoScreen opens messaging_safety and registers listener off main thread`() {
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val ioOpens = CopyOnWriteArrayList<String>()
        val mainThreadRegistrations = AtomicInteger(0)
        val ioRegistrations = AtomicInteger(0)

        PrefsOffMainThread0590Activity.body = { base ->
            val wrapped = trackingContext(base, setOf("messaging_safety"), mainThreadOpens, ioOpens) { _, prefs ->
                TrackingSharedPreferences(
                    delegate = prefs,
                    onRegister = {
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            mainThreadRegistrations.incrementAndGet()
                        } else {
                            ioRegistrations.incrementAndGet()
                        }
                    },
                )
            }
            CompositionLocalProvider(LocalContext provides wrapped) {
                InstalacaoScreen(
                    db = db,
                    data = sampleAppData(),
                    host = idleHost(),
                    onBack = {},
                    onOpen = {},
                )
            }
        }
        val started = Robolectric.buildActivity(PrefsOffMainThread0590Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitCondition(activity, "aguardava registro do listener de messaging_safety em IO") {
            ioRegistrations.get() > 0
        }
        assertEquals("InstalacaoScreen nao pode abrir messaging_safety na main thread", emptyList<String>(), mainThreadOpens.toList())
        assertEquals("InstalacaoScreen nao pode registrar listener na main thread", 0, mainThreadRegistrations.get())
        assertTrue("esperava abertura de messaging_safety em IO", ioOpens.contains("messaging_safety"))
    }

    @Test(timeout = 60_000L)
    fun `InstalacaoScreen disposed mid registration never leaks listener and never deadlocks`() {
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val ioOpens = CopyOnWriteArrayList<String>()
        val mainThreadRegistrations = AtomicInteger(0)
        val registerThread = AtomicReference<Thread?>(null)
        val blockOnce = AtomicBoolean(false)
        val enteredRegister = CountDownLatch(1)
        val allowFinishRegister = CountDownLatch(1)
        val exitedRegister = CountDownLatch(1)
        val unregisterCount = AtomicInteger(0)
        val activeListeners = Collections.newSetFromMap(
            IdentityHashMap<SharedPreferences.OnSharedPreferenceChangeListener, Boolean>(),
        )
        var showScreen by mutableStateOf(true)

        PrefsOffMainThread0590Activity.body = { base ->
            val wrapped = trackingContext(base, setOf("messaging_safety"), mainThreadOpens, ioOpens) { _, prefs ->
                TrackingSharedPreferences(
                    delegate = prefs,
                    onRegister = {
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            mainThreadRegistrations.incrementAndGet()
                        }
                        if (blockOnce.compareAndSet(false, true)) {
                            registerThread.set(Thread.currentThread())
                            enteredRegister.countDown()
                            assertTrue(
                                "esperava liberacao de registro no teste de corrida",
                                allowFinishRegister.await(10, TimeUnit.SECONDS),
                            )
                        }
                    },
                    afterRegister = { listener ->
                        if (listener != null) {
                            synchronized(activeListeners) { activeListeners.add(listener) }
                        }
                        exitedRegister.countDown()
                    },
                    onUnregister = { listener ->
                        unregisterCount.incrementAndGet()
                        if (listener != null) {
                            synchronized(activeListeners) { activeListeners.remove(listener) }
                        }
                    },
                )
            }
            CompositionLocalProvider(LocalContext provides wrapped) {
                if (showScreen) {
                    InstalacaoScreen(
                        db = db,
                        data = sampleAppData(),
                        host = idleHost(),
                        onBack = {},
                        onOpen = {},
                    )
                }
            }
        }
        val started = Robolectric.buildActivity(PrefsOffMainThread0590Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitCondition(activity, "esperava coroutine entrar em registerOnSharedPreferenceChangeListener") {
            enteredRegister.count == 0L
        }

        // Sai da composicao enquanto IO esta bloqueado dentro de register: nao pode travar a Main Thread.
        showScreen = false
        settle(activity)
        allowFinishRegister.countDown()

        assertTrue("esperava termino do registro em IO", exitedRegister.await(10, TimeUnit.SECONDS))
        awaitCondition(activity, "listener registrado apos dispose deveria ser removido imediatamente") {
            synchronized(activeListeners) { activeListeners.isEmpty() } && unregisterCount.get() >= 1
        }

        assertNotEquals(Looper.getMainLooper().thread, registerThread.get())
        assertEquals(0, mainThreadRegistrations.get())
        assertEquals(emptyList<String>(), mainThreadOpens.toList())
        assertEquals(0, synchronized(activeListeners) { activeListeners.size })
    }

    // ---------- Runtime: FuncionamentoPanel ----------

    @Test(timeout = 60_000L)
    fun `FuncionamentoPanel opens messaging_safety off main thread and shows loaded diagnostic`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit()
            .putString("diagnostic", "Pausado: fila operacional indisponível.")
            .putLong("diagnostic_at", System.currentTimeMillis())
            .commit()
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val ioOpens = CopyOnWriteArrayList<String>()

        PrefsOffMainThread0590Activity.body = { base ->
            val wrapped = trackingContext(base, setOf("messaging_safety"), mainThreadOpens, ioOpens)
            CompositionLocalProvider(LocalContext provides wrapped) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    FuncionamentoPanel(
                        db = db,
                        zone = ZoneId.of("America/Sao_Paulo"),
                        busy = false,
                        execute = {},
                    )
                }
            }
        }
        val started = Robolectric.buildActivity(PrefsOffMainThread0590Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitShows(
            activity,
            "Como está o robô",
            "O robô parou por uma falha interna ao ler as mensagens.",
        )
        assertEquals("FuncionamentoPanel nao pode abrir messaging_safety na main thread", emptyList<String>(), mainThreadOpens.toList())
        assertTrue("esperava abertura de messaging_safety em IO", ioOpens.contains("messaging_safety"))
    }

    // ---------- Runtime: ClientesTela ----------

    @Test(timeout = 60_000L)
    fun `ClientesTela renders clients without opening messaging_safety on main thread`() {
        val client = ClientEntity(id = "c-1", name = "Bruno Alves", phone = "5511999990001")
        runBlocking { db.dao().saveClient(client) }
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val ioOpens = CopyOnWriteArrayList<String>()

        PrefsOffMainThread0590Activity.body = { base ->
            val wrapped = trackingContext(base, setOf("messaging_safety"), mainThreadOpens, ioOpens)
            CompositionLocalProvider(LocalContext provides wrapped) {
                ClientesTela(
                    db = db,
                    data = sampleAppData(clients = listOf(client)),
                    host = idleHost(),
                    robot = null,
                )
            }
        }
        val started = Robolectric.buildActivity(PrefsOffMainThread0590Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitShows(activity, "Bruno Alves")
        assertEquals("ClientesTela nao pode abrir messaging_safety na main thread", emptyList<String>(), mainThreadOpens.toList())
    }

    // ---------- Runtime: AlertsPermissionUi ----------

    @Test(timeout = 60_000L)
    fun `rememberAskAlertsPermission preloads robot_watch off main thread and preserves synchronous increment`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        RobotWatchState(context).permissionRequests = 0
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val ioOpens = CopyOnWriteArrayList<String>()
        val preloadReadFinished = CountDownLatch(1)
        var ask: (() -> Boolean)? = null
        var answered = 0
        val owner = registryOwner()

        PrefsOffMainThread0590Activity.body = { base ->
            val wrapped = trackingContext(base, setOf("robot_watch"), mainThreadOpens, ioOpens) { _, prefs ->
                TrackingSharedPreferences(
                    delegate = prefs,
                    onGetInt = { key, _ ->
                        if (key == "alerts_permission_requests" && Looper.myLooper() != Looper.getMainLooper()) {
                            preloadReadFinished.countDown()
                        }
                    },
                )
            }
            CompositionLocalProvider(
                LocalContext provides wrapped,
                LocalActivityResultRegistryOwner provides owner,
            ) {
                ask = rememberAskAlertsPermission { answered += 1 }
            }
        }
        val started = Robolectric.buildActivity(PrefsOffMainThread0590Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitCondition(activity, "esperava pre-carregamento de robot_watch em IO") {
            preloadReadFinished.count == 0L
        }
        Thread.sleep(50)
        settle(activity)

        val trigger = requireNotNull(ask)
        assertTrue(trigger())
        assertEquals("incremento precisa continuar sincrono no clique", 1, RobotWatchState(context).permissionRequests)
        assertEquals(0, answered)
        assertEquals("robot_watch nao pode ser aberto na main thread", emptyList<String>(), mainThreadOpens.toList())
        assertTrue("esperava abertura de robot_watch em IO", ioOpens.contains("robot_watch"))
    }

    // ---------- Helpers ----------

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun settle(activity: ComponentActivity) {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val windows = listOf(activity.window.decorView) +
                ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
            windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun roots(activity: ComponentActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
    }

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: ComponentActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun awaitCondition(activity: ComponentActivity, message: String, predicate: () -> Boolean) {
        settle(activity)
        var tries = 0
        while (!predicate() && tries++ < 200) {
            Thread.sleep(25)
            settle(activity)
        }
        assertTrue(message, predicate())
    }

    private fun awaitShows(activity: ComponentActivity, vararg expected: String) {
        settle(activity)
        var on = texts(activity)
        var tries = 0
        while (expected.any { text -> on.none { it.contains(text) } } && tries++ < 200) {
            Thread.sleep(25)
            settle(activity)
            on = texts(activity)
        }
        for (text in expected) {
            assertTrue("esperava '$text' na tela; tem: $on", on.any { it.contains(text) })
        }
    }
}
