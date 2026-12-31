import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.room.useWriterConnection
import com.barberflow.app.OperationalDataFlows
import com.barberflow.app.data.AppointmentEntity
import java.time.Instant
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AppNoComputador

private const val INDISPONIVEL = "Horário indisponível. Confira expediente e conflitos."

private fun hora(h: Int, m: Int = 0): Long =
    AGORA_DE_QUEM_GRAVA.with(LocalTime.of(h, m)).toInstant().toEpochMilli()

private fun Bancada.marcados(): List<AppointmentEntity> = doDisco { it.dao().appointments().first() }

private fun Bancada.doCliente(cliente: String, inicio: Long): AppointmentEntity =
    marcados().single { it.clientId == cliente && it.startsAtEpochMs == inicio }

/** Outro (o robô, o celular) ocupa o horário do Léo. */
private fun Bancada.ocupar(inicio: Long) = runBlocking {
    db.dao().insertAppointment(
        AppointmentEntity("de-outro", "renato", "leo", "corte", inicio, inicio + 30 * 60_000L, "CONFIRMED", 4_500),
    )
}

/** A casca com a lista de horários parada como estava ao abrir: a tela ainda não viu o que foi marcado depois. */
@OptIn(ExperimentalTestApi::class)
private fun comAgendaAtrasada(teste: ComposeUiTest.(Bancada) -> Unit) {
    Bancada(quando = AGORA_DE_QUEM_GRAVA).use { bancada ->
        runDesktopComposeUiTest(width = 1280, height = 768) {
            val antes = runBlocking { bancada.db.dao().appointments().first() }
            val fluxos = OperationalDataFlows.from(bancada.db).let { real ->
                OperationalDataFlows(
                    real.services, real.professionals, real.clients, { flowOf(antes) }, real.workingHours,
                    real.timeBlocks, real.messagingBindings, real.settings, real.conversations,
                )
            }
            setContent { ComCicloDeVida { AppNoComputador(bancada.db, bancada.context, bancada.pilha, fluxos, estado = bancada.gravacoes) } }
            teste(bancada)
        }
    }
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.horario(texto: String) = tocar(hasText(texto).and(isSelectable()))

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.escolherClienteServicoEProfissional() {
    ate("campo de busca") { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    onAllNodes(hasSetTextAction())[0].performTextInput("Rodrigo")
    tocarTexto("Rodrigo Alves")
    tocar(hasText("Corte · 30 min", substring = true))
    tocar(hasText("Léo").and(isSelectable()))
}

@OptIn(ExperimentalTestApi::class)
class AgendaTest {
    @get:Rule val teto = Timeout.seconds(90)

    @Test
    fun `Ver agenda em Hoje abre a Agenda do dia`() = naCasca {
        esperarTexto("Marcos Vieira")
        tocarTexto("Ver agenda")
        esperarTexto("Semana")
        onNodeWithTag("menu-AGENDA").assertIsSelected()
        esperarTexto("Marcos Vieira")
        assertEquals(0, quantos("Em construção"))
        assertEquals(0, quantos("2 conversas precisam de você"))
    }

    @Test
    fun `Novo agendamento abre a tela e Fechar volta para onde estava`() = naCasca {
        irPara("AGENDA")
        tocarTexto("Novo agendamento")
        esperarTexto("Confirmar agendamento")
        onNodeWithTag("menu-AGENDA").assertIsSelected()
        tocar(hasContentDescription("Fechar"))
        esperarTexto("Semana")
        assertEquals(0, quantos("Confirmar agendamento"))
    }

    @Test
    fun `horario marcado continua la depois de reabrir o banco`() = naCasca(quando = AGORA_DE_QUEM_GRAVA) { bancada ->
        val antes = bancada.marcados().size
        tocarTexto("Novo agendamento")
        escolherClienteServicoEProfissional()
        horario("11:00")
        tocarTexto("Confirmar agendamento")
        esperarTexto("Agendamento salvo.")
        val novo = bancada.doCliente("rodrigo", hora(11))
        assertEquals("leo", novo.professionalId)
        assertEquals("corte", novo.serviceId)
        assertEquals("CONFIRMED", novo.status)
        assertEquals(4_500, novo.priceCents)
        assertEquals(antes + 1, bancada.marcados().size)
    }

    @Test
    fun `horario que outro acabou de ocupar nao e marcado por cima`() = comAgendaAtrasada { bancada ->
        tocarTexto("Novo agendamento")
        escolherClienteServicoEProfissional()
        horario("11:00")
        bancada.ocupar(hora(11))
        val antes = bancada.marcados().size
        tocarTexto("Confirmar agendamento")
        esperarTexto(INDISPONIVEL)
        assertEquals(0, quantos("Agendamento salvo."))
        assertEquals(antes, bancada.marcados().size)
        assertTrue(bancada.marcados().none { it.clientId == "rodrigo" && it.startsAtEpochMs == hora(11) })
    }

    @Test
    fun `horario que nao gravou nao aparece como salvo`() = naCasca(quando = AGORA_DE_QUEM_GRAVA) { bancada ->
        val antes = bancada.marcados().size
        tocarTexto("Novo agendamento")
        escolherClienteServicoEProfissional()
        horario("11:00")
        bancada.quebrarGravacaoEm("appointments")
        tocarTexto("Confirmar agendamento")
        esperarTexto(NAO_GRAVOU)
        assertEquals(0, quantos("Agendamento salvo."))
        // A tela continua aberta.
        assertEquals(1, quantos("Confirmar agendamento"))
        assertEquals(antes, bancada.marcados().size)
    }

    @Test
    fun `durante a gravacao o menu nao tira o novo agendamento da tela`() = naCasca(quando = AGORA_DE_QUEM_GRAVA) { bancada ->
        tocarTexto("Novo agendamento")
        escolherClienteServicoEProfissional()
        horario("11:00")
        // Outro escritor segura o banco: a gravação do novo horário fica na fila.
        val soltar = CompletableDeferred<Unit>()
        val preso = CompletableDeferred<Unit>()
        runBlocking {
            val dono = Dispatchers.IO.let { io ->
                kotlinx.coroutines.CoroutineScope(io).async {
                    bancada.db.useWriterConnection { preso.complete(Unit); soltar.await() }
                }
            }
            preso.await()
            tocarTexto("Confirmar agendamento")
            tocar(androidx.compose.ui.test.hasTestTag("menu-CLIENTES"))
            waitForIdle()
            val continuou = quantos("Confirmar agendamento")
            bancada.pilha.voltar()
            waitForIdle()
            val depoisDoEsc = quantos("Confirmar agendamento")
            val salvoAntesDeGravar = quantos("Agendamento salvo.")
            soltar.complete(Unit)
            dono.await()
            assertEquals(1, continuou, "o menu tirou a tela no meio da gravação")
            assertEquals(1, depoisDoEsc, "o Esc tirou a tela no meio da gravação")
            assertEquals(0, salvoAntesDeGravar, "o aviso de salvo apareceu antes de o banco gravar")
        }
        esperarTexto("Agendamento salvo.")
        bancada.doCliente("rodrigo", hora(11))
    }

    @Test
    fun `do zero - servico, profissional, expediente, cliente e horario ficam gravados`() =
        naCasca(comExemplo = false, quando = AGORA_DE_QUEM_GRAVA) { bancada ->
            irPara("BARBEARIA")
            tocarTexto("+ Adicionar")
            preencher("Nome do serviço", "Corte inventado")
            tocarTexto("Adicionar serviço")
            esperarTexto("Serviço salvo.")
            tocarTexto("+ Adicionar", indice = 1)
            preencher("Nome do profissional", "Barbeiro Inventado")
            tocarTexto("Adicionar profissional")
            esperarTexto("Profissional salvo", parte = true)
            tocarTexto("Barbeiro Inventado")
            tocar(hasContentDescription("Quarta-feira"))
            tocarTexto("Salvar jornada")
            esperarTexto("Jornada salva", parte = true)

            irPara("HOJE")
            tocarTexto("Novo agendamento")
            tocarTexto("Cadastrar novo cliente")
            preencher("Nome do cliente", "Cliente Inventado")
            tocarTexto("Salvar cliente")
            ate("o cadastro fechar") { quantos("Salvar cliente") == 0 }
            // O aviso cobre "Confirmar agendamento" por uns segundos: como no celular, um toque o tira da frente.
            esperarTexto("Cliente salvo.")
            tocarTexto("Cliente salvo.")
            ate("o aviso sair") { quantos("Cliente salvo.") == 0 }
            horario("11:00")
            tocarTexto("Confirmar agendamento")
            esperarTexto("Agendamento salvo.")

            val marcado = bancada.marcados().single()
            assertEquals(hora(11), marcado.startsAtEpochMs)
            assertEquals(3_000, marcado.priceCents)
            assertEquals("Cliente Inventado", bancada.doDisco { it.dao().clients().first() }.single().name)
            irPara("AGENDA")
            esperarTexto("Cliente Inventado")
        }

    private fun ComposeUiTest.abrirHorarioDoMarcos() {
        irPara("AGENDA")
        tocar(hasContentDescription("Marcos Vieira", substring = true))
        esperarTexto("Cancelar agendamento")
    }

    @Test
    fun `cancelar pela Agenda grava`() = naCasca(quando = AGORA_DE_QUEM_GRAVA) { bancada ->
        abrirHorarioDoMarcos()
        tocarTexto("Cancelar agendamento")
        tocarTexto("Confirmar cancelamento")
        esperarTexto("Agendamento cancelado.")
        assertEquals("CANCELLED", bancada.doCliente("marcos", hora(10)).status)
    }

    @Test
    fun `cancelamento que nao gravou nao aparece como cancelado`() = naCasca(quando = AGORA_DE_QUEM_GRAVA) { bancada ->
        abrirHorarioDoMarcos()
        tocarTexto("Cancelar agendamento")
        bancada.quebrarGravacaoEm("appointments")
        tocarTexto("Confirmar cancelamento")
        esperarTexto(NAO_GRAVOU)
        assertEquals(0, quantos("Agendamento cancelado."))
        assertEquals("CONFIRMED", bancada.doCliente("marcos", hora(10)).status)
    }

    @Test
    fun `remarcar grava o horario novo`() = naCasca(quando = AGORA_DE_QUEM_GRAVA) { bancada ->
        abrirHorarioDoMarcos()
        tocarTexto("Remarcar horário")
        horario("12:00")
        tocarTexto("Confirmar novo horário")
        esperarTexto("Agendamento atualizado.")
        val novo = bancada.marcados().single { it.clientId == "marcos" && it.status == "CONFIRMED" }
        assertEquals(Instant.ofEpochMilli(hora(12)), Instant.ofEpochMilli(novo.startsAtEpochMs))
    }

    @Test
    fun `remarcar para um horario que outro ocupou mantem o original`() = comAgendaAtrasada { bancada ->
        abrirHorarioDoMarcos()
        tocarTexto("Remarcar horário")
        horario("12:00")
        bancada.ocupar(hora(12))
        tocarTexto("Confirmar novo horário")
        esperarTexto("Horário indisponível; agendamento original preservado.")
        assertEquals(0, quantos("Agendamento atualizado."))
        assertEquals("CONFIRMED", bancada.doCliente("marcos", hora(10)).status)
    }
}
