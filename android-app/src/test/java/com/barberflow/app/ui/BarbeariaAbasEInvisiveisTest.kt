package com.barberflow.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.scheduleBlockRange
import com.barberflow.app.screens.barbeariaNowEpochMs
import com.barberflow.app.screens.limitCatalogName
import com.barberflow.app.screens.sanitizeCatalogName
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.MainTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Testes separados de [BarbeariaDefectsTest] para respeitar o teto de 44 testes do
 * [FreshSandboxRunner]: caracteres invisíveis em nomes do catálogo e troca de aba durante `busy`.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class BarbeariaAbasEInvisiveisTest : ShellHarness() {
    override val semAnimacao = true

    @Test
    fun `invisible characters are rejected or normalized as duplicates in service and professional names`() {
        assertEquals("", limitCatalogName("\u200B"))
        assertEquals("Corte", limitCatalogName("Corte\u200B"))
        assertEquals("Corte", limitCatalogName("\u200B".repeat(120) + "Corte"))
        assertEquals("Corte 👨‍🦰", limitCatalogName("Corte 👨‍🦰"))
        assertEquals("", sanitizeCatalogName("\u200B"))
        assertEquals("", sanitizeCatalogName("\u200D"))
        assertEquals("Corte", sanitizeCatalogName("\u200DCorte"))
        assertEquals("Corte", sanitizeCatalogName("\u200D".repeat(120) + "Corte"))
        assertEquals("Corte", sanitizeCatalogName("Corte\u200B"))
        assertEquals("Corte", sanitizeCatalogName("Corte\u200D"))
        assertEquals("Corte 👨‍🦰", sanitizeCatalogName("Corte 👨‍🦰"))

        runBlocking {
            db.dao().saveService(ServiceEntity("s-corte", "Corte", 30, 3_500L, active = true))
            db.dao().saveProfessional(ProfessionalEntity("p-joao", "João", active = true))
        }

        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
        activity.shows("Serviços", "Equipe", "Corte", "João")

        // 1) Serviço só com ZWSP ou ZWJ é recusado como vazio; "Corte\u200B" é barrado como duplicata.
        activity.click("+ Adicionar")
        activity.shows("Novo serviço", "Adicionar serviço")
        activity.setText("Nome do serviço", "\u200B")
        assertEquals("", activity.editableText("Nome do serviço"))
        activity.click("Adicionar serviço")
        activity.shows("Informe o nome do serviço.")
        activity.setText("Nome do serviço", "\u200D")
        activity.click("Adicionar serviço")
        activity.shows("Informe o nome do serviço.")
        activity.click("Cancelar")
        activity.doesNotShow("Sair sem salvar?", "Novo serviço")

        activity.click("+ Adicionar")
        activity.shows("Novo serviço", "Adicionar serviço")
        activity.setText("Nome do serviço", "Corte\u200B")
        assertEquals("Corte", activity.editableText("Nome do serviço"))
        activity.click("Adicionar serviço")
        activity.shows("Já existe um serviço com esse nome.")
        activity.click("Cancelar")
        activity.shows("Sair sem salvar?")
        activity.click("Sair sem salvar")
        assertEquals(1, runBlocking { db.dao().services().first().size })

        // 2) Profissional só com ZWSP ou ZWJ é recusado; "João\u200B" é barrado como duplicata.
        activity.clickLast("+ Adicionar")
        activity.shows("Novo profissional", "Adicionar profissional")
        activity.setText("Nome do profissional", "\u200B")
        assertEquals("", activity.editableText("Nome do profissional"))
        activity.click("Adicionar profissional")
        activity.shows("Informe o nome do profissional.")
        activity.setText("Nome do profissional", "\u200D")
        activity.click("Adicionar profissional")
        activity.shows("Informe o nome do profissional.")
        activity.click("Cancelar")
        activity.doesNotShow("Sair sem salvar?", "Novo profissional")

        activity.clickLast("+ Adicionar")
        activity.shows("Novo profissional", "Adicionar profissional")
        activity.setText("Nome do profissional", "João\u200B")
        assertEquals("João", activity.editableText("Nome do profissional"))
        activity.click("Adicionar profissional")
        activity.shows("Já existe um profissional com esse nome.")
        activity.click("Cancelar")
        activity.shows("Sair sem salvar?")
        activity.click("Sair sem salvar")
        assertEquals(1, runBlocking { db.dao().professionals().first().size })
    }

    @Test
    fun `switching tab while checking working hours removal conflict warns QUESTION_LOST_NOTICE without opening dialog`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val monday = LocalDate.of(2031, 5, 19)
        val fakeNow = LocalDateTime.of(monday, LocalTime.of(8, 0)).atZone(zone).toInstant().toEpochMilli()
        val apptStart = LocalDateTime.of(monday, LocalTime.of(10, 0)).atZone(zone).toInstant().toEpochMilli()
        val segurarContagem = AtomicBoolean(false)
        val contando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        agendaNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurarContagem.compareAndSet(true, false)) {
                contando.countDown()
                soltar.segura()
            }
            fakeNow
        }
        try {
            runBlocking {
                db.dao().saveProfessional(ProfessionalEntity("p-rem-tab", "Cláudio Rezende", active = true))
                db.dao().saveService(ServiceEntity("s-rem-tab", "Corte navalhado", 30, 4_500L, active = true))
                db.dao().saveClient(ClientEntity("c-rem-tab", "Fábio Nogueira", "34994445566"))
                db.dao().saveWorkingHours(WorkingHoursEntity("w-rem-tab-seg", "p-rem-tab", 1, 9 * 60, 18 * 60))
                db.dao().saveWorkingHours(WorkingHoursEntity("w-rem-tab-ter", "p-rem-tab", 2, 9 * 60, 18 * 60))
                db.dao().insertAppointment(
                    AppointmentEntity("a-rem-tab", "c-rem-tab", "p-rem-tab", "s-rem-tab", apptStart, apptStart + 1_800_000L, "CONFIRMED"),
                )
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
            activity.shows("Cláudio Rezende")
            activity.click("Cláudio Rezende")
            activity.shows("Segunda-feira", "09:00–18:00", "Remover")

            try {
                segurarContagem.set(true)
                activity.click("Remover")
                assertTrue("esperava a contagem da remoção entrar na transação", contando.await(10, TimeUnit.SECONDS))
                activity.click("Agenda")
                activity.shows("Dia", "Semana")
            } finally {
                soltar.countDown()
            }

            activity.shows(QUESTION_LOST_NOTICE)
            assertEquals(
                "expediente não pode ter sido removido após troca de aba",
                listOf("w-rem-tab-seg", "w-rem-tab-ter"),
                runBlocking { db.dao().allWorkingHours().filter { it.professionalId == "p-rem-tab" }.map { it.id }.sorted() },
            )
            activity.click("Barbearia")
            activity.shows("Segunda-feira", "09:00–18:00")
            activity.doesNotShow("Remover horário?", "Confirmar remoção")
        } finally {
            soltar.countDown()
            agendaNowEpochMs = System::currentTimeMillis
        }
    }

    @Test
    fun `switching tab while checking schedule draft conflict warns QUESTION_LOST_NOTICE without opening dialog`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val monday = LocalDate.of(2031, 5, 19)
        val fakeNow = LocalDateTime.of(monday, LocalTime.of(8, 0)).atZone(zone).toInstant().toEpochMilli()
        val apptStart = LocalDateTime.of(monday, LocalTime.of(12, 15)).atZone(zone).toInstant().toEpochMilli()
        val segurarJornada = AtomicBoolean(false)
        val gravando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        agendaNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurarJornada.compareAndSet(true, false)) {
                gravando.countDown()
                soltar.segura()
            }
            fakeNow
        }
        try {
            runBlocking {
                db.dao().saveProfessional(ProfessionalEntity("p-jorn-tab", "Henrique Bastos", active = true))
                db.dao().saveService(ServiceEntity("s-jorn-tab", "Corte clássico", 30, 4_500L, active = true))
                db.dao().saveClient(ClientEntity("c-jorn-tab", "Rômulo Dias", "34992223344"))
                db.dao().saveWorkingHours(WorkingHoursEntity("w-jorn-tab", "p-jorn-tab", 1, 9 * 60, 18 * 60))
                db.dao().insertAppointment(
                    AppointmentEntity("a-jorn-tab", "c-jorn-tab", "p-jorn-tab", "s-jorn-tab", apptStart, apptStart + 1_800_000L, "CONFIRMED"),
                )
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
            activity.shows("Henrique Bastos")
            activity.click("Henrique Bastos")
            activity.shows("Segunda-feira", "09:00–18:00", "Editar horário")
            activity.click("Editar horário")
            activity.shows("Tem intervalo?", "Salvar alteração")
            activity.click("Tem intervalo?")
            activity.shows("Início do intervalo", "Fim do intervalo")

            try {
                segurarJornada.set(true)
                activity.click("Salvar alteração")
                assertTrue("esperava a verificação da jornada entrar em NonCancellable", gravando.await(10, TimeUnit.SECONDS))
                activity.click("Agenda")
                activity.shows("Dia", "Semana")
            } finally {
                soltar.countDown()
            }

            activity.shows(QUESTION_LOST_NOTICE)
            assertEquals(
                "jornada não pode ter sido gravada após troca de aba",
                listOf(9 * 60 to 18 * 60),
                runBlocking { db.dao().allWorkingHours().filter { it.professionalId == "p-jorn-tab" }.map { it.startMinute to it.endMinute } },
            )
            activity.click("Barbearia")
            activity.shows("Salvar alteração")
            activity.doesNotShow("Salvar jornada?")
        } finally {
            soltar.countDown()
            agendaNowEpochMs = System::currentTimeMillis
        }
    }

    @Test
    fun `switching tab while checking professional deactivation conflict warns QUESTION_LOST_NOTICE without opening dialog`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val day = LocalDate.of(2031, 5, 19)
        val fakeNow = LocalDateTime.of(day, LocalTime.of(8, 0)).atZone(zone).toInstant().toEpochMilli()
        val apptStart = LocalDateTime.of(day, LocalTime.of(10, 0)).atZone(zone).toInstant().toEpochMilli()
        val segurarConsulta = AtomicBoolean(false)
        val consultando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        barbeariaNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurarConsulta.compareAndSet(true, false)) {
                consultando.countDown()
                soltar.segura()
            }
            fakeNow
        }
        try {
            runBlocking {
                db.dao().saveProfessional(ProfessionalEntity("p-des-tab", "Marcos Ribeiro", active = true))
                db.dao().saveService(ServiceEntity("s-des-tab", "Corte", 30, 4_000L, active = true))
                db.dao().saveClient(ClientEntity("c-des-tab", "Lucas Prado", "34991112233"))
                db.dao().insertAppointment(
                    AppointmentEntity("a-des-tab", "c-des-tab", "p-des-tab", "s-des-tab", apptStart, apptStart + 1_800_000L, "CONFIRMED"),
                )
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
            activity.shows("Marcos Ribeiro")
            activity.click("Marcos Ribeiro")
            activity.shows("Aceita novas reservas", "Disponível para novos agendamentos.")

            try {
                segurarConsulta.set(true)
                activity.click("Aceita novas reservas")
                assertTrue("esperava a consulta de desativação iniciar em background", consultando.await(10, TimeUnit.SECONDS))
                activity.click("Agenda")
                activity.shows("Dia", "Semana")
            } finally {
                soltar.countDown()
            }

            activity.shows(QUESTION_LOST_NOTICE)
            assertEquals(
                "profissional não pode ser desativado após troca de aba",
                true,
                runBlocking { db.dao().professional("p-des-tab")?.active },
            )
            activity.click("Barbearia")
            activity.shows("Aceita novas reservas")
            activity.doesNotShow("Desativar profissional?")
        } finally {
            soltar.countDown()
            barbeariaNowEpochMs = System::currentTimeMillis
        }
    }

    @Test
    fun `switching tab when saving new schedule draft fails preserves draft even after matching hours arrive`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val monday = LocalDate.of(2031, 5, 19)
        val fakeNow = LocalDateTime.of(monday, LocalTime.of(8, 0)).atZone(zone).toInstant().toEpochMilli()
        val segurarJornada = AtomicBoolean(false)
        val iniciando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        agendaNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurarJornada.compareAndSet(true, false)) {
                iniciando.countDown()
                soltar.segura()
            }
            fakeNow
        }
        try {
            runBlocking {
                db.dao().saveProfessional(ProfessionalEntity("p-jorn-abort", "Otávio Nunes", active = true))
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
            activity.shows("Otávio Nunes")
            activity.click("Otávio Nunes")
            activity.shows("Jornada semanal", "Salvar jornada")
            activity.click("Seg")
            activity.click("Tem intervalo?")
            activity.shows("Início do intervalo", "Fim do intervalo")

            try {
                segurarJornada.set(true)
                activity.click("Salvar jornada")
                assertTrue("esperava a gravação da jornada iniciar em IO", iniciando.await(10, TimeUnit.SECONDS))
                activity.click("Agenda")
                activity.shows("Dia", "Semana")
                // Insere exatamente as duas janelas propostas para provocar erro de sobreposição e depois coincidir no Flow.
                runBlocking {
                    db.dao().saveWorkingHours(WorkingHoursEntity("w-jorn-abort-1", "p-jorn-abort", 1, 9 * 60, 12 * 60))
                    db.dao().saveWorkingHours(WorkingHoursEntity("w-jorn-abort-2", "p-jorn-abort", 1, 13 * 60, 18 * 60))
                }
            } finally {
                soltar.countDown()
            }

            activity.shows("Já existe expediente nesse horário. Edite ou remova a janela existente antes de salvar.")
            activity.click("Barbearia")
            activity.shows("09:00–12:00", "13:00–18:00")
            activity.shows("Início do intervalo", "Fim do intervalo", "Salvar jornada")
            val segChip = roots(activity).asReversed().flatMap { it.walk().toList() }.first { candidate ->
                candidate.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Segunda-feira")
            }
            assertEquals("rascunho do dia não pode ter sido apagado ao voltar", true, segChip.config.getOrNull(SemanticsProperties.Selected))
            val salvarBtn = roots(activity).asReversed().flatMap { it.walk().toList() }.first { candidate ->
                candidate.config.contains(SemanticsActions.OnClick) &&
                    candidate.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Salvar jornada" } }
            }
            assertTrue("botão Salvar jornada deve continuar habilitado com o rascunho preservado", !salvarBtn.config.contains(SemanticsProperties.Disabled))
        } finally {
            soltar.countDown()
            agendaNowEpochMs = System::currentTimeMillis
        }
    }

    @Test
    fun `switching tab with QUESTION_LOST_NOTICE while saving new time block keeps draft even after matching block arrives`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val monday = LocalDate.of(2031, 5, 19)
        val fakeNow = LocalDateTime.of(monday, LocalTime.of(8, 0)).atZone(zone).toInstant().toEpochMilli()
        val apptStart = LocalDateTime.of(monday, LocalTime.of(10, 0)).atZone(zone).toInstant().toEpochMilli()
        val (blockStartMs, blockEndMs) = scheduleBlockRange(monday, zone, allDay = false, start = 540, end = 1080)
        val segurarBloqueio = AtomicBoolean(false)
        val iniciando = CountDownLatch(1)
        val soltar = CountDownLatch(1)
        agendaNowEpochMs = {
            if (Looper.myLooper() != Looper.getMainLooper() && segurarBloqueio.compareAndSet(true, false)) {
                iniciando.countDown()
                soltar.segura()
            }
            fakeNow
        }
        try {
            runBlocking {
                db.dao().saveProfessional(ProfessionalEntity("p-bloq-tab", "Rafael Moreira", active = true))
                db.dao().saveService(ServiceEntity("s-bloq-tab", "Corte", 30, 4_000L, active = true))
                db.dao().saveClient(ClientEntity("c-bloq-tab", "Caio Rocha", "34993334455"))
                db.dao().insertAppointment(
                    AppointmentEntity("a-bloq-tab", "c-bloq-tab", "p-bloq-tab", "s-bloq-tab", apptStart, apptStart + 1_800_000L, "CONFIRMED"),
                )
            }

            val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
            activity.shows("Rafael Moreira")
            activity.click("Rafael Moreira")
            activity.shows("Folgas e bloqueios")
            activity.click("Folgas e bloqueios")
            activity.shows("Dia inteiro", "Salvar bloqueio")
            activity.click("Dia inteiro")
            activity.shows("Início", "Fim")

            try {
                segurarBloqueio.set(true)
                activity.click("Salvar bloqueio")
                assertTrue("esperava verificação do bloqueio entrar em IO", iniciando.await(10, TimeUnit.SECONDS))
                activity.click("Agenda")
                activity.shows("Dia", "Semana")
            } finally {
                soltar.countDown()
            }

            activity.shows(QUESTION_LOST_NOTICE)
            runBlocking {
                db.dao().saveTimeBlock(
                    TimeBlockEntity("tb-bloq-tab", "p-bloq-tab", blockStartMs, blockEndMs, "Bloqueio manual"),
                )
            }
            activity.click("Barbearia")
            activity.shows("09:00 até 19/05/2031 18:00")
            activity.shows("Início", "Fim")
            activity.doesNotShow("Salvar bloqueio?")
            val diaInteiroRow = roots(activity).asReversed().flatMap { it.walk().toList() }.first { candidate ->
                candidate.config.contains(SemanticsProperties.ToggleableState) &&
                    candidate.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Dia inteiro" } }
            }
            assertEquals(
                "rascunho de bloqueio (Dia inteiro desmarcado) não pode ter sido apagado ao voltar",
                ToggleableState.Off,
                diaInteiroRow.config.getOrNull(SemanticsProperties.ToggleableState),
            )
        } finally {
            soltar.countDown()
            agendaNowEpochMs = System::currentTimeMillis
        }
    }

    private fun ShellTestActivity.editableText(label: String): String {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.SetText) &&
                candidate.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")
        return node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    }

    private fun ShellTestActivity.clickLast(label: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.lastOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum botão '$label' na tela; textos: ${texts(this)}")
        val ret = node.config[SemanticsActions.OnClick].action!!.invoke()
        check(ret) { "o botão '$label' recusou o toque" }
        settle()
    }

    private fun ShellTestActivity.setText(label: String, value: String) {
        val node = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.SetText) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")
        val ok = node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        check(ok) { "o campo '$label' recusou o texto '$value'" }
        settle()
    }
}
