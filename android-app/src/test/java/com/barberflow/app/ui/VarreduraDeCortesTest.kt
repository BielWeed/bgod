package com.barberflow.app.ui

import android.content.pm.PackageManager
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.contatos.ContatosPermissaoPrefs
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.AuditEventEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.screens.barbeariaNowEpochMs
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.screens.hojeNowEpochMs
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.LocalDate
import java.time.ZoneId

private const val W320 = "w320dp-h640dp-xhdpi"
private const val W360 = "w360dp-h740dp-xhdpi"

/** MEDIÇÃO, não entra no aplicativo: abre cada tela e imprime todo texto com reticências, linha cortada ou palavra partida. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = W320)
class VarreduraDeCortesTest : ShellHarness() {
    override val semAnimacao = true

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val hoje: LocalDate = LocalDate.now(fuso)
    // 11:00 no dia atual: garante horário passado (09:00) e próximos horários hoje (14:00, 15:00) em qualquer hora do CI.
    private val agoraFixo: Long = ms(hoje, 11, 0)
    private val agoraReal: Long = System.currentTimeMillis()
    private var onde = ""
    private val vistos = mutableSetOf<String>()

    private fun ms(dia: LocalDate, hora: Int, minuto: Int = 0): Long =
        dia.atTime(hora, minuto).atZone(fuso).toInstant().toEpochMilli()

    @Before
    fun dados() = runBlocking<Unit> {
        hojeNowEpochMs = { agoraFixo }
        agendaNowEpochMs = { agoraFixo }
        clientesNowEpochMs = { agoraFixo }
        barbeariaNowEpochMs = { agoraFixo }
        limpaPermissaoContatos()

        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = true, timezone = fuso.id))

        // 3 serviços: um de 24 letras, um com preço R$ 1.250,00 e um inativo.
        dao.saveService(ServiceEntity(id = "s1", name = "Corte e barba com toalha", durationMinutes = 40, priceCents = 7_500L, active = true))
        dao.saveService(ServiceEntity(id = "s2", name = "Dia do noivo completo", durationMinutes = 90, priceCents = 125_000L, active = true))
        dao.saveService(ServiceEntity(id = "s3", name = "Luzes platinadas", durationMinutes = 60, priceCents = 14_000L, active = false))

        // 3 profissionais (um pausado), jornadas e folga futura.
        dao.saveProfessional(ProfessionalEntity(id = "p1", name = "Rafael Oliveira", active = true))
        dao.saveProfessional(ProfessionalEntity(id = "p2", name = "Lucas Ferreira", active = true))
        dao.saveProfessional(ProfessionalEntity(id = "p3", name = "Tiago Mendes", active = false))
        for (dia in 1..7) {
            dao.saveWorkingHours(WorkingHoursEntity("wh-p1-$dia", "p1", dia, startMinute = 540, endMinute = 1140))
        }
        for (dia in 1..6) {
            dao.saveWorkingHours(WorkingHoursEntity("wh-p2-$dia", "p2", dia, startMinute = 540, endMinute = 1080))
        }
        val folgaInicio = hoje.plusDays(3).atStartOfDay(fuso).toInstant().toEpochMilli()
        val folgaFim = hoje.plusDays(4).atStartOfDay(fuso).toInstant().toEpochMilli()
        dao.saveTimeBlock(TimeBlockEntity("tb1", "p1", folgaInicio, folgaFim, "Folga — dia inteiro"))

        // 4 clientes: esperando o barbeiro, bloqueado, sem nome só com telefone e sem horários (removível).
        dao.saveClient(ClientEntity(id = "c1", name = "Carlos Eduardo", phone = "34999110001"))
        dao.saveClient(ClientEntity(id = "c2", name = "Bruno Almeida", phone = "34999110002"))
        dao.saveClient(ClientEntity(id = "c3", name = "+55 34 99877-1203", phone = "34998771203"))
        dao.saveClient(ClientEntity(id = "c4", name = "Diego Santos", phone = "34999110004"))

        // Conversa esperando o barbeiro (c1) e conversa bloqueada (c2).
        dao.saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = "wa:carlos",
                displayLabel = "Carlos Eduardo",
                clientId = "c1",
                paused = false,
                lastSeenAt = agoraFixo - 600_000L,
                automationSince = agoraFixo - 3_600_000L,
                blocked = false,
                invalidStreak = 0,
                pausedAt = 0L,
            ),
        )
        dao.saveConversation(
            ConversationSessionEntity(
                conversationId = "wa:carlos",
                clientId = "c1",
                step = "HUMAN",
                service = null,
                professional = null,
                date = null,
                time = null,
                paused = false,
                updatedAt = agoraFixo - 600_000L,
                bookingKey = "varre-espera",
            ),
        )
        dao.saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = "wa:bruno",
                displayLabel = "Bruno Almeida",
                clientId = "c2",
                paused = true,
                lastSeenAt = agoraFixo - 7_200_000L,
                blocked = true,
            ),
        )

        // Horários hoje (já passado, confirmado próximo, confirmado R$ 1.250 e cancelado) e nos próximos dias.
        val amanha10 = ms(hoje.plusDays(1), 10, 0)
        dao.insertAppointment(AppointmentEntity("a1", "c3", "p1", "s1", ms(hoje, 9, 0), ms(hoje, 9, 40), "CONFIRMED", 7_500L))
        dao.insertAppointment(AppointmentEntity("a2", "c1", "p1", "s1", ms(hoje, 14, 0), ms(hoje, 14, 40), "CONFIRMED", 7_500L))
        dao.insertAppointment(AppointmentEntity("a3", "c3", "p2", "s2", ms(hoje, 15, 0), ms(hoje, 16, 30), "CONFIRMED", 125_000L))
        dao.insertAppointment(AppointmentEntity("a4", "c1", "p1", "s1", ms(hoje, 17, 0), ms(hoje, 17, 40), "CANCELLED", 7_500L))
        dao.insertAppointment(AppointmentEntity("a5", "c1", "p1", "s1", amanha10, ms(hoje.plusDays(1), 10, 40), "CONFIRMED", 7_500L))
        dao.insertAppointment(AppointmentEntity("a6", "c3", "p2", "s2", ms(hoje.plusDays(2), 14, 0), ms(hoje.plusDays(2), 15, 30), "CONFIRMED", 125_000L))

        // Um lembrete pendente no horário futuro de amanhã (sempre futuro mesmo para o relógio real de OperationsHistoryPanel).
        dao.insertReminder(
            ReminderEntity(
                id = "lem1",
                appointmentId = "a5",
                dueAtEpochMs = amanha10 - 3_600_000L,
                status = "PENDING",
                requestKey = "varre:a5",
                appointmentStartsAtEpochMs = amanha10,
            ),
        )
        dao.insertAuditEvent(AuditEventEntity("ev1", "BOOKED", "a2", agoraReal - 3_600_000L))
        dao.insertAuditEvent(AuditEventEntity("ev2", "CANCELLED", "a4", agoraReal - 1_800_000L))
        dao.insertAuditEvent(AuditEventEntity("ev3", "RESCHEDULED", "a5", agoraReal - 900_000L))
    }

    @After
    fun limpaEstado() {
        hojeNowEpochMs = System::currentTimeMillis
        agendaNowEpochMs = System::currentTimeMillis
        clientesNowEpochMs = System::currentTimeMillis
        barbeariaNowEpochMs = System::currentTimeMillis
        limpaPermissaoContatos()
    }

    private fun limpaPermissaoContatos() {
        ContatosPermissaoPrefs(RuntimeEnvironment.getApplication()).pediuAntes = false
    }

    // ---- Leitura ----

    @OptIn(InternalComposeUiApi::class)
    private fun janela(): SemanticsNode {
        val aberta = checkNotNull(controller).get()
        val views = listOf(aberta.window.decorView) + ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return views.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.last().semanticsOwner.unmergedRootSemanticsNode
    }

    private fun leTela() {
        val raiz = janela()
        for (no in raiz.walk()) {
            val texto = no.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text ?: continue
            val saida = mutableListOf<TextLayoutResult>()
            no.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(saida)
            val l = saida.firstOrNull() ?: continue
            val linhas = 0 until l.lineCount
            val maior = linhas.maxOfOrNull { l.getLineRight(it) - l.getLineLeft(it) } ?: 0f
            val motivos = mutableListOf<String>()
            if (linhas.any { l.isLineEllipsized(it) }) motivos += "RETICENCIAS"
            if (l.didOverflowHeight) motivos += "ALTURA"
            if (maior > l.size.width + 1f) motivos += "LARGURA"
            if (l.lineCount > 0 && l.getLineEnd(l.lineCount - 1) < texto.length) motivos += "FIM"
            for (i in 0 until l.lineCount - 1) {
                val f = l.getLineEnd(i)
                if (f in 1 until texto.length) {
                    val a = texto[f - 1]
                    val b = texto[f]
                    if ((a.isLetterOrDigit() && b.isLetterOrDigit()) || (a.isDigit() && b in ":,.") || (a in ":,." && b.isDigit())) motivos += "PARTIDA@$f"
                }
            }
            if (no.positionInRoot.x + no.size.width > raiz.size.width + 1f || no.positionInRoot.x < -1f) motivos += "FORA"
            val chave = "$onde|$texto"
            if (motivos.isNotEmpty() && vistos.add(chave)) {
                println("VARRE|$onde|${motivos.distinct().take(4).joinToString("+")}|linhas=${l.lineCount}|caixa=${l.size.width}x${l.size.height}|maior=${maior.toInt()}|${texto.replace('\n', ' ').take(90)}")
            }
        }
    }

    private fun varre(tela: String) {
        val base = onde
        onde = "$base $tela"
        var passos = 0
        repeat(2) { settle() }
        while (passos++ < 25) {
            leTela()
            val rolavel = janela().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height } ?: break
            val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
            if (eixo.maxValue() - eixo.value() <= 0.5f) break
            rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, rolavel.size.height * 0.6f)
            settle()
        }
        if (tela == "hoje") println("VARRE|$onde|TEXTOS|${texts(checkNotNull(controller).get())}")
        println("VARRE|$onde|FIM DA TELA|passos=$passos|textos=${janela().walk().count { it.config.contains(SemanticsProperties.Text) }}")
        onde = base
    }

    private fun passo(nome: String, estado: AppNavigationState?, abre: (ShellTestActivity) -> Unit = {}) {
        try {
            val tela = relaunch(estado)
            repeat(12) { Thread.sleep(25); settle() }
            abre(tela)
            repeat(12) { Thread.sleep(25); settle() }
            varre(nome)
        } catch (falha: Throwable) {
            println("VARRE|$onde $nome|NAO ABRIU|${falha.message?.take(300)}")
        }
    }

    private fun ShellTestActivity.botoesCom(rotulo: String): List<SemanticsNode> =
        roots(this).asReversed().firstNotNullOfOrNull { raiz ->
            raiz.walk().filter { no ->
                no.config.contains(SemanticsActions.OnClick) &&
                    !no.config.contains(SemanticsProperties.Disabled) &&
                    no.walk().any { filho -> filho.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == rotulo } }
            }.toList().takeIf { it.isNotEmpty() }
        }.orEmpty()

    /** Rola até existir um botão habilitado com [rotulo] e toca nele ([ultimo] escolhe o último na janela do topo). */
    private fun ShellTestActivity.vai(rotulo: String, ultimo: Boolean = false) {
        var rolou = 0
        for (tentativa in 0 until 40) {
            val achados = botoesCom(rotulo)
            val alvo = if (ultimo) achados.lastOrNull() else achados.firstOrNull()
            if (alvo != null) {
                val ok = alvo.config[SemanticsActions.OnClick].action?.invoke() == true
                check(ok) { "o botão '$rotulo' recusou o toque" }
                repeat(3) { settle() }
                return
            }
            if (tentativa < 8) {
                Thread.sleep(25)
                settle()
                continue
            }
            val rolavel = janela().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) && it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height }
            if (rolavel != null && rolou++ < 20) {
                val eixo = rolavel.config[SemanticsProperties.VerticalScrollAxisRange]
                if (eixo.maxValue() - eixo.value() > 0.5f) {
                    rolavel.config[SemanticsActions.ScrollBy].action?.invoke(0f, rolavel.size.height * 0.5f)
                    settle()
                    continue
                }
            }
            Thread.sleep(25)
            settle()
        }
        error("sem '$rotulo'; tem ${texts(this).take(40)}")
    }

    private fun ShellTestActivity.tentaVai(rotulo: String) {
        botoesCom(rotulo).firstOrNull()?.config?.get(SemanticsActions.OnClick)?.action?.invoke()
        repeat(2) { settle() }
    }

    @Suppress("DEPRECATION")
    private fun ShellTestActivity.negarPermissaoContatos(botao: String) {
        vai(botao)
        val pedido = checkNotNull(shadowOf(this).lastRequestedPermission) { "sem pedido de permissão ao tocar em '$botao'" }
        onRequestPermissionsResult(pedido.requestCode, pedido.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        repeat(4) { settle() }
    }

    private fun aba(aba: MainTab) = AppNavigationState(destination = Destination.Tab(aba))

    private fun preparaMedicao(escala: Float) {
        val largura = RuntimeEnvironment.getApplication().resources.configuration.screenWidthDp
        onde = "$largura@$escala"
        ShellTestActivity.fontScale = escala
    }

    /** Parte 1 (30 telas): Hoje, Agenda (Dia/Semana), Novo agendamento, detalhe/remarcação/troca, Clientes e Contatos. */
    private fun medeParte1(escala: Float) {
        preparaMedicao(escala)
        val novoAgendamento = AppNavigationState(
            destination = Destination.NovoAgendamento(date = hoje.toString(), professionalId = "p1"),
        )

        passo("hoje", null)
        passo("agenda dia", aba(MainTab.AGENDA))
        passo("agenda dia profissional", aba(MainTab.AGENDA)) { it.vai("Rafael Oliveira") }
        passo("agenda semana", aba(MainTab.AGENDA)) { it.vai("Semana") }
        passo("novo agendamento", novoAgendamento)
        passo("novo agendamento horarios", novoAgendamento) {
            it.vai("Carlos Eduardo")
            it.vai("Corte e barba com toalha · 40 min · R$ 75")
        }
        passo("novo agendamento cliente", novoAgendamento) { it.vai("Cadastrar novo cliente") }
        passo("horario detalhe", aba(MainTab.AGENDA)) { it.vai("Carlos Eduardo") }
        passo("horario remarcar", aba(MainTab.AGENDA)) {
            it.vai("Carlos Eduardo")
            it.vai("Remarcar horário")
        }
        passo("horario trocar cliente", aba(MainTab.AGENDA)) {
            it.vai("Carlos Eduardo")
            it.vai("Trocar cliente")
        }
        passo("confirmar trocar cliente", aba(MainTab.AGENDA)) {
            it.vai("Carlos Eduardo")
            it.vai("Trocar cliente")
            it.vai("Diego Santos")
        }
        passo("confirmar cancelar horario", aba(MainTab.AGENDA)) {
            it.vai("Carlos Eduardo")
            it.vai("Cancelar agendamento")
        }

        passo("clientes todos", aba(MainTab.CLIENTES))
        passo("clientes com voce", AppNavigationState().openClientesComVoce())
        passo("clientes bloqueados", aba(MainTab.CLIENTES)) { it.vai("Bloqueados") }
        passo("cliente ficha esperando", aba(MainTab.CLIENTES)) { it.vai("Carlos Eduardo") }
        passo("confirmar bloquear cliente", aba(MainTab.CLIENTES)) {
            it.vai("Carlos Eduardo")
            it.vai("Bloquear")
        }
        passo("cliente corrigir conversa", aba(MainTab.CLIENTES)) {
            it.vai("Carlos Eduardo")
            it.vai("Corrigir")
        }
        passo("cliente escolher outro", aba(MainTab.CLIENTES)) {
            it.vai("Carlos Eduardo")
            it.vai("Corrigir")
            it.vai("É outro cliente")
        }
        passo("confirmar separar conversa", aba(MainTab.CLIENTES)) {
            it.vai("Carlos Eduardo")
            it.vai("Corrigir")
            it.vai("Separar de Carlos Eduardo")
        }
        passo("cliente ficha bloqueado", aba(MainTab.CLIENTES)) {
            it.vai("Bloqueados")
            it.vai("Bruno Almeida")
        }
        passo("cliente ficha telefone", aba(MainTab.CLIENTES)) { it.vai("+55 34 99877-1203") }
        passo("cliente editar com horario", aba(MainTab.CLIENTES)) {
            it.vai("Carlos Eduardo")
            it.vai("Editar")
        }
        passo("cliente editar removivel", aba(MainTab.CLIENTES)) {
            it.vai("Diego Santos")
            it.vai("Editar")
        }
        passo("confirmar remover cliente", aba(MainTab.CLIENTES)) {
            it.vai("Diego Santos")
            it.vai("Editar")
            it.vai("Remover cliente")
        }
        passo("cliente novo", aba(MainTab.CLIENTES)) { it.vai("Novo cliente") }

        passo("contatos trazer", aba(MainTab.CLIENTES)) {
            limpaPermissaoContatos()
            it.vai("Trazer dos contatos")
        }
        passo("contatos bloquear", aba(MainTab.CLIENTES)) {
            limpaPermissaoContatos()
            it.vai("Bloqueados")
            it.vai("Bloquear dos contatos")
        }
        passo("contatos negou uma vez", aba(MainTab.CLIENTES)) {
            limpaPermissaoContatos()
            it.vai("Trazer dos contatos")
            it.negarPermissaoContatos("Continuar")
        }
        passo("contatos negou de vez", aba(MainTab.CLIENTES)) {
            limpaPermissaoContatos()
            it.vai("Trazer dos contatos")
            it.negarPermissaoContatos("Continuar")
            it.negarPermissaoContatos("Tentar de novo")
        }
    }

    /** Parte 2 (31 telas): Barbearia (serviços, equipe, jornada, folga), Instalação, todos os InstallItem e guias. */
    private fun medeParte2(escala: Float) {
        preparaMedicao(escala)

        passo("barbearia", AppNavigationState().openBarbearia(BarbeariaSection.SERVICOS))
        passo("barbearia equipe", AppNavigationState().openBarbearia(BarbeariaSection.EQUIPE))
        passo("novo servico", aba(MainTab.BARBEARIA)) { it.vai("+ Adicionar") }
        passo("editar servico", aba(MainTab.BARBEARIA)) { it.vai("Corte e barba com toalha") }
        passo("editar servico preco alto", aba(MainTab.BARBEARIA)) { it.vai("Dia do noivo completo") }
        passo("editar servico inativo", aba(MainTab.BARBEARIA)) { it.vai("Luzes platinadas") }
        passo("confirmar desativar servico", aba(MainTab.BARBEARIA)) {
            it.vai("Corte e barba com toalha")
            it.vai("Serviço ativo")
        }
        passo("novo profissional", aba(MainTab.BARBEARIA)) { it.vai("+ Adicionar", ultimo = true) }
        passo("profissional detalhe jornada", aba(MainTab.BARBEARIA)) { it.vai("Rafael Oliveira") }
        passo("profissional detalhe folga", aba(MainTab.BARBEARIA)) {
            it.vai("Rafael Oliveira")
            it.vai("Folgas e bloqueios")
        }
        passo("profissional pausado", aba(MainTab.BARBEARIA)) { it.vai("Tiago Mendes") }
        passo("confirmar desativar profissional", aba(MainTab.BARBEARIA)) {
            it.vai("Rafael Oliveira")
            it.vai("Aceita novas reservas")
        }
        passo("confirmar remover jornada", aba(MainTab.BARBEARIA)) {
            it.vai("Rafael Oliveira")
            it.vai("Remover")
        }
        passo("confirmar remover folga", aba(MainTab.BARBEARIA)) {
            it.vai("Rafael Oliveira")
            it.vai("Folgas e bloqueios")
            it.vai("Remover bloqueio")
        }

        passo("instalacao", AppNavigationState(destination = Destination.Instalacao))
        for (item in InstallItem.entries) {
            passo(item.label, AppNavigationState(destination = Destination.InstalacaoItem(item)))
        }
        passo("mensagens exemplo", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.MENSAGENS))) {
            it.vai("Ver exemplo")
            it.tentaVai("Mostrar tudo")
        }
        passo("mensagens mais opcoes", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.MENSAGENS))) {
            it.vai("Mais opções")
        }
        passo("funcionamento suporte", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO))) {
            it.vai("Ferramentas de suporte")
        }
        passo("historico expandido", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.HISTORICO))) {
            it.vai("Histórico")
        }
        passo("historico escolher horario", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.HISTORICO))) {
            it.vai("Escolher horário")
        }
        passo("confirmar cancelar lembrete", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.HISTORICO))) {
            it.vai("Cancelar")
        }
        passo("confirmar apagar dados", AppNavigationState(destination = Destination.InstalacaoItem(InstallItem.COPIA))) {
            it.vai("Apagar todos os dados")
        }
        passo("bateria", AppNavigationState(destination = Destination.Bateria))
        // Passo 1 do RoboGuia não exibe CircularProgressIndicator (só aparece no passo 3 / CONFERINDO_ATIVACAO).
        passo("robo guia", AppNavigationState(destination = Destination.RoboGuia))
    }

    @Test fun `mede 320 em 1x parte 1`() = medeParte1(1f)

    @Test fun `mede 320 em 1x parte 2`() = medeParte2(1f)

    @Test fun `mede 320 em 1_3x parte 1`() = medeParte1(1.3f)

    @Test fun `mede 320 em 1_3x parte 2`() = medeParte2(1.3f)

    @Test fun `mede 320 em 2x parte 1`() = medeParte1(2f)

    @Test fun `mede 320 em 2x parte 2`() = medeParte2(2f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 1x parte 1`() = medeParte1(1f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 1x parte 2`() = medeParte2(1f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 1_3x parte 1`() = medeParte1(1.3f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 1_3x parte 2`() = medeParte2(1.3f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 2x parte 1`() = medeParte1(2f)

    @Test @Config(sdk = [34], qualifiers = W360) fun `mede 360 em 2x parte 2`() = medeParte2(2f)
}
