package com.barberflow.app.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.agenda.limparPermitirEncaixe
import com.barberflow.app.agenda.rememberPermitirEncaixe
import com.barberflow.app.agenda.salvarPermitirEncaixe
import com.barberflow.app.contatos.ContatoCelular
import com.barberflow.app.contatos.ContatoReconhecido
import com.barberflow.app.contatos.ContatosCaminho
import com.barberflow.app.contatos.ContatosEscolhas
import com.barberflow.app.contatos.ContatosFluxo
import com.barberflow.app.contatos.ContatosFonte
import com.barberflow.app.contatos.ContatosImportacao
import com.barberflow.app.contatos.ContatosPermissaoConteudo
import com.barberflow.app.contatos.ContatosPermissaoControle
import com.barberflow.app.contatos.ContatosTextos
import com.barberflow.app.contatos.EscolhaContato
import com.barberflow.app.contatos.EtapaContatos
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.NumeroContato
import com.barberflow.app.contatos.PediuAntes
import com.barberflow.app.contatos.Reconhecimento
import com.barberflow.app.contatos.TipoEscolha
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.instalacao.RoboGuiaActionViewModel
import com.barberflow.app.instalacao.RoboGuiaPendingResult
import com.barberflow.app.instalacao.RoboGuiaScreen
import com.barberflow.app.instalacao.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.instalacao.roboGuiaActionViewModelFactory
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotWatchdog
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

class UiOffMainAndEpoch0591Activity : ComponentActivity() {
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

private class TrackingSharedPreferences0591(
    private val delegate: SharedPreferences,
    private val onRegister: ((isMainThread: Boolean) -> Unit)? = null,
    private val onUnregister: (() -> Unit)? = null,
    private val onGetBoolean: ((key: String?, isMainThread: Boolean) -> Unit)? = null,
    private val blockCommitKey: String? = null,
    private val blockCommitValue: Boolean = true,
    private val commitStarted: CountDownLatch? = null,
    private val allowCommit: CountDownLatch? = null,
    private val commitResult: Boolean = true,
    private val blockFirstCommit: AtomicBoolean = AtomicBoolean(true),
) : SharedPreferences by delegate {
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        onRegister?.invoke(Looper.myLooper() == Looper.getMainLooper())
        delegate.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        delegate.unregisterOnSharedPreferenceChangeListener(listener)
        onUnregister?.invoke()
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        onGetBoolean?.invoke(key, Looper.myLooper() == Looper.getMainLooper())
        return delegate.getBoolean(key, defValue)
    }

    override fun edit(): SharedPreferences.Editor =
        if (blockCommitKey == null) delegate.edit() else BlockingEditor(delegate.edit())

    private inner class BlockingEditor(
        private val realEditor: SharedPreferences.Editor,
    ) : SharedPreferences.Editor {
        private var matchedTarget = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            realEditor.putString(key, value)
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            realEditor.putStringSet(key, values)
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            realEditor.putInt(key, value)
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            realEditor.putLong(key, value)
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            realEditor.putFloat(key, value)
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key == blockCommitKey && value == blockCommitValue) {
                matchedTarget = true
            }
            realEditor.putBoolean(key, value)
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            realEditor.remove(key)
        }

        override fun clear(): SharedPreferences.Editor = apply {
            realEditor.clear()
        }

        override fun commit(): Boolean {
            if (matchedTarget && blockFirstCommit.compareAndSet(true, false)) {
                commitStarted?.countDown()
                allowCommit?.await(5, TimeUnit.SECONDS)
                if (!commitResult) return false
            }
            return realEditor.commit()
        }

        override fun apply() {
            realEditor.apply()
        }
    }
}

private class FailingMainDispatcher0591(private val failure: Throwable) : MainCoroutineDispatcher() {
    override val immediate: MainCoroutineDispatcher get() = this

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        throw failure
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class UiOffMainAndEpoch0591Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private var controller: ActivityController<UiOffMainAndEpoch0591Activity>? = null

