package com.barberflow.app.ui

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.barbearia.DUPLICATE_PROFESSIONAL_NAME_MESSAGE
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.barbeariaNowEpochMs
import com.barberflow.app.screens.canDismissBarbeariaSheet
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.theme.BarberTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class BarbeariaSheetBusyTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = requireNotNull(contentProvider)
        setContent { BarberTheme { content() } }
    }

    companion object {
        var contentProvider: (@Composable () -> Unit)? = null
    }
}

/**
 * Testes em Robolectric/Compose para as folhas de serviço e novo profissional da Barbearia:
 * enquanto `host.busy` está ativo, voltar, dismiss da folha e "Cancelar" não podem esconder a folha.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class BarbeariaSheetBusyDismissTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val day = LocalDate.of(2031, 2, 12)
    private val fakeNow = LocalDateTime.of(day, LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()

    private lateinit var db: AppDatabase
    private var controller: ActivityController<BarbeariaSheetBusyTestActivity>? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
        barbeariaNowEpochMs = { fakeNow }
    }

    @After
    fun tearDown() {
        barbeariaNowEpochMs = System::currentTimeMillis
        controller?.let { runCatching { it.pause().stop().destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        controller = null
        BarbeariaSheetBusyTestActivity.contentProvider = null
        db.close()
    }

    private fun sampleData(): AppData = AppData(
        services = listOf(ServiceEntity("s1", "Corte", 30, 3_500L, active = true)),
        professionals = listOf(ProfessionalEntity("p1", "Rafael", active = true)),
        clients = emptyList(),
        appointments = emptyList(),
        workingHours = emptyList(),
        timeBlocks = emptyList(),
        messagingBindings = emptyList(),
        botSettings = null,
        zone = zone,
    )

    private fun launch(content: @Composable () -> Unit): BarbeariaSheetBusyTestActivity {
        BarbeariaSheetBusyTestActivity.contentProvider = content
        val started = Robolectric.buildActivity(BarbeariaSheetBusyTestActivity::class.java).setup()
        controller = started
        settle()
        return started.get()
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
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun roots(activity: BarbeariaSheetBusyTestActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .also { check(it.isNotEmpty()) { "Compose não montou" } }
    }

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: BarbeariaSheetBusyTestActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun BarbeariaSheetBusyTestActivity.shows(vararg expected: String) {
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

    private fun BarbeariaSheetBusyTestActivity.doesNotShow(vararg unexpected: String) {
        val on = texts(this)
        for (text in unexpected) {
            assertFalse("não esperava '$text' na tela; tem: $on", on.any { it == text })
        }
    }

    private fun BarbeariaSheetBusyTestActivity.findButton(label: String): SemanticsNode =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum botão '$label' na tela; tem: ${texts(this)}")

    private fun BarbeariaSheetBusyTestActivity.isDisabled(label: String): Boolean =
        findButton(label).config.contains(SemanticsProperties.Disabled)

    private fun BarbeariaSheetBusyTestActivity.tap(label: String) {
        val node = findButton(label)
        val ret = node.config[SemanticsActions.OnClick].action!!.invoke()
        check(ret) { "o botão '$label' recusou o toque" }
    }

    private fun BarbeariaSheetBusyTestActivity.tapOutsideSheet() {
        val scrim = roots(this).last().walk().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty() &&
                !node.config.getOrNull(SemanticsProperties.ContentDescription).isNullOrEmpty()
        } ?: error("nenhum scrim encontrado na janela da folha")
        val ret = scrim.config[SemanticsActions.OnClick].action!!.invoke()
        check(ret) { "o toque fora da folha foi recusado" }
    }

    /** Sem isto o Robolectric roda a descida inteira num idle só, e não existe "enquanto a folha desce". */
    private fun umQuadroPorVez() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private fun advance(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        flushPendingLayout()
    }

    private fun BarbeariaSheetBusyTestActivity.click(label: String) {
        tap(label)
        settle()
    }

    private fun BarbeariaSheetBusyTestActivity.clickLast(label: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.lastOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum botão '$label' na tela; tem: ${texts(this)}")
        val ret = node.config[SemanticsActions.OnClick].action!!.invoke()
        check(ret) { "o botão '$label' recusou o toque" }
        settle()
    }

    /** Altura do botão na janela da folha: quem desliza a folha para fora (o defeito) muda este número, mesmo com o texto ainda montado. */
    private fun BarbeariaSheetBusyTestActivity.topOf(label: String): Float = findButton(label).boundsInWindow.top

    private fun BarbeariaSheetBusyTestActivity.assertStayedAt(top: Float, label: String, action: String) {
        repeat(5) { settle() }
        assertEquals("a folha não pode deslizar para fora no $action enquanto salva", top, topOf(label), 1f)
    }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertTrue(message, condition())
    }

    @Test
    fun `BarbeariaScreen service sheet ignores back, sheet dismiss and Cancelar after becoming busy and closes when idle`() {
        val data = sampleData()
        var busy by mutableStateOf(false)

        val activity = launch {
            BarbeariaScreen(
                db = db,
                data = data,
                host = ScreenHost(
                    busy = busy,
                    execute = {},
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }

        activity.shows("Serviços", "Corte", "Equipe", "Rafael")
        activity.click("Corte")
        activity.shows("Editar serviço", "Salvar serviço", "Cancelar")

        // Simula início do salvamento depois da folha já aberta (valida rememberUpdatedState(host.busy)).
        busy = true
        Snapshot.sendApplyNotifications()
        settle()
        assertTrue("botão Salvar serviço precisa ficar desabilitado enquanto busy = true", activity.isDisabled("Salvar serviço"))
        assertTrue("botão Cancelar precisa ficar desabilitado enquanto busy = true", activity.isDisabled("Cancelar"))

        val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava ModalBottomSheet aberto enquanto busy = true", sheetDialog)
        repeat(5) { settle() }
        val topBeforeDismiss = activity.topOf("Salvar serviço")

        // Voltar não pode fechar enquanto busy = true.
        sheetDialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue("folha de serviço não pode fechar no voltar enquanto busy = true", sheetDialog.isShowing)
        activity.shows("Editar serviço", "Salvar serviço")
        activity.assertStayedAt(topBeforeDismiss, "Salvar serviço", "voltar")

        // Dismiss da folha (arrastar/scrim) também precisa ser barrado pelo confirmValueChange enquanto busy = true.
        roots(activity).last().walk()
            .filter { it.config.contains(SemanticsActions.Dismiss) }
            .forEach { it.config[SemanticsActions.Dismiss].action?.invoke() }
        settle()
        assertTrue("folha de serviço não pode fechar no dismiss enquanto busy = true", sheetDialog.isShowing)
        activity.shows("Editar serviço", "Salvar serviço")
        activity.assertStayedAt(topBeforeDismiss, "Salvar serviço", "arrastar")

        // Mesmo via ação direta de acessibilidade, Cancelar não pode fechar enquanto busy = true.
        activity.findButton("Cancelar").config[SemanticsActions.OnClick].action?.invoke()
        settle()
        assertTrue("Cancelar não pode fechar folha de serviço enquanto busy = true", sheetDialog.isShowing)
        activity.shows("Editar serviço", "Salvar serviço")

        // Ao terminar o salvamento (busy = false), voltar volta a fechar a folha normalmente.
        busy = false
        Snapshot.sendApplyNotifications()
        settle()
        assertFalse("botão Cancelar precisa habilitar quando busy = false", activity.isDisabled("Cancelar"))

        // Salvar e voltar quase juntos: a gravação começa com a folha já deslizando, e ela tem de voltar para o lugar.
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        busy = true
        Snapshot.sendApplyNotifications()
        repeat(12) { settle() }
        activity.assertStayedAt(topBeforeDismiss, "Salvar serviço", "voltar junto com o salvar")
        busy = false
        Snapshot.sendApplyNotifications()
        settle()

        val activeDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava ModalBottomSheet ainda aberto ao liberar busy", activeDialog)
        activeDialog!!.onBackPressedDispatcher.onBackPressed()
        awaitCondition("voltar deve fechar a folha de serviço quando busy = false") {
            texts(activity).none { it == "Editar serviço" }
        }
        activity.doesNotShow("Editar serviço", "Salvar serviço")
    }

    @Test
    fun `BarbeariaScreen new professional sheet ignores back, sheet dismiss and Cancelar after becoming busy and closes when idle`() {
        val data = sampleData()
        var busy by mutableStateOf(false)

        val activity = launch {
            BarbeariaScreen(
                db = db,
                data = data,
                host = ScreenHost(
                    busy = busy,
                    execute = {},
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }

        activity.shows("Serviços", "Equipe", "Rafael")
        activity.clickLast("+ Adicionar")
        activity.shows("Novo profissional", "Adicionar profissional", "Cancelar")

        busy = true
        Snapshot.sendApplyNotifications()
        settle()
        assertTrue("botão Adicionar profissional precisa ficar desabilitado enquanto busy = true", activity.isDisabled("Adicionar profissional"))
        assertTrue("botão Cancelar precisa ficar desabilitado enquanto busy = true", activity.isDisabled("Cancelar"))

        val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava ModalBottomSheet aberto enquanto busy = true", sheetDialog)
        repeat(5) { settle() }
        val topBeforeDismiss = activity.topOf("Adicionar profissional")

        sheetDialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue("folha de novo profissional não pode fechar no voltar enquanto busy = true", sheetDialog.isShowing)
        activity.shows("Novo profissional", "Adicionar profissional")
        activity.assertStayedAt(topBeforeDismiss, "Adicionar profissional", "voltar")

        roots(activity).last().walk()
            .filter { it.config.contains(SemanticsActions.Dismiss) }
            .forEach { it.config[SemanticsActions.Dismiss].action?.invoke() }
        settle()
        assertTrue("folha de novo profissional não pode fechar no dismiss enquanto busy = true", sheetDialog.isShowing)
        activity.shows("Novo profissional", "Adicionar profissional")
        activity.assertStayedAt(topBeforeDismiss, "Adicionar profissional", "arrastar")

        activity.findButton("Cancelar").config[SemanticsActions.OnClick].action?.invoke()
        settle()
        assertTrue("Cancelar não pode fechar folha de novo profissional enquanto busy = true", sheetDialog.isShowing)
        activity.shows("Novo profissional", "Adicionar profissional")

        busy = false
        Snapshot.sendApplyNotifications()
        settle()
        assertFalse("botão Cancelar precisa habilitar quando busy = false", activity.isDisabled("Cancelar"))
        activity.click("Cancelar")
        awaitCondition("Cancelar deve fechar a folha de novo profissional quando busy = false") {
            texts(activity).none { it == "Novo profissional" }
        }
        activity.doesNotShow("Novo profissional", "Adicionar profissional")
    }

    @Test
    fun `BarbeariaScreen service sheet returns to screen when tapping outside and saving while it slides down`() {
        val data = AppData(
            services = listOf(ServiceEntity("s-barba", "Barba completa", 30, 4_000L, active = true)),
            professionals = listOf(ProfessionalEntity("p-bruno", "Bruno", active = true)),
            clients = emptyList(),
            appointments = emptyList(),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = null,
            zone = zone,
        )
        var busy by mutableStateOf(false)
        val releaseSave = CompletableDeferred<Unit>()
        val expectedError = "Este serviço foi apagado. Feche e confira a lista."

        val activity = launch {
            val scope = rememberCoroutineScope()
            val runExecute = remember(scope) {
                operationalExecute(
                    scope = scope,
                    onBusyChange = { busy = it },
                    onFeedback = { _, _ -> },
                )
            }
            BarbeariaScreen(
                db = db,
                data = data,
                host = ScreenHost(
                    busy = busy,
                    execute = { block ->
                        runExecute {
                            releaseSave.await()
                            block()
                        }
                    },
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }

        activity.shows("Serviços", "Barba completa")
        activity.click("Barba completa")
        activity.shows("Editar serviço", "Salvar serviço", "Cancelar")

        val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava folha de serviço aberta", sheetDialog)
        repeat(5) { settle() }
        val topBeforeDismiss = activity.topOf("Salvar serviço")
        umQuadroPorVez()

        // Toca fora da folha e, enquanto ela desce, toca em Salvar serviço.
        activity.tapOutsideSheet()
        repeat(4) { advance(20) }
        assertTrue("esperava a folha já descendo antes do toque em Salvar", activity.topOf("Salvar serviço") > topBeforeDismiss)
        activity.tap("Salvar serviço")
        advance(20)
        assertTrue("salvar precisa marcar busy = true", busy)

        // Mesmo depois do tempo inteiro da descida, a folha tem de voltar para a tela em vez de ficar invisível.
        repeat(12) { settle() }
        assertTrue("folha não pode fechar enquanto grava", sheetDialog!!.isShowing)
        activity.assertStayedAt(topBeforeDismiss, "Salvar serviço", "tocar fora e salvar na descida")

        // A gravação falha (serviço não está no banco): o erro aparece com a folha no lugar.
        releaseSave.complete(Unit)
        awaitCondition("gravação precisa terminar") { !busy }
        activity.shows("Editar serviço", expectedError)
        activity.assertStayedAt(topBeforeDismiss, "Salvar serviço", "erro após tocar fora e salvar")

        // Com o app livre depois do erro, tocar fora volta a fechar normalmente.
        activity.tapOutsideSheet()
        awaitCondition("tocar fora deve fechar a folha depois do erro") {
            texts(activity).none { it == "Editar serviço" }
        }
        activity.doesNotShow("Editar serviço", "Salvar serviço")
    }

    @Test
    fun `BarbeariaScreen service sheet returns to screen when back and save race and save fails before hide finishes`() {
        val data = AppData(
            services = listOf(ServiceEntity("s-sobrancelha", "Sobrancelha", 20, 2_500L, active = true)),
            professionals = listOf(ProfessionalEntity("p-lucas", "Lucas", active = true)),
            clients = emptyList(),
            appointments = emptyList(),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = null,
            zone = zone,
        )
        var busy by mutableStateOf(false)
        val releaseSave = CompletableDeferred<Unit>()
        val expectedError = "Este serviço foi apagado. Feche e confira a lista."

        val activity = launch {
            val scope = rememberCoroutineScope()
            val runExecute = remember(scope) {
                operationalExecute(
                    scope = scope,
                    onBusyChange = { busy = it },
                    onFeedback = { _, _ -> },
                )
            }
            BarbeariaScreen(
                db = db,
                data = data,
                host = ScreenHost(
                    busy = busy,
                    execute = { block ->
                        runExecute {
                            releaseSave.await()
                            block()
                        }
                    },
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }

        activity.shows("Serviços", "Sobrancelha")
        activity.click("Sobrancelha")
        activity.shows("Editar serviço", "Salvar serviço", "Cancelar")

        val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava folha de serviço aberta", sheetDialog)
        repeat(5) { settle() }
        val topBeforeDismiss = activity.topOf("Salvar serviço")
        umQuadroPorVez()

        // Aperta Voltar e, com a folha descendo, toca em Salvar; a gravação falha ANTES de a descida acabar.
        sheetDialog!!.onBackPressedDispatcher.onBackPressed()
        repeat(4) { advance(20) }
        assertTrue("esperava a folha já descendo antes do toque em Salvar", activity.topOf("Salvar serviço") > topBeforeDismiss)
        activity.tap("Salvar serviço")
        advance(20)
        assertTrue("salvar precisa marcar busy = true durante a descida", busy)

        // Libera a gravação para falhar sem avançar o relógio da animação: busy volta a false antes de hide() terminar.
        releaseSave.complete(Unit)
        var tries = 0
        while (busy && tries++ < 80) {
            Thread.sleep(25)
            shadowOf(Looper.getMainLooper()).idle()
            flushPendingLayout()
        }
        assertFalse("gravação precisa ter falhado antes de a descida acabar", busy)
        advance(20)

        // Deixa toda animação terminar: a folha tem de voltar ao lugar exibindo o erro, e não fechar.
        repeat(12) { settle() }
        assertTrue("folha precisa continuar aberta para mostrar o erro", sheetDialog.isShowing)
        activity.shows("Editar serviço", expectedError)
        activity.assertStayedAt(topBeforeDismiss, "Salvar serviço", "voltar com gravação que falha na descida")

        // Depois de ver o erro, apertar Voltar de novo fecha a folha normalmente.
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        awaitCondition("voltar deve fechar a folha depois do erro") {
            texts(activity).none { it == "Editar serviço" }
        }
        activity.doesNotShow("Editar serviço", "Salvar serviço")
    }

    @Test(timeout = 30_000)
    fun `BarbeariaScreen new professional sheet returns to screen when back and save race and save fails before hide finishes`() {
        runBlocking {
            db.dao().saveService(ServiceEntity("s-corte-dup", "Corte", 30, 3_500L, active = true))
            db.dao().saveProfessional(ProfessionalEntity("p-dup", "Carlos", active = true))
        }
        val data = AppData(
            services = listOf(ServiceEntity("s-corte-dup", "Corte", 30, 3_500L, active = true)),
            professionals = listOf(ProfessionalEntity("p-lucas", "Lucas", active = true)),
            clients = emptyList(),
            appointments = emptyList(),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = null,
            zone = zone,
        )
        var busy by mutableStateOf(false)
        val releaseSave = CompletableDeferred<Unit>()

        val activity = launch {
            val scope = rememberCoroutineScope()
            val runExecute = remember(scope) {
                operationalExecute(
                    scope = scope,
                    onBusyChange = { busy = it },
                    onFeedback = { _, _ -> },
                )
            }
            BarbeariaScreen(
                db = db,
                data = data,
                host = ScreenHost(
                    busy = busy,
                    execute = { block ->
                        runExecute {
                            releaseSave.await()
                            block()
                        }
                    },
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }

        activity.shows("Serviços", "Equipe", "Lucas")
        activity.clickLast("+ Adicionar")
        activity.shows("Novo profissional", "Adicionar profissional", "Cancelar")

        val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("esperava folha de novo profissional aberta", sheetDialog)
        repeat(5) { settle() }
        val topBeforeDismiss = activity.topOf("Adicionar profissional")
        umQuadroPorVez()

        // Com o nome ainda em branco, Voltar inicia hide(). Durante a descida, preenche um nome que só existe no banco
        // (recompondo BarbeariaScreenContent) e toca em Adicionar profissional para falhar dentro da folha antes de hide() acabar.
        sheetDialog!!.onBackPressedDispatcher.onBackPressed()
        repeat(4) { advance(20) }
        assertTrue("esperava a folha já descendo antes de preencher e salvar", activity.topOf("Adicionar profissional") > topBeforeDismiss)
        val nameField = roots(activity).last().walk().firstOrNull { node ->
            node.config.contains(SemanticsActions.SetText)
        } ?: error("esperava campo Nome do profissional")
        val setTextOk = nameField.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Carlos"))
        assertTrue("esperava conseguir digitar no campo Nome do profissional", setTextOk)
        Snapshot.sendApplyNotifications()
        advance(20)
        activity.tap("Adicionar profissional")
        Snapshot.sendApplyNotifications()
        var waitBusyFrame = 0
        while (!activity.isDisabled("Adicionar profissional") && waitBusyFrame++ < 5) {
            advance(20)
        }
        assertTrue("adicionar profissional precisa marcar busy = true durante a descida", busy)
        assertTrue("botão Adicionar profissional precisa desabilitar enquanto busy = true", activity.isDisabled("Adicionar profissional"))
        assertTrue("folha ainda precisa estar aberta antes de liberar a falha", sheetDialog.isShowing)

        // Libera a gravação para falhar com nome duplicado no banco sem avançar o relógio da animação: busy volta a false antes de hide() terminar.
        releaseSave.complete(Unit)
        var tries = 0
        while (busy && tries++ < 80) {
            Thread.sleep(25)
            shadowOf(Looper.getMainLooper()).idle()
            flushPendingLayout()
        }
        assertFalse("gravação precisa ter falhado antes de a descida acabar", busy)
        advance(20)

        // Deixa toda animação terminar: a folha tem de voltar ao lugar exibindo o erro, e não fechar.
        repeat(12) { settle() }
        assertTrue("folha precisa continuar aberta para mostrar o erro", sheetDialog.isShowing)
        activity.shows("Novo profissional", DUPLICATE_PROFESSIONAL_NAME_MESSAGE)
        activity.assertStayedAt(topBeforeDismiss, "Adicionar profissional", "voltar com falha ao adicionar profissional na descida")

        // Como há texto digitado, Voltar após o erro pede confirmação e "Sair sem salvar" fecha normalmente.
        sheetDialog.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Sair sem salvar?", "Sair sem salvar", "Continuar editando")
        activity.click("Sair sem salvar")
        awaitCondition("sair sem salvar deve fechar a folha de novo profissional") {
            texts(activity).none { it == "Novo profissional" }
        }
        activity.doesNotShow("Novo profissional", "Adicionar profissional")
    }

    @Test
    fun `canDismissBarbeariaSheet blocks closing while busy and allows when idle`() {
        assertFalse(canDismissBarbeariaSheet(busy = true))
        assertTrue(canDismissBarbeariaSheet(busy = false))
    }

    @Test
    fun `BarbeariaScreen closes editing service sheet after rotation when saving unchanged fields succeeds`() {
        val data = sampleData()
        runBlocking { db.dao().saveService(data.services.single()) }
        var busy by mutableStateOf(false)
        val startedSave = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val runExecute = operationalExecute(
            scope = testScope,
            onBusyChange = { busy = it },
            onFeedback = { _, _ -> },
        )
        try {
            val activity = launch {
                BarbeariaScreen(
                    db = db,
                    data = data,
                    host = ScreenHost(
                        busy = busy,
                        execute = { block ->
                            runExecute {
                                startedSave.complete(Unit)
                                releaseSave.await()
                                block()
                            }
                        },
                        navigate = {},
                        onOpenAppointment = {},
                    ),
                )
            }
            activity.shows("Serviços", "Corte")
            activity.click("Corte")
            activity.shows("Editar serviço", "Salvar serviço")

            // Salva sem mudar nenhum campo e gira enquanto a gravação está em voo.
            activity.click("Salvar serviço")
            awaitCondition("gravação precisa iniciar") { startedSave.isCompleted && busy }

            controller!!.recreate()
            val rotated = controller!!.get()
            settle()
            rotated.shows("Editar serviço", "Salvar serviço")

            releaseSave.complete(Unit)
            awaitCondition("gravação precisa terminar") { !busy }
            awaitCondition("folha deve fechar após rotação mesmo sem mudanças nos campos") {
                texts(rotated).none { it == "Editar serviço" }
            }
            rotated.doesNotShow("Editar serviço", "Salvar serviço")
        } finally {
            releaseSave.complete(Unit)
            testScope.cancel()
        }
    }

    @Test
    fun `BarbeariaScreen blocks closing professional detail and disables rows and add buttons while busy`() {
        val data = sampleData()
        var busy by mutableStateOf(true)
        val activity = launch {
            BarbeariaScreen(
                db = db,
                data = data,
                host = ScreenHost(
                    busy = busy,
                    execute = {},
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }
        activity.shows("Serviços", "Equipe", "Corte", "Rafael")

        val addButtons = roots(activity).first().walk().filter { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "+ Adicionar" } }
        }.toList()
        assertEquals("esperava dois botões + Adicionar (Serviços e Equipe)", 2, addButtons.size)
        for ((index, button) in addButtons.withIndex()) {
            assertTrue("+ Adicionar #$index precisa ficar desabilitado enquanto busy", button.config.contains(SemanticsProperties.Disabled))
        }
        assertTrue("ServiceRow precisa ficar desabilitada enquanto busy", activity.isDisabled("Corte"))
        assertTrue("ProfessionalRow precisa ficar desabilitada enquanto busy", activity.isDisabled("Rafael"))

        // Abre o detalhe enquanto ocioso, fica busy, e verifica que Voltar não fecha nem pergunta descarte.
        busy = false
        settle()
        activity.click("Rafael")
        activity.shows("Salvar nome")
        busy = true
        settle()

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Salvar nome")
        activity.doesNotShow("Sair sem salvar?", "Serviços")
    }

    @Test
    fun `BarbeariaScreen does not close unchanged service sheet or call execute when inFlight is already true`() {
        val data = sampleData()
        val executionState = OperationalExecutionState().apply { inFlight.set(true) }
        var executed = 0
        val activity = launch {
            CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                BarbeariaScreen(
                    db = db,
                    data = data,
                    host = ScreenHost(
                        busy = false,
                        execute = { executed += 1 },
                        navigate = {},
                        onOpenAppointment = {},
                    ),
                )
            }
        }
        activity.shows("Serviços", "Corte")
        activity.click("Corte")
        activity.shows("Editar serviço", "Salvar serviço")
        activity.click("Salvar serviço")
        executionState.inFlight.set(false)
        settle()
        assertEquals("com inFlight=true não deve chamar host.execute", 0, executed)
        activity.shows("Editar serviço", "Salvar serviço")
    }

    private fun BarbeariaSheetBusyTestActivity.setText(label: String, value: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.SetText) &&
                candidate.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")
        assertTrue("campo '$label' recusou o texto '$value'", node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
        settle()
    }

    private fun BarbeariaSheetBusyTestActivity.mainVerticalScrollValue(): Float =
        roots(this).first().walk()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke() }
            .firstOrNull() ?: 0f

    @Test
    fun `BarbeariaScreen sectionRequest waits for host busy while saving service and scrolls after idle`() {
        val services = (1..20).map { i ->
            ServiceEntity("s$i", if (i == 1) "Corte" else "Serviço $i", 30, 3_500L, active = true)
        }
        runBlocking { services.forEach { db.dao().saveService(it) } }
        var currentServices by mutableStateOf(services)
        var busy by mutableStateOf(false)
        var section by mutableStateOf(BarbeariaSection.SERVICOS)
        var sectionRequest by mutableStateOf(0)
        val startedSave = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val runExecute = operationalExecute(
            scope = testScope,
            onBusyChange = { busy = it },
            onFeedback = { _, _ -> },
        )
        try {
            val activity = launch {
                BarbeariaScreen(
                    db = db,
                    data = sampleData().copy(services = currentServices),
                    host = ScreenHost(
                        busy = busy,
                        execute = { block ->
                            runExecute {
                                startedSave.complete(Unit)
                                releaseSave.await()
                                val msg = block()
                                Snapshot.withMutableSnapshot {
                                    currentServices = currentServices.map {
                                        if (it.id == "s1") it.copy(name = "Corte Tesoura") else it
                                    }
                                }
                                msg
                            }
                        },
                        navigate = {},
                        onOpenAppointment = {},
                    ),
                    section = section,
                    sectionRequest = sectionRequest,
                )
            }
            activity.shows("Serviços", "Corte")
            activity.click("Corte")
            activity.shows("Editar serviço", "Salvar serviço")
            activity.setText("Nome do serviço", "Corte Tesoura")
            activity.click("Salvar serviço")
            awaitCondition("gravação do serviço precisa iniciar") { startedSave.isCompleted && busy }

            Snapshot.withMutableSnapshot {
                section = BarbeariaSection.EQUIPE
                sectionRequest = 1
            }
            settle()
            val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
            assertNotNull("esperava folha de serviço aberta durante busy = true", sheetDialog)
            repeat(5) { settle() }
            assertTrue("folha de serviço não pode fechar enquanto busy = true", sheetDialog!!.isShowing)
            activity.shows("Editar serviço", "Salvar serviço")
            activity.doesNotShow("Sair sem salvar?")
            assertEquals("rolagem para Equipe não pode ocorrer enquanto busy = true", 0f, activity.mainVerticalScrollValue(), 0.01f)

            releaseSave.complete(Unit)
            awaitCondition("gravação do serviço precisa terminar") { !busy }
            awaitCondition("folha deve fechar após busy voltar a false") {
                texts(activity).none { it == "Editar serviço" }
            }
            awaitCondition("rolagem para Equipe deve ocorrer após busy voltar a false") {
                activity.mainVerticalScrollValue() > 0f
            }
            activity.doesNotShow("Editar serviço", "Salvar serviço", "Sair sem salvar?")
        } finally {
            releaseSave.complete(Unit)
            testScope.cancel()
        }
    }

    @Test
    fun `BarbeariaScreen sectionRequest waits for host busy while saving professional name and closes after idle`() {
        val professional = ProfessionalEntity("p1", "Rafael", active = true)
        runBlocking { db.dao().saveProfessional(professional) }
        var currentProfessionals by mutableStateOf(listOf(professional))
        var busy by mutableStateOf(false)
        var section by mutableStateOf(BarbeariaSection.SERVICOS)
        var sectionRequest by mutableStateOf(0)
        val startedSave = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val runExecute = operationalExecute(
            scope = testScope,
            onBusyChange = { busy = it },
            onFeedback = { _, _ -> },
        )
        try {
            val activity = launch {
                BarbeariaScreen(
                    db = db,
                    data = sampleData().copy(professionals = currentProfessionals),
                    host = ScreenHost(
                        busy = busy,
                        execute = { block ->
                            runExecute {
                                startedSave.complete(Unit)
                                releaseSave.await()
                                val msg = block()
                                Snapshot.withMutableSnapshot {
                                    currentProfessionals = listOf(professional.copy(name = "Rafael Silva"))
                                }
                                msg
                            }
                        },
                        navigate = {},
                        onOpenAppointment = {},
                    ),
                    section = section,
                    sectionRequest = sectionRequest,
                )
            }
            activity.shows("Serviços", "Equipe", "Rafael")
            activity.click("Rafael")
            activity.shows("Salvar nome")
            activity.setText("Nome do profissional", "Rafael Silva")
            activity.click("Salvar nome")
            awaitCondition("gravação do nome precisa iniciar") { startedSave.isCompleted && busy }

            Snapshot.withMutableSnapshot {
                section = BarbeariaSection.EQUIPE
                sectionRequest = 1
            }
            settle()
            repeat(5) { settle() }
            activity.shows("Salvar nome")
            activity.doesNotShow("Serviços", "Sair sem salvar?")

            releaseSave.complete(Unit)
            awaitCondition("gravação do nome precisa terminar") { !busy }
            awaitCondition("detalhe deve fechar após busy voltar a false") {
                texts(activity).any { it == "Serviços" } && texts(activity).none { it == "Salvar nome" }
            }
            activity.shows("Serviços", "Equipe", "Rafael Silva")
            activity.doesNotShow("Salvar nome", "Sair sem salvar?")
        } finally {
            releaseSave.complete(Unit)
            testScope.cancel()
        }
    }
}
