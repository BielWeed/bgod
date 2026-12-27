package com.barberflow.app.ui

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.HealthPanel
import com.barberflow.app.OperationalApp
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationPanelViewModel
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationStore
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.activation.activationMessage
import com.barberflow.app.activation.activationPanelViewModelFactory
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.instalacao.RoboGuiaActionViewModel
import com.barberflow.app.instalacao.RoboGuiaScreen
import com.barberflow.app.instalacao.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.instalacao.roboGuiaActionViewModelFactory
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotWatchdog
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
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
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HealthExport0578Provider : ContentProvider() {
    override fun onCreate(): Boolean = true
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null
    override fun getType(uri: Uri): String? = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        openStarted?.countDown()
        allowOpen?.segura()
        if (returnNull) return null
        val file = targetFile ?: return null
        val pfd = ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY,
        )
        return AssetFileDescriptor(pfd, 0L, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    companion object {
        const val AUTHORITY = "com.barberflow.app.test.health0578"
        @Volatile var targetFile: File? = null
        @Volatile var openStarted: CountDownLatch? = null
        @Volatile var allowOpen: CountDownLatch? = null
        @Volatile var returnNull: Boolean = false

        fun reset() {
            targetFile = null
            openStarted = null
            allowOpen = null
            returnNull = false
        }
    }
}

class Rotacao0578TestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(contentProvider)
        setContent { BarberTheme { content(this) } }
    }

    companion object {
        @Volatile var contentProvider: (@Composable (ComponentActivity) -> Unit)? = null
    }
}

