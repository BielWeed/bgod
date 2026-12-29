package com.barberflow.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.clientesconversas.ClienteEditarSheet
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.ClientesVazioBloqueados
import com.barberflow.app.clientesconversas.ClientesVazioTodos
import com.barberflow.app.clientesconversas.PodeRemover
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.screens.AgendaScreen
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.InstalacaoRobotStatusSample
import com.barberflow.app.screens.NovoAgendamentoFab
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.ToggledRobotOverride
import com.barberflow.app.screens.hojeNowEpochMs
import com.barberflow.app.screens.shouldClearToggledRobot
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Testes da Fatia 2 da 0.5.84:
 * - guards de host.busy em NovoAgendamentoFab, HojeScreen, AgendaScreen, ClientesVazio e ClientesTela;
 * - preservacao de erro de folha em ClientesTela na rotacao (rememberSaveable + onErroMudou/erroPendenteAoFechar);
 * - corrida de toggledRobot por tick de poll em InstalacaoScreen;
 * - DicaDaBusca memoizada entre recomposicoes sem perder a semantica esperada.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class UiA11yBusyRotacao0584Test : ClientesTelaHarness() {
    @After
    fun restoreClocks() {
        agendaNowEpochMs = System::currentTimeMillis
        hojeNowEpochMs = System::currentTimeMillis
    }

    @Test(timeout = 60_000L)
    fun `NovoAgendamentoFab desabilitado expoe Disabled, Role Button, altura minima 56dp e ignora toque`() {
        var enabled by mutableStateOf(false)
        var clicks = 0
        mostrar {
            NovoAgendamentoFab(onClick = { clicks++ }, enabled = enabled)
        }
        val fabDesligado = nodeWithText("Novo agendamento")
        assertFalse("FAB deve ficar desabilitado quando enabled = false", fabDesligado.isEnabled())
        assertEquals(Role.Button, fabDesligado.role())
        assertTrue("FAB deve manter >= 56dp (atual: ${fabDesligado.heightDp()}dp)", fabDesligado.heightDp() >= 55.5f)
        fabDesligado.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertEquals("toque em FAB desabilitado nao deve disparar onClick", 0, clicks)

        enabled = true
        settle()
        val fabLigado = nodeWithText("Novo agendamento")
        assertTrue("FAB deve voltar a ficar habilitado", fabLigado.isEnabled())
        clicar("Novo agendamento")
        assertEquals("toque em FAB habilitado deve disparar onClick uma vez", 1, clicks)
    }

    @Test(timeout = 60_000L)
    fun `ClientesVazioTodos e ClientesVazioBloqueados desabilitam botoes e ignoram toque quando enabled = false`() {
        var trouxe = 0
        var cadastrou = 0
        var bloqueou = 0
        mostrar {
            Column {
                ClientesVazioTodos(
                    onTrazerDosContatos = { trouxe++ },
                    onCadastrarAMao = { cadastrou++ },
                    enabled = false,
                )
                ClientesVazioBloqueados(
                    onBloquearDosContatos = { bloqueou++ },
                    enabled = false,
                )
            }
        }
        for (rotulo in listOf(
            ClientesTextos.LINK_TRAZER_DOS_CONTATOS,
            ClientesTextos.BOTAO_CADASTRAR_A_MAO,
            ClientesTextos.LINK_BLOQUEAR_DOS_CONTATOS,
        )) {
            val botao = nodeWithText(rotulo)
            assertFalse("'$rotulo' deve ficar desabilitado", botao.isEnabled())
            botao.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        }
        assertEquals(listOf(0, 0, 0), listOf(trouxe, cadastrou, bloqueou))
    }

    @Test(timeout = 60_000L)
    fun `HojeScreen desabilita Ver agenda e Novo agendamento durante host busy e reabilita depois`() {
        val fixedNow = LocalDateTime.of(2026, 12, 20, 9, 10).atZone(ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli()
        hojeNowEpochMs = { fixedNow }
        var busy by mutableStateOf(true)
        val navegados = CopyOnWriteArrayList<Destination>()
        mostrar {
            HojeScreen(
                db = db,
                data = fakeAppData(),
                host = ScreenHost(
                    busy = busy,
                    execute = {},
                    navigate = { navegados += it },
                    onOpenAppointment = {},
                ),
            )
        }
        val verAgenda = nodeWithText("Ver agenda")
        val fab = nodeWithText("Novo agendamento")
        assertFalse("Ver agenda deve ficar desabilitado durante host.busy", verAgenda.isEnabled())
        assertFalse("FAB de Hoje deve ficar desabilitado durante host.busy", fab.isEnabled())
        verAgenda.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        fab.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertTrue("nenhuma navegacao deve ocorrer durante host.busy", navegados.isEmpty())

        busy = false
        settle()
        clicar("Ver agenda")
        clicar("Novo agendamento")
        assertEquals(Destination.Tab(MainTab.AGENDA), navegados.first())
        assertTrue(navegados.last() is Destination.NovoAgendamento)
    }

    @Test(timeout = 60_000L)
    fun `AgendaScreen desabilita FreeSlot e Novo agendamento durante host busy`() {
        val spZone = ZoneId.of("America/Sao_Paulo")
        val fixedNow = LocalDateTime.of(2026, 12, 20, 9, 10).atZone(spZone).toInstant().toEpochMilli()
        agendaNowEpochMs = { fixedNow }
        var busy by mutableStateOf(true)
        val navegados = CopyOnWriteArrayList<Destination>()
        val agendaData = AppData(
            services = listOf(ServiceEntity(id = "s1", name = "Corte", durationMinutes = 30, priceCents = 4000L)),
            professionals = listOf(ProfessionalEntity(id = "p1", name = "Carlos")),
            clients = emptyList(),
            appointments = emptyList(),
            workingHours = (1..7).map { day -> WorkingHoursEntity("wh-$day", "p1", day, 9 * 60, 18 * 60) },
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"),
            zone = spZone,
        )
        mostrar {
            AgendaScreen(
                db = db,
                data = agendaData,
                host = ScreenHost(
                    busy = busy,
                    execute = {},
                    navigate = { navegados += it },
                    onOpenAppointment = {},
                ),
            )
        }
        val fab = nodeWithText("Novo agendamento")
        val freeSlot = nodeWithTextOrNull("+ Agendar")
            ?: allNodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> d.contains("livre até") } }
        assertFalse("FAB de Agenda deve ficar desabilitado durante host.busy", fab.isEnabled())
        assertFalse("FreeSlot deve ficar desabilitado durante host.busy", freeSlot.isEnabled())
        freeSlot.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        fab.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        assertTrue("nenhuma navegacao deve ocorrer durante host.busy", navegados.isEmpty())

        busy = false
        settle()
        clicar("Novo agendamento")
        assertTrue(navegados.any { it is Destination.NovoAgendamento })
    }

    @Test(timeout = 60_000L)
    fun `ClientesTela bloqueia LinkContatos, FAB e toque na linha durante host busy`() {
        semear(clientes = listOf(andre), conversas = listOf(conversaAndre))
        ocupado = true
        abrirTela()
        val fab = nodeWithText(ClientesTextos.BOTAO_NOVO_CLIENTE)
        val link = nodeWithText(ClientesTextos.LINK_TRAZER_DOS_CONTATOS)
        assertFalse("FAB Novo cliente deve ficar desabilitado durante host.busy", fab.isEnabled())
        assertFalse("Link Trazer dos contatos deve ficar desabilitado durante host.busy", link.isEnabled())
        fab.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        link.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        nodeWithText("André Souza").config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        settle()
        naoMostra(ClientesTextos.BOTAO_EDITAR, ClientesTextos.EDITAR_TITULO, ClientesTextos.SALVAR_CLIENTE)
    }

    @Test(timeout = 60_000L)
    fun `ClientesTela preserva erroNaFolhaEditar na rotacao e promove erroPendenteAoFechar quando cliente some`() {
        val erroEsperado = "Não foi possível salvar. Seus dados anteriores foram preservados."
        val c = ClientEntity(id = "c-rot-1", name = "Carlos Rotacao", phone = "34999990001")
        semear(clientes = listOf(c))
        abrirTela()
        clicar("Carlos Rotacao")
        settle()
        clicar(ClientesTextos.BOTAO_EDITAR)
        settle()

        // Simula falha de gravacao dentro da folha mantendo o cliente no banco antes de girar.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_clients_update_0584 BEFORE UPDATE ON clients BEGIN SELECT RAISE(ABORT, 'falha'); END",
        )
        val campoNome = allNodes().first {
            it.config.contains(SemanticsActions.SetText) &&
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Carlos Rotacao"
        }
        campoNome.config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("Carlos Novo"))
        settle()
        clicar(ClientesTextos.SALVAR_CLIENTE)
        repeat(10) {
            Thread.sleep(25)
            settle()
        }
        assertNotNull("erro deve estar visivel na folha de edicao antes da rotacao", nodeWithTextOrNull(erroEsperado))

        // Gira a tela: erroNaFolhaEditar deve sobreviver via rememberSaveable.
        girar()
        assertNotNull("erro deve permanecer na folha apos girar", nodeWithTextOrNull(erroEsperado))

        // Agora o cliente desaparece concorrentemente do banco: a folha fecha e o erro sobe para o host.
        runBlocking {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_clients_update_0584")
            db.clientesDao().deleteClient(c.id)
        }
        dados = lerDados()
        repeat(10) {
            Thread.sleep(25)
            settle()
        }
        assertTrue(
            "erro deve ser encaminhado ao host ao fechar involuntariamente; avisos: $avisosDoTopo",
            avisosDoTopo.any { it == erroEsperado },
        )
    }

    @Test(timeout = 60_000L)
    fun `ClientesTela limpa erroNaFolhaEditar ao cancelar para nao vazar erro apos exclusao posterior`() {
        val c = ClientEntity(id = "c-cancel-1", name = "Diego Cancel", phone = "34999990002")
        semear(clientes = listOf(c))
        abrirTela()
        clicar("Diego Cancel")
        settle()
        clicar(ClientesTextos.BOTAO_EDITAR)
        settle()

        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_clients_update_cancel BEFORE UPDATE ON clients BEGIN SELECT RAISE(ABORT, 'falha'); END",
        )
        val campoNome = allNodes().first {
            it.config.contains(SemanticsActions.SetText) &&
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Diego Cancel"
        }
        campoNome.config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("Diego Novo"))
        settle()
        clicar(ClientesTextos.SALVAR_CLIENTE)
        repeat(10) {
            Thread.sleep(25)
            settle()
        }
        clicar(ClientesTextos.CANCELAR)
        settle()

        runBlocking {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_clients_update_cancel")
            db.clientesDao().deleteClient(c.id)
        }
        dados = lerDados()
        repeat(5) { settle() }
        assertTrue("nenhum erro fantasma deve vazar apos cancelar; avisos: $avisosDoTopo", avisosDoTopo.isEmpty())
    }

    @Test(timeout = 60_000L)
    fun `ClienteEditarSheet reporta erro via onErroMudou e limpa ao editar campo`() {
        val c = ClientEntity(id = "c-cb-1", name = "Eduardo Callback", phone = "34999990003")
        semear(clientes = listOf(c))
        val ultimoErro = AtomicReference<String?>("sentinela")
        mostrar {
            ClienteEditarSheet(
                cliente = c,
                clientes = listOf(c),
                nomeNoWhatsApp = null,
                conversasDoCliente = emptyList(),
                remocao = PodeRemover.Pode,
                zone = zone,
                db = db,
                acoes = acoes,
                host = ScreenHost(
                    busy = false,
                    execute = { bloco ->
                        escopoTela.launch {
                            runCatching { bloco() }
                        }
                    },
                    navigate = {},
                    onOpenAppointment = {},
                ),
                onFechar = {},
                onUsarCliente = {},
                onErroMudou = { ultimoErro.set(it) },
            )
        }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_clients_cb BEFORE UPDATE ON clients BEGIN SELECT RAISE(ABORT, 'falha'); END",
        )
        val campoNome = allNodes().first {
            it.config.contains(SemanticsActions.SetText) &&
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Eduardo Callback"
        }
        campoNome.config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("Eduardo Alterado"))
        settle()
        assertNull("editar campo deve limpar erro via onErroMudou(null)", ultimoErro.get())
        clicar(ClientesTextos.SALVAR_CLIENTE)
        repeat(10) {
            Thread.sleep(25)
            settle()
        }
        assertEquals("Não foi possível salvar. Seus dados anteriores foram preservados.", ultimoErro.get())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_clients_cb")
    }

    @Test(timeout = 60_000L)
    fun `shouldClearToggledRobot ignora poll iniciado antes do toggle e limpa apenas em tick posterior nao nulo`() {
        val stale = RobotStatus(
            licensed = true, notificationPermission = true, listenerConnected = true, operationalConsent = true, paused = true,
        )
        val fresh = stale.copy(paused = false)
        val toggle = ToggledRobotOverride(clearAfterPollSeq = 5L, status = fresh)

        assertFalse("poll iniciado antes (seq 4 <= 5) nao pode limpar toggle", shouldClearToggledRobot(InstalacaoRobotStatusSample(4L, stale), toggle))
        assertFalse("poll em voo iniciado no mesmo tick (seq 5 <= 5) nao pode limpar toggle", shouldClearToggledRobot(InstalacaoRobotStatusSample(5L, stale), toggle))
        assertFalse("poll posterior com falha (status = null) nao pode limpar toggle", shouldClearToggledRobot(InstalacaoRobotStatusSample(6L, null), toggle))
        assertTrue("poll posterior com leitura valida (seq 6 > 5) deve limpar toggle", shouldClearToggledRobot(InstalacaoRobotStatusSample(6L, fresh), toggle))
        assertFalse("sem toggle ativo retorna false", shouldClearToggledRobot(InstalacaoRobotStatusSample(7L, fresh), null))
    }

    @Test(timeout = 60_000L)
    fun `DicaDaBusca memoizada preserva texto esperado em recomposicoes nao relacionadas`() {
        var tick by mutableIntStateOf(0)
        mostrar(fontScale = 1.0f) {
            Column {
                Button(onClick = { tick++ }) { Text("Recomp $tick") }
                Box(Modifier.width(248.dp)) {
                    DicaDaBusca(texto = "Buscar por nome ou telefone", curta = "Buscar")
                }
            }
        }
        mostra("Buscar por nome ou telefone")
        clicar("Recomp 0")
        clicar("Recomp 1")
        mostra("Buscar por nome ou telefone")
    }
}
