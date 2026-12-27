package com.barberflow.app.agenda

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.messaging.BrokenDisk
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.confereTrava
import com.barberflow.app.ui.preparaTrava
import com.barberflow.app.ui.segura
import com.barberflow.app.ui.theme.BarberTheme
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
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private class ToggleableCommitPrefs(
    private val delegate: SharedPreferences,
    @Volatile var failCommit: Boolean = true,
    private val onCommit: ((isMainThread: Boolean) -> Unit)? = null,
) : SharedPreferences by delegate {
    val commitAttempts = AtomicInteger(0)
    val rollbackApplied = AtomicInteger(0)

    override fun edit(): SharedPreferences.Editor {
        val realEditor = delegate.edit()
        return object : SharedPreferences.Editor by realEditor {
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (!failCommit) realEditor.putBoolean(key, value)
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (!failCommit) realEditor.remove(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                if (!failCommit) realEditor.clear()
                return this
            }

            override fun commit(): Boolean {
                onCommit?.invoke(Looper.myLooper() == Looper.getMainLooper())
                val result = if (failCommit) false else realEditor.commit()
                commitAttempts.incrementAndGet()
                return result
            }

            override fun apply() {
                realEditor.apply()
                rollbackApplied.incrementAndGet()
            }
        }
    }
}

private fun wrapContextWithPrefs(base: Context, prefs: SharedPreferences): Context =
    object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            if (name == "barber_flow_agenda") prefs else super.getSharedPreferences(name, mode)
    }

class EncaixePrefsTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val provided = requireNotNull(testContext)
        setContent {
            BarberTheme {
                CompositionLocalProvider(LocalContext provides provided) {
                    val (permitir, setPermitir) = rememberPermitirEncaixeControl()
                    Button(onClick = { setPermitir(!permitir) }) {
                        Text(if (permitir) "ENCAIXE_LIGADO" else "ENCAIXE_DESLIGADO")
                    }
                }
            }
        }
    }

    companion object {
        var testContext: Context? = null
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class EncaixePrefsTest {
    private val appContext: Context get() = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<EncaixePrefsTestActivity>? = null

    @Before
    fun setUp() {
        preparaTrava(appContext)
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        controller = null
        EncaixePrefsTestActivity.testContext = null
        limparPermitirEncaixe(appContext)
        confereTrava()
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
        val root = findRoot(activity.window.decorView) ?: return
        if (activity.window.decorView.isAttachedToWindow) {
            root.measureAndLayoutForTest()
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
    private fun rootNode(activity: ComponentActivity): SemanticsNode =
        requireNotNull(findRoot(activity.window.decorView)?.semanticsOwner?.rootSemanticsNode)

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: ComponentActivity): List<String> =
        rootNode(activity).walk().toList()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 200) {
            Thread.sleep(10)
            settle()
        }
        assertTrue(description, condition())
    }

    private fun click(activity: ComponentActivity, label: String) {
        val node = rootNode(activity).walk().firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.OnClick) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("botão '$label' não encontrado; tem: ${texts(activity)}")
        node.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    @Test(timeout = 30_000)
    fun `salvarPermitirEncaixe reports false when commit fails and aplicarToggleEncaixe keeps saved value`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val controlledPrefs = ToggleableCommitPrefs(realPrefs, failCommit = true)
        val wrapped = wrapContextWithPrefs(appContext, controlledPrefs)

        assertTrue(permitirEncaixe(wrapped))
        assertFalse("commit() falhando deve retornar false", salvarPermitirEncaixe(wrapped, false))
        assertTrue(
            "Quando commit() retorna false, aplicarToggleEncaixe deve manter o valor realmente salvo",
            aplicarToggleEncaixe(wrapped, valorAtual = true, novoValor = false),
        )
        assertTrue(permitirEncaixe(wrapped))

        controlledPrefs.failCommit = false
        assertFalse(aplicarToggleEncaixe(wrapped, valorAtual = true, novoValor = false))
        assertFalse(permitirEncaixe(wrapped))

        assertTrue(limparPermitirEncaixe(wrapped))
        assertTrue("Após limpar, preferência volta ao padrão true", permitirEncaixe(wrapped))
    }

    @Test(timeout = 30_000)
    fun `rememberPermitirEncaixeControl reflects only what was actually saved when commit fails`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val controlledPrefs = ToggleableCommitPrefs(realPrefs, failCommit = true)
        EncaixePrefsTestActivity.testContext = wrapContextWithPrefs(appContext, controlledPrefs)

        val started = Robolectric.buildActivity(EncaixePrefsTestActivity::class.java).setup()
        controller = started
        settle()
        val activity = started.get()

        assertTrue("Estado inicial deve ser ligado; tem ${texts(activity)}", "ENCAIXE_LIGADO" in texts(activity))

        // Com commit() retornando false, a tela NÃO pode alternar para desligado.
        val cyclesBeforeFirst = encaixeWriteCyclesForTest.get()
        click(activity, "ENCAIXE_LIGADO")
        awaitCondition("commit() falhando deveria ter concluído e liberado inFlight") {
            encaixeWriteCyclesForTest.get() >= cyclesBeforeFirst + 1 &&
                controlledPrefs.commitAttempts.get() == 1 &&
                controlledPrefs.rollbackApplied.get() == 1
        }
        assertTrue("Tela deve continuar mostrando o valor realmente salvo; tem ${texts(activity)}", "ENCAIXE_LIGADO" in texts(activity))
        assertFalse("ENCAIXE_DESLIGADO" in texts(activity))

        // Quando commit() passa a ter sucesso, a tela atualiza para desligado.
        controlledPrefs.failCommit = false
        val cyclesBeforeSecond = encaixeWriteCyclesForTest.get()
        click(activity, "ENCAIXE_LIGADO")
        awaitCondition("Após commit() bem-sucedido, tela deve mostrar desligado; tem ${texts(activity)}") {
            encaixeWriteCyclesForTest.get() >= cyclesBeforeSecond + 1 &&
                controlledPrefs.commitAttempts.get() == 2 &&
                "ENCAIXE_DESLIGADO" in texts(activity)
        }
        assertFalse(permitirEncaixe(appContext))
    }

    @Test(timeout = 30_000)
    fun `rememberPermitirEncaixeControl runs commit off main thread and updates state`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val commitOnMainThread = AtomicReference<Boolean?>(null)
        val controlledPrefs = ToggleableCommitPrefs(
            delegate = realPrefs,
            failCommit = false,
            onCommit = { isMain -> commitOnMainThread.set(isMain) },
        )
        EncaixePrefsTestActivity.testContext = wrapContextWithPrefs(appContext, controlledPrefs)

        val started = Robolectric.buildActivity(EncaixePrefsTestActivity::class.java).setup()
        controller = started
        settle()
        val activity = started.get()

        assertTrue("ENCAIXE_LIGADO" in texts(activity))

        val cyclesBeforeFirst = encaixeWriteCyclesForTest.get()
        click(activity, "ENCAIXE_LIGADO")
        awaitCondition("toggle deveria atualizar a tela para desligado após escrita em IO; tem ${texts(activity)}") {
            encaixeWriteCyclesForTest.get() >= cyclesBeforeFirst + 1 &&
                controlledPrefs.commitAttempts.get() == 1 &&
                "ENCAIXE_DESLIGADO" in texts(activity)
        }
        assertEquals("commit() precisa rodar fora da thread principal", false, commitOnMainThread.get())
        assertFalse(permitirEncaixe(appContext))

        commitOnMainThread.set(null)
        val cyclesBeforeSecond = encaixeWriteCyclesForTest.get()
        click(activity, "ENCAIXE_DESLIGADO")
        awaitCondition("toggle deveria atualizar a tela para ligado após nova escrita em IO; tem ${texts(activity)}") {
            encaixeWriteCyclesForTest.get() >= cyclesBeforeSecond + 1 &&
                controlledPrefs.commitAttempts.get() == 2 &&
                "ENCAIXE_LIGADO" in texts(activity)
        }
        assertEquals("segundo commit() também precisa rodar fora da thread principal", false, commitOnMainThread.get())
        assertTrue(permitirEncaixe(appContext))
    }

    @Test(timeout = 30_000)
    fun `rememberPermitirEncaixeControl ignores duplicate taps in flight and unlocks after commit failure`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val commitEntered = CountDownLatch(1)
        val allowCommitFinish = CountDownLatch(1)
        val blockFirstCommit = AtomicBoolean(true)
        val offMainCommits = AtomicInteger(0)
        val controlledPrefs = ToggleableCommitPrefs(
            delegate = realPrefs,
            failCommit = true,
            onCommit = { isMain ->
                if (!isMain) offMainCommits.incrementAndGet()
                if (blockFirstCommit.compareAndSet(true, false)) {
                    commitEntered.countDown()
                    allowCommitFinish.segura()
                }
            },
        )
        EncaixePrefsTestActivity.testContext = wrapContextWithPrefs(appContext, controlledPrefs)

        try {
            val started = Robolectric.buildActivity(EncaixePrefsTestActivity::class.java).setup()
            controller = started
            settle()
            val activity = started.get()

            assertTrue("ENCAIXE_LIGADO" in texts(activity))

            // 1º toque entra em commit() na thread de IO e segura a trava inFlight.
            val cyclesBeforeFirst = encaixeWriteCyclesForTest.get()
            click(activity, "ENCAIXE_LIGADO")
            assertTrue("escrita deveria iniciar em segundo plano", commitEntered.await(5, TimeUnit.SECONDS))

            // Toque duplicado enquanto a escrita ainda está em voo deve ser descartado.
            click(activity, "ENCAIXE_LIGADO")

            // Libera o commit() falhando: o estado não alterna e inFlight precisa ser solta.
            allowCommitFinish.countDown()
            awaitCondition("commit() falhando deveria concluir com rollback e liberar inFlight") {
                encaixeWriteCyclesForTest.get() >= cyclesBeforeFirst + 1 &&
                    controlledPrefs.commitAttempts.get() == 1 &&
                    controlledPrefs.rollbackApplied.get() == 1
            }
            assertEquals("toque duplicado em voo não pode disparar segundo commit()", 1, controlledPrefs.commitAttempts.get())
            assertTrue("ENCAIXE_LIGADO" in texts(activity))
            assertFalse("ENCAIXE_DESLIGADO" in texts(activity))

            // Com commit() funcionando novamente, uma nova tentativa precisa ser aceita e gravar em IO.
            controlledPrefs.failCommit = false
            val cyclesBeforeRetry = encaixeWriteCyclesForTest.get()
            click(activity, "ENCAIXE_LIGADO")
            awaitCondition("nova tentativa após falha deve atualizar tela para desligado; tem ${texts(activity)}") {
                encaixeWriteCyclesForTest.get() >= cyclesBeforeRetry + 1 &&
                    controlledPrefs.commitAttempts.get() == 2 &&
                    "ENCAIXE_DESLIGADO" in texts(activity)
            }
            assertEquals(2, offMainCommits.get())
            assertFalse(permitirEncaixe(appContext))
        } finally {
            allowCommitFinish.countDown()
        }
    }

    @Test(timeout = 30_000)
    fun `rememberPermitirEncaixeControl finishes disk write across dispose and rotation without crashing`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val commitEntered = CountDownLatch(1)
        val allowCommitFinish = CountDownLatch(1)
        val blockFirstCommit = AtomicBoolean(true)
        val controlledPrefs = ToggleableCommitPrefs(
            delegate = realPrefs,
            failCommit = false,
            onCommit = { _ ->
                if (blockFirstCommit.compareAndSet(true, false)) {
                    commitEntered.countDown()
                    allowCommitFinish.segura()
                }
            },
        )
        EncaixePrefsTestActivity.testContext = wrapContextWithPrefs(appContext, controlledPrefs)

        try {
            val first = Robolectric.buildActivity(EncaixePrefsTestActivity::class.java).setup()
            controller = first
            settle()
            assertTrue("ENCAIXE_LIGADO" in texts(first.get()))

            // Dispara a gravação e destrói a atividade enquanto o commit() ainda está em voo.
            val cyclesBeforeFirst = encaixeWriteCyclesForTest.get()
            click(first.get(), "ENCAIXE_LIGADO")
            assertTrue("escrita deveria estar em voo antes da rotação", commitEntered.await(5, TimeUnit.SECONDS))

            controller = null
            first.pause().stop().destroy()
            settle()

            // Simula a atividade recriada após rotação antes de o disco responder.
            val rotated = Robolectric.buildActivity(EncaixePrefsTestActivity::class.java).setup()
            controller = rotated
            settle()
            val rotatedActivity = rotated.get()
            assertTrue("ENCAIXE_LIGADO" in texts(rotatedActivity))

            // Libera o commit() em voo: gravação conclui no disco sem crash e atualiza a tela recriada.
            allowCommitFinish.countDown()
            awaitCondition("gravação em voo deve concluir no disco e atualizar tela recriada; tem ${texts(rotatedActivity)}") {
                encaixeWriteCyclesForTest.get() >= cyclesBeforeFirst + 1 &&
                    controlledPrefs.commitAttempts.get() == 1 &&
                    !permitirEncaixe(appContext) &&
                    "ENCAIXE_DESLIGADO" in texts(rotatedActivity)
            }
            assertFalse(permitirEncaixe(appContext))
        } finally {
            allowCommitFinish.countDown()
        }
    }

    @Test(timeout = 30_000)
    fun `salvarPermitirEncaixe and limparPermitirEncaixe roll back in-memory state when real disk commit fails`() {
        val realPrefs = appContext.getSharedPreferences("barber_flow_agenda", Context.MODE_PRIVATE)
        realPrefs.edit().clear().commit()
        val broken = BrokenDisk(realPrefs)
        try {
            // 1) Chave ausente (padrão true): salvar false falha e memória volta ao estado ausente (true).
            broken.breakIt()
            assertFalse(salvarPermitirEncaixe(appContext, false))
            assertTrue("sem chave gravada, memória precisa voltar para true", permitirEncaixe(appContext))
            assertFalse(realPrefs.contains("permitir_encaixe"))

            // 2) Chave gravada como true: salvar false falha e memória volta para true.
            broken.heal()
            assertTrue(salvarPermitirEncaixe(appContext, true))
            broken.breakIt()
            assertFalse(salvarPermitirEncaixe(appContext, false))
            assertTrue("memória precisa voltar para true salvo no disco", permitirEncaixe(appContext))

            // 3) Chave gravada como false: salvar true e limpar falham e memória volta para false.
            broken.heal()
            assertTrue(salvarPermitirEncaixe(appContext, false))
            broken.breakIt()
            assertFalse(salvarPermitirEncaixe(appContext, true))
            assertFalse("memória precisa voltar para false salvo no disco", permitirEncaixe(appContext))
            assertFalse(limparPermitirEncaixe(appContext))
            assertFalse("limpar falhando precisa manter false na memória", permitirEncaixe(appContext))
        } finally {
            broken.heal()
        }
    }
}
