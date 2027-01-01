// Quando chamar a dona com a janela minimizada: o robô desistiu ou se pausou, uma vez por parada.
import kotlin.test.assertEquals
import kotlin.test.assertNull
import ligacao.MotivoDoProblema
import org.junit.Test
import telas.ChamadoDaParada
import telas.O_ROBO_PAROU
import telas.ProblemaDoRobo

private fun comProblemaDe(motivo: MotivoDoProblema?, desistiu: Boolean = false) =
    TUDO_POR_FAZER.copy(problema = motivo?.let { ProblemaDoRobo("09:12", it, desistiu) })

class ChamadoDaParadaTest {
    @Test
    fun `sem ver o WhatsApp e ainda tentando nao chama, e ao desistir chama uma vez so`() {
        val chamado = ChamadoDaParada()
        assertNull(chamado.ver(comProblemaDe(null)))
        assertNull(chamado.ver(comProblemaDe(MotivoDoProblema.SEM_VER_O_WHATSAPP)))
        assertEquals(O_ROBO_PAROU, chamado.ver(comProblemaDe(MotivoDoProblema.SEM_VER_O_WHATSAPP, desistiu = true)))
        assertNull(chamado.ver(comProblemaDe(MotivoDoProblema.SEM_VER_O_WHATSAPP, desistiu = true)))
        // O motivo mudou, a parada é a mesma.
        assertNull(chamado.ver(comProblemaDe(MotivoDoProblema.PAUSOU_SOZINHO)))
    }

    @Test
    fun `cada parada nova chama de novo`() {
        val chamado = ChamadoDaParada()
        for (motivo in MotivoDoProblema.entries.filter { it != MotivoDoProblema.SEM_VER_O_WHATSAPP }) {
            assertEquals(O_ROBO_PAROU, chamado.ver(comProblemaDe(motivo)), motivo.name)
            assertNull(chamado.ver(comProblemaDe(motivo)), motivo.name)
            assertNull(chamado.ver(comProblemaDe(null)))
        }
    }
}
