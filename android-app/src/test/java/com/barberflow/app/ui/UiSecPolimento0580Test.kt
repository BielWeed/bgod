package com.barberflow.app.ui

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationStore
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.instalacao.InstalacaoSummaryCard
import com.barberflow.app.instalacao.InstallStatus
import com.barberflow.app.instalacao.InstallSummary
import com.barberflow.app.screens.delayUntilNextMinuteMs
import com.barberflow.app.screens.tryAcquireShareDeviceCodeWindow
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Cobertura das alterações de UI, acessibilidade e segurança da fatia 0.5.80:
 * `HojeScreen` (ticker por minuto e debounce), `AoLadoOuEmbaixo`, `InstalacaoSummaryCard`,
 * `ActivationPanel` (`48.dp` + `liveRegion`) e guarda em `OperationsHistoryPanel.onRequestCancel`.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h900dp")
class UiSecPolimento0580Test : ShellHarness() {

    override val semAnimacao = true

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushComponentLayout(activity: ComponentActivity) {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun componentRoots(activity: ComponentActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
    }

    private fun settleComponent(activity: ComponentActivity, ms: Long = 100L) {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            flushComponentLayout(activity)
        }
    }

    private fun withComponentActivity(block: (ComponentActivity) -> Unit) {
        val extra = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            block(extra.get())
        } finally {
            runCatching { extra.pause().stop().destroy() }
        }
    }

    @Test
    fun hojeScreen_delayUntilNextMinuteMs_alignsToMinuteAndClamps() {
        assertEquals(60_000L, delayUntilNextMinuteMs(0L))
        assertEquals(60_000L, delayUntilNextMinuteMs(60_000L))
        assertEquals(30_000L, delayUntilNextMinuteMs(30_000L))
        assertEquals(1_000L, delayUntilNextMinuteMs(59_000L))
        assertEquals(1_000L, delayUntilNextMinuteMs(59_500L))
        assertEquals(1_000L, delayUntilNextMinuteMs(-1L))
    }

    @Test
    fun hojeScreen_tryAcquireShareDeviceCodeWindow_allowsFirstAtZeroAndDebounces() {
        val gate = AtomicLong(Long.MIN_VALUE)
        assertTrue(tryAcquireShareDeviceCodeWindow(gate, nowElapsedMs = 0L, windowMs = 1_000L))
        assertFalse(tryAcquireShareDeviceCodeWindow(gate, nowElapsedMs = 500L, windowMs = 1_000L))
        assertFalse(tryAcquireShareDeviceCodeWindow(gate, nowElapsedMs = 999L, windowMs = 1_000L))
        assertTrue(tryAcquireShareDeviceCodeWindow(gate, nowElapsedMs = 1_000L, windowMs = 1_000L))
        assertFalse(tryAcquireShareDeviceCodeWindow(gate, nowElapsedMs = 1_200L, windowMs = 1_000L))
    }

    @Test
    fun aoLadoOuEmbaixo_stackedBranchClampsHeightToMaxHeight() {
        withComponentActivity { activity ->
            val maxPx = 50f * activity.resources.displayMetrics.density
            activity.setContent {
                BarberTheme {
                    AoLadoOuEmbaixo(
                        principal = { Box(Modifier.width(120.dp).height(100.dp)) },
                        lateral = { Box(Modifier.width(60.dp).height(40.dp)) },
                        larguraMinima = 10_000,
                        vaoEmbaixo = 12.dp,
                        modifier = Modifier
                            .width(200.dp)
                            .heightIn(max = 50.dp)
                            .semantics { contentDescription = "ao-lado-alvo" },
                    )
                }
            }
            settleComponent(activity)
            val target = componentRoots(activity).flatMap { it.walk().toList() }
                .first { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("ao-lado-alvo") }
            assertTrue(
                "altura empilhada deveria ser limitada a 50dp ($maxPx px), mas foi ${target.boundsInRoot.height} px",
                target.boundsInRoot.height <= maxPx + 1f,
            )
        }
    }

    @Test
    fun instalacaoSummaryCard_exposesPoliteLiveRegion() {
        withComponentActivity { activity ->
            activity.setContent {
                BarberTheme {
                    InstalacaoSummaryCard(
                        summary = InstallSummary(
                            status = InstallStatus.OK,
                            title = "Tudo certo",
                            detail = "Pronto para atender.",
                        ),
                        onAction = {},
                    )
                }
            }
            settleComponent(activity)
            val polite = componentRoots(activity).flatMap { it.walk().toList() }.any {
                it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
            }
            assertTrue("InstalacaoSummaryCard deve expor liveRegion = Polite", polite)
        }
    }

    @Test(timeout = 30_000)
    fun activationPanel_buttonsHave48dpMinHeightAndProgressHasPoliteLiveRegion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val readStarted = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0580-${System.nanoTime()}").apply { mkdirs() }
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val backing = MemoryActivationStore()
            val blockingStore = object : ActivationStore {
                override fun read(): String? {
                    readStarted.countDown()
                    allowRead.segura()
                    return backing.read()
                }
                override fun write(value: String) = backing.write(value)
                override fun clear() = backing.clear()
            }
            ActivationRuntime.setForTest(
                ActivationController(blockingStore, keys.verifier, { deviceId }, MemoryClockStore()),
            )

            withComponentActivity { activity ->
                val minHeightPx = 48f * activity.resources.displayMetrics.density - 0.5f
                activity.setContent {
                    BarberTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            ActivationPanel(playDistribution = false)
                        }
                    }
                }
                var waited = 0
                while (!readStarted.await(50, TimeUnit.MILLISECONDS) && waited++ < 100) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                    flushComponentLayout(activity)
                }
                assertTrue("initialize deveria iniciar leitura", readStarted.count == 0L)
                settleComponent(activity, ms = 20L)
                val loadingLiveRegion = componentRoots(activity).flatMap { it.walk().toList() }.any {
                    it.config.contains(SemanticsProperties.ProgressBarRangeInfo) &&
                        it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
                }
                assertTrue(
                    "LinearProgressIndicator de carregamento deve expor liveRegion = Polite",
                    loadingLiveRegion,
                )

                allowRead.countDown()
                var tries = 0
                while (tries++ < 80) {
                    val on = componentRoots(activity).flatMap { it.walk().toList() }
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
                    if (on.any { it == "Copiar" } && on.any { it == "Ativar" }) break
                    Thread.sleep(25)
                    settleComponent(activity, ms = 50L)
                }

                for (label in listOf("Copiar", "Enviar pelo WhatsApp", "Colar", "Ativar")) {
                    val button = componentRoots(activity).flatMap { it.walk().toList() }.firstOrNull { node ->
                        node.config.contains(SemanticsActions.OnClick) &&
                            node.walk().any { child ->
                                child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                            }
                    } ?: error("botão '$label' não encontrado")
                    assertTrue(
                        "botão '$label' precisa ter altura mínima de 48dp ($minHeightPx px), mas teve ${button.boundsInRoot.height} px",
                        button.boundsInRoot.height >= minHeightPx,
                    )
                }
            }
        } finally {
            allowRead.countDown()
            ActivationRuntime.resetForTest()
            keysDir?.deleteRecursively()
        }
    }

    @Test
    fun operationsHistoryPanel_onRequestCancelIgnoresImmediateTapAfterClosingPicker() {
        val futureStart = System.currentTimeMillis() + 3_600_000L
        runBlocking {
            db.dao().saveService(ServiceEntity("s1", "Corte", 30, 4_500L))
            db.dao().saveProfessional(ProfessionalEntity("p1", "Marcos"))
            db.dao().saveClient(ClientEntity("c1", "Carla Dias", "34992220001"))
            db.dao().insertAppointment(AppointmentEntity("a1", "c1", "p1", "s1", futureStart, futureStart + 1_800_000L, "CONFIRMED"))
            db.dao().insertReminder(ReminderEntity("r1", "a1", futureStart - 1_800_000L, "PENDING", "req-guard-1"))
        }

        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.HISTORICO)))
        activity.shows("Lembretes de hoje e próximos", "Carla Dias", "Escolher horário", "Cancelar")
        activity.click("Escolher horário")
        activity.shows("Fechar")

        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val fecharMs = SystemClock.uptimeMillis()
        val fecharBtn = roots(activity).asReversed().flatMap { it.walk().toList() }.first { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Fechar" } }
        }
        check(fecharBtn.config[SemanticsActions.OnClick].action!!.invoke())
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            flushComponentLayout(activity)
        }
        assertTrue("diálogo de horário deveria ter fechado", texts(activity).none { it == "Fechar" })
        assertTrue(
            "relógio avançou demais (${SystemClock.uptimeMillis() - fecharMs} ms)",
            SystemClock.uptimeMillis() - fecharMs < ESPERA_MUDANCA_LUGAR_MS,
        )

        val cancelarBtn = roots(activity).asReversed().flatMap { it.walk().toList() }.first { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Cancelar" } }
        }
        check(cancelarBtn.config[SemanticsActions.OnClick].action!!.invoke())
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            flushComponentLayout(activity)
        }
        assertTrue(
            "toque imediato em Cancelar após fechar o seletor deve ser ignorado pela janela de segurança",
            texts(activity).none { it == "Cancelar este lembrete?" },
        )

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ESPERA_MUDANCA_LUGAR_MS))
        settle()
        activity.click("Cancelar")
        activity.shows("Cancelar este lembrete?", "Cancelar lembrete")
    }
}