private class BlockingCommit0578Preferences(
    private val delegate: SharedPreferences,
    private val targetKey: String,
    private val targetValue: Boolean,
    private val commitStarted: CountDownLatch,
    private val allowCommit: CountDownLatch,
    private val commitResult: Boolean = true,
    private val commitCount: AtomicInteger = AtomicInteger(0),
) : SharedPreferences by delegate {
    override fun edit(): SharedPreferences.Editor = BlockingEditor(delegate.edit())

    private inner class BlockingEditor(
        private val delegate: SharedPreferences.Editor,
    ) : SharedPreferences.Editor {
        private var matchedTarget = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            delegate.putString(key, value)
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            delegate.putStringSet(key, values)
        }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            delegate.putInt(key, value)
        }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            delegate.putLong(key, value)
        }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            delegate.putFloat(key, value)
        }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key == targetKey && value == targetValue) {
                matchedTarget = true
            }
            delegate.putBoolean(key, value)
        }
        override fun remove(key: String?): SharedPreferences.Editor = apply {
            delegate.remove(key)
        }
        override fun clear(): SharedPreferences.Editor = apply {
            delegate.clear()
        }
        override fun commit(): Boolean {
            if (matchedTarget) {
                commitCount.incrementAndGet()
                commitStarted.countDown()
                allowCommit.segura()
                if (!commitResult) return false
            }
            return delegate.commit()
        }
        override fun apply() {
            delegate.apply()
        }
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class RotacaoAcoes0578Test {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private var controller: ActivityController<Rotacao0578TestActivity>? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        preparaTrava(context)
        ActivationRuntime.resetForTest()
        HealthExport0578Provider.reset()
        context.getSharedPreferences("onboarding", Context.MODE_PRIVATE).edit().putBoolean("completed", true).commit()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        Rotacao0578TestActivity.contentProvider = null
        HealthExport0578Provider.reset()
        ActivationRuntime.resetForTest()
        MessagingSettings(context).setListenerConnected(false)
        db.close()
        confereTrava()
    }

    private fun launch(content: @Composable (ComponentActivity) -> Unit): Rotacao0578TestActivity {
        Rotacao0578TestActivity.contentProvider = content
        val started = Robolectric.buildActivity(Rotacao0578TestActivity::class.java).setup()
        controller = started
        settle()
        return started.get()
    }

    private fun recreate(): Rotacao0578TestActivity {
        val active = requireNotNull(controller)
        active.recreate()
        settle()
        return active.get()
    }

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            flushPendingLayout()
        }
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val activity = controller?.get() ?: return
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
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

    private fun allTexts(activity: ComponentActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 200) {
            Thread.sleep(25)
            settle()
        }
        assertTrue(description, condition())
    }

    private fun ComponentActivity.shows(vararg expected: String) {
        awaitCondition("esperava ${expected.toList()}; tem: ${allTexts(this)}") {
            val on = allTexts(this)
            expected.all { text -> on.any { it.contains(text) } }
        }
    }

    private fun findButton(activity: ComponentActivity, label: String): SemanticsNode? =
        roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        }

    private fun click(activity: ComponentActivity, label: String) {
        awaitCondition("botão '$label' não apareceu; textos: ${allTexts(activity)}") {
            findButton(activity, label) != null
        }
        val node = requireNotNull(findButton(activity, label))
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "botão '$label' recusou o toque" }
        settle()
    }

    private fun findTextField(activity: ComponentActivity, label: String): SemanticsNode =
        roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.SetText) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum campo '$label' na tela; textos: ${allTexts(activity)}")

    private fun setText(activity: ComponentActivity, label: String, value: String) {
        val node = findTextField(activity, label)
        check(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))) {
            "campo '$label' recusou texto"
        }
        settle()
    }

    private fun editableText(activity: ComponentActivity, label: String): String =
        findTextField(activity, label).config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun findBackButton(activity: ComponentActivity): SemanticsNode? =
        roots(activity).firstOrNull()?.walk()?.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Voltar")
        }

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

    private fun contextWithBlockingMessagingPrefs(
        baseActivity: ComponentActivity,
        prefs: SharedPreferences,
    ): Context {
        val wrappedApp = object : ContextWrapper(baseActivity.applicationContext) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "messaging_safety") prefs else super.getSharedPreferences(name, mode)
        }
        return object : ContextWrapper(baseActivity) {
            override fun getApplicationContext(): Context = wrappedApp
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "messaging_safety") prefs else super.getSharedPreferences(name, mode)
        }
    }

    private fun uriReturningRegistryOwner(
        targetUri: Uri,
        beforeDispatch: () -> Unit = {},
    ): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                @Suppress("UNCHECKED_CAST")
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    beforeDispatch()
                    dispatchResult(requestCode, targetUri as O)
                }
            }
        }

    @Test(timeout = 60_000)
    fun `activation panel keeps busy locked across rotation, clears input and delivers success feedback`() {
        val originalEnabled = KeepAlive.enabled
        val originalStarter = KeepAlive.starter
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val reconcileCalls = AtomicInteger(0)
        val trialStart = Instant.parse("2026-12-19T12:00:00Z")
        val trialEnd = trialStart.plus(Duration.ofDays(7))
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val trialToken = keys.trialToken(deviceId, trialStart, trialEnd)
            val backing = MemoryActivationStore()
            val blockingStore = object : ActivationStore {
                override fun read(): String? = backing.read()
                override fun write(value: String) {
                    writeStarted.countDown()
                    allowWrite.segura()
                    backing.write(value)
                }
                override fun clear() = backing.clear()
            }
            val activationController = ActivationController(
                blockingStore,
                keys.verifier,
                { deviceId },
                MemoryClockStore(),
            ) { trialStart }
            ActivationRuntime.setForTest(activationController)

            KeepAlive.resetPendingForTest()
            KeepAlive.enabled = { true }
            KeepAlive.starter = { _, _ -> reconcileCalls.incrementAndGet() }
            MessagingSettings(context).apply {
                operationalEnabled = true
                paused = false
            }

            val activity = launch {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ActivationPanel()
                }
            }
            activity.shows("Código deste aparelho", "Código de ativação", "Ativar")
            setText(activity, "Código de ativação", trialToken)
            click(activity, "Ativar")
            assertTrue("ativação precisa chegar na escrita da licença", writeStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            rotated.shows("Código deste aparelho", "Código de ativação", "Ativar")

            val activateButton = requireNotNull(findButton(rotated, "Ativar"))
            val pasteButton = requireNotNull(findButton(rotated, "Colar"))
            assertTrue("botão Ativar deve continuar desabilitado após rotação em voo", SemanticsProperties.Disabled in activateButton.config)
            assertTrue("botão Colar deve continuar desabilitado após rotação em voo", SemanticsProperties.Disabled in pasteButton.config)

            allowWrite.countDown()

            rotated.shows("Pronto! Teste grátis ativado até sábado, 26/12.", "Teste grátis até sábado, 26/12")
            assertEquals("campo Código de ativação deve ser limpo no sucesso após rotação", "", editableText(rotated, "Código de ativação"))
            awaitCondition("reconciliação pós-ativação deve concluir após rotação") {
                reconcileCalls.get() == 1
            }
            awaitCondition("botão Colar deve reabilitar ao concluir") {
                findButton(rotated, "Colar")?.let { SemanticsProperties.Disabled !in it.config } == true
            }
        } finally {
            allowWrite.countDown()
            KeepAlive.enabled = originalEnabled
            KeepAlive.starter = originalStarter
            KeepAlive.resetPendingForTest()
            RobotWatchdog.cancel(context)
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `activation panel delivers error feedback and preserves input after rotation`() {
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val writeAttempts = AtomicInteger(0)
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val failingStore = object : ActivationStore {
                override fun read(): String? = null
                override fun write(value: String) {
                    writeAttempts.incrementAndGet()
                    writeStarted.countDown()
                    allowWrite.segura()
                    throw IOException("disco cheio")
                }
                override fun clear() = Unit
            }
            val activationController = ActivationController(
                failingStore,
                keys.verifier,
                { deviceId },
                MemoryClockStore(),
            )
            ActivationRuntime.setForTest(activationController)

            val activity = launch {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ActivationPanel()
                }
            }
            activity.shows("Código deste aparelho", "Código de ativação", "Ativar")
            setText(activity, "Código de ativação", validToken)
            click(activity, "Ativar")
            assertTrue("ativação precisa entrar na escrita em disco", writeStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            val vm = ViewModelProvider(rotated, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
            assertTrue("busy deve sobreviver à rotação enquanto activate está em voo", vm.busy)
            assertTrue("inFlight deve permanecer travado após rotação", vm.inFlight.get())
            // Segunda chamada concorrente deve ser descartada pelo inFlight.
            vm.activate(context, activationController, validToken, DEFAULT_STORE_ZONE)

            allowWrite.countDown()

            val expectedError = activationMessage(ActivationResult.STORAGE)
            rotated.shows(expectedError)
            assertEquals("segunda ativação concorrente não pode escrever duas vezes", 1, writeAttempts.get())
            assertEquals("campo Código de ativação deve preservar o texto em caso de erro", validToken, editableText(rotated, "Código de ativação"))
            val errorNode = roots(rotated).flatMap { it.walk().toList() }.firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == expectedError }
            }
            assertNotNull("mensagem de erro precisa estar na árvore", errorNode)
            assertEquals(LiveRegionMode.Assertive, errorNode!!.config.getOrNull(SemanticsProperties.LiveRegion))
            awaitCondition("busy deve voltar para false ao terminar") { !vm.busy }
        } finally {
            allowWrite.countDown()
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `robo guia keeps ocupado locked across rotation during salvarTermo, blocks back and delivers success`() {
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitCount = AtomicInteger(0)
        val backCalls = AtomicInteger(0)
        val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val blockingPrefs = BlockingCommit0578Preferences(
            delegate = realPrefs,
            targetKey = "operational",
            targetValue = true,
            commitStarted = commitStarted,
            allowCommit = allowCommit,
            commitResult = true,
            commitCount = commitCount,
        )
        try {
            val activity = launch { baseActivity ->
                val wrapped = contextWithBlockingMessagingPrefs(baseActivity, blockingPrefs)
                CompositionLocalProvider(LocalContext provides wrapped) {
                    RoboGuiaScreen(onBack = { backCalls.incrementAndGet() })
                }
            }
            activity.shows("Passo 1 de 3", "Aceito")
            click(activity, "Aceito")
            assertTrue("salvarTermo precisa alcançar commit em IO", commitStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            rotated.shows("Passo 1 de 3", "Aceito")

            val acceptButton = requireNotNull(findButton(rotated, "Aceito"))
            assertTrue("botão Aceito deve ficar desabilitado após rotação em voo", SemanticsProperties.Disabled in acceptButton.config)
            val backButton = requireNotNull(findBackButton(rotated))
            assertTrue("botão Voltar do topo deve ficar desabilitado durante salvarTermo após rotação", SemanticsProperties.Disabled in backButton.config)
            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve continuar bloqueado após rotação em salvarTermo", 0, backCalls.get())

            val vm = ViewModelProvider(rotated, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            assertTrue("salvandoTermo deve permanecer true na tela recriada", vm.salvandoTermo)
            vm.salvarTermo(contextWithBlockingMessagingPrefs(rotated, blockingPrefs).applicationContext, 1)

            allowCommit.countDown()

            rotated.shows("Passo 2 de 3", "Liberar as notificações")
            awaitCondition("salvandoTermo deve voltar para false ao concluir") { !vm.salvandoTermo }
            assertEquals("duplo clique durante salvarTermo não pode gravar duas vezes", 1, commitCount.get())
            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve destravar após salvarTermo concluir", 1, backCalls.get())
        } finally {
            allowCommit.countDown()
        }
    }

    @Test(timeout = 60_000)
    fun `robo guia delivers salvarTermo error to recreated activity after rotation`() {
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val blockingPrefs = BlockingCommit0578Preferences(
            delegate = realPrefs,
            targetKey = "operational",
            targetValue = true,
            commitStarted = commitStarted,
            allowCommit = allowCommit,
            commitResult = false,
        )
        try {
            val activity = launch { baseActivity ->
                val wrapped = contextWithBlockingMessagingPrefs(baseActivity, blockingPrefs)
                CompositionLocalProvider(LocalContext provides wrapped) {
                    RoboGuiaScreen(onBack = {})
                }
            }
            activity.shows("Passo 1 de 3", "Aceito")
            click(activity, "Aceito")
            assertTrue("salvarTermo precisa alcançar commit em IO", commitStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            allowCommit.countDown()

            rotated.shows("Passo 1 de 3", "Não foi possível salvar agora. Tente de novo.")
            awaitCondition("botão Aceito deve reabilitar após falha para permitir tentar de novo") {
                findButton(rotated, "Aceito")?.let { SemanticsProperties.Disabled !in it.config } == true
            }
        } finally {
            allowCommit.countDown()
        }
    }

    @Test(timeout = 60_000)
    fun `robo guia keeps ocupado locked across rotation during ligarRobo, blocks back and delivers error`() {
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitCount = AtomicInteger(0)
        val backCalls = AtomicInteger(0)
        var keysDir: File? = null
        try {
            shadowOf(ApplicationProvider.getApplicationContext<Application>())
                .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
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
            val blockingPrefs = BlockingCommit0578Preferences(
                delegate = realPrefs,
                targetKey = "paused",
                targetValue = false,
                commitStarted = commitStarted,
                allowCommit = allowCommit,
                commitResult = false,
                commitCount = commitCount,
            )

            val activity = launch { baseActivity ->
                val wrapped = contextWithBlockingMessagingPrefs(baseActivity, blockingPrefs)
                CompositionLocalProvider(LocalContext provides wrapped) {
                    RoboGuiaScreen(onBack = { backCalls.incrementAndGet() })
                }
            }
            activity.shows("Ligar o robô agora")
            click(activity, "Ligar o robô agora")
            assertTrue("ligarRobo precisa alcançar commit de paused=false em IO", commitStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            val vm = ViewModelProvider(rotated, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            assertTrue("ligandoRobo deve permanecer true após rotação", vm.ligandoRobo)
            assertTrue("inFlight deve permanecer travado durante ligarRobo após rotação", vm.inFlight.get())

            val backButton = requireNotNull(findBackButton(rotated))
            assertTrue("botão Voltar do topo deve ficar desabilitado durante ligarRobo após rotação", SemanticsProperties.Disabled in backButton.config)
            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve continuar bloqueado após rotação em ligarRobo", 0, backCalls.get())

            // Chamada duplicada concorrente deve ser descartada.
            vm.ligarRobo(contextWithBlockingMessagingPrefs(rotated, blockingPrefs).applicationContext)

            allowCommit.countDown()

            rotated.shows("Ligar o robô agora", "Não foi possível ligar agora. Tente de novo.")
            awaitCondition("ligandoRobo deve voltar para false ao concluir") { !vm.ligandoRobo }
            assertEquals("duplo clique durante ligarRobo não pode gravar duas vezes", 1, commitCount.get())
            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve destravar após ligarRobo concluir", 1, backCalls.get())
        } finally {
            allowCommit.countDown()
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `robo guia keeps ocupado locked across rotation during ligarRobo and delivers success to recreated activity`() {
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitCount = AtomicInteger(0)
        val backCalls = AtomicInteger(0)
        var keysDir: File? = null
        try {
            shadowOf(ApplicationProvider.getApplicationContext<Application>())
                .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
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
            val blockingPrefs = BlockingCommit0578Preferences(
                delegate = realPrefs,
                targetKey = "paused",
                targetValue = false,
                commitStarted = commitStarted,
                allowCommit = allowCommit,
                commitResult = true,
                commitCount = commitCount,
            )

            val activity = launch { baseActivity ->
                val wrapped = contextWithBlockingMessagingPrefs(baseActivity, blockingPrefs)
                CompositionLocalProvider(LocalContext provides wrapped) {
                    RoboGuiaScreen(onBack = { backCalls.incrementAndGet() })
                }
            }
            activity.shows("Ligar o robô agora")
            click(activity, "Ligar o robô agora")
            assertTrue("ligarRobo precisa alcançar commit de paused=false em IO", commitStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            val vm = ViewModelProvider(rotated, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            assertTrue("ligandoRobo deve permanecer true após rotação", vm.ligandoRobo)
            assertTrue("inFlight deve permanecer travado durante ligarRobo após rotação", vm.inFlight.get())

            val backButton = requireNotNull(findBackButton(rotated))
            assertTrue("botão Voltar do topo deve ficar desabilitado durante ligarRobo após rotação", SemanticsProperties.Disabled in backButton.config)
            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve continuar bloqueado após rotação em ligarRobo", 0, backCalls.get())

            vm.ligarRobo(contextWithBlockingMessagingPrefs(rotated, blockingPrefs).applicationContext)

            allowCommit.countDown()

            rotated.shows("Pronto! O robô está respondendo seus clientes.")
            awaitCondition("ligandoRobo deve voltar para false ao concluir") { !vm.ligandoRobo }
            assertEquals("duplo clique durante ligarRobo não pode gravar duas vezes", 1, commitCount.get())
            assertFalse("robô deve ficar despausado após ligarRobo com rotação", MessagingSettings(context).paused)
            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve destravar após ligarRobo concluir", 1, backCalls.get())
        } finally {
            allowCommit.countDown()
            RobotWatchdog.cancel(context)
            KeepAlive.resetPendingForTest()
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `activation panel discards pending outcome when screen is exited during flight and reopened`() {
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        var showPanel by mutableStateOf(true)
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val failingStore = object : ActivationStore {
                override fun read(): String? = null
                override fun write(value: String) {
                    writeStarted.countDown()
                    allowWrite.segura()
                    throw IOException("disco cheio")
                }
                override fun clear() = Unit
            }
            ActivationRuntime.setForTest(
                ActivationController(failingStore, keys.verifier, { deviceId }, MemoryClockStore()),
            )

            val activity = launch {
                if (showPanel) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ActivationPanel()
                    }
                } else {
                    Text("Fora da ativação")
                }
            }
            activity.shows("Código deste aparelho", "Código de ativação", "Ativar")
            setText(activity, "Código de ativação", validToken)
            click(activity, "Ativar")
            assertTrue("ativação precisa entrar na escrita em disco", writeStarted.await(10, TimeUnit.SECONDS))

            // Saída real (não é rotação): onScreenExited() deve marcar discardPending.
            showPanel = false
            Snapshot.sendApplyNotifications()
            settle()
            activity.shows("Fora da ativação")

            val vm = ViewModelProvider(activity, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
            allowWrite.countDown()
            awaitCondition("ativação precisa terminar em segundo plano") { !vm.busy && !vm.inFlight.get() }
            assertNull("resultado concluído após saída real não pode ficar pendente", vm.pendingOutcome)

            // Reabre a tela na mesma Activity: nenhum feedback fantasma pode aparecer.
            showPanel = true
            Snapshot.sendApplyNotifications()
            settle()
            activity.shows("Código deste aparelho", "Código de ativação")
            val phantom = activationMessage(ActivationResult.STORAGE)
            assertTrue(
                "feedback fantasma não deve aparecer ao reabrir a tela; textos: ${allTexts(activity)}",
                allTexts(activity).none { it.contains(phantom) },
            )
        } finally {
            allowWrite.countDown()
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `robo guia discards pending error when screen is exited during flight and reopened`() {
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        var showGuia by mutableStateOf(true)
        val realPrefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val blockingPrefs = BlockingCommit0578Preferences(
            delegate = realPrefs,
            targetKey = "operational",
            targetValue = true,
            commitStarted = commitStarted,
            allowCommit = allowCommit,
            commitResult = false,
        )
        try {
            val activity = launch { baseActivity ->
                if (showGuia) {
                    val wrapped = contextWithBlockingMessagingPrefs(baseActivity, blockingPrefs)
                    CompositionLocalProvider(LocalContext provides wrapped) {
                        RoboGuiaScreen(onBack = {})
                    }
                } else {
                    Text("Fora do guia")
                }
            }
            activity.shows("Passo 1 de 3", "Aceito")
            click(activity, "Aceito")
            assertTrue("salvarTermo precisa alcançar commit em IO", commitStarted.await(10, TimeUnit.SECONDS))

            // Saída real (não é rotação): onScreenExited() deve descartar o erro ao terminar.
            showGuia = false
            Snapshot.sendApplyNotifications()
            settle()
            activity.shows("Fora do guia")

            val vm = ViewModelProvider(activity, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
            allowCommit.countDown()
            awaitCondition("salvarTermo precisa terminar em segundo plano") { !vm.salvandoTermo && !vm.inFlight.get() }
            assertNull("erro concluído após saída real não pode ficar pendente", vm.pendingResult)

            // Reabre o guia na mesma Activity: erro fantasma não deve aparecer.
            showGuia = true
            Snapshot.sendApplyNotifications()
            settle()
            activity.shows("Passo 1 de 3", "Aceito")
            assertTrue(
                "erro fantasma não deve aparecer ao reabrir o guia; textos: ${allTexts(activity)}",
                allTexts(activity).none { it.contains("Não foi possível salvar agora. Tente de novo.") },
            )
        } finally {
            allowCommit.countDown()
        }
    }

    @Test(timeout = 60_000)
    fun `health panel export survives rotation during capture, respects hostBusy and delivers success to host`() {
        val captureStarted = CountDownLatch(1)
        val allowCapture = CountDownLatch(1)
        val blockExportCapture = AtomicBoolean(true)
        val outFile = File(context.cacheDir, "health-export-0578-${System.nanoTime()}.json")
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val token = keys.issuer().issue(deviceId)
            ActivationRuntime.setForTest(
                ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
            )
            HealthExport0578Provider.targetFile = outFile
            Robolectric.setupContentProvider(HealthExport0578Provider::class.java, HealthExport0578Provider.AUTHORITY)
            val targetUri = Uri.parse("content://${HealthExport0578Provider.AUTHORITY}/diagnostico.json")
            val blockingStore = object : ActivationStore {
                override fun read(): String? {
                    val fromHealthCapture = Thread.currentThread().stackTrace.any {
                        it.className.startsWith("com.barberflow.app.HealthPanelKt")
                    }
                    if (!fromHealthCapture) {
                        throw IOException("ignora polling fora da exportacao")
                    }
                    if (blockExportCapture.compareAndSet(true, false)) {
                        captureStarted.countDown()
                        allowCapture.segura()
                    }
                    return token
                }
                override fun write(value: String) = Unit
                override fun clear() = Unit
            }
            val blockingController = ActivationController(blockingStore, keys.verifier, { deviceId }, MemoryClockStore())
            val registryOwner = uriReturningRegistryOwner(targetUri) {
                ActivationRuntime.setForTest(blockingController)
            }

            val activity = launch {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    OperationalApp(
                        db = db,
                        initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO)),
                    )
                }
            }
            activity.shows("Ferramentas de suporte")
            click(activity, "Ferramentas de suporte")
            activity.shows("Saúde do sistema", "Estado atualizado localmente.", "Salvar diagnóstico sem dados pessoais")

            click(activity, "Salvar diagnóstico sem dados pessoais")
            assertTrue("export precisa entrar em capture() antes da rotação", captureStarted.await(10, TimeUnit.SECONDS))

            // Restaura controller não bloqueante para que a tela recriada conclua seu carregamento local (`loading = false`)
            // enquanto a exportação anterior ainda está em voo (`hostBusy = true`).
            ActivationRuntime.setForTest(
                ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
            )

            val rotated = recreate()
            rotated.shows("Saúde do sistema", "Estado atualizado localmente.", "Salvar diagnóstico sem dados pessoais")
            assertEquals("arquivo ainda não deve ter sido gravado enquanto capture() está preso", 0L, outFile.length())
            val exportButtonDuringBusy = requireNotNull(findButton(rotated, "Salvar diagnóstico sem dados pessoais"))
            assertTrue(
                "botão Salvar diagnóstico deve respeitar !hostBusy na tela recriada",
                SemanticsProperties.Disabled in exportButtonDuringBusy.config,
            )

            allowCapture.countDown()

            rotated.shows("Diagnóstico salvo no destino escolhido. Nenhum arquivo foi enviado ao suporte.")
            assertTrue("exportação deve concluir a escrita sem cancelar capture() na rotação", outFile.length() > 0L)
            assertTrue("conteúdo salvo deve ser JSON válido", outFile.readText().trim().startsWith("{"))
        } finally {
            allowCapture.countDown()
            outFile.delete()
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `health panel export delivers error feedback to host after rotation when destination fails`() {
        val openStarted = CountDownLatch(1)
        val allowOpen = CountDownLatch(1)
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val token = keys.issuer().issue(deviceId)
            ActivationRuntime.setForTest(
                ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
            )
            HealthExport0578Provider.openStarted = openStarted
            HealthExport0578Provider.allowOpen = allowOpen
            HealthExport0578Provider.returnNull = true
            Robolectric.setupContentProvider(HealthExport0578Provider::class.java, HealthExport0578Provider.AUTHORITY)
            val targetUri = Uri.parse("content://${HealthExport0578Provider.AUTHORITY}/diagnostico-falha.json")
            val registryOwner = uriReturningRegistryOwner(targetUri)

            val activity = launch {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    OperationalApp(
                        db = db,
                        initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO)),
                    )
                }
            }
            activity.shows("Ferramentas de suporte")
            click(activity, "Ferramentas de suporte")
            activity.shows("Saúde do sistema", "Estado atualizado localmente.", "Salvar diagnóstico sem dados pessoais")

            click(activity, "Salvar diagnóstico sem dados pessoais")
            assertTrue("export precisa alcançar openOutputStream em IO", openStarted.await(10, TimeUnit.SECONDS))

            val rotated = recreate()
            rotated.shows("Saúde do sistema", "Estado atualizado localmente.", "Salvar diagnóstico sem dados pessoais")
            val exportButton = requireNotNull(findButton(rotated, "Salvar diagnóstico sem dados pessoais"))
            assertTrue("botão Salvar diagnóstico deve ficar desabilitado com hostBusy", SemanticsProperties.Disabled in exportButton.config)

            allowOpen.countDown()

            rotated.shows("Arquivo não concluído. Escolha outro destino e tente novamente.")
        } finally {
            allowOpen.countDown()
            keysDir?.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun `health panel without hostExecute exports and reports success and error locally`() {
        val outFile = File(context.cacheDir, "health-isolated-0578-${System.nanoTime()}.json")
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0578-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val token = keys.issuer().issue(deviceId)
            ActivationRuntime.setForTest(
                ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
            )
            HealthExport0578Provider.targetFile = outFile
            Robolectric.setupContentProvider(HealthExport0578Provider::class.java, HealthExport0578Provider.AUTHORITY)
            val targetUri = Uri.parse("content://${HealthExport0578Provider.AUTHORITY}/diagnostico-isolado.json")
            val registryOwner = uriReturningRegistryOwner(targetUri)

            val activity = launch {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        HealthPanel(db = db)
                    }
                }
            }
            activity.shows("Saúde do sistema", "Estado atualizado localmente.", "Salvar diagnóstico sem dados pessoais")

            click(activity, "Salvar diagnóstico sem dados pessoais")
            activity.shows("Diagnóstico salvo no destino escolhido. Nenhum arquivo foi enviado ao suporte.")
            assertTrue("exportação isolada precisa gravar o JSON", outFile.length() > 0L)
            assertTrue("arquivo gravado deve ser JSON", outFile.readText().trim().startsWith("{"))
            awaitCondition("botão Salvar diagnóstico deve reabilitar após concluir") {
                findButton(activity, "Salvar diagnóstico sem dados pessoais")?.let { SemanticsProperties.Disabled !in it.config } == true
            }

            HealthExport0578Provider.returnNull = true
            click(activity, "Salvar diagnóstico sem dados pessoais")
            activity.shows("Arquivo não concluído. Escolha outro destino e tente novamente.")
        } finally {
            outFile.delete()
            keysDir?.deleteRecursively()
        }
    }
}
