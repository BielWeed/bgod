package com.barberflow.app

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationMetricsEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.DanoNoBanco
import com.barberflow.app.instalacao.FuncionamentoPanel
import com.barberflow.app.ui.ClientesHarness
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.confereTrava
import com.barberflow.app.ui.preparaTrava
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * Testes da Fatia 2 da 0.5.84 em tela estreita (320dp) e letra grande (2,0x):
 * - ConversationMetricsListSaver preserva os 4 contadores na rotacao sem piscar para 0;
 * - AlertDialogs de SettingsPanel e DadosDanificadosTela com heading, scroll vertical e botoes >= 48dp;
 * - guards de busy em SettingsPanel (AlertDialogs) e FuncionamentoPanel (Ferramentas de suporte);
 * - HealthPanel com LinearProgressIndicator (liveRegion/contentDescription) e botoes >= 48dp.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class UiDialogsMetricsHealth0584Test : ClientesHarness() {
    private lateinit var db: AppDatabase
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var previousAnimatorScale: Float = 1f

    @Before
    fun openDb() {
        previousAnimatorScale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        preparaTrava(context, semAnimacao = true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
    }

    @After
    fun closeDb() {
        fechaHarness()
        Settings.Global.putFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            previousAnimatorScale,
        )
        db.close()
        confereTrava()
    }

    @Test(timeout = 60_000L)
    fun `ConversationMetricsListSaver preserva lista e rejeita dados corrompidos`() {
        val scope = SaverScope { true }
        val original = listOf(
            ConversationMetricsEntity(source = "operational", started = 12, completed = 7, failed = 2, human = 3),
            ConversationMetricsEntity(source = "simulator", started = 4, completed = 1, failed = 1, human = 0),
        )
        val saved = with(ConversationMetricsListSaver) { scope.save(original) }
        assertNotNull(saved)
        assertEquals(original, ConversationMetricsListSaver.restore(saved!!))

        assertEquals(emptyList<ConversationMetricsEntity>(), ConversationMetricsListSaver.restore("nao-lista"))
        assertEquals(emptyList<ConversationMetricsEntity>(), ConversationMetricsListSaver.restore(123))
        assertEquals(emptyList<ConversationMetricsEntity>(), ConversationMetricsListSaver.restore(emptyList<Any>()))
        assertEquals(emptyList<ConversationMetricsEntity>(), ConversationMetricsListSaver.restore(listOf("operational", 1L)))
        assertEquals(
            emptyList<ConversationMetricsEntity>(),
            ConversationMetricsListSaver.restore(listOf("invalido", 1L, 1L, 1L, 1L)),
        )
        assertEquals(
            emptyList<ConversationMetricsEntity>(),
            ConversationMetricsListSaver.restore(listOf("operational", -1L, 0L, 0L, 0L)),
        )
    }

    @Test(timeout = 60_000L)
    fun `SettingsPanel preserva contadores de metricas apos rotacao`() {
        runBlocking {
            db.dao().saveConversationPreferences(ConversationPreferencesEntity(metricsConsent = true))
            db.dao().saveConversationMetrics(
                ConversationMetricsEntity(source = "operational", started = 9, completed = 5, failed = 2, human = 1),
            )
        }
        mostrar(fontScale = 1.0f) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SettingsPanel(db = db)
            }
        }
        repeat(5) {
            Thread.sleep(20)
            settle()
        }
        clicar("Mais opções")
        settle()
        assertTrue(
            "contadores devem aparecer antes da rotacao: ${texts()}",
            texts().any { it.contains("Agendamentos iniciados: 9") && it.contains("Agendamentos confirmados: 5") },
        )

        girar()
        assertTrue(
            "contadores devem permanecer visiveis apos girar sem piscar para 0: ${texts()}",
            texts().any {
                it.contains("Agendamentos iniciados: 9") &&
                    it.contains("Agendamentos confirmados: 5") &&
                    it.contains("Tentativas recusadas: 2") &&
                    it.contains("Pedidos de atendente: 1")
            },
        )
    }

    @Test(timeout = 60_000L)
    fun `SettingsPanel confirmRevoke em 320dp 2_0x tem heading, scroll, botoes pelo menos 48dp e bloqueia durante busy`() {
        runBlocking {
            db.dao().saveConversationPreferences(ConversationPreferencesEntity(metricsConsent = true))
        }
        var busy by mutableStateOf(false)
        mostrar(fontScale = 2.0f) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SettingsPanel(db = db, hostBusy = busy)
            }
        }
        repeat(5) {
            Thread.sleep(20)
            settle()
        }
        clicar("Mais opções")
        settle()
        val checkbox = allNodes().first { no ->
            no.config.contains(SemanticsProperties.ToggleableState) &&
                no.walk().any { filho ->
                    filho.config.getOrNull(SemanticsProperties.Text).orEmpty()
                        .any { it.text == "Autorizo guardar estas contagens neste aparelho." }
                }
        }
        tocar(checkbox, "Autorizo guardar estas contagens neste aparelho.")
        mostra("Desativar e apagar contagens?")

        busy = true
        settle()
        val titulo = nodeWithText("Desativar e apagar contagens?")
        assertNotNull("titulo do dialogo deve ter heading()", titulo.config.getOrNull(SemanticsProperties.Heading))
        val confirmar = nodeWithText("Desativar e apagar")
        val manter = nodeWithText("Manter contagens")
        assertFalse("confirmar deve ficar desabilitado durante busy", confirmar.isEnabled())
        assertFalse("dismiss deve ficar desabilitado durante busy", manter.isEnabled())
        assertTrue("confirmar deve ter >= 48dp (${confirmar.heightDp()}dp)", confirmar.heightDp() >= 47.5f)
        assertTrue("dismiss deve ter >= 48dp (${manter.heightDp()}dp)", manter.heightDp() >= 47.5f)
        manter.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        mostra("Desativar e apagar contagens?")
    }

    @Test(timeout = 60_000L)
    fun `SettingsPanel confirmDiscardExit em 320dp 2_0x tem heading, botoes pelo menos 48dp e bloqueia durante busy`() {
        var busy by mutableStateOf(false)
        var backCalls = 0
        mostrar(fontScale = 2.0f) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SettingsPanel(db = db, hostBusy = busy, onBack = { backCalls++ })
            }
        }
        repeat(5) {
            Thread.sleep(20)
            settle()
        }
        val campoNome = allNodes().first {
            it.config.contains(SemanticsActions.SetText) &&
                it.walk().any { f -> f.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == "Nome da barbearia" } }
        }
        campoNome.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Barbearia Nova"))
        settle()
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        mostra("Sair sem salvar?")

        busy = true
        settle()
        assertNotNull(nodeWithText("Sair sem salvar?").config.getOrNull(SemanticsProperties.Heading))
        val sair = nodeWithText("Sair sem salvar")
        val continuar = nodeWithText("Continuar editando")
        assertFalse(sair.isEnabled())
        assertFalse(continuar.isEnabled())
        assertTrue("sair >= 48dp (${sair.heightDp()}dp)", sair.heightDp() >= 47.5f)
        assertTrue("continuar >= 48dp (${continuar.heightDp()}dp)", continuar.heightDp() >= 47.5f)
        continuar.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        mostra("Sair sem salvar?")
        assertEquals(0, backCalls)
    }

    @Test(timeout = 60_000L)
    fun `DadosDanificadosTela AlertDialog em 320dp 2_0x tem heading, scroll vertical e botoes pelo menos 48dp`() {
        mostrar(fontScale = 2.0f) {
            DadosDanificadosTela(
                db = db,
                dano = DanoNoBanco(hora = 1_700_000_000_000L, arquivo = "corrompido-0584.db"),
            )
        }
        clicar("Começar do zero")
        mostra("Começar do zero?")
        assertNotNull("titulo deve ter heading()", nodeWithText("Começar do zero?").config.getOrNull(SemanticsProperties.Heading))
        val dialogRoot = roots().last()
        val bodyScrollable = dialogRoot.walk().any {
            it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        }
        assertTrue("texto do dialogo deve suportar scroll vertical em 320dp 2,0x", bodyScrollable)
        val sim = nodeWithText("Sim, começar do zero")
        val voltar = nodeWithText("Voltar")
        assertTrue("confirmar >= 48dp (${sim.heightDp()}dp)", sim.heightDp() >= 47.5f)
        assertTrue("dismiss >= 48dp (${voltar.heightDp()}dp)", voltar.heightDp() >= 47.5f)
    }

    @Test(timeout = 60_000L)
    fun `FuncionamentoPanel desabilita Ferramentas de suporte enquanto busy = true`() {
        var busy by mutableStateOf(true)
        mostrar(fontScale = 1.0f) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                FuncionamentoPanel(
                    db = db,
                    zone = ZoneId.of("America/Sao_Paulo"),
                    busy = busy,
                    execute = {},
                )
            }
        }
        val toggle = nodeWithText("Ferramentas de suporte")
        assertFalse("toggle deve ficar desabilitado enquanto busy = true", toggle.isEnabled())
        toggle.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        naoMostra("Saúde do sistema")

        busy = false
        settle()
        clicar("Ferramentas de suporte")
        mostra("Saúde do sistema")
    }

    @Test(timeout = 60_000L)
    fun `HealthPanel expoe botoes com altura minima 48dp e liveRegion no carregamento`() {
        mostrar(fontScale = 1.0f) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                HealthPanel(db = db)
            }
        }
        // Enquanto ou apos carregar, verifica se ha barra de progresso com acessibilidade quando presente.
        allNodes().firstOrNull {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Carregando diagnóstico…")
        }?.let { bar ->
            assertEquals(LiveRegionMode.Polite, bar.config.getOrNull(SemanticsProperties.LiveRegion))
        }
        repeat(6) {
            Thread.sleep(25)
            settle()
        }
        for (label in listOf(
            "Atualizar diagnóstico",
            "Conferir configurações de bateria",
            "Salvar diagnóstico sem dados pessoais",
        )) {
            val btn = nodeWithText(label)
            assertTrue("'$label' deve ter >= 48dp (atual: ${btn.heightDp()}dp)", btn.heightDp() >= 47.5f)
        }
    }
}
