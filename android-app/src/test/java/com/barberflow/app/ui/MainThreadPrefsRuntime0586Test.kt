package com.barberflow.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.OperationalApp
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.instalacao.BateriaScreen
import com.barberflow.app.instalacao.KEY_PASSO2_FEITO
import com.barberflow.app.instalacao.PREFS_BATERIA
import com.barberflow.app.ui.theme.BarberTheme
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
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

class MainThreadPrefs0586Activity : ComponentActivity() {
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

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class MainThreadPrefsRuntime0586Test {
    private lateinit var db: AppDatabase
    private var controller: ActivityController<MainThreadPrefs0586Activity>? = null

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
        MainThreadPrefs0586Activity.body = null
        db.close()
        confereTrava()
    }

    private fun trackingWrapper(
        base: Context,
        watchedNames: Set<String>,
        mainThreadOpens: MutableList<String>,
    ): ContextWrapper = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            if (name != null && name in watchedNames && Looper.myLooper() == Looper.getMainLooper()) {
                mainThreadOpens += name
            }
            return super.getSharedPreferences(name, mode)
        }
    }

    @Test(timeout = 60_000L)
    fun `BateriaScreen never opens battery prefs on main thread and renders step 2 without flashing step 1`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(PREFS_BATERIA, Context.MODE_PRIVATE).edit().clear().commit()
        val powerManager = context.getSystemService(PowerManager::class.java)
        shadowOf(powerManager).setIgnoringBatteryOptimizations(context.packageName, true)
        val mainThreadOpens = CopyOnWriteArrayList<String>()

        MainThreadPrefs0586Activity.body = { base ->
            val wrapped = trackingWrapper(base, setOf(PREFS_BATERIA), mainThreadOpens)
            CompositionLocalProvider(LocalContext provides wrapped) {
                BateriaScreen(onBack = {})
            }
        }
        val started = Robolectric.buildActivity(MainThreadPrefs0586Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitShows(activity, "Passo 2 de 3", "Abrir ajuste")
        assertEquals("BateriaScreen nao pode abrir prefs na main thread", emptyList<String>(), mainThreadOpens.toList())
        assertTrue(
            "nao pode mostrar Passo 1 quando bateria ja estava livre",
            texts(activity).none { it.contains("Passo 1 de 3") },
        )
        assertFalse(
            context.getSharedPreferences(PREFS_BATERIA, Context.MODE_PRIVATE).getBoolean(KEY_PASSO2_FEITO, false),
        )
    }

    @Test(timeout = 60_000L)
    fun `OperationalApp never opens onboarding prefs on main thread and never flashes onboarding when completed`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
            .edit().putBoolean("completed", true).commit()
        val mainThreadOpens = CopyOnWriteArrayList<String>()
        val sawOnboardingDuringStartup = java.util.concurrent.atomic.AtomicBoolean(false)

        MainThreadPrefs0586Activity.body = { base ->
            val wrapped = trackingWrapper(base, setOf("onboarding", "messaging_safety"), mainThreadOpens)
            CompositionLocalProvider(LocalContext provides wrapped) {
                OperationalApp(db = db, initialState = null)
            }
        }
        val started = Robolectric.buildActivity(MainThreadPrefs0586Activity::class.java).setup()
        controller = started
        val activity = started.get()

        var tries = 0
        while (texts(activity).none { it.contains("PREVISTO NO DIA") } && tries++ < 200) {
            if (texts(activity).any { it.contains("Vamos preparar sua barbearia") }) {
                sawOnboardingDuringStartup.set(true)
            }
            Thread.sleep(25)
            settle(activity)
        }
        assertTrue("esperava tela Hoje apos carregar onboarding", texts(activity).any { it.contains("PREVISTO NO DIA") })
        assertFalse("onboarding nao pode piscar para quem ja concluiu", sawOnboardingDuringStartup.get())
        assertEquals(
            "OperationalApp nao pode abrir onboarding nem messaging_safety na main thread",
            emptyList<String>(),
            mainThreadOpens.toList(),
        )
    }

    @Test(timeout = 60_000L)
    fun `OperationalApp opens onboarding off main thread when completed is false`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
            .edit().putBoolean("completed", false).commit()
        val mainThreadOpens = CopyOnWriteArrayList<String>()

        MainThreadPrefs0586Activity.body = { base ->
            val wrapped = trackingWrapper(base, setOf("onboarding", "messaging_safety"), mainThreadOpens)
            CompositionLocalProvider(LocalContext provides wrapped) {
                OperationalApp(db = db, initialState = null)
            }
        }
        val started = Robolectric.buildActivity(MainThreadPrefs0586Activity::class.java).setup()
        controller = started
        val activity = started.get()

        awaitShows(activity, "Vamos preparar sua barbearia", "Ir para a agenda")
        assertEquals(
            "OperationalApp nao pode abrir onboarding na main thread",
            emptyList<String>(),
            mainThreadOpens.toList(),
        )
    }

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
