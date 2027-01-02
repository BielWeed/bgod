// Quando chamar a dona com a janela minimizada: o robô desistiu ou se pausou, uma vez por parada.
import kotlin.test.assertEquals
import kotlin.test.assertNull
import ligacao.MotivoDoProblema
import org.junit.Test
import telas.ChamadoDaParada
import telas.DESLIGADO_APOS_ATUALIZAR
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
        // Olha de 15 em 15 segundos, como a janela.
        fun passar(quanto: Long): List<String> {
            val ditas = mutableListOf<String>()
            var falta = quanto
            while (falta > 0) {
                val passo = minOf(falta, 15_000L)
                relogio += passo
                falta -= passo
                chamado.ver(semVer)?.let { ditas.add(it) }
            }
            return ditas
        }
        assertNull(chamado.ver(semVer))
        assertEquals(emptyList(), passar(SEM_VER_DEMAIS_MS))
        assertEquals(listOf(O_ROBO_PAROU), passar(1))
        assertEquals(emptyList(), passar(SEM_VER_DEMAIS_MS * 3))
        // Voltou e parou de ver outra vez: conta do zero.
        assertNull(chamado.ver(comProblemaDe(null)))
        assertNull(chamado.ver(semVer))
        assertEquals(emptyList(), passar(SEM_VER_DEMAIS_MS - 1))
        assertEquals(listOf(O_ROBO_PAROU), passar(2))
    }

    @Test
    fun `computador suspenso nao conta como tempo sem ver o WhatsApp`() {
        var relogio = 1_000L
        val chamado = ChamadoDaParada { relogio }
        val semVer = comProblemaDe(MotivoDoProblema.SEM_VER_O_WHATSAPP)
        assertNull(chamado.ver(semVer))
        relogio += 8 * 3_600_000L
        assertNull(chamado.ver(semVer))
        // Das 8 horas entraram só 30 segundos: faltam 4 minutos e meio.
        repeat(18) {
            relogio += 15_000
            assertNull(chamado.ver(semVer))
        }
        relogio += 1
        assertEquals(O_ROBO_PAROU, chamado.ver(semVer))
    }

    @Test
    fun `desligado pela troca de forma chama uma vez so`() {
        val chamado = ChamadoDaParada()
        val desligado = TUDO_POR_FAZER.copy(desligadoPelaTroca = true)
        assertEquals(DESLIGADO_APOS_ATUALIZAR, chamado.ver(desligado))
        assertNull(chamado.ver(desligado))
        // Depois do clique em Ligar, uma parada chama como sempre.
        assertNull(chamado.ver(comProblemaDe(null)))
        assertEquals(O_ROBO_PAROU, chamado.ver(comProblemaDe(MotivoDoProblema.PAUSOU_SOZINHO)))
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