    private val contatosFluxoTestFactory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass == ContatosFluxo::class.java) {
                return ContatosFluxo() as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
        }
    }

    @Before
    fun setUp() {
        preparaTrava(context, semAnimacao = true)
        ActivationRuntime.resetForTest()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        limparPermitirEncaixe(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        UiOffMainAndEpoch0591Activity.body = null
        RobotWatchdog.cancel(context)
        KeepAlive.resetPendingForTest()
        ActivationRuntime.resetForTest()
        MessagingSettings(context).setListenerConnected(false)
        limparPermitirEncaixe(context)
        db.close()
        confereTrava()
    }

    private fun trackingWrapper(
        base: Context,
        watchedNames: Set<String>,
        mainThreadOpens: MutableList<String>,
        overridePrefs: Map<String, SharedPreferences> = emptyMap(),
        onOpen: ((name: String, isMainThread: Boolean) -> Unit)? = null,
    ): ContextWrapper = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val isMain = Looper.myLooper() == Looper.getMainLooper()
            if (name != null && name in watchedNames) {
                if (isMain) mainThreadOpens += name
                onOpen?.invoke(name, isMain)
                overridePrefs[name]?.let { return it }
            }
            return super.getSharedPreferences(name, mode)
        }
    }

    private fun sampleContato(): ContatoCelular = ContatoCelular(
        contactId = 1L,
        chave = "k-carlos",
        nome = "Carlos Mendes",
        numeros = listOf(NumeroContato("(34) 99321-4455", "+5534993214455", 2, null)),
    )

    private fun sampleEscolhas(contato: ContatoCelular = sampleContato()): ContatosEscolhas =
        ContatosEscolhas(
            escolhas = listOf(
                EscolhaContato(
                    contato = ContatoReconhecido(
                        contato = contato,
                        reconhecimento = Reconhecimento.Livre,
                        conversaId = null,
                        marcadorId = null,
                        nomeRepetido = false,
                        doisNumeros = false,
                    ),
                    tipo = TipoEscolha.CLIENTE,
                    numero = contato.numeros.first(),
                ),
            ),
            completarTelefone = emptyList(),
        )

    private fun installFakePackage(packageName: String) {
        val info = PackageInfo().apply {
            this.packageName = packageName
            applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                this.enabled = true
            }
        }
        shadowOf(context.packageManager).installPackage(info)
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun settle() {
        val active = controller?.get()
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (active != null) {
                val windows = listOf(active.window.decorView) +
                    ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
                windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
            }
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
    private fun texts(activity: ComponentActivity): List<String> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .flatMap { root -> walk(root).toList() }
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    }

    private fun walk(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
        yield(node)
        node.children.forEach { yieldAll(walk(it)) }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findButton(activity: ComponentActivity, label: String): SemanticsNode? {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.asReversed()
            .mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .flatMap { root -> walk(root).toList() }
            .firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    walk(node).any { child ->
                        child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                    }
            }
    }

    private fun awaitUntil(description: String, timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!condition() && System.nanoTime() < deadlineNanos) {
            settle()
            if (!condition()) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10L))
            }
        }
        assertTrue(description, condition())
    }

    // ---- 1) RoboGuiaScreen e RoboGuiaActionViewModel ----

    @Test(timeout = 30_000L)
    fun `robo guia never opens messaging safety or robot watch on main thread and skips step 1 flash`() {
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = true
            setListenerConnected(false)
        }
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val sawStep1 = AtomicBoolean(false)

        UiOffMainAndEpoch0591Activity.body = { base ->
            val wrapped = trackingWrapper(base, setOf("messaging_safety", "robot_watch"), mainThreadOpens)
            CompositionLocalProvider(LocalContext provides wrapped) {
                RoboGuiaScreen(onBack = {})
            }
        }
        val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
        controller = started
        val activity = started.get()
        if (texts(activity).any { it.contains("Passo 1 de 3") }) sawStep1.set(true)

        awaitUntil("esperava Passo 2 de 3 apos leitura em IO") {
            val on = texts(activity)
            if (on.any { it.contains("Passo 1 de 3") }) sawStep1.set(true)
            on.any { it.contains("Passo 2 de 3") }
        }
        assertEquals(
            "RoboGuiaScreen nao pode abrir messaging_safety nem robot_watch na Main Thread",
            emptyList<String>(),
            mainThreadOpens.toList(),
        )
        assertFalse("Passo 1 de 3 nao pode piscar quando termo ja foi aceito", sawStep1.get())
    }

    @Test(timeout = 30_000L)
    fun `robo guia salvarTermo discards stale result after exit and reenter before completion`() {
        val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val tracking = TrackingSharedPreferences0591(
            delegate = realPrefs,
            blockCommitKey = "operational",
            blockCommitValue = true,
            commitStarted = commitStarted,
            allowCommit = allowCommit,
        )
        val wrapped = trackingWrapper(
            base = context,
            watchedNames = setOf("messaging_safety"),
            mainThreadOpens = CopyOnWriteArrayList(),
            overridePrefs = mapOf("messaging_safety" to tracking),
        )
        val store = ViewModelStore()
        try {
            val vm = ViewModelProvider(store, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            vm.onScreenEntered()
            vm.salvarTermo(wrapped, 1)
            assertTrue("salvarTermo deve alcancar commit em IO", commitStarted.await(5, TimeUnit.SECONDS))

            vm.onScreenExited()
            vm.onScreenEntered()
            allowCommit.countDown()

            awaitUntil("salvarTermo deve liberar flags e inFlight") {
                !vm.salvandoTermo && !vm.inFlight.get()
            }
            assertNull("resultado da visita anterior nao pode vazar apos reentrada", vm.pendingResult)
            assertEquals(2L, vm.mutationGeneration.get())

            // Nova chamada na visita atual deve publicar normalmente.
            vm.salvarTermo(wrapped, 1)
            awaitUntil("nova chamada deve publicar TermoSalvo") {
                vm.pendingResult is RoboGuiaPendingResult.TermoSalvo && !vm.salvandoTermo && !vm.inFlight.get()
            }
        } finally {
            allowCommit.countDown()
            store.clear()
        }
    }

    @Test(timeout = 30_000L)
    fun `robo guia ligarRobo discards stale result after exit and reenter before completion`() {
        val keysDir = File(context.cacheDir, "test-keys-0591-ligar-${System.nanoTime()}").apply { mkdirs() }
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val store = ViewModelStore()
        try {
            shadowOf(ApplicationProvider.getApplicationContext<Application>())
                .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val token = keys.issuer().issue(deviceId)
            ActivationRuntime.setForTest(
                ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
            )
            Settings.Secure.putString(
                context.contentResolver,
                "enabled_notification_listeners",
                "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
            )
            installFakePackage(WHATSAPP_BUSINESS_PACKAGE)
            MessagingSettings(context).apply {
                operationalEnabled = true
                paused = true
                setListenerConnected(true)
            }

            val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
            val tracking = TrackingSharedPreferences0591(
                delegate = realPrefs,
                blockCommitKey = "paused",
                blockCommitValue = false,
                commitStarted = commitStarted,
                allowCommit = allowCommit,
            )
            val wrapped = trackingWrapper(
                base = context,
                watchedNames = setOf("messaging_safety"),
                mainThreadOpens = CopyOnWriteArrayList(),
                overridePrefs = mapOf("messaging_safety" to tracking),
            )

            val vm = ViewModelProvider(store, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            vm.onScreenEntered()
            vm.ligarRobo(wrapped)
            assertTrue("ligarRobo deve alcancar commit de paused=false", commitStarted.await(5, TimeUnit.SECONDS))

            vm.onScreenExited()
            vm.onScreenEntered()
            allowCommit.countDown()

            awaitUntil("ligarRobo deve liberar flags e inFlight") {
                !vm.ligandoRobo && !vm.inFlight.get()
            }
            assertNull("resultado de ligarRobo da visita anterior nao pode vazar", vm.pendingResult)
            assertEquals(2L, vm.mutationGeneration.get())
        } finally {
            allowCommit.countDown()
            store.clear()
            keysDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test(timeout = 30_000L)
    fun `robo guia salvarTermo and ligarRobo release inFlight on synchronous launch failure`() {
        val boom = IllegalStateException("falha sincrona no dispatch")
        val store = ViewModelStore()
        Dispatchers.setMain(FailingMainDispatcher0591(boom))
        try {
            val vm = ViewModelProvider(store, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]

            val thrownTermo = runCatching { vm.salvarTermo(context, 1) }.exceptionOrNull()
            assertNotNull(thrownTermo)
            assertTrue(thrownTermo === boom || thrownTermo?.cause === boom)
            assertFalse(vm.salvandoTermo)
            assertFalse(vm.inFlight.get())
            assertNull(vm.pendingResult)

            val thrownLigar = runCatching { vm.ligarRobo(context) }.exceptionOrNull()
            assertNotNull(thrownLigar)
            assertTrue(thrownLigar === boom || thrownLigar?.cause === boom)
            assertFalse(vm.ligandoRobo)
            assertFalse(vm.inFlight.get())
            assertNull(vm.pendingResult)

            assertEquals(4L, vm.mutationGeneration.get())
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test(timeout = 30_000L)
    fun `robo guia salvarTermo and ligarRobo clean up via invokeOnCompletion when scope is cancelled`() {
        val store = ViewModelStore()
        val vm = ViewModelProvider(store, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
        store.clear()

        vm.salvarTermo(context, 1)
        assertFalse(vm.salvandoTermo)
        assertFalse(vm.inFlight.get())
        assertNull(vm.pendingResult)

        vm.ligarRobo(context)
        assertFalse(vm.ligandoRobo)
        assertFalse(vm.inFlight.get())
        assertNull(vm.pendingResult)

        assertEquals(4L, vm.mutationGeneration.get())
    }

    @Test(timeout = 30_000L)
    fun `robo guia keeps ligar robo card across rotation during flight and shows RoboErro without waiting poll`() {
        val keysDir = File(context.cacheDir, "test-keys-0591-rot-ligar-${System.nanoTime()}").apply { mkdirs() }
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val sawStep1 = AtomicBoolean(false)
        try {
            shadowOf(ApplicationProvider.getApplicationContext<Application>())
                .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val token = keys.issuer().issue(deviceId)
            ActivationRuntime.setForTest(
                ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
            )
            Settings.Secure.putString(
                context.contentResolver,
                "enabled_notification_listeners",
                "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
            )
            installFakePackage(WHATSAPP_BUSINESS_PACKAGE)
            MessagingSettings(context).apply {
                operationalEnabled = true
                paused = true
                setListenerConnected(true)
            }

            val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
            val tracking = TrackingSharedPreferences0591(
                delegate = realPrefs,
                blockCommitKey = "paused",
                blockCommitValue = false,
                commitStarted = commitStarted,
                allowCommit = allowCommit,
                commitResult = false,
            )

            UiOffMainAndEpoch0591Activity.body = { base ->
                val wrapped = trackingWrapper(
                    base = base,
                    watchedNames = setOf("messaging_safety", "robot_watch"),
                    mainThreadOpens = mainThreadOpens,
                    overridePrefs = mapOf("messaging_safety" to tracking),
                )
                CompositionLocalProvider(LocalContext provides wrapped) {
                    RoboGuiaScreen(onBack = {})
                }
            }
            val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
            controller = started
            val activity = started.get()

            awaitUntil("esperava botao Ligar o robo agora habilitado") {
                val btn = findButton(activity, "Ligar o robô agora")
                btn != null && SemanticsProperties.Disabled !in btn.config
            }
            val vmBefore = ViewModelProvider(activity, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            assertEquals(true, vmBefore.ultimoTermoAceito)
            assertEquals(true, vmBefore.ultimoPausado)

            val button = requireNotNull(findButton(activity, "Ligar o robô agora"))
            check(button.config[SemanticsActions.OnClick].action!!.invoke()) { "botao Ligar o robo agora recusou toque" }
            assertTrue("ligarRobo deve alcancar commit de paused=false", commitStarted.await(5, TimeUnit.SECONDS))

            // Rotaciona com ligarRobo em voo: deve permanecer no card Ligar o robo agora (desabilitado), nunca Passo 1.
            started.recreate()
            val rotated = started.get()
            if (texts(rotated).any { it.contains("Passo 1 de 3") }) sawStep1.set(true)
            settle()
            val vmAfter = ViewModelProvider(rotated, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            assertTrue(vmAfter.ligandoRobo)
            assertTrue(vmAfter.inFlight.get())
            if (texts(rotated).any { it.contains("Passo 1 de 3") }) sawStep1.set(true)
            val rotatedButton = requireNotNull(findButton(rotated, "Ligar o robô agora"))
            assertTrue("botao Ligar o robo agora deve seguir desabilitado durante voo", SemanticsProperties.Disabled in rotatedButton.config)
            assertFalse("Passo 1 de 3 nao pode aparecer na rotacao durante ligarRobo", sawStep1.get())

            // Libera commit falhando (dispara RoboErro): erroLigar deve aparecer imediatamente ao concluir sem aguardar 1,5 s.
            allowCommit.countDown()
            awaitUntil("RoboErro deve concluir e mostrar erroLigar imediatamente") {
                val on = texts(rotated)
                if (on.any { it.contains("Passo 1 de 3") }) sawStep1.set(true)
                !vmAfter.ligandoRobo &&
                    !vmAfter.inFlight.get() &&
                    on.contains("Ligar o robô agora") &&
                    on.contains("Não foi possível ligar agora. Tente de novo.")
            }
            assertFalse("Passo 1 de 3 nunca pode piscar antes ou depois de RoboErro", sawStep1.get())
            assertEquals(
                "RoboGuiaScreen nao pode abrir messaging_safety nem robot_watch na Main Thread na rotacao",
                emptyList<String>(),
                mainThreadOpens.toList(),
            )
        } finally {
            allowCommit.countDown()
            keysDir.deleteRecursively()
        }
    }

    // ---- 2) EncaixePrefs ----

    @Test(timeout = 30_000L)
    fun `encaixe prefs opens reads and registers off main thread and unregisters once on dispose`() {
        assertTrue(salvarPermitirEncaixe(context, false))
        val realPrefs = context.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val mainThreadReads = AtomicInteger(0)
        val mainThreadRegisters = AtomicInteger(0)
        val registerCount = AtomicInteger(0)
        val unregisterCount = AtomicInteger(0)
        val tracking = TrackingSharedPreferences0591(
            delegate = realPrefs,
            onRegister = { isMain ->
                if (isMain) mainThreadRegisters.incrementAndGet()
                registerCount.incrementAndGet()
            },
            onUnregister = { unregisterCount.incrementAndGet() },
            onGetBoolean = { key, isMain ->
                if (key == "permitir_encaixe" && isMain) mainThreadReads.incrementAndGet()
            },
        )

        UiOffMainAndEpoch0591Activity.body = { base ->
            val wrapped = trackingWrapper(
                base = base,
                watchedNames = setOf("barber_flow_agenda"),
                mainThreadOpens = mainThreadOpens,
                overridePrefs = mapOf("barber_flow_agenda" to tracking),
            )
            CompositionLocalProvider(LocalContext provides wrapped) {
                val permitir by rememberPermitirEncaixe()
                Text(if (permitir) "ENCAIXE_LIGADO" else "ENCAIXE_DESLIGADO")
            }
        }
        val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitUntil("esperava registro em IO e valor false vindo do disco") {
            registerCount.get() == 1 && texts(activity).contains("ENCAIXE_DESLIGADO")
        }
        assertEquals(emptyList<String>(), mainThreadOpens.toList())
        assertEquals(0, mainThreadReads.get())
        assertEquals(0, mainThreadRegisters.get())
        assertEquals(1, registerCount.get())
        assertEquals(0, unregisterCount.get())

        controller = null
        started.pause().stop().destroy()
        assertEquals("dispose deve desregistrar listener exatamente uma vez", 1, unregisterCount.get())
    }

    @Test(timeout = 30_000L)
    fun `encaixe desligado never flashes on when the screen opens`() {
        val aberturasNaMain = CopyOnWriteArrayList<String>()
        val gravando = AtomicBoolean(true)
        // O mesmo contexto de app grava (chave desligada, ou leitura ao abrir o app) e depois desenha a tela.
        val wrapped = trackingWrapper(
            base = context,
            watchedNames = setOf("barber_flow_agenda"),
            mainThreadOpens = CopyOnWriteArrayList(),
            onOpen = { name, isMain -> if (isMain && !gravando.get()) aberturasNaMain += name },
        )
        assertTrue(salvarPermitirEncaixe(wrapped, false))
        gravando.set(false)

        val vistos = CopyOnWriteArrayList<Boolean>()
        UiOffMainAndEpoch0591Activity.body = { _ ->
            CompositionLocalProvider(LocalContext provides wrapped) {
                val permitir by rememberPermitirEncaixe()
                vistos += permitir
                Text(if (permitir) "ENCAIXE_LIGADO" else "ENCAIXE_DESLIGADO")
            }
        }
        val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
        controller = started
        awaitUntil("esperava o encaixe desligado") { texts(started.get()).contains("ENCAIXE_DESLIGADO") }
        repeat(5) { settle() }

        assertTrue("a tela precisa ter sido desenhada", vistos.isNotEmpty())
        assertFalse("nenhum quadro pode mostrar ligado; veio: $vistos", vistos.any { it })
        assertEquals(emptyList<String>(), aberturasNaMain.toList())
    }

    @Test(timeout = 30_000L)
    fun `robo guia reentered during a write never offers step 1 with the terms already accepted`() {
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        MessagingSettings(context).apply {
            operationalEnabled = true
            setListenerConnected(false)
        }
        val gravando = CountDownLatch(1)
        val liberar = CountDownLatch(1)
        val gravador = trackingWrapper(
            base = context,
            watchedNames = setOf("messaging_safety"),
            mainThreadOpens = CopyOnWriteArrayList(),
            overridePrefs = mapOf(
                "messaging_safety" to TrackingSharedPreferences0591(
                    delegate = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE),
                    blockCommitKey = "operational",
                    blockCommitValue = true,
                    commitStarted = gravando,
                    allowCommit = liberar,
                ),
            ),
        )
        val mostrar = mutableStateOf(false)
        UiOffMainAndEpoch0591Activity.body = { _ -> if (mostrar.value) RoboGuiaScreen(onBack = {}) }
        try {
            val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
            controller = started
            val activity = started.get()
            val vm = ViewModelProvider(activity, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            vm.salvarTermo(gravador, 1)
            assertTrue("a gravacao deve estar em voo", gravando.await(5, TimeUnit.SECONDS))

            // Saiu (a epoca muda: o resultado desta gravacao sera descartado) e voltou com ela em voo.
            vm.onScreenExited()
            mostrar.value = true
            repeat(10) { settle() }
            assertTrue("a leitura da tela precisa comecar com a gravacao em voo", vm.inFlight.get())

            // A gravacao termina durante a leitura: a leitura tambem e descartada e a tela segue sem saber do termo.
            val viuPasso1 = AtomicBoolean(false)
            liberar.countDown()
            awaitUntil("a tela deve abrir no passo certo depois da gravacao") {
                val naTela = texts(activity)
                if (naTela.any { it.contains("Passo 1 de 3") }) viuPasso1.set(true)
                naTela.any { it.contains("Passo 2 de 3") }
            }
            assertFalse("Passo 1 com o termo ja aceito: tocar em Aceito pausaria o robo", viuPasso1.get())
        } finally {
            liberar.countDown()
        }
    }

    @Test(timeout = 30_000L)
    fun `encaixe prefs unregisters once without deadlock when disposed during listener registration`() {
        val realPrefs = context.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val mainThreadRegisters = AtomicInteger(0)
        val registerCount = AtomicInteger(0)
        val unregisterCount = AtomicInteger(0)
        val registerEntered = CountDownLatch(1)
        val allowRegisterFinish = CountDownLatch(1)
        val unregisterDone = CountDownLatch(1)
        val tracking = TrackingSharedPreferences0591(
            delegate = realPrefs,
            onRegister = { isMain ->
                if (isMain) mainThreadRegisters.incrementAndGet()
                registerCount.incrementAndGet()
                registerEntered.countDown()
                allowRegisterFinish.await(5, TimeUnit.SECONDS)
            },
            onUnregister = {
                unregisterCount.incrementAndGet()
                unregisterDone.countDown()
            },
        )

        UiOffMainAndEpoch0591Activity.body = { base ->
            val wrapped = trackingWrapper(
                base = base,
                watchedNames = setOf("barber_flow_agenda"),
                mainThreadOpens = mainThreadOpens,
                overridePrefs = mapOf("barber_flow_agenda" to tracking),
            )
            CompositionLocalProvider(LocalContext provides wrapped) {
                val permitir by rememberPermitirEncaixe()
                Text(if (permitir) "ENCAIXE_LIGADO" else "ENCAIXE_DESLIGADO")
            }
        }
        val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
        controller = started
        try {
            assertTrue("registro em IO precisa iniciar", registerEntered.await(5, TimeUnit.SECONDS))

            // Destroi enquanto a thread de IO esta dentro de registerOnSharedPreferenceChangeListener.
            controller = null
            started.pause().stop().destroy()

            allowRegisterFinish.countDown()
            assertTrue("IO deve desregistrar apos concluir registro pos-dispose", unregisterDone.await(5, TimeUnit.SECONDS))
            assertEquals(1, registerCount.get())
            assertEquals(1, unregisterCount.get())
            assertEquals(emptyList<String>(), mainThreadOpens.toList())
            assertEquals(0, mainThreadRegisters.get())
        } finally {
            allowRegisterFinish.countDown()
        }
    }

    @Test(timeout = 30_000L)
    fun `encaixe prefs performs zero register and zero unregister when disposed before open finishes`() {
        val realPrefs = context.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val registerCount = AtomicInteger(0)
        val unregisterCount = AtomicInteger(0)
        val openEntered = CountDownLatch(1)
        val allowOpenFinish = CountDownLatch(1)
        val openFinished = CountDownLatch(1)
        val tracking = TrackingSharedPreferences0591(
            delegate = realPrefs,
            onRegister = { registerCount.incrementAndGet() },
            onUnregister = { unregisterCount.incrementAndGet() },
        )

        UiOffMainAndEpoch0591Activity.body = { base ->
            val wrapped = trackingWrapper(
                base = base,
                watchedNames = setOf("barber_flow_agenda"),
                mainThreadOpens = mainThreadOpens,
                overridePrefs = mapOf("barber_flow_agenda" to tracking),
                onOpen = { _, _ ->
                    // Segura TODAS as aberturas (registerJob e refreshOnIo) ate o onDispose concluir.
                    openEntered.countDown()
                    allowOpenFinish.await(5, TimeUnit.SECONDS)
                    openFinished.countDown()
                },
            )
            CompositionLocalProvider(LocalContext provides wrapped) {
                val permitir by rememberPermitirEncaixe()
                Text(if (permitir) "ENCAIXE_LIGADO" else "ENCAIXE_DESLIGADO")
            }
        }
        val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
        controller = started
        try {
            assertTrue("abertura em IO precisa iniciar", openEntered.await(5, TimeUnit.SECONDS))
            controller = null
            started.pause().stop().destroy()

            allowOpenFinish.countDown()
            assertTrue("abertura bloqueada precisa finalizar", openFinished.await(5, TimeUnit.SECONDS))
            // Aguarda um breve ciclo de park para garantir que nenhuma coroutine residual registre depois do dispose.
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50L))
            assertEquals(0, registerCount.get())
            assertEquals(0, unregisterCount.get())
            assertEquals(emptyList<String>(), mainThreadOpens.toList())
        } finally {
            allowOpenFinish.countDown()
        }
    }

    // ---- 3) ContatosFluxo.salvar ----

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test(timeout = 30_000L)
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
        UiOffMainAndEpoch0591Activity.body = { _ ->
            ContatosPermissaoConteudo(controle, ContatosCaminho.TRAZER, onLiberada = {}, onFechar = {})
        }
        val started = Robolectric.buildActivity(UiOffMainAndEpoch0591Activity::class.java).setup()
        controller = started
        repeat(5) { settle() }
        assertTrue(controle.aguardandoPediuAntes)
        assertEquals("nada para ler nem tocar enquanto nao se sabe a resposta", emptyList<String>(), texts(started.get()))

        controle.aplicarPediuAntesInicial(true)
        awaitUntil("deve abrir direto nos passos das configuracoes") {
            texts(started.get()).contains(ContatosTextos.DE_VEZ_TITULO)
        }
    }

    @Test(timeout = 30_000L)
    fun `contatos fluxo salvar releases salvando when launch throws synchronously`() {
        val boom = IllegalStateException("falha sincrona em ContatosFluxo")
        val store = ViewModelStore()
        val contato = sampleContato()
        val importacao = ContatosImportacao(
            db = db,
            fonte = object : ContatosFonte {
                override suspend fun ler(): LeituraContatos = LeituraContatos.Lidos(listOf(contato), truncado = false)
            },
        )
        Dispatchers.setMain(FailingMainDispatcher0591(boom))
        try {
            val fluxo = ViewModelProvider(store, contatosFluxoTestFactory)[ContatosFluxo::class.java]
            fluxo.abrir(ContatosCaminho.TRAZER, jaTemPermissao = true)

            val thrown = runCatching {
                fluxo.salvar(sampleEscolhas(contato), importacao)
            }.exceptionOrNull()

            assertNotNull(thrown)
            assertTrue(thrown === boom || thrown?.cause === boom)
            assertFalse("salvando nao pode ficar preso apos falha sincrona", fluxo.salvando)
            assertFalse(fluxo.falhouAoSalvar)
            assertNull(fluxo.recibo)
            assertEquals(EtapaContatos.LISTA, fluxo.etapa)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test(timeout = 30_000L)
    fun `contatos fluxo salvar cleans up via invokeOnCompletion when viewModelScope is cancelled`() {
        val store = ViewModelStore()
        val fonteCalls = AtomicInteger(0)
        val contato = sampleContato()
        val importacao = ContatosImportacao(
            db = db,
            fonte = object : ContatosFonte {
                override suspend fun ler(): LeituraContatos {
                    fonteCalls.incrementAndGet()
                    return LeituraContatos.Lidos(listOf(contato), truncado = false)
                }
            },
        )
        val fluxo = ViewModelProvider(store, contatosFluxoTestFactory)[ContatosFluxo::class.java]
        fluxo.abrir(ContatosCaminho.TRAZER, jaTemPermissao = true)
        store.clear()

        fluxo.salvar(sampleEscolhas(contato), importacao)

        assertFalse("salvando deve ser liberado via invokeOnCompletion", fluxo.salvando)
        assertFalse(fluxo.falhouAoSalvar)
        assertNull(fluxo.recibo)
        assertEquals(0, fonteCalls.get())
    }

    @Test(timeout = 30_000L)
    fun `contatos fluxo salvar discards stale result via screenEpoch after exit even if legacy flag resets`() {
        val store = ViewModelStore()
        val readStarted = CountDownLatch(1)
        val allowRead = CompletableDeferred<Unit>()
        val contato = sampleContato()
        val importacao = ContatosImportacao(
            db = db,
            fonte = object : ContatosFonte {
                override suspend fun ler(): LeituraContatos {
                    readStarted.countDown()
                    allowRead.await()
                    return LeituraContatos.Lidos(listOf(contato), truncado = false)
                }
            },
        )
        try {
            val fluxo = ViewModelProvider(store, contatosFluxoTestFactory)[ContatosFluxo::class.java]
            fluxo.abrir(ContatosCaminho.TRAZER, jaTemPermissao = true)
            fluxo.salvar(sampleEscolhas(contato), importacao)
            assertTrue("gravacao deve alcancar fonte.ler", readStarted.await(5, TimeUnit.SECONDS))
            assertTrue(fluxo.salvando)

            // Saida real avanca screenEpoch; zera flag legada para provar que screenEpoch sozinho descarta resultado velho.
            fluxo.aoSairDaTela()
            val epochField = ContatosFluxo::class.java.getDeclaredField("screenEpoch").apply { isAccessible = true }
            val currentEpoch = (epochField.get(fluxo) as AtomicLong).get()
            assertEquals(1L, currentEpoch)
            val legacyFlagField = ContatosFluxo::class.java.getDeclaredField("descartarAoTerminar").apply { isAccessible = true }
            legacyFlagField.setBoolean(fluxo, false)

            allowRead.complete(Unit)
            awaitUntil("gravacao deve finalizar e liberar salvando") { !fluxo.salvando }
            assertNull("recibo da visita anterior nao pode vazar", fluxo.recibo)
            assertEquals(EtapaContatos.FECHADO, fluxo.etapa)
            assertFalse(fluxo.falhouAoSalvar)
        } finally {
            allowRead.complete(Unit)
            store.clear()
        }
    }
}
