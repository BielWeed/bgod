package com.barberflow.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.OperationsHistoryPanel
import com.barberflow.app.agenda.NovoAgendamentoScreen
import com.barberflow.app.agenda.RemarcarSheet
import com.barberflow.app.agenda.TrocarClienteStep
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.clientesconversas.ClienteLinha
import com.barberflow.app.clientesconversas.ClienteLinhaModelo
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.ConversaEstado
import com.barberflow.app.contatos.ContatosCaminho
import com.barberflow.app.contatos.ContatosPermissaoConteudo
import com.barberflow.app.contatos.ContatosPermissaoControle
import com.barberflow.app.contatos.PediuAntes
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.instalacao.EstadoPasso
import com.barberflow.app.instalacao.GuiaStepCard
import com.barberflow.app.mensagens.ExemploConversaDialog
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ClientesScreen
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.screens.hojeNowEpochMs
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.ScreenColumn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val W320 = "w320dp-h640dp-xhdpi"

/**
 * Prova com gráficos NATIVOS os cortes remanescentes de `varre1.txt` (0.5.72):
 * - BookingPickerDialog: data/hora e nome sem corte mudo em 320@2.0;
 * - RemarcarSheet: data/hora e nome sem corte em 320@2.0;
 * - Os 6 grupos de círculos fixos (GuiaComponents 1.3x e 2.0x, HojeScreen badge,
 *   ContatosPermissaoTelas 1..4, NovoAgendamentoScreen, TrocarCliente, ClienteLinha e ClientesScreen);
 * - TrocarCliente: nome longo sem corte precoce em 2 linhas;
 * - ClientesScreen: botão "Devolver ao robô" sem corte mudo em 320@2.0;
 * - ExemploConversaDialog: FilterChip com altura mínima de 48 dp.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = W320)
class CortesVarredura0572Test : ClientesHarness() {
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val diaRef: LocalDate = LocalDate.of(2031, 2, 12)
    private val agoraFixo: Long = ms(diaRef, 11, 0)
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private var db: AppDatabase? = null
    private var escopo: CoroutineScope? = null
    private var escalaAnimacaoAnterior: Float = 1f

    private fun ms(dia: LocalDate, hora: Int, minuto: Int = 0): Long =
        dia.atTime(hora, minuto).atZone(fuso).toInstant().toEpochMilli()

    @Before
    fun preparaAmbiente() {
        escalaAnimacaoAnterior = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        hojeNowEpochMs = { agoraFixo }
        agendaNowEpochMs = { agoraFixo }
        clientesNowEpochMs = { agoraFixo }
    }

    @After
    fun limpaAmbiente() {
        fechaHarness()
        escopo?.cancel()
        escopo = null
        hojeNowEpochMs = System::currentTimeMillis
        agendaNowEpochMs = System::currentTimeMillis
        clientesNowEpochMs = System::currentTimeMillis
        db?.close()
        db = null
        Settings.Global.putFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            escalaAnimacaoAnterior,
        )
    }

    private fun abreBanco(): AppDatabase {
        db?.close()
        escopo?.cancel()
        val aberto = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        aberto.openHelper.writableDatabase
        db = aberto
        escopo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return aberto
    }

    private fun hostAgora(): ScreenHost = ScreenHost(
        busy = false,
        execute = { bloco -> checkNotNull(escopo).launch { bloco() } },
        navigate = {},
        onOpenAppointment = {},
    )

    private fun esperar(oQue: String, condicao: () -> Boolean) {
        var tentativas = 0
        while (!condicao() && tentativas++ < 200) {
            Thread.sleep(25)
            settle()
        }
        assertTrue("tempo esgotado esperando: $oQue; textos: ${texts()}", condicao())
    }

    private fun acharTextoRolando(esperado: String): SemanticsNode {
        for (passo in 0 until 25) {
            val achado = allUnmergedNodes().firstOrNull { no ->
                no.config.getOrNull(SemanticsProperties.Text).orEmpty().singleOrNull()?.text == esperado
            }
            if (achado != null && achado.size.height > 0 && achado.size.width > 0) {
                return achado
            }
            val rolavel = roots().last().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height } ?: break
            val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
            if (eixo.maxValue() - eixo.value() <= 0.5f) break
            rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, maxOf(120f, rolavel.size.height * 0.5f))
            settle()
        }
        return textoSolto(esperado)
    }

    private fun modeloCliente(nome: String, iniciais: String) = ClienteLinhaModelo(
        chave = "c:$nome",
        clientId = "id:$nome",
        conversationIds = emptyList(),
        nome = nome,
        naoECliente = false,
        bloqueado = false,
        marcador = false,
        estado = ConversaEstado.RoboResponde,
        iniciais = iniciais,
        segundaLinha = "Robô responde",
        icone = null,
        terceiraLinha = null,
        data = "10:50",
        dataDeHoje = false,
    )

    // ---- 1. BookingPickerDialog: data/hora e nome sem corte em 320@2.0 ----------------------------------------------

    @Test
    fun `booking picker dialog em 320dp com letra 2_0x mostra data hora e nome inteiros`() {
        val banco = abreBanco()
        val diaFuturo = LocalDate.now(fuso).plusYears(2).withMonth(12).withDayOfMonth(25)
        val dataHora = "${diaFuturo.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))} às 14:00"
        val nomeLongo = "Francisco de Assis Oliveira Júnior de Albuquerque"
        runBlocking {
            val dao = banco.dao()
            dao.saveSettings(BotSettingsEntity(paused = true, timezone = fuso.id))
            dao.saveService(ServiceEntity("s1", "Corte e barba", 40, 7_500L, true))
            dao.saveProfessional(ProfessionalEntity("p1", "Rafael Oliveira", true))
            dao.saveClient(ClientEntity("c1", nomeLongo, "34999110001"))
            dao.insertAppointment(
                AppointmentEntity("a1", "c1", "p1", "s1", ms(diaFuturo, 14, 0), ms(diaFuturo, 14, 40), "CONFIRMED", 7_500L),
            )
        }
        mostrar(fontScale = 2.0f) {
            ScreenColumn { OperationsHistoryPanel(db = banco) }
        }
        esperar("botão Escolher horário") { texts().any { it == "Escolher horário" } }
        acharTextoRolando("Escolher horário")
        clicar("Escolher horário")
        esperar("opção do diálogo") { texts().any { it == dataHora } }
        confereInteiro(textoSolto(dataHora), "BookingPickerDialog 320dp 2,0x (data/hora)")
        confereInteiro(textoSolto(nomeLongo), "BookingPickerDialog 320dp 2,0x (nome)")
    }

    // ---- 2. RemarcarSheet: data/hora e nome sem corte em 320@2.0 ----------------------------------------------------

    @Test
    fun `remarcar sheet em 320dp com letra 2_0x mostra data hora e nome inteiros`() {
        val banco = abreBanco()
        val diaFuturo = LocalDate.of(2033, 12, 25)
        val nomeLongo = "Francisco de Assis Oliveira Júnior de Albuquerque"
        val dataHora = "Dom, 25 de dez de 2033 · 14:00 às 14:40"
        val s1 = ServiceEntity("s1", "Corte e barba", 40, 7_500L, true)
        val p1 = ProfessionalEntity("p1", "Rafael Oliveira", true)
        val c1 = ClientEntity("c1", nomeLongo, "34999110001")
        val a1 = AppointmentEntity("a1", "c1", "p1", "s1", ms(diaFuturo, 14, 0), ms(diaFuturo, 14, 40), "CONFIRMED", 7_500L)
        val dados = AppData(
            services = listOf(s1),
            professionals = listOf(p1),
            clients = listOf(c1),
            appointments = listOf(a1),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = BotSettingsEntity(paused = true, timezone = fuso.id),
            zone = fuso,
        )
        mostrar(fontScale = 2.0f) {
            RemarcarSheet(
                db = banco,
                data = dados,
                host = hostAgora(),
                appointmentId = "a1",
                onDismiss = {},
            )
        }
        esperar("RemarcarSheet abriu") { texts().any { it == nomeLongo } }
        confereInteiro(acharTextoRolando(nomeLongo), "RemarcarSheet 320dp 2,0x (nome)")
        confereInteiro(acharTextoRolando(dataHora), "RemarcarSheet 320dp 2,0x (data/hora)")
    }

    // ---- 3. GuiaComponents: círculos 28dp em 1.3x e 2.0x ------------------------------------------------------------

    @Test
    fun `guia step card em 320dp com letra 1_3x e 2_0x nao corta os numeros dos circulos`() {
        for (escala in listOf(1.3f, 2.0f)) {
            mostrar(fontScale = escala) {
                ScreenColumn {
                    GuiaStepCard(
                        number = 1,
                        title = "Passo atual",
                        explanation = "Explicação do passo atual.",
                        state = EstadoPasso.ATUAL,
                        errorMessage = null,
                        actionContent = {},
                    )
                    GuiaStepCard(
                        number = 2,
                        title = "Passo futuro aberto",
                        explanation = "Explicação visível do próximo passo.",
                        state = EstadoPasso.FUTURO,
                        errorMessage = null,
                        showFutureExplanation = true,
                        actionContent = {},
                    )
                    GuiaStepCard(
                        number = 3,
                        title = "Passo futuro compacto",
                        explanation = "Explicação oculta.",
                        state = EstadoPasso.FUTURO,
                        errorMessage = null,
                        showFutureExplanation = false,
                        actionContent = {},
                    )
                }
            }
            for (numero in listOf("1", "2", "3")) {
                confereInteiro(acharTextoRolando(numero), "GuiaStepCard 320dp ${escala}x (número $numero)")
            }
            fechaHarness()
        }
    }

    // ---- 4. HojeScreen: badge 36dp em 320@2.0 -----------------------------------------------------------------------

    @Test
    fun `hoje screen badge de conversas esperando em 320dp com letra 2_0x nao corta`() {
        val banco = abreBanco()
        val agoraReal = System.currentTimeMillis()
        val chat = "wa:" + "1".repeat(64)
        val s1 = ServiceEntity("s1", "Corte e barba", 40, 7_500L, true)
        val p1 = ProfessionalEntity("p1", "Rafael Oliveira", true)
        val c1 = ClientEntity("c1", "Carlos Eduardo", "34999110001")
        val a2 = AppointmentEntity("a2", "c1", "p1", "s1", ms(diaRef, 14, 0), ms(diaRef, 14, 40), "CONFIRMED", 7_500L)
        val a3 = AppointmentEntity("a3", "c1", "p1", "s1", ms(diaRef, 15, 0), ms(diaRef, 15, 40), "CONFIRMED", 7_500L)
        val binding = MessagingBindingEntity(chat, "Carlos Eduardo", "c1", paused = true, lastSeenAt = agoraReal, pausedAt = agoraReal)
        val session = ConversationSessionEntity(chat, "c1", "HUMAN", null, null, null, null, paused = true, updatedAt = agoraReal, bookingKey = "k-1")
        runBlocking {
            val dao = banco.dao()
            dao.saveSettings(BotSettingsEntity(paused = true, timezone = fuso.id))
            dao.saveClient(c1)
            dao.saveMessagingBinding(binding)
            dao.saveConversation(session)
        }
        val dados = AppData(
            services = listOf(s1),
            professionals = listOf(p1),
            clients = listOf(c1),
            appointments = listOf(a2, a3),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = listOf(binding),
            botSettings = BotSettingsEntity(paused = true, timezone = fuso.id),
            zone = fuso,
            conversations = listOf(session),
        )
        mostrar(fontScale = 2.0f) {
            HojeScreen(db = banco, data = dados, host = hostAgora())
        }
        esperar("cartão Conversas esperando você") { texts().any { it == "Conversas esperando você" } }
        acharTextoRolando("Conversas esperando você")
        val cartao = nodeWithText("Conversas esperando você")
        val badge = unmergedTextInside("1", cartao.boundsInRoot)
        confereInteiro(badge, "HojeScreen badge 320dp 2,0x")
    }

    // ---- 5. ContatosPermissaoTelas: círculos 32dp em 320@2.0 --------------------------------------------------------

    @Test
    fun `contatos permissao passos 1 a 4 em 320dp com letra 2_0x nao cortam`() {
        val memoria = object : PediuAntes {
            override var pediuAntes: Boolean = true
        }
        val controle = ContatosPermissaoControle(
            concedida = { false },
            podePerguntarDeNovo = { false },
            memoria = memoria,
            pedir = {},
            abrirConfiguracoes = { true },
        )
        mostrar(fontScale = 2.0f) {
            ContatosPermissaoConteudo(
                controle = controle,
                caminho = ContatosCaminho.TRAZER,
                onLiberada = {},
                onFechar = {},
            )
        }
        for (passo in listOf("1", "2", "3", "4")) {
            confereInteiro(acharTextoRolando(passo), "ContatosPermissaoTelas 320dp 2,0x (passo $passo)")
        }
    }

    // ---- 6. NovoAgendamentoScreen: círculos 36dp em 320@2.0 ---------------------------------------------------------

    @Test
    fun `novo agendamento iniciais em 320dp com letra 2_0x nao cortam`() {
        val banco = abreBanco()
        val dados = AppData(
            services = listOf(ServiceEntity("s1", "Corte", 30, 5_000L, true)),
            professionals = listOf(ProfessionalEntity("p1", "Rafael Oliveira", true)),
            clients = listOf(
                ClientEntity("c1", "Bruno Almeida", "34999110001"),
                ClientEntity("c2", "Carlos Eduardo", "34999110002"),
                ClientEntity("c3", "Diego Santos", "34999110003"),
            ),
            appointments = emptyList(),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = BotSettingsEntity(paused = true, timezone = fuso.id),
            zone = fuso,
        )
        mostrar(fontScale = 2.0f) {
            NovoAgendamentoScreen(
                db = banco,
                data = dados,
                host = hostAgora(),
                args = Destination.NovoAgendamento(),
                onBack = {},
            )
        }
        esperar("lista de clientes em NovoAgendamentoScreen") { texts().any { it == "BA" } }
        for (iniciais in listOf("BA", "CE", "DS")) {
            confereInteiro(acharTextoRolando(iniciais), "NovoAgendamentoScreen 320dp 2,0x ($iniciais)")
        }
    }

    // ---- 7. TrocarCliente: círculos 36dp e nome longo em 320@2.0 ----------------------------------------------------

    @Test
    fun `trocar cliente iniciais e nome em 320dp com letra 2_0x nao cortam`() {
        val nomeLongo = "Francisco de Assis Oliveira Júnior de Albuquerque Sobrinho"
        val clientes = listOf(
            ClientEntity("c1", nomeLongo, "34999110001"),
            ClientEntity("c2", "Bruno Almeida", "34999110002"),
            ClientEntity("c3", "Carlos Eduardo", "34999110003"),
        )
        mostrar(fontScale = 2.0f) {
            TrocarClienteStep(
                clients = clientes,
                currentClientId = "c1",
                currentClientName = nomeLongo,
                serviceName = "Corte",
                professionalName = "Rafael Oliveira",
                searchQuery = "",
                errorMessage = null,
                enabled = true,
                onSearchChange = {},
                onSelectClient = {},
                onBack = {},
            )
        }
        confereInteiro(acharTextoRolando(nomeLongo), "TrocarClienteStep 320dp 2,0x (nome longo)")
        for (iniciais in listOf("BA", "CE")) {
            confereInteiro(acharTextoRolando(iniciais), "TrocarClienteStep 320dp 2,0x ($iniciais)")
        }
    }

    // ---- 8. ClienteLinha e ClientesScreen: círculos 40dp e botão em 320@2.0 -----------------------------------------

    @Test
    fun `cliente linha iniciais em 320dp com letra 2_0x nao cortam`() {
        mostrar(fontScale = 2.0f) {
            Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth()) {
                ClienteLinha(modeloCliente("Bruno Almeida", "BA"), onClick = {})
                ClienteLinha(modeloCliente("Carlos Eduardo", "CE"), onClick = {})
                ClienteLinha(modeloCliente("Diego Santos", "DS"), onClick = {})
            }
        }
        for (iniciais in listOf("BA", "CE", "DS")) {
            confereInteiro(textoSolto(iniciais), "ClienteLinha 320dp 2,0x ($iniciais)")
        }
    }

    @Test
    fun `clientes screen esperando em 320dp com letra 2_0x nao corta iniciais nem botao`() {
        val banco = abreBanco()
        val chat = "wa:" + "a".repeat(64)
        val bruno = ClientEntity("c1", "Bruno Almeida", "34999110001", nameConfirmed = true)
        val binding = MessagingBindingEntity(chat, "Bruno Almeida", "c1", paused = false, lastSeenAt = agoraFixo)
        val session = ConversationSessionEntity(chat, "c1", "HUMAN", null, null, null, null, paused = false, updatedAt = agoraFixo, bookingKey = "k-$chat")
        runBlocking {
            val dao = banco.dao()
            dao.saveSettings(BotSettingsEntity(paused = true, timezone = fuso.id))
            dao.saveClient(bruno)
            dao.saveMessagingBinding(binding)
            dao.saveConversation(session)
        }
        val dados = AppData(
            services = emptyList(),
            professionals = emptyList(),
            clients = listOf(bruno),
            appointments = emptyList(),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = listOf(binding),
            botSettings = BotSettingsEntity(paused = true, timezone = fuso.id),
            zone = fuso,
            conversations = listOf(session),
        )
        mostrar(fontScale = 2.0f) {
            ClientesScreen(db = banco, data = dados, host = hostAgora())
        }
        esperar("cartão esperando barbeiro") { texts().any { it == ClientesTextos.BOTAO_DEVOLVER } }
        confereInteiro(acharTextoRolando("BA"), "ClientesScreen 320dp 2,0x (BA)")
        confereInteiro(acharTextoRolando(ClientesTextos.BOTAO_DEVOLVER), "ClientesScreen botão Devolver ao robô 320dp 2,0x")
    }

    // ---- 9. ExemploConversaDialog: área de toque mínima 48dp nos FilterChips ----------------------------------------

    @Test
    fun `exemplo conversa dialog chips de estilo tem altura minima de 48dp`() {
        mostrar(fontScale = 1.0f) {
            ExemploConversaDialog(
                initialStylePresetId = "PADRAO",
                busy = false,
                onUseStyle = {},
                onDismiss = {},
            )
        }
        esperar("chip Padrão") { texts().any { it == "Padrão" } }
        val chip = clickableWithText("Padrão")
        assertTrue(
            "esperava chip 'Padrão' com altura >= 48dp, mas mediu ${chip.heightDp()}dp",
            chip.heightDp() >= 48f - 0.5f,
        )
    }
}
