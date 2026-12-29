package com.barberflow.app.ui

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.agenda.AGENDA_MAX_DATE
import com.barberflow.app.agenda.AGENDA_MIN_DATE
import com.barberflow.app.agenda.AGENDA_YEAR_RANGE
import com.barberflow.app.agenda.AgendaDatePickerDialog
import com.barberflow.app.agenda.clampAgendaDate
import com.barberflow.app.clientesconversas.AVISO_DESFAZER_MS
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.clientesconversas.ClienteEditarSheet
import com.barberflow.app.clientesconversas.ClientesAcoes
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.FabOuAvisoDesfazer
import com.barberflow.app.clientesconversas.FiltroClientes
import com.barberflow.app.clientesconversas.PodeRemover
import com.barberflow.app.clientesconversas.RoboAgora
import com.barberflow.app.clientesconversas.montarClientes
import com.barberflow.app.clientesconversas.montarDetalhe
import com.barberflow.app.conversas.blockConfirmationTitle
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.mensagens.ExemploConversaDialog
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.barbeariaNowEpochMs
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.AppShell
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.LocalBottomBarBlocked
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Testes da Fatia 2 da 0.5.86:
 * 1) delays de UI via Dispatchers.Main.immediate (visíveis ao ShadowLooper.idleFor);
 * 2) BooleanStateSaver preservando flags booleanas na rotação;
 * 3) rememberUpdatedState(executionState) nas folhas de Barbearia e Clientes;
 * 4) guarda no frame 0 pós-rotação em FilePickerGuard, BarbeariaScreen e AppShell;
 * 5) AGENDA_YEAR_RANGE (1900..2169) e clampAgendaDate em AgendaDatePickerDialog.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class UiDelayRotacao0586Test : ClientesHarness() {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val agora: Long = LocalDateTime.of(2026, 12, 20, 9, 10).atZone(zone).toInstant().toEpochMilli()
    private lateinit var db: AppDatabase

    @Before
    fun setUpDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preparaTrava(context, semAnimacao = true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
        clientesNowEpochMs = { agora }
        barbeariaNowEpochMs = { agora }
    }

    @After
    fun tearDownDb() {
        // Fecha o Compose antes de fechar o Room para nenhum efeito observar banco fechado.
        fechaHarness()
        clientesNowEpochMs = System::currentTimeMillis
        barbeariaNowEpochMs = System::currentTimeMillis
        db.close()
        confereTrava()
    }

    private fun sampleAppData(
        professionals: List<ProfessionalEntity> = emptyList(),
        services: List<ServiceEntity> = emptyList(),
        clients: List<ClientEntity> = emptyList(),
        bindings: List<MessagingBindingEntity> = emptyList(),
        professionalsLoaded: Boolean = true,
        servicesLoaded: Boolean = true,
    ): AppData = AppData(
        services = services,
        professionals = professionals,
        clients = clients,
        appointments = emptyList(),
        workingHours = emptyList(),
        timeBlocks = emptyList(),
        messagingBindings = bindings,
        botSettings = null,
        zone = zone,
        servicesLoaded = servicesLoaded,
        professionalsLoaded = professionalsLoaded,
    )

    private fun dispatchBackAndSettle() {
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
    }

    // ---- 1. Dispatchers.Main.immediate em delays de UI ------------------------------------------------------------------

    @Test(timeout = 60_000L)
    fun `FabOuAvisoDesfazer usa relogio do Looper principal no esperar padrao`() {
        var sumiu = 0
        mostrar {
            FabOuAvisoDesfazer(
                aviso = "Bruno Lima bloqueado.",
                avisoId = 1,
                onDesfazer = {},
                onSumir = { sumiu++ },
                fab = { Text("Novo cliente") },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        mostra("Bruno Lima bloqueado.")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(AVISO_DESFAZER_MS - 1_000L))
        settle()
        assertEquals("antes de 10 s o aviso não deve sumir", 0, sumiu)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000L))
        settle()
        assertEquals("com Dispatchers.Main.immediate o idleFor deve disparar onSumir", 1, sumiu)
    }

    @Test(timeout = 60_000L)
    fun `ExemploConversaDialog revela segundo balao com idleFor no Looper principal`() {
        mostrar {
            ExemploConversaDialog(
                initialStylePresetId = "",
                busy = false,
                onUseStyle = {},
                onDismiss = {},
            )
        }
        val primeiro = allNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Oi" }
        }
        assertTrue("primeiro balão deve aparecer de imediato; textos: ${texts()}", primeiro)
        val antes = allNodes().count { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.contains("qual é o seu nome") }
        }
        assertEquals("segundo balão ainda não deve estar visível no frame inicial", 0, antes)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500L))
        settle()
        val depois = allNodes().count { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.contains("qual é o seu nome") }
        }
        assertTrue("idleFor deve revelar o segundo balão via Dispatchers.Main.immediate", depois > 0)
    }

    // ---- 2. BooleanStateSaver preservando confirmacoes apos rotacao -----------------------------------------------------

    @Test(timeout = 60_000L)
    fun `ClienteDetalheSheet preserva confirmacao de bloqueio apos rotacao`() {
        val bruno = ClientEntity("c1", "Bruno Lima", "(34) 99702-3344", "manual")
        val conv = MessagingBindingEntity(
            conversationId = "b1",
            displayLabel = "Bruno Lima",
            clientId = "c1",
            paused = false,
            lastSeenAt = agora,
        )
        runBlocking {
            db.dao().saveClient(bruno)
            db.dao().saveMessagingBinding(conv)
        }
        val linha = montarClientes(listOf(bruno), listOf(conv), emptyList(), emptyList(), agora, zone, FiltroClientes.TODOS)
            .linhas.first()
        val detalhe = montarDetalhe(linha, listOf(bruno), listOf(conv), emptyList(), emptyList(), agora, zone, RoboAgora.RESPONDE)
        val acoes = ClientesAcoes(db)
        val bindings = ConversationBindings(db)

        mostrar {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = listOf(bruno),
                acoes = acoes,
                bindings = bindings,
                host = ScreenHost(busy = false, execute = {}, navigate = {}, onOpenAppointment = {}),
                onFechar = {},
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }
        clicar(ClientesTextos.BOTAO_BLOQUEAR)
        mostra(blockConfirmationTitle("Bruno Lima"))

        recriar()
        mostra(blockConfirmationTitle("Bruno Lima"))
    }

    @Test(timeout = 60_000L)
    fun `ClienteEditarSheet preserva confirmacao de remocao apos rotacao`() {
        val bruno = ClientEntity("c1", "Bruno Lima", "(34) 99702-3344", "manual")
        runBlocking { db.dao().saveClient(bruno) }
        val acoes = ClientesAcoes(db)

        mostrar {
            ClienteEditarSheet(
                cliente = bruno,
                clientes = listOf(bruno),
                nomeNoWhatsApp = null,
                conversasDoCliente = emptyList(),
                remocao = PodeRemover.Pode,
                zone = zone,
                db = db,
                acoes = acoes,
                host = ScreenHost(busy = false, execute = {}, navigate = {}, onOpenAppointment = {}),
                onFechar = {},
                onUsarCliente = {},
                nowEpochMs = agora,
            )
        }
        clicar(ClientesTextos.REMOVER_CLIENTE)
        mostra(ClientesTextos.removerTitulo(bruno.name))

        recriar()
        mostra(ClientesTextos.removerTitulo(bruno.name))
    }

    // ---- 3. rememberUpdatedState(executionState) nas folhas -------------------------------------------------------------

    @Test(timeout = 60_000L)
    fun `ClienteDetalheSheet bloqueia fechamento ao trocar executionState para busy`() {
        val bruno = ClientEntity("c1", "Bruno Lima", "(34) 99702-3344", "manual")
        runBlocking { db.dao().saveClient(bruno) }
        val linha = montarClientes(listOf(bruno), emptyList(), emptyList(), emptyList(), agora, zone, FiltroClientes.TODOS)
            .linhas.first()
        val detalhe = montarDetalhe(linha, listOf(bruno), emptyList(), emptyList(), emptyList(), agora, zone, RoboAgora.RESPONDE)
        val acoes = ClientesAcoes(db)
        val bindings = ConversationBindings(db)
        val state1 = OperationalExecutionState()
        val state2 = OperationalExecutionState()
        var currentExec by mutableStateOf<OperationalExecutionState?>(state1)
        var fechou = 0

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides currentExec) {
                ClienteDetalheSheet(
                    detalhe = detalhe,
                    candidatos = listOf(bruno),
                    acoes = acoes,
                    bindings = bindings,
                    host = ScreenHost(busy = false, execute = {}, navigate = {}, onOpenAppointment = {}),
                    onFechar = { fechou++ },
                    onEditar = {},
                    onBloqueou = { _, _ -> },
                )
            }
        }
        mostra("Bruno Lima")

        state2.onBusyChange(true)
        Snapshot.withMutableSnapshot { currentExec = state2 }
        settle()

        val dialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("ModalBottomSheet deve estar visível", dialog)
        dialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        assertEquals("não deve fechar com executionState novo em busy", 0, fechou)
        mostra("Bruno Lima")

        state2.onBusyChange(false)
        settle()
        dialog.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue("deve fechar quando executionState novo sai de busy", fechou > 0)
    }

    @Test(timeout = 60_000L)
    fun `ClienteEditarSheet bloqueia fechamento ao trocar executionState para busy`() {
        val bruno = ClientEntity("c1", "Bruno Lima", "(34) 99702-3344", "manual")
        runBlocking { db.dao().saveClient(bruno) }
        val acoes = ClientesAcoes(db)
        val state1 = OperationalExecutionState()
        val state2 = OperationalExecutionState()
        var currentExec by mutableStateOf<OperationalExecutionState?>(state1)
        var fechou = 0

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides currentExec) {
                ClienteEditarSheet(
                    cliente = bruno,
                    clientes = listOf(bruno),
                    nomeNoWhatsApp = null,
                    conversasDoCliente = emptyList(),
                    remocao = PodeRemover.Pode,
                    zone = zone,
                    db = db,
                    acoes = acoes,
                    host = ScreenHost(busy = false, execute = {}, navigate = {}, onOpenAppointment = {}),
                    onFechar = { fechou++ },
                    onUsarCliente = {},
                    nowEpochMs = agora,
                )
            }
        }
        mostra("Editar cliente")

        state2.onBusyChange(true)
        Snapshot.withMutableSnapshot { currentExec = state2 }
        settle()

        val dialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("ModalBottomSheet deve estar visível", dialog)
        dialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        assertEquals("não deve fechar com executionState novo em busy", 0, fechou)
        mostra("Editar cliente")

        state2.onBusyChange(false)
        settle()
        dialog.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue("deve fechar quando executionState novo sai de busy", fechou > 0)
    }

    @Test(timeout = 60_000L)
    fun `BarbeariaScreen folhas leem executionState atualizado via rememberUpdatedState`() {
        val corte = ServiceEntity("s1", "Corte", 30, 3_500L, active = true)
        runBlocking { db.dao().saveService(corte) }
        val state2 = OperationalExecutionState()
        var currentExec by mutableStateOf<OperationalExecutionState?>(null)

        mostrar {
            CompositionLocalProvider(LocalOperationalExecutionState provides currentExec) {
                BarbeariaScreen(
                    db = db,
                    data = sampleAppData(services = listOf(corte)),
                    host = ScreenHost(busy = false, execute = {}, navigate = {}, onOpenAppointment = {}),
                )
            }
        }
        clicar("Corte")
        mostra("Editar serviço", "Salvar serviço")

        state2.onBusyChange(true)
        Snapshot.withMutableSnapshot { currentExec = state2 }
        settle()

        val serviceDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("folha Editar serviço deve estar visível", serviceDialog)
        serviceDialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        mostra("Editar serviço")

        state2.onBusyChange(false)
        settle()
        serviceDialog.onBackPressedDispatcher.onBackPressed()
        settle()
        naoMostra("Editar serviço")

        // Agora valida BarbeariaNewProfessionalSheet começando com executionState nulo.
        Snapshot.withMutableSnapshot { currentExec = null }
        settle()
        val addButtons = allNodes().filter { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { c -> c.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "+ Adicionar" } }
        }
        assertTrue("esperava dois botões + Adicionar em Serviços e Equipe", addButtons.size >= 2)
        tocar(addButtons.last(), "+ Adicionar profissional")
        mostra("Novo profissional")

        state2.onBusyChange(true)
        Snapshot.withMutableSnapshot { currentExec = state2 }
        settle()

        val proDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("folha Novo profissional deve estar visível", proDialog)
        proDialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        mostra("Novo profissional")

        state2.onBusyChange(false)
        settle()
        proDialog.onBackPressedDispatcher.onBackPressed()
        settle()
        naoMostra("Novo profissional")
    }

    // ---- 4. Frame 0 pos-rotacao (FilePickerGuard, BarbeariaScreen, AppShell) --------------------------------------------

    @Test(timeout = 60_000L)
    fun `FilePickerGuard initialInFlight bloqueia launch ate release`() {
        val guard = FilePickerGuard(initialInFlight = true)
        var chamadas = 0
        assertTrue("deve nascer em voo", guard.isInFlight)
        assertFalse("launch não deve rodar enquanto em voo", guard.launch { chamadas++ })
        assertEquals(0, chamadas)

        guard.release()
        assertFalse(guard.isInFlight)
        assertTrue("launch deve rodar após release", guard.launch { chamadas++ })
        assertEquals(1, chamadas)
    }

    @Test(timeout = 60_000L)
    fun `rememberFilePickerGuard preserva isInFlight no frame 0 pos-rotacao ate ON_RESUME`() {
        val owner1 = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
            override val lifecycle: Lifecycle get() = registry
        }
        val owner2 = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
            override val lifecycle: Lifecycle get() = registry
        }
        var currentOwner by mutableStateOf<LifecycleOwner>(owner1)
        var capturedGuard: FilePickerGuard? = null
        val frame0States = mutableListOf<Boolean>()

        mostrar {
            CompositionLocalProvider(LocalLifecycleOwner provides currentOwner) {
                val guard = rememberFilePickerGuard()
                capturedGuard = guard
                frame0States += guard.isInFlight
                Text(if (guard.isInFlight) "em-voo" else "livre")
            }
        }
        mostra("livre")
        val guard1 = requireNotNull(capturedGuard)
        assertTrue(guard1.launch {})
        settle()
        mostra("em-voo")

        // Gira mantendo o novo LifecycleOwner em CREATED (frame 0 antes de ON_RESUME).
        currentOwner = owner2
        frame0States.clear()
        recriar()
        assertTrue("no quadro 0 pós-rotação (antes de ON_RESUME) isInFlight deve seguir true", frame0States.firstOrNull() == true)
        mostra("em-voo")

        // Ao receber ON_RESUME o anti-deadlock libera o guarda.
        owner2.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        settle()
        mostra("livre")
    }

    @Test(timeout = 60_000L)
    fun `BarbeariaScreen segura Voltar e barra inferior no quadro 0 pos-rotacao`() {
        val rafael = ProfessionalEntity("p1", "Rafael")
        runBlocking { db.dao().saveProfessional(rafael) }
        var loaded by mutableStateOf(true)
        var professionals by mutableStateOf(listOf(rafael))
        var busy by mutableStateOf(false)
        var nav by mutableStateOf(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
        var leakedBack = 0

        mostrar {
            AppShell(
                state = nav,
                onStateChange = { next ->
                    leakedBack++
                    nav = next
                },
            ) {
                BarbeariaScreen(
                    db = db,
                    data = sampleAppData(professionals = professionals, professionalsLoaded = loaded),
                    host = ScreenHost(busy = busy, execute = {}, navigate = {}, onOpenAppointment = {}),
                )
            }
        }
        clicar("Rafael")
        mostra("Salvar nome")

        busy = true
        loaded = false
        settle()
        recriar()

        // Quadro 0 pós-rotação com professionalsLoaded = false e busy = true: Voltar não vaza para AppShell.
        val beforeBack = leakedBack
        dispatchBackAndSettle()
        assertEquals("Voltar não pode vazar para AppShell no quadro 0 pós-rotação", beforeBack, leakedBack)

        // Barra inferior também deve estar bloqueada enquanto o profissional não carrega em busy.
        assertFalse(
            "troca de aba deve estar desabilitada no quadro 0 pós-rotação",
            clickableWithText("Hoje").isEnabled(),
        )
        assertEquals("troca de aba deve estar bloqueada no quadro 0 pós-rotação", MainTab.BARBEARIA, (nav.destination as Destination.Tab).tab)

        // Profissional excluído quando professionalsLoaded vira true: bloqueio cai imediatamente mesmo com busy = true.
        professionals = emptyList()
        loaded = true
        settle()
        clicar("Hoje")
        assertEquals("troca de aba deve liberar quando o profissional carregou ausente", MainTab.HOJE, (nav.destination as Destination.Tab).tab)
    }

    @Test(timeout = 60_000L)
    fun `AppShell confere localBottomBarBlocked ao vivo no onClick sem recompor pai`() {
        var nav by mutableStateOf(AppNavigationState().navigate(Destination.Tab(MainTab.HOJE)))
        var localFlagRef: MutableState<Boolean>? = null

        mostrar {
            AppShell(state = nav, onStateChange = { nav = it }) {
                localFlagRef = LocalBottomBarBlocked.current
                Box(Modifier.fillMaxSize()) { Text("Conteúdo") }
            }
        }
        val flag = requireNotNull(localFlagRef) { "AppShell deve fornecer LocalBottomBarBlocked" }
        // Muda o valor sem esperar recomposição do AppShell: onClick precisa ler localBottomBarBlocked.value ao vivo.
        flag.value = true
        val agendaNode = clickableWithText("Agenda")
        val ok = agendaNode.config[SemanticsActions.OnClick].action!!.invoke()
        assertTrue("onClick foi disparado", ok)
        assertEquals(
            "onClick ao vivo deve ignorar clique quando localBottomBarBlocked.value == true",
            MainTab.HOJE,
            (nav.destination as Destination.Tab).tab,
        )
    }

    // ---- 5. AGENDA_YEAR_RANGE (1900..2169) e clampAgendaDate ------------------------------------------------------------

    @Test(timeout = 60_000L)
    fun `AGENDA_YEAR_RANGE cobre ultima semana do pager e clampAgendaDate limita extremos`() {
        assertEquals(1900, AGENDA_YEAR_RANGE.first)
        assertEquals(2169, AGENDA_YEAR_RANGE.last)
        assertEquals(LocalDate.of(1900, 1, 1), AGENDA_MIN_DATE)
        assertEquals(LocalDate.of(2169, 12, 31), AGENDA_MAX_DATE)
        assertEquals(LocalDate.of(1900, 1, 1), clampAgendaDate(LocalDate.of(1899, 12, 31)))
        assertEquals(LocalDate.of(2169, 4, 30), clampAgendaDate(LocalDate.of(2169, 4, 30)))
        assertEquals(LocalDate.of(2169, 12, 31), clampAgendaDate(LocalDate.of(2175, 1, 1)))
    }

    @Test(timeout = 60_000L)
    fun `AgendaDatePickerDialog aceita 2169 e datas fora da faixa sem excecao`() {
        var selected by mutableStateOf<LocalDate?>(null)
        mostrar {
            AgendaDatePickerDialog(
                initialDate = LocalDate.of(2169, 4, 30),
                onDismiss = {},
                onSelect = { selected = it },
            )
        }
        mostra("Selecione a data", "30/04/2169")
        clicar("Selecionar")
        assertEquals(LocalDate.of(2169, 4, 30), selected)

        fechaHarness()
        mostrar {
            AgendaDatePickerDialog(
                initialDate = LocalDate.of(2175, 6, 15),
                minDate = LocalDate.of(2175, 1, 1),
                onDismiss = {},
                onSelect = {},
            )
        }
        mostra("Selecione a data")
        assertFalse("com minDate acima de 2169 Selecionar deve ficar desabilitado", clickableWithText("Selecionar").isEnabled())
    }
}
