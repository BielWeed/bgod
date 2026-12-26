package com.barberflow.app.ui

import android.content.ActivityNotFoundException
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.BackupValidationError
import com.barberflow.app.EXPORT_ERROR_MESSAGE
import com.barberflow.app.OperationalApp
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.theme.BarberTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class OperationalAppDefectsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(contentProvider)
        setContent { BarberTheme { content(this) } }
    }

    companion object {
        var contentProvider: (@Composable (ComponentActivity) -> Unit)? = null
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class OperationalAppDefectsTest {
    private lateinit var db: AppDatabase
    private var controller: ActivityController<OperationalAppDefectsActivity>? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
        context.getSharedPreferences("onboarding", Context.MODE_PRIVATE).edit().putBoolean("completed", true).commit()
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        controller = null
        OperationalAppDefectsActivity.contentProvider = null
        db.close()
    }

    private fun launch(content: @Composable (ComponentActivity) -> Unit): OperationalAppDefectsActivity {
        OperationalAppDefectsActivity.contentProvider = content
        val started = Robolectric.buildActivity(OperationalAppDefectsActivity::class.java).setup()
        controller = started
        settle()
        return started.get()
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val activity = controller?.get() ?: return@repeat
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
    private fun roots(activity: OperationalAppDefectsActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .also { check(it.isNotEmpty()) { "Compose não montou" } }
    }

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: OperationalAppDefectsActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun OperationalAppDefectsActivity.shows(vararg expected: String) {
        var on = texts(this)
        var tries = 0
        while (expected.any { text -> on.none { it.contains(text) } } && tries++ < 40) {
            Thread.sleep(25)
            settle()
            on = texts(this)
        }
        for (text in expected) {
            assertTrue("esperava '$text' na tela; tem: $on", on.any { it.contains(text) })
        }
    }

    private fun OperationalAppDefectsActivity.click(label: String) {
        for (step in 0 until 10) {
            val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
                candidate.config.contains(SemanticsActions.OnClick) &&
                    candidate.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
            }
            if (node != null) {
                check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "o botão '$label' recusou o toque" }
                settle()
                return
            }
            val scrollable = roots(this).first().walk().firstOrNull {
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange) && it.config.contains(SemanticsActions.ScrollBy)
            } ?: break
            scrollable.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 300f)
            settle()
        }
        error("nenhum botão '$label' na tela; tem: ${texts(this)}")
    }

    private fun failingRegistryOwner(failure: () -> RuntimeException): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    throw failure()
                }
            }
        }

    @Test
    fun `export and restore handle ActivityNotFoundException showing existing error feedback`() {
        val activity = launch {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides failingRegistryOwner { ActivityNotFoundException("sem gerenciador") },
            ) {
                OperationalApp(
                    db = db,
                    initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.COPIA)),
                )
            }
        }
        activity.shows("Fazer cópia agora", "Restaurar cópia")

        activity.click("Fazer cópia agora")
        activity.shows(EXPORT_ERROR_MESSAGE)

        activity.click("Restaurar cópia")
        activity.shows(BackupValidationError.READ_FAILED.userMessage)
    }

    @Test
    fun `export and restore handle SecurityException showing existing error feedback`() {
        val activity = launch {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides failingRegistryOwner { SecurityException("negado") },
            ) {
                OperationalApp(
                    db = db,
                    initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.COPIA)),
                )
            }
        }
        activity.shows("Fazer cópia agora", "Restaurar cópia")

        activity.click("Fazer cópia agora")
        activity.shows(EXPORT_ERROR_MESSAGE)

        activity.click("Restaurar cópia")
        activity.shows(BackupValidationError.READ_FAILED.userMessage)
    }

    private class MainThreadCommitTrackingPreferences(
        private val delegate: SharedPreferences,
        private val onMainThreadCommit: () -> Unit,
    ) : SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor = TrackingEditor(delegate.edit(), onMainThreadCommit)

        private class TrackingEditor(
            private val delegate: SharedPreferences.Editor,
            private val onMainThreadCommit: () -> Unit,
        ) : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { delegate.putString(key, value) }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { delegate.putStringSet(key, values) }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { delegate.putInt(key, value) }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { delegate.putLong(key, value) }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { delegate.putFloat(key, value) }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { delegate.putBoolean(key, value) }
            override fun remove(key: String?): SharedPreferences.Editor = apply { delegate.remove(key) }
            override fun clear(): SharedPreferences.Editor = apply { delegate.clear() }
            override fun commit(): Boolean {
                if (Looper.myLooper() == Looper.getMainLooper()) onMainThreadCommit()
                return delegate.commit()
            }
            override fun apply() {
                delegate.apply()
            }
        }
    }

    @Test
    fun `finishing onboarding never calls SharedPreferences commit on the main thread`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", false).commit()
        var commitOnMainThread = false

        val activity = launch { baseActivity ->
            val wrappedContext = object : ContextWrapper(baseActivity) {
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                    if (name == "onboarding") {
                        MainThreadCommitTrackingPreferences(super.getSharedPreferences(name, mode)) {
                            commitOnMainThread = true
                        }
                    } else {
                        super.getSharedPreferences(name, mode)
                    }
            }
            CompositionLocalProvider(LocalContext provides wrappedContext) {
                OperationalApp(db = db, initialState = null)
            }
        }
        activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
        activity.click("Ir para a agenda")
        activity.shows("Hoje")

        var tries = 0
        while (!realPrefs.getBoolean("completed", false) && tries++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertTrue("onboarding deve ficar marcado como concluído", realPrefs.getBoolean("completed", false))
        assertFalse("finishOnboarding não pode chamar SharedPreferences.Editor.commit() na main thread", commitOnMainThread)
    }

    private class BlockingCommitPreferences(
        private val delegate: SharedPreferences,
        private val blockOnce: AtomicBoolean,
        private val commitStarted: CountDownLatch,
        private val allowCommit: CountDownLatch,
        private val commitDone: CountDownLatch,
        private val commitResult: Boolean = true,
    ) : SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor = BlockingEditor(delegate.edit())

        private inner class BlockingEditor(
            private val delegate: SharedPreferences.Editor,
        ) : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { delegate.putString(key, value) }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { delegate.putStringSet(key, values) }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { delegate.putInt(key, value) }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { delegate.putLong(key, value) }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { delegate.putFloat(key, value) }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { delegate.putBoolean(key, value) }
            override fun remove(key: String?): SharedPreferences.Editor = apply { delegate.remove(key) }
            override fun clear(): SharedPreferences.Editor = apply { delegate.clear() }
            override fun commit(): Boolean {
                val shouldBlock = blockOnce.compareAndSet(true, false)
                if (shouldBlock) {
                    commitStarted.countDown()
                    allowCommit.await(10, TimeUnit.SECONDS)
                    if (!commitResult) {
                        commitDone.countDown()
                        return false
                    }
                }
                return delegate.commit().also {
                    if (shouldBlock) commitDone.countDown()
                }
            }
            override fun apply() {
                delegate.apply()
            }
        }
    }

    private fun OperationalAppDefectsActivity.awaitNotShowing(unexpected: String) {
        var on = texts(this)
        var tries = 0
        while (on.any { it.contains(unexpected) } && tries++ < 200) {
            Thread.sleep(25)
            settle()
            on = texts(this)
        }
        assertFalse("não esperava '$unexpected' na tela; tem: $on", on.any { it.contains(unexpected) })
    }

    private fun OperationalAppDefectsActivity.isTabSelected(label: String): Boolean =
        roots(this).flatMap { it.walk().toList() }
            .filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
            .any { node ->
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
            }

    @Test
    fun `rotating while finishOnboarding commit finishes before recreation leaves onboarding for Hoje`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", false).commit()
        val blockOnce = AtomicBoolean(true)
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitDone = CountDownLatch(1)

        try {
            val activity = launch { baseActivity ->
                val wrappedContext = object : ContextWrapper(baseActivity) {
                    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                        if (name == "onboarding") {
                            BlockingCommitPreferences(
                                super.getSharedPreferences(name, mode),
                                blockOnce,
                                commitStarted,
                                allowCommit,
                                commitDone,
                            )
                        } else {
                            super.getSharedPreferences(name, mode)
                        }
                }
                CompositionLocalProvider(LocalContext provides wrappedContext) {
                    OperationalApp(db = db, initialState = null)
                }
            }
            activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
            activity.click("Ir para a agenda")
            assertTrue("esperava commit de finishOnboarding iniciar em IO", commitStarted.await(5, TimeUnit.SECONDS))

            val savedState = Bundle()
            requireNotNull(controller).pause().stop().saveInstanceState(savedState).destroy()
            controller = null

            allowCommit.countDown()
            assertTrue("esperava commit de finishOnboarding concluir", commitDone.await(5, TimeUnit.SECONDS))
            assertTrue(realPrefs.getBoolean("completed", false))

            val recreated = Robolectric.buildActivity(OperationalAppDefectsActivity::class.java).setup(savedState)
            controller = recreated
            settle()
            recreated.get().awaitNotShowing("Vamos preparar sua barbearia")
            assertTrue("Hoje precisa estar selecionado após recriação", recreated.get().isTabSelected("Hoje"))
        } finally {
            allowCommit.countDown()
        }
    }

    @Test
    fun `rotating while finishOnboarding commit finishes after recreation leaves onboarding for Hoje`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", false).commit()
        val blockOnce = AtomicBoolean(true)
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitDone = CountDownLatch(1)

        try {
            val activity = launch { baseActivity ->
                val wrappedContext = object : ContextWrapper(baseActivity) {
                    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                        if (name == "onboarding") {
                            BlockingCommitPreferences(
                                super.getSharedPreferences(name, mode),
                                blockOnce,
                                commitStarted,
                                allowCommit,
                                commitDone,
                            )
                        } else {
                            super.getSharedPreferences(name, mode)
                        }
                }
                CompositionLocalProvider(LocalContext provides wrappedContext) {
                    OperationalApp(db = db, initialState = null)
                }
            }
            activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
            activity.click("Ir para a agenda")
            assertTrue("esperava commit de finishOnboarding iniciar em IO", commitStarted.await(5, TimeUnit.SECONDS))

            val recreated = requireNotNull(controller).also { it.recreate() }
            settle()
            recreated.get().shows("Vamos preparar sua barbearia", "Ir para a agenda")

            allowCommit.countDown()
            assertTrue("esperava commit de finishOnboarding concluir", commitDone.await(5, TimeUnit.SECONDS))
            assertTrue(realPrefs.getBoolean("completed", false))

            recreated.get().awaitNotShowing("Vamos preparar sua barbearia")
            assertTrue("Hoje precisa estar selecionado após commit tardio", recreated.get().isTabSelected("Hoje"))
        } finally {
            allowCommit.countDown()
        }
    }

    @Test
    fun `rotating while finishOnboarding commit returns false clears pending flag and does not hijack later completion`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", false).commit()
        val blockOnce = AtomicBoolean(true)
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitDone = CountDownLatch(1)

        try {
            val activity = launch { baseActivity ->
                val wrappedContext = object : ContextWrapper(baseActivity) {
                    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                        if (name == "onboarding") {
                            BlockingCommitPreferences(
                                super.getSharedPreferences(name, mode),
                                blockOnce,
                                commitStarted,
                                allowCommit,
                                commitDone,
                                commitResult = false,
                            )
                        } else {
                            super.getSharedPreferences(name, mode)
                        }
                }
                CompositionLocalProvider(LocalContext provides wrappedContext) {
                    OperationalApp(db = db, initialState = null)
                }
            }
            activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
            activity.click("Ir para a agenda")
            assertTrue("esperava commit de finishOnboarding iniciar em IO", commitStarted.await(5, TimeUnit.SECONDS))

            val recreated = requireNotNull(controller).also { it.recreate() }
            settle()
            recreated.get().shows("Vamos preparar sua barbearia", "Ir para a agenda")

            allowCommit.countDown()
            assertTrue("esperava commit falho de finishOnboarding concluir", commitDone.await(5, TimeUnit.SECONDS))
            assertFalse(realPrefs.getBoolean("completed", false))

            recreated.get().shows("Não foi possível salvar a conclusão. Você pode continuar usando as abas.")
            recreated.get().shows("Vamos preparar sua barbearia", "Ir para a agenda")

            // Se o 5o passo concluir depois, o onboarding nao pode ser fechado a forca por uma pendencia velha.
            realPrefs.edit().putBoolean("completed", true).commit()
            Thread.sleep(100)
            settle()
            recreated.get().shows("Vamos preparar sua barbearia", "Ir para a agenda")
        } finally {
            allowCommit.countDown()
        }
    }

    @Test
    fun `reopening onboarding via Ajuda and rotating stays on onboarding even when completed is true`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", true).commit()

        val activity = launch {
            OperationalApp(
                db = db,
                initialState = AppNavigationState().navigate(Destination.Instalacao),
            )
        }
        activity.click("Ajuda")
        activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")

        val savedState = Bundle()
        requireNotNull(controller).pause().stop().saveInstanceState(savedState).destroy()
        controller = null

        val recreated = Robolectric.buildActivity(OperationalAppDefectsActivity::class.java).setup(savedState)
        controller = recreated
        settle()
        Thread.sleep(100)
        settle()

        recreated.get().shows("Vamos preparar sua barbearia", "Ir para a agenda")
    }

    @Test
    fun `finishing onboarding from Instalacao Ajuda when not completed saves and lands on Hoje`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", false).commit()

        val activity = launch {
            OperationalApp(
                db = db,
                initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.AJUDA)),
            )
        }
        activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
        activity.click("Ir para a agenda")

        activity.awaitNotShowing("Vamos preparar sua barbearia")
        assertTrue("Hoje precisa estar selecionado após concluir via Ajuda", activity.isTabSelected("Hoje"))
        assertTrue("onboarding deve ficar marcado como concluído", realPrefs.getBoolean("completed", false))
    }

    @Test
    fun `finishing onboarding from Instalacao Ajuda when commit fails shows error and stays on Ajuda`() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val realPrefs = appContext.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        realPrefs.edit().putBoolean("completed", false).commit()
        val blockOnce = AtomicBoolean(true)
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val commitDone = CountDownLatch(1)

        try {
            val activity = launch { baseActivity ->
                val wrappedContext = object : ContextWrapper(baseActivity) {
                    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                        if (name == "onboarding") {
                            BlockingCommitPreferences(
                                super.getSharedPreferences(name, mode),
                                blockOnce,
                                commitStarted,
                                allowCommit,
                                commitDone,
                                commitResult = false,
                            )
                        } else {
                            super.getSharedPreferences(name, mode)
                        }
                }
                CompositionLocalProvider(LocalContext provides wrappedContext) {
                    OperationalApp(
                        db = db,
                        initialState = AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.AJUDA)),
                    )
                }
            }
            activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
            activity.click("Ir para a agenda")
            assertTrue("esperava commit de finishOnboarding iniciar em IO", commitStarted.await(5, TimeUnit.SECONDS))

            allowCommit.countDown()
            assertTrue("esperava commit falho de finishOnboarding concluir", commitDone.await(5, TimeUnit.SECONDS))
            assertFalse(realPrefs.getBoolean("completed", false))

            activity.shows("Não foi possível salvar a conclusão. Você pode continuar usando as abas.")
            activity.shows("Vamos preparar sua barbearia", "Ir para a agenda")
        } finally {
            allowCommit.countDown()
        }
    }
}
