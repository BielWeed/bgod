// O encaixe é mudado numa tela (Barbearia) e usado noutra (Agenda): aqui se confere a passagem.
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import com.barberflow.app.agenda.encaixeWriteCyclesForTest
import com.barberflow.app.agenda.salvarPermitirEncaixe
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import java.io.File
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * Sobra de 10:16 a 10:46. Sem encaixe a Agenda oferece a grade (10:00, 10:30) e o fim da marcação arredondado em 5 minutos
 * (10:20), e em nenhum deles cabe o corte de 30. Só o encaixe, que começa às 10:16 em ponto, a aproveita.
 */
private const val SOBRA = "Livre até 10:46"

private fun Bancada.umaSobraForaDaGrade() = runBlocking {
    fun as_(hora: Int, minuto: Int) = AGORA_DOS_DESENHOS.with(LocalTime.of(hora, minuto)).toInstant().toEpochMilli()
    val dao = db.dao()
    dao.saveSettings(BotSettingsEntity(paused = true, timezone = AGORA_DOS_DESENHOS.zone.id))
    dao.saveService(ServiceEntity("corte", "Corte", 30, 4_500))
    dao.saveProfessional(ProfessionalEntity("leo", "Léo"))
    dao.saveWorkingHours(WorkingHoursEntity("leo-quarta", "leo", 3, 9 * 60, 18 * 60))
    dao.saveClient(ClientEntity("cliente", "Cliente Inventado", ""))
    dao.insertAppointment(AppointmentEntity("antes", "cliente", "leo", "corte", as_(9, 0), as_(10, 16), "CONFIRMED", 4_500))
    dao.insertAppointment(AppointmentEntity("depois", "cliente", "leo", "corte", as_(10, 46), as_(18, 0), "CONFIRMED", 4_500))
}

/** A Agenda já desenhou os horários e já teve tempo de ler o ajuste de novo. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.abrirAgenda() {
    irPara("AGENDA")
    esperarTexto("Cliente Inventado", parte = true)
    Thread.sleep(400)
    waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.virarEncaixeNaBarbearia() {
    irPara("BARBEARIA")
    esperarTexto("Permitir encaixe")
    tocar(hasText("Permitir encaixe"))
}

/** Espera a gravação que o toque pediu terminar, bem ou mal. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.esperarGravacao(antes: Int) =
    ate("a gravação do encaixe terminar") { encaixeWriteCyclesForTest.get() > antes }

/** Uma pasta no lugar do arquivo temporário: toda gravação de ajustes falha. */
private fun Bancada.discoRecusaAjustes() = assertTrue(File(pasta, "barber_flow_agenda.json.novo").mkdirs())

@OptIn(ExperimentalTestApi::class)
class EncaixeNaAgendaTest {
    @get:Rule val teto = Timeout.seconds(90)

    @Test
    fun `desligar o encaixe na Barbearia tira da Agenda a sobra fora da grade, e religar devolve`() =
        naCasca(comExemplo = false) { bancada ->
            bancada.umaSobraForaDaGrade()
            abrirAgenda()
            assertEquals(1, quantos(SOBRA, parte = true))

            var antes = encaixeWriteCyclesForTest.get()
            virarEncaixeNaBarbearia()
            esperarGravacao(antes)
            abrirAgenda()
            assertEquals(0, quantos(SOBRA, parte = true))

            antes = encaixeWriteCyclesForTest.get()
            virarEncaixeNaBarbearia()
            esperarGravacao(antes)
            abrirAgenda()
            assertEquals(1, quantos(SOBRA, parte = true))
        }

    /** O ajuste muda com a Agenda na frente: a tela não reabre nem volta a ser retomada, só o aviso da gravação a alcança. */
    @Test
    fun `com a Agenda aberta, desligar o encaixe tira a sobra e religar devolve`() = naCasca(comExemplo = false) { bancada ->
        bancada.umaSobraForaDaGrade()
        abrirAgenda()
        assertEquals(1, quantos(SOBRA, parte = true))
        assertTrue(salvarPermitirEncaixe(bancada.context, false))
        ate("a sobra sair com a Agenda aberta") { quantos(SOBRA, parte = true) == 0 }
        assertTrue(salvarPermitirEncaixe(bancada.context, true))
        ate("a sobra voltar com a Agenda aberta") { quantos(SOBRA, parte = true) == 1 }
    }

    @Test
    fun `disco recusou desligar o encaixe e a Agenda continua como estava gravado`() = naCasca(comExemplo = false) { bancada ->
        bancada.umaSobraForaDaGrade()
        bancada.discoRecusaAjustes()
        abrirAgenda()
        val antes = encaixeWriteCyclesForTest.get()
        virarEncaixeNaBarbearia()
        esperarGravacao(antes)
        abrirAgenda()
        assertEquals(1, quantos(SOBRA, parte = true))
    }
}
