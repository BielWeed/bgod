package com.barberflow.app.ui

import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.LocalStoreZoneLoaded
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.agenda.NovoAgendamentoScreen
import com.barberflow.app.agenda.RemarcarSheet
import com.barberflow.app.agenda.TrocarClienteConfirmDialog
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.clientesconversas.ClienteLinha
import com.barberflow.app.clientesconversas.ClienteLinhaModelo
import com.barberflow.app.clientesconversas.ConversaEstado
import com.barberflow.app.clientesconversas.FabOuAvisoDesfazer
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.instalacao.CopiaPanel
import com.barberflow.app.instalacao.FuncionamentoPanel
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.CopiaActions
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.shell.Destination
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.LocalDate
import java.time.ZoneId

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class UiDialogsA11y0585Test : ClientesHarness() {
    private lateinit var db: AppDatabase
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var previousAnimatorScale: Float = 1f
    private val defaultZone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val originalNow = agendaNowEpochMs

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
        agendaNowEpochMs = originalNow
        fechaHarness()
        Settings.Global.putFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            previousAnimatorScale,
        )
        db.close()
        confereTrava()
    }

    private fun baseData(
        clients: List<ClientEntity> = listOf(ClientEntity("c-1", "Andre Souza", "34999990001")),
        services: List<ServiceEntity> = listOf(ServiceEntity("s-1", "Corte", 30, 4000L)),
        professionals: List<ProfessionalEntity> = listOf(ProfessionalEntity("p-1", "Marcos")),
        workingHours: List<WorkingHoursEntity> = listOf(
            WorkingHoursEntity("wh-1", "p-1", LocalDate.of(2026, 12, 29).dayOfWeek.value, 9 * 60, 18 * 60),
        ),
        appointments: List<AppointmentEntity> = emptyList(),
        timeBlocks: List<TimeBlockEntity> = emptyList(),
        clientsLoaded: Boolean = true,
        timeBlocksLoaded: Boolean = true,
        appointmentsLoaded: Boolean = true,
    ): AppData = AppData(
        services = services,
        professionals = professionals,
        clients = clients,
        appointments = appointments,
        workingHours = workingHours,
        timeBlocks = timeBlocks,
        messagingBindings = emptyList(),
        botSettings = null,
        zone = defaultZone,
        clientsLoaded = clientsLoaded,
        timeBlocksLoaded = timeBlocksLoaded,
        appointmentsLoaded = appointmentsLoaded,
    )

    @Test(timeout = 60_000L)
    fun `aviso desfazer expired rejects late click even after ocupado turns false`() {
        val gate = CompletableDeferred<Unit>()
        var aviso by mutableStateOf<String?>("Bruno Lima bloqueado.")
        var ocupado by mutableStateOf(true)
        var desfez = 0
        var sumiu = 0

        mostrar {
            FabOuAvisoDesfazer(
                aviso = aviso,
                ocupado = ocupado,
                onDesfazer = { desfez++ },
                onSumir = { sumiu++ },
                fab = {},
                esperar = { gate.await() },
            )
        }

        // Expira enquanto ocupado ainda esta true e antes de onSumir limpar aviso.
        gate.complete(Unit)
        settle()
        assertEquals(1, sumiu)

        ocupado = false
        settle()
        val botao = clickableWithText("Desfazer")
        assertTrue(botao.config.contains(SemanticsProperties.Disabled))
        botao.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        assertEquals("nao pode chamar onDesfazer apos expirar", 0, desfez)
        aviso = null
        settle()
    }

    @Test(timeout = 60_000L)
    fun `feedback banner caps height and scrolls when message is long at 2x font`() {
        val longMessage = (1..30).joinToString(" ") { "Mensagem longa numero $it para testar rolagem." }
        mostrar(fontScale = 2f) {
            Box(Modifier.fillMaxSize()) {
                FeedbackBanner(
                    message = longMessage,
                    kind = FeedbackKind.ERROR,
                    onDismiss = {},
                )
            }
        }
        val banner = allNodes().first { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        val maxScreenBannerPx = activity.resources.displayMetrics.heightPixels * 0.45f + 2f
        assertTrue(
            "FeedbackBanner deve respeitar teto vertical (${banner.boundsInRoot.height} <= $maxScreenBannerPx)",
            banner.boundsInRoot.height <= maxScreenBannerPx,
        )
        val range = banner.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("FeedbackBanner longo precisa rolar; maxValue=${range.maxValue()}", range.maxValue() > 0f)
    }

    @Test(timeout = 60_000L)
    fun `funcionamento panel consumes back when busy and releases when idle`() {
        var busy by mutableStateOf(true)
        mostrar {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                FuncionamentoPanel(
                    db = db,
                    zone = defaultZone,
                    busy = busy,
                    execute = {},
                )
            }
        }
        assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
        busy = false
        settle()
        assertFalse(activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test(timeout = 60_000L)
    fun `cliente linha hides avatar initials from merged semantics while keeping unmerged text`() {
        val linha = ClienteLinhaModelo(
            chave = "c:andre",
            clientId = "c-1",
            conversationIds = emptyList(),
            nome = "Andre Souza",
            naoECliente = false,
            bloqueado = false,
            marcador = false,
            estado = ConversaEstado.RoboResponde,
            iniciais = "AS",
            segundaLinha = "(34) 99811-2020",
            icone = null,
            terceiraLinha = null,
            data = "Veio 28 nov",
            dataDeHoje = false,
        )
        mostrar {
            ClienteLinha(linha = linha, onClick = {})
        }
        textoSolto("AS")
        naoMostra("AS")
        assertTrue(descriptions().any { it.contains("Andre Souza") })
    }

    @Test(timeout = 60_000L)
    fun `dialog titles expose heading semantics in trocar cliente and copia`() {
        mostrar {
            TrocarClienteConfirmDialog(
                startsAtEpochMs = LocalDate.of(2026, 12, 29).atTime(10, 0).atZone(defaultZone).toInstant().toEpochMilli(),
                zone = defaultZone,
                currentClientName = "Andre",
                newClientName = "Lucas",
                enabled = true,
                onConfirm = {},
                onDismiss = {},
            )
        }
        assertTrue(
            "Trocar cliente? deve ter heading()",
            nodeWithText("Trocar cliente?").config.contains(SemanticsProperties.Heading),
        )
        fechaHarness()

        var restoreUri by mutableStateOf<Uri?>(Uri.parse("content://backup/teste.json"))
        mostrar {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                CopiaPanel(
                    busy = false,
                    actions = CopiaActions(
                        restoreUri = restoreUri,
                        onExport = {},
                        onPickBackup = {},
                        onRestoreDismiss = { restoreUri = null },
                        onRestoreConfirm = {},
                        onEraseConfirmed = {},
                    ),
                )
            }
        }
        assertTrue(
            "titulo de restaurar copia deve ter heading()",
            nodeWithText("Restaurar substitui a agenda atual. Continuar?").config.contains(SemanticsProperties.Heading),
        )
        restoreUri = null
        settle()
        clicar("Apagar todos os dados")
        assertTrue(
            "titulo de apagar dados deve ter heading()",
            nodeWithText("Apagar todos os dados?").config.contains(SemanticsProperties.Heading),
        )
    }

    @Test(timeout = 60_000L)
    fun `novo agendamento keeps time while blocks or appointments load and blocks new client save before clientsLoaded`() {
        val date = LocalDate.of(2026, 12, 29)
        val start10Ms = date.atTime(10, 0).atZone(defaultZone).toInstant().toEpochMilli()
        val end1030Ms = start10Ms + 30 * 60_000L
        agendaNowEpochMs = { date.atTime(8, 0).atZone(defaultZone).toInstant().toEpochMilli() }
        var appData by mutableStateOf(
            baseData(
                clientsLoaded = false,
                timeBlocks = listOf(TimeBlockEntity("tb-1", "p-1", start10Ms, end1030Ms, "Pausa")),
                timeBlocksLoaded = false,
                appointments = listOf(AppointmentEntity("a-blk", "c-1", "p-1", "s-1", start10Ms, end1030Ms, "CONFIRMED")),
                appointmentsLoaded = false,
            ),
        )
        val exec = OperationalExecutionState()
        val host = ScreenHost(
            busy = false,
            execute = {},
            navigate = {},
            onOpenAppointment = {},
        )
        mostrar {
            CompositionLocalProvider(
                LocalOperationalExecutionState provides exec,
                LocalStoreZoneLoaded provides true,
            ) {
                NovoAgendamentoScreen(
                    db = db,
                    data = appData,
                    host = host,
                    args = Destination.NovoAgendamento(date = date.toString(), time = "10:00", professionalId = "p-1"),
                    onBack = {},
                )
            }
        }

        // Quando os fluxos terminam sem conflito, 10:00 precisa continuar selecionado (nao foi limpo antes de carregar).
        appData = appData.copy(
            timeBlocks = emptyList(),
            timeBlocksLoaded = true,
            appointments = emptyList(),
            appointmentsLoaded = true,
        )
        settle()
        assertTrue(
            "resumo deve manter 10:00 às 10:30 apos carregar blocos e agendamentos; textos=${texts()}",
            texts().any { it.contains("10:00 às 10:30") },
        )

        // Abre dialogo de novo cliente com clientsLoaded = false e nome preenchido.
        clicar("Cadastrar novo cliente")
        assertTrue(
            "titulo Novo cliente deve ter heading()",
            nodeWithText("Novo cliente").config.contains(SemanticsProperties.Heading),
        )
        val nomeField = roots().asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.SetText) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Nome do cliente" }
                }
        } ?: error("campo 'Nome do cliente' nao encontrado; textos=${texts()}")
        val textApplied = nomeField.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Maria Nova"))
        assertTrue("campo Nome do cliente deve aceitar texto", textApplied)
        settle()
        val salvar = clickableWithText("Salvar cliente")
        val cancelar = clickableWithText("Cancelar")
        assertTrue("Salvar cliente precisa >= 48dp", salvar.heightDp() >= 48f)
        assertTrue("Cancelar precisa >= 48dp", cancelar.heightDp() >= 48f)
        assertTrue("Salvar cliente deve estar desabilitado enquanto clientsLoaded=false", salvar.config.contains(SemanticsProperties.Disabled))

        appData = appData.copy(clientsLoaded = true)
        settle()
        assertFalse(
            "Salvar cliente deve habilitar quando clientsLoaded=true e nome preenchido",
            clickableWithText("Salvar cliente").config.contains(SemanticsProperties.Disabled),
        )
    }

    @Test(timeout = 60_000L)
    fun `remarcar sheet blocks dismiss in one-frame window when executionState becomes busy and marks cancel title heading`() {
        val date = LocalDate.of(2026, 12, 29)
        val startMs = date.atTime(11, 0).atZone(defaultZone).toInstant().toEpochMilli()
        val appt = AppointmentEntity("a-1", "c-1", "p-1", "s-1", startMs, startMs + 30 * 60_000L, "CONFIRMED")
        agendaNowEpochMs = { date.atTime(8, 0).atZone(defaultZone).toInstant().toEpochMilli() }

        val exec = OperationalExecutionState()
        var dismissed = 0
        val host = ScreenHost(
            busy = false,
            execute = {},
            navigate = {},
            onOpenAppointment = {},
        )
        mostrar {
            CompositionLocalProvider(
                LocalOperationalExecutionState provides exec,
                LocalStoreZoneLoaded provides true,
            ) {
                RemarcarSheet(
                    db = db,
                    data = baseData(appointments = listOf(appt)),
                    host = host,
                    appointmentId = appt.id,
                    onDismiss = { dismissed++ },
                )
            }
        }

        // Janela de 1 quadro: exec.busy vira true antes de host.busy recompor.
        exec.onBusyChange(true)
        val sheetDialog = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull("ModalBottomSheet deve expor ComponentDialog visivel", sheetDialog)
        sheetDialog!!.onBackPressedDispatcher.onBackPressed()
        settle()
        assertEquals("podeFecharAoVivo deve impedir fechar enquanto executionState.busy=true", 0, dismissed)

        exec.onBusyChange(false)
        settle()
        clicar("Cancelar agendamento")
        assertTrue(
            "titulo Cancelar este agendamento? deve ter heading()",
            nodeWithText("Cancelar este agendamento?").config.contains(SemanticsProperties.Heading),
        )
    }
}
