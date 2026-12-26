package com.barberflow.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.OperationsHistoryPanel
import com.barberflow.app.agenda.RemarcarSheet
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.clientesconversas.BlocoWhatsApp
import com.barberflow.app.clientesconversas.ClienteDetalheModelo
import com.barberflow.app.clientesconversas.ClienteDetalheSheet
import com.barberflow.app.clientesconversas.ClienteLinha
import com.barberflow.app.clientesconversas.ClienteLinhaModelo
import com.barberflow.app.clientesconversas.ClientesAcoes
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.ConversaEstado
import com.barberflow.app.clientesconversas.ConversaIcone
import com.barberflow.app.clientesconversas.PontoStatus
import com.barberflow.app.clientesconversas.StatusDetalhe
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.AuditEventEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.instalacao.EstadoPasso
import com.barberflow.app.instalacao.GuiaProgressHeader
import com.barberflow.app.instalacao.InstalacaoActionRow
import com.barberflow.app.instalacao.InstalacaoCard
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.hojeNowEpochMs
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.SubHeader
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

private const val W320 = "w320dp-h640dp-xhdpi"
private const val W360 = "w360dp-h740dp-xhdpi"

/**
 * Mede com gráficos NATIVOS os cortes achados pela varredura (51927550604) e o recuo de [AoLadoOuEmbaixo]:
 * - Próximos em Hoje (360@1.0/1.3 e 320@1.0/1.3/2.0);
 * - Lista de clientes em 320dp (1.0x e 2.0x);
 * - Histórico expandido (320@2.0 e 360@2.0);
 * - Detalhe do horário com preço (320@2.0);
 * - Ficha do cliente (nome em 320@2.0 e telefone em 360@2.0);
 * - Detalhe do profissional ativo/pausado (320@2.0);
 * - Instalação, SubHeader Funcionamento e progresso da Ajuda (320@2.0);
 * - AoLadoOuEmbaixo descontando recuoEmbaixo da largura do lateral.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = W360)
class CortesVarredura0571Test : ClientesHarness() {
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
    }

    @After
    fun limpaAmbiente() {
        fechaHarness()
        escopo?.cancel()
        escopo = null
        hojeNowEpochMs = System::currentTimeMillis
        agendaNowEpochMs = System::currentTimeMillis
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

    private fun dadosHoje(): AppData {
        val s1 = ServiceEntity("s1", "Corte e barba com toalha", 40, 7_500L, true)
        val s2 = ServiceEntity("s2", "Dia do noivo completo", 90, 125_000L, true)
        val p1 = ProfessionalEntity("p1", "Rafael Oliveira", true)
        val p2 = ProfessionalEntity("p2", "Lucas Ferreira", true)
        val c1 = ClientEntity("c1", "Carlos Eduardo", "34999110001")
        val c3 = ClientEntity("c3", "+55 34 99877-1203", "34998771203")
        val a2 = AppointmentEntity("a2", "c1", "p1", "s1", ms(diaRef, 14, 0), ms(diaRef, 14, 40), "CONFIRMED", 7_500L)
        val a3 = AppointmentEntity("a3", "c3", "p2", "s2", ms(diaRef, 15, 0), ms(diaRef, 16, 30), "CONFIRMED", 125_000L)
        return AppData(
            services = listOf(s1, s2),
            professionals = listOf(p1, p2),
            clients = listOf(c1, c3),
            appointments = listOf(a2, a3),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = BotSettingsEntity(paused = true, timezone = fuso.id),
            zone = fuso,
        )
    }

    private fun medeHojeProximos(escala: Float, onde: String) {
        val banco = abreBanco()
        val dados = dadosHoje()
        mostrar(fontScale = escala) {
            HojeScreen(db = banco, data = dados, host = hostAgora())
        }
        esperar("Hoje em $onde") { texts().any { it == "Novo agendamento" } }
        acharTextoRolando("Próximos")
        listOf(
            "Carlos Eduardo",
            "Corte e barba com toalha · Rafael Oliveira",
            "+55 34 99877-1203",
            "Dia do noivo completo · Lucas Ferreira",
        ).forEach { texto ->
            confereInteiro(acharTextoRolando(texto), "$onde ($texto)")
        }
    }

    // ---- 1. HojeScreen: cartão Próximos -----------------------------------------------------------------------------

    @Test
    fun `hoje proximos em 360dp com letra 1_0x mostra nome telefone e servico inteiros`() =
        medeHojeProximos(1.0f, "Hoje Próximos 360dp 1,0x")

    @Test
    fun `hoje proximos em 360dp com letra 1_3x mostra nome telefone e servico inteiros`() =
        medeHojeProximos(1.3f, "Hoje Próximos 360dp 1,3x")

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `hoje proximos em 320dp com letra 1_0x 1_3x e 2_0x mostra nome telefone e servico inteiros`() {
        for (escala in listOf(1.0f, 1.3f, 2.0f)) {
            medeHojeProximos(escala, "Hoje Próximos 320dp ${escala}x")
            fechaHarness()
        }
    }

    // ---- 2. ClienteLinha: lista de clientes em 320dp ----------------------------------------------------------------

    private fun modeloCliente(
        nome: String,
        segunda: String? = null,
        terceira: String? = null,
        data: String? = null,
        bloqueado: Boolean = false,
    ) = ClienteLinhaModelo(
        chave = "c:$nome",
        clientId = "id:$nome",
        conversationIds = emptyList(),
        nome = nome,
        naoECliente = false,
        bloqueado = bloqueado,
        marcador = false,
        estado = if (bloqueado) ConversaEstado.Bloqueado else ConversaEstado.RoboResponde,
        iniciais = nome.split(" ").take(2).mapNotNull { it.firstOrNull()?.uppercaseChar() }.joinToString(""),
        segundaLinha = segunda,
        icone = if (bloqueado) ConversaIcone.PROIBIDO else null,
        terceiraLinha = terceira,
        data = data,
        dataDeHoje = false,
    )

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `clientes em 320dp com letra 1_0x mostra Carlos Eduardo inteiro mesmo com hora`() {
        val carlos = modeloCliente("Carlos Eduardo", segunda = "Pediu o barbeiro", data = "10:50")
        mostrar(fontScale = 1.0f) {
            Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth()) {
                ClienteLinha(carlos, onClick = {})
            }
        }
        confereInteiro(textoSolto("Carlos Eduardo"), "ClienteLinha 320dp 1,0x")
    }

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `clientes em 320dp com letra 2_0x mostra nomes sem data e subtitulo inteiros`() {
        val bruno = modeloCliente("Bruno Almeida", segunda = "Bloqueado", data = null, bloqueado = true)
        val diego = modeloCliente("Diego Santos", segunda = "(34) 99911-0004", data = null)
        val carlos = modeloCliente(
            "Carlos Eduardo",
            segunda = "Pediu o barbeiro",
            terceira = ClientesTextos.SO_VOLTA_QUANDO_DEVOLVER,
            data = "10:50",
        )
        mostrar(fontScale = 2.0f) {
            ScreenColumn {
                ClienteLinha(bruno, onClick = {})
                ClienteLinha(diego, onClick = {})
                ClienteLinha(carlos, onClick = {})
            }
        }
        confereInteiro(acharTextoRolando("Bruno Almeida"), "ClienteLinha bloqueado 320dp 2,0x")
        confereInteiro(acharTextoRolando("Diego Santos"), "ClienteLinha sem data 320dp 2,0x")
        confereInteiro(acharTextoRolando(ClientesTextos.SO_VOLTA_QUANDO_DEVOLVER), "ClienteLinha com voce 320dp 2,0x")
    }

    @Test
    fun `clientes em 360dp com nome muito longo mostra reticencias em vez de cortar sem aviso`() {
        val nomeLongo = "Francisco de Assis Oliveira Júnior de Albuquerque Sobrinho"
        val casos = listOf(
            Triple(1.0f, modeloCliente(nomeLongo, segunda = "Bloqueado", data = null, bloqueado = true), "360dp 1,0x sem data"),
            Triple(1.3f, modeloCliente(nomeLongo, segunda = "Pediu o barbeiro", data = "10:50"), "360dp 1,3x data embaixo"),
        )
        for ((escala, modelo, onde) in casos) {
            mostrar(fontScale = escala) {
                Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth()) {
                    ClienteLinha(modelo, onClick = {})
                }
            }
            val layout = layoutMedido(textoSolto(nomeLongo))
            assertTrue(
                "$onde: esperava reticências ao limitar a 2 linhas (linhas=${layout.lineCount}, ellipsized=${layout.isLineEllipsized(layout.lineCount - 1)}, overflow=${layout.hasVisualOverflow})",
                !layout.hasVisualOverflow || layout.isLineEllipsized(layout.lineCount - 1),
            )
            assertTrue(
                "$onde: esperava nome limitado com reticências em 2 linhas (linhas=${layout.lineCount})",
                layout.lineCount == 2 && layout.isLineEllipsized(1),
            )
            fechaHarness()
        }
    }

    // ---- 3. OperationsHistoryPanel: histórico expandido -------------------------------------------------------------

    private fun medeHistoricoExpandido(onde: String) {
        val banco = abreBanco()
        val agoraReal = System.currentTimeMillis()
        runBlocking {
            val dao = banco.dao()
            dao.saveSettings(BotSettingsEntity(paused = true, timezone = fuso.id))
            dao.saveService(ServiceEntity("s1", "Corte e barba com toalha", 40, 7_500L, true))
            dao.saveProfessional(ProfessionalEntity("p1", "Rafael Oliveira", true))
            dao.saveClient(ClientEntity("c1", "Carlos Eduardo", "34999110001"))
            dao.insertAppointment(AppointmentEntity("a2", "c1", "p1", "s1", ms(diaRef, 14, 0), ms(diaRef, 14, 40), "CONFIRMED", 7_500L))
            dao.insertAppointment(AppointmentEntity("a4", "c1", "p1", "s1", ms(diaRef, 17, 0), ms(diaRef, 17, 40), "CANCELLED", 7_500L))
            dao.insertAppointment(AppointmentEntity("a5", "c1", "p1", "s1", ms(diaRef.plusDays(1), 10, 0), ms(diaRef.plusDays(1), 10, 40), "CONFIRMED", 7_500L))
            dao.insertAuditEvent(AuditEventEntity("ev1", "BOOKED", "a2", agoraReal - 3_600_000L))
            dao.insertAuditEvent(AuditEventEntity("ev2", "CANCELLED", "a4", agoraReal - 1_800_000L))
            dao.insertAuditEvent(AuditEventEntity("ev3", "RESCHEDULED", "a5", agoraReal - 900_000L))
        }
        mostrar(fontScale = 2.0f) {
            ScreenColumn { OperationsHistoryPanel(db = banco) }
        }
        esperar("Histórico em $onde") { texts().any { it == "Histórico" } }
        acharTextoRolando("Histórico")
        clicar("Histórico")
        esperar("eventos expandidos em $onde") { texts().any { it == "Horário remarcado" } }
        listOf("Horário remarcado", "Horário cancelado", "Horário marcado", "Carlos Eduardo").forEach { texto ->
            confereInteiro(acharTextoRolando(texto), "$onde ($texto)")
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `historico expandido em 320dp com letra 2_0x mostra titulos e cliente inteiros`() =
        medeHistoricoExpandido("Histórico 320dp 2,0x")

    @Test
    fun `historico expandido em 360dp com letra 2_0x mostra titulos e cliente inteiros`() =
        medeHistoricoExpandido("Histórico 360dp 2,0x")

    // ---- 4. RemarcarSheet: detalhe do horário -----------------------------------------------------------------------

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `horario detalhe em 320dp com letra 2_0x mostra servico profissional e preco inteiros`() {
        val banco = abreBanco()
        val dados = dadosHoje()
        mostrar(fontScale = 2.0f) {
            RemarcarSheet(
                db = banco,
                data = dados,
                host = hostAgora(),
                appointmentId = "a2",
                onDismiss = {},
            )
        }
        val linhaDetalhe = "Corte e barba com toalha · Rafael Oliveira · R$ 75"
        esperar("detalhe do horário abriu") { texts().any { it == linhaDetalhe } }
        confereInteiro(acharTextoRolando(linhaDetalhe), "RemarcarSheet detalhe 320dp 2,0x")
    }

    // ---- 5. ClienteDetalheSheet: ficha do cliente -------------------------------------------------------------------

    private fun abreFichaCliente(nome: String, escala: Float, onde: String) {
        val banco = abreBanco()
        val detalhe = ClienteDetalheModelo(
            clientId = "c1",
            nome = nome,
            subtitulos = listOf("(34) 99911-0001"),
            podeEditar = true,
            status = StatusDetalhe(null, PontoStatus.VERDE, "Robô responde", "O robô responde este cliente.", null),
            devolverConversaId = null,
            bloquearConversaIds = emptyList(),
            desbloquearConversaIds = emptyList(),
            desbloquearPedeConfirmacao = false,
            bloquearAntes = null,
            jaTenhoConversaId = null,
            dicaSemConversa = null,
            whatsapp = BlocoWhatsApp.Nenhum,
        )
        mostrar(fontScale = escala) {
            ClienteDetalheSheet(
                detalhe = detalhe,
                candidatos = emptyList(),
                acoes = ClientesAcoes(banco),
                bindings = ConversationBindings(banco),
                host = hostAgora(),
                onFechar = {},
                onEditar = {},
                onBloqueou = { _, _ -> },
            )
        }
        esperar("ficha abriu em $onde") { texts().any { it == nome } }
        confereInteiro(textoSolto(nome), onde)
    }

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `ficha do cliente em 320dp com letra 2_0x nao parte o nome`() {
        for (nome in listOf("Carlos Eduardo", "Bruno Almeida")) {
            abreFichaCliente(nome, 2.0f, "ClienteDetalheSheet 320dp 2,0x ($nome)")
            fechaHarness()
        }
    }

    @Test
    fun `ficha do cliente em 360dp com letra 2_0x nao parte o telefone`() =
        abreFichaCliente("+55 34 99877-1203", 2.0f, "ClienteDetalheSheet 360dp 2,0x (telefone)")

    // ---- 6. BarbeariaScreen: detalhe do profissional ativo e pausado ------------------------------------------------

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `profissional detalhe em 320dp com letra 2_0x nao parte palavra em ativo e pausado`() {
        val p1 = ProfessionalEntity("p1", "Rafael Oliveira", active = true)
        val p3 = ProfessionalEntity("p3", "Tiago Mendes", active = false)
        val dados = AppData(
            services = emptyList(),
            professionals = listOf(p1, p3),
            clients = emptyList(),
            appointments = emptyList(),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = emptyList(),
            botSettings = BotSettingsEntity(paused = true, timezone = fuso.id),
            zone = fuso,
        )

        val casos = listOf(
            "Rafael Oliveira" to "Disponível para novos agendamentos.",
            "Tiago Mendes" to "Pausado para novos agendamentos. Os já marcados continuam valendo.",
        )
        for ((profissional, frase) in casos) {
            val banco = abreBanco()
            mostrar(fontScale = 2.0f) {
                BarbeariaScreen(
                    db = banco,
                    data = dados,
                    host = hostAgora(),
                    section = BarbeariaSection.EQUIPE,
                )
            }
            esperar("equipe listou $profissional") { texts().any { it == profissional } }
            acharTextoRolando(profissional)
            clicar(profissional)
            esperar("detalhe de $profissional abriu") { texts().any { it == frase } }
            confereInteiro(acharTextoRolando(frase), "Profissional detalhe 320dp 2,0x ($profissional)")
            fechaHarness()
        }
    }

    // ---- 7. Instalação, SubHeader Funcionamento e Ajuda -------------------------------------------------------------

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `instalacao funcionamento e ajuda em 320dp com letra 2_0x nao partem palavras`() {
        mostrar(fontScale = 2.0f) {
            Column(Modifier.fillMaxWidth()) {
                SubHeader("Funcionamento", onBack = {})
                ScreenColumn {
                    InstalacaoCard {
                        InstalacaoActionRow(
                            icon = Icons.Outlined.HealthAndSafety,
                            title = "Funcionamento",
                            subtitle = "Conferir se tudo está certo",
                            trailingLabel = "Atenção",
                            onClick = {},
                        )
                    }
                    GuiaProgressHeader(
                        states = listOf(
                            EstadoPasso.FEITO,
                            EstadoPasso.FEITO,
                            EstadoPasso.FEITO,
                            EstadoPasso.ATUAL,
                            EstadoPasso.FUTURO,
                        ),
                        currentStep = 4,
                        label = "3 de 5 prontos",
                    )
                }
            }
        }
        val nosFuncionamento = allUnmergedNodes().filter { no ->
            no.config.getOrNull(SemanticsProperties.Text).orEmpty().singleOrNull()?.text == "Funcionamento"
        }
        assertTrue("esperava 2 textos 'Funcionamento' (SubHeader e InstalacaoActionRow), achou ${nosFuncionamento.size}", nosFuncionamento.size == 2)
        nosFuncionamento.forEachIndexed { idx, no ->
            confereInteiro(no, "Funcionamento #$idx em 320dp 2,0x")
        }
        confereInteiro(acharTextoRolando("3 de 5 prontos"), "GuiaProgressHeader Ajuda 320dp 2,0x")
    }

    // ---- 8. AoLadoOuEmbaixo: lateral recuado não ultrapassa a borda direita -----------------------------------------

    @Test
    @Config(sdk = [34], qualifiers = W320)
    fun `ao lado ou embaixo desconta recuoEmbaixo da largura do lateral`() {
        val acao = "Ação longa que ocupa toda a largura disponível"
        mostrar(fontScale = 2.0f) {
            Box(
                Modifier
                    .width(200.dp)
                    .semantics { contentDescription = "caixa-ao-lado" },
            ) {
                AoLadoOuEmbaixo(
                    principal = { Text("Mensagem longa para forçar a ação para baixo") },
                    lateral = { Text(acao) },
                    modifier = Modifier.fillMaxWidth(),
                    vao = 12.dp,
                    vaoEmbaixo = 8.dp,
                    recuoEmbaixo = 18.dp,
                )
            }
        }
        val caixa = nodeWithDescription("caixa-ao-lado")
        val lateral = textoSolto(acao)
        val caixaDir = caixa.positionInRoot.x + caixa.size.width
        val lateralDir = lateral.positionInRoot.x + lateral.size.width
        assertTrue(
            "lateral recuado passou da borda direita: lateralDir=${lateralDir / density}dp > caixaDir=${caixaDir / density}dp",
            lateralDir <= caixaDir + 1f,
        )
    }
}
