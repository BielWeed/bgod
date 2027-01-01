// Quando chamar a dona com a janela minimizada: o robô desistiu ou se pausou, uma vez por parada.
import kotlin.test.assertEquals
import kotlin.test.assertNull
import ligacao.MotivoDoProblema
import org.junit.Test
import telas.ChamadoDaParada
import telas.O_ROBO_PAROU
import telas.ProblemaDoRobo
import telas.SEM_VER_DEMAIS_MS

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
    fun `sem ver o WhatsApp por mais de 5 minutos chama uma vez por ocorrencia`() {
        var relogio = 1_000L
        val chamado = ChamadoDaParada { relogio }
        val semVer = comProblemaDe(MotivoDoProblema.SEM_VER_O_WHATSAPP)
        assertNull(chamado.ver(semVer))
        relogio += SEM_VER_DEMAIS_MS
        assertNull(chamado.ver(semVer))
        relogio += 1
        assertEquals(O_ROBO_PAROU, chamado.ver(semVer))
        relogio += SEM_VER_DEMAIS_MS * 3
        assertNull(chamado.ver(semVer))
        // Voltou e parou de ver outra vez: conta do zero.
        assertNull(chamado.ver(comProblemaDe(null)))
        assertNull(chamado.ver(semVer))
        relogio += SEM_VER_DEMAIS_MS - 1
        assertNull(chamado.ver(semVer))
        relogio += 2
        assertEquals(O_ROBO_PAROU, chamado.ver(semVer))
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
