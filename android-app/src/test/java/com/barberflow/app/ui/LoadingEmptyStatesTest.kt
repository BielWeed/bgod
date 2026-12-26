package com.barberflow.app.ui

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalStoreZoneLoaded
import com.barberflow.app.TeamSchedulePanel
import com.barberflow.app.agenda.NovoAgendamentoScreen
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.screens.AgendaScreen
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.barbeariaNowEpochMs
import com.barberflow.app.screens.hojeNowEpochMs
import com.barberflow.app.ui.shell.Destination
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class LoadingEmptyStatesTestActivity : ComponentActivity() {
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
 * Garante que Agenda, Barbearia, Hoje e Novo Agendamento nao exibam cartoes ou avisos de lista vazia
 * (nem o resumo zerado da Hoje) antes de as respectivas tabelas chegarem do banco (*Loaded == true).
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class LoadingEmptyStatesTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val day = LocalDate.of(2031, 2, 12)
    private val fakeNow = LocalDateTime.of(day, LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()

    private lateinit var db: AppDatabase
    private var controller: ActivityController<LoadingEmptyStatesTestActivity>? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.openHelper.writableDatabase
        agendaNowEpochMs = { fakeNow }
        barbeariaNowEpochMs = { fakeNow }
        hojeNowEpochMs = { fakeNow }
    }

    @After
    fun tearDown() {
        agendaNowEpochMs = System::currentTimeMillis
        barbeariaNowEpochMs = System::currentTimeMillis
        hojeNowEpochMs = System::currentTimeMillis
        controller?.let { runCatching { it.pause().stop().destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        controller = null
        LoadingEmptyStatesTestActivity.contentProvider = null
        db.close()
    }

    private fun emptyData(
        servicesLoaded: Boolean = true,
        professionalsLoaded: Boolean = true,
        clientsLoaded: Boolean = true,
        appointmentsLoaded: Boolean = true,
        timeBlocksLoaded: Boolean = true,
    ): AppData = AppData(
        services = emptyList(),
        professionals = emptyList(),
        clients = emptyList(),
        appointments = emptyList(),
        workingHours = emptyList(),
        timeBlocks = emptyList(),
        messagingBindings = emptyList(),
        botSettings = null,
        zone = zone,
        servicesLoaded = servicesLoaded,
        professionalsLoaded = professionalsLoaded,
        clientsLoaded = clientsLoaded,
        appointmentsLoaded = appointmentsLoaded,
        timeBlocksLoaded = timeBlocksLoaded,
    )

    private fun host(): ScreenHost = ScreenHost(
        busy = false,
        execute = {},
        navigate = {},
        onOpenAppointment = {},
    )

    private fun launch(content: @Composable () -> Unit): LoadingEmptyStatesTestActivity {
        LoadingEmptyStatesTestActivity.contentProvider = content
        val started = Robolectric.buildActivity(LoadingEmptyStatesTestActivity::class.java).setup()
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
    private fun roots(activity: LoadingEmptyStatesTestActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .also { check(it.isNotEmpty()) { "Compose nao montou" } }
    }

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun texts(activity: LoadingEmptyStatesTestActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun LoadingEmptyStatesTestActivity.shows(vararg expected: String) {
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

    private fun LoadingEmptyStatesTestActivity.doesNotShow(vararg unexpected: String) {
        val on = texts(this)
        for (text in unexpected) {
            assertFalse("nao esperava '$text' na tela; tem: $on", on.any { it.contains(text) })
        }
    }

    private fun LoadingEmptyStatesTestActivity.findButton(label: String): SemanticsNode =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum botao '$label' na tela; tem: ${texts(this)}")

    private fun LoadingEmptyStatesTestActivity.click(label: String) {
        val action = findButton(label).config[SemanticsActions.OnClick].action
            ?: error("botao '$label' sem acao")
        assertTrue("acao '$label' retornou false", action.invoke())
        settle()
    }

    private fun updateState(block: () -> Unit) {
        Snapshot.withMutableSnapshot(block)
        settle()
    }

    @Test
    fun `agenda hides empty day and week cards while appointments are not loaded`() {
        var appointmentsLoaded by mutableStateOf(false)
        val activity = launch {
            AgendaScreen(
                db = db,
                data = emptyData(appointmentsLoaded = appointmentsLoaded),
                host = host(),
            )
        }

        activity.shows("Dia", "Semana")
        activity.doesNotShow("Nenhum agendamento neste dia.")

        activity.click("Semana")
        assertTrue("aba Semana deveria ficar selecionada", activity.findButton("Semana").config.getOrNull(SemanticsProperties.Selected) == true)
        activity.doesNotShow("Nenhum agendamento nesta semana.")

        updateState { appointmentsLoaded = true }
        activity.shows("Nenhum agendamento nesta semana.")

        activity.click("Dia")
        activity.shows("Nenhum agendamento neste dia.")
    }

    @Test
    fun `agenda hides provisional free slots while appointments or time blocks are not loaded`() {
        var appointmentsLoaded by mutableStateOf(false)
        var timeBlocksLoaded by mutableStateOf(false)
        val scheduleData = emptyData().copy(
            services = listOf(ServiceEntity("s1", "Corte", 30, 3_500L, active = true)),
            professionals = listOf(ProfessionalEntity("p1", "Rafael", active = true)),
            workingHours = listOf(WorkingHoursEntity("w1", "p1", day.dayOfWeek.value, 9 * 60, 18 * 60)),
        )
        val activity = launch {
            AgendaScreen(
                db = db,
                data = scheduleData.copy(
                    appointmentsLoaded = appointmentsLoaded,
                    timeBlocksLoaded = timeBlocksLoaded,
                ),
                host = host(),
            )
        }

        activity.shows("Dia", "Semana")
        activity.doesNotShow("Livre até", "Nenhum agendamento neste dia.")

        updateState { appointmentsLoaded = true }
        activity.shows("Nenhum agendamento neste dia.")
        activity.doesNotShow("Livre até")

        updateState { timeBlocksLoaded = true }
        activity.shows("Livre até 18:00")
        activity.doesNotShow("Nenhum agendamento neste dia.")
    }

    @Test
    fun `agenda preserves chosen next day across fallback Sao Paulo zone while storeZoneLoaded is false near midnight`() {
        val manaus = ZoneId.of("America/Manaus")
        val saoPaulo = ZoneId.of("America/Sao_Paulo")
        // 2026-12-27T03:30:00Z = 2026-12-26 23:30 em Manaus (sábado) e 2026-12-27 00:30 em São Paulo (domingo).
        agendaNowEpochMs = { Instant.parse("2026-12-27T03:30:00Z").toEpochMilli() }
        var currentZone by mutableStateOf(manaus)
        var storeZoneLoaded by mutableStateOf(true)
        val activity = launch {
            CompositionLocalProvider(LocalStoreZoneLoaded provides storeZoneLoaded) {
                AgendaScreen(
                    db = db,
                    data = emptyData().copy(zone = currentZone),
                    host = host(),
                )
            }
        }
        fun dayChipMatches(node: SemanticsNode, description: String): Boolean =
            node.walk().any { child ->
                child.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    .any { desc -> desc == description || desc.startsWith("$description, ") }
            }
        fun isDayChipSelected(description: String): Boolean =
            roots(activity).asReversed().flatMap { it.walk().toList() }.any { node ->
                node.config.getOrNull(SemanticsProperties.Selected) == true && dayChipMatches(node, description)
            }
        fun clickDayChip(description: String) {
            val node = roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
                candidate.config.contains(SemanticsActions.OnClick) && dayChipMatches(candidate, description)
            } ?: error("nenhum chip '$description' na tela; tem: ${texts(activity)}")
            assertTrue("chip '$description' recusou o toque", node.config[SemanticsActions.OnClick].action!!.invoke())
            settle()
        }

        assertTrue("em Manaus 23:30 deveria iniciar em Sáb, dia 26", isDayChipSelected("Sáb, dia 26"))
        clickDayChip("Dom, dia 27")
        assertTrue("usuário escolheu Dom, dia 27", isDayChipSelected("Dom, dia 27"))
        activity.shows("Ir para hoje")

        // Simula primeiro quadro após giro: fallback São Paulo antes de bot_settings emitir.
        updateState {
            currentZone = saoPaulo
            storeZoneLoaded = false
        }
        // Em seguida bot_settings emite America/Manaus: a escolha explícita do dia seguinte não pode sumir.
        updateState {
            currentZone = manaus
            storeZoneLoaded = true
        }
        assertTrue("escolha explícita Dom, dia 27 deve ser mantida após emissão de America/Manaus", isDayChipSelected("Dom, dia 27"))
        activity.shows("Ir para hoje")
    }

    @Test
    fun `agenda follows saved non-Brasilia zone once storeZoneLoaded becomes true when user did not pick a date`() {
        val manaus = ZoneId.of("America/Manaus")
        val saoPaulo = ZoneId.of("America/Sao_Paulo")
        // 2026-12-27T03:30:00Z = 2026-12-26 23:30 em Manaus (sábado) e 2026-12-27 00:30 em São Paulo (domingo).
        agendaNowEpochMs = { Instant.parse("2026-12-27T03:30:00Z").toEpochMilli() }
        var currentZone by mutableStateOf(saoPaulo)
        var storeZoneLoaded by mutableStateOf(false)
        val activity = launch {
            CompositionLocalProvider(LocalStoreZoneLoaded provides storeZoneLoaded) {
                AgendaScreen(
                    db = db,
                    data = emptyData().copy(zone = currentZone),
                    host = host(),
                )
            }
        }
        fun isDayChipSelected(description: String): Boolean =
            roots(activity).asReversed().flatMap { it.walk().toList() }.any { node ->
                node.config.getOrNull(SemanticsProperties.Selected) == true &&
                    node.walk().any { child ->
                        child.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                            .any { desc -> desc == description || desc.startsWith("$description, ") }
                    }
            }

        assertTrue("antes de carregar o fuso, fallback São Paulo abre em Dom, dia 27", isDayChipSelected("Dom, dia 27"))
        updateState {
            currentZone = manaus
            storeZoneLoaded = true
        }
        assertTrue("sem escolha explícita, deve acompanhar Sáb, dia 26 em America/Manaus", isDayChipSelected("Sáb, dia 26"))
        activity.doesNotShow("Ir para hoje")
    }

    private fun LoadingEmptyStatesTestActivity.awaitDatePickerDay(dayOfMonth: Int, year: Int): SemanticsNode {
        val dayRegex = Regex("(?<!\\d)$dayOfMonth(?!\\d)")
        val yearText = year.toString()
        fun find(): SemanticsNode? {
            val dialogRoot = roots(this).lastOrNull() ?: return null
            return dialogRoot.walk().firstOrNull { node ->
                if (!node.config.contains(SemanticsProperties.Selected) || !node.config.contains(SemanticsActions.OnClick)) {
                    return@firstOrNull false
                }
                val labels = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                labels.any { label -> yearText in label && dayRegex.containsMatchIn(label) }
            }
        }
        var found = find()
        var tries = 0
        while (found == null && tries++ < 40) {
            Thread.sleep(25)
            settle()
            found = find()
        }
        return found ?: error("dia $dayOfMonth/$year nao encontrado no DatePicker; textos: ${texts(this)}")
    }

    @Test
    fun `team schedule preserves chosen next day across fallback Sao Paulo zone while storeZoneLoaded is false`() {
        val rioBranco = ZoneId.of("America/Rio_Branco")
        val saoPaulo = ZoneId.of("America/Sao_Paulo")
        // 2026-12-27T03:30:00Z = 2026-12-26 22:30 em Rio Branco (UTC-5) e 2026-12-27 00:30 em Sao Paulo (UTC-3).
        agendaNowEpochMs = { Instant.parse("2026-12-27T03:30:00Z").toEpochMilli() }
        var currentZone by mutableStateOf(rioBranco)
        var storeZoneLoaded by mutableStateOf(true)
        val professional = ProfessionalEntity("p1", "Rafael", active = true)
        val activity = launch {
            CompositionLocalProvider(LocalStoreZoneLoaded provides storeZoneLoaded) {
                Column {
                    TeamSchedulePanel(
                        db = db,
                        professionals = listOf(professional),
                        zone = currentZone,
                        busy = false,
                        execute = {},
                        initialProfessionalId = professional.id,
                    )
                }
            }
        }

        activity.shows("Horários de atendimento", "Folgas e bloqueios")
        activity.click("Folgas e bloqueios")
        activity.shows("Data: 26/12/2026")

        activity.click("Data: 26/12/2026")
        activity.shows("Selecione a data", "Selecionar")
        val day27 = activity.awaitDatePickerDay(27, 2026)
        assertTrue("dia 27 recusou o toque", day27.config[SemanticsActions.OnClick].action!!.invoke())
        settle()
        activity.click("Selecionar")
        activity.shows("Data: 27/12/2026")

        // Simula primeiro quadro apos giro: fallback Sao Paulo antes de bot_settings emitir.
        updateState {
            currentZone = saoPaulo
            storeZoneLoaded = false
        }
        // Em seguida bot_settings emite America/Rio_Branco: "2026-12-27" escolhida pelo usuario deve ser preservada.
        updateState {
            currentZone = rioBranco
            storeZoneLoaded = true
        }
        activity.shows("Data: 27/12/2026")
        activity.doesNotShow("Data: 26/12/2026")
    }

    @Test
    fun `barbearia hides empty service and professional cards until each table is loaded`() {
        var servicesLoaded by mutableStateOf(false)
        var professionalsLoaded by mutableStateOf(false)
        val emptyServices = "Nenhum serviço cadastrado ainda. Toque em + Adicionar para começar."
        val emptyProfessionals = "Nenhum profissional cadastrado ainda. Toque em + Adicionar para começar."
        val activity = launch {
            BarbeariaScreen(
                db = db,
                data = emptyData(
                    servicesLoaded = servicesLoaded,
                    professionalsLoaded = professionalsLoaded,
                ),
                host = host(),
            )
        }

        activity.shows("Serviços", "Equipe")
        activity.doesNotShow(emptyServices, emptyProfessionals)

        updateState { servicesLoaded = true }
        activity.shows(emptyServices)
        activity.doesNotShow(emptyProfessionals)

        updateState { professionalsLoaded = true }
        activity.shows(emptyServices, emptyProfessionals)
    }

    @Test
    fun `hoje hides summary card and empty upcoming card until required tables are loaded`() {
        var appointmentsLoaded by mutableStateOf(false)
        var servicesLoaded by mutableStateOf(false)
        val activity = launch {
            HojeScreen(
                db = db,
                data = emptyData(
                    appointmentsLoaded = appointmentsLoaded,
                    servicesLoaded = servicesLoaded,
                ),
                host = host(),
            )
        }

        activity.shows("Próximos", "Ver agenda")
        activity.doesNotShow(
            "Dia livre por enquanto",
            "ATENDIMENTOS",
            "PREVISTO NO DIA",
            "Nenhum atendimento hoje",
            "R$ 0",
        )

        updateState { appointmentsLoaded = true }
        activity.shows("Dia livre por enquanto")
        activity.doesNotShow(
            "ATENDIMENTOS",
            "PREVISTO NO DIA",
            "Nenhum atendimento hoje",
            "R$ 0",
        )

        updateState { servicesLoaded = true }
        activity.shows(
            "ATENDIMENTOS",
            "PREVISTO NO DIA",
            "Nenhum atendimento hoje",
            "R$ 0",
            "Dia livre por enquanto",
        )
    }

    @Test
    fun `novo agendamento hides empty client service and professional hints until each table is loaded`() {
        var clientsLoaded by mutableStateOf(false)
        var servicesLoaded by mutableStateOf(false)
        var professionalsLoaded by mutableStateOf(false)
        val emptyClients = "Nenhum cliente cadastrado ainda."
        val emptyServices = "Nenhum serviço ativo cadastrado. Cadastre em Barbearia."
        val emptyProfessionals = "Nenhum profissional ativo cadastrado. Cadastre em Barbearia."
        val activity = launch {
            NovoAgendamentoScreen(
                db = db,
                data = emptyData(
                    servicesLoaded = servicesLoaded,
                    professionalsLoaded = professionalsLoaded,
                    clientsLoaded = clientsLoaded,
                ),
                host = host(),
                args = Destination.NovoAgendamento(date = day.toString()),
                onBack = {},
            )
        }

        activity.shows("CLIENTE", "SERVIÇO", "COM QUEM", "Cadastrar novo cliente")
        activity.doesNotShow(emptyClients, emptyServices, emptyProfessionals)

        updateState { clientsLoaded = true }
        activity.shows(emptyClients)
        activity.doesNotShow(emptyServices, emptyProfessionals)

        updateState { servicesLoaded = true }
        activity.shows(emptyClients, emptyServices)
        activity.doesNotShow(emptyProfessionals)

        updateState { professionalsLoaded = true }
        activity.shows(emptyClients, emptyServices, emptyProfessionals)
    }
}
