package ligacao

import org.junit.Assert.assertEquals
import org.junit.Test

/** Quais perdidas não são pedido: só o agradecimento e a figurinha mandados pela mesma pessoa depois do "1" ou "sim" dela. */
class CortesiaDepoisDoSimTest {
    private var numero = 0

    private fun aviso(texto: String, quando: Long, de: String = "Ana") = Aviso(++numero, numero.toLong(), quando, de, texto)

    private fun cortesias(vararg avisos: Aviso) = cortesiasDepoisDoSim(avisos.toList()).map { it.texto }

    @Test fun `depois do um ou do sim o obrigado e a figurinha nao contam`() {
        assertEquals(listOf("obrigado", "Figurinha"), cortesias(aviso("1", 1), aviso("obrigado", 2), aviso("Figurinha", 3)))
        assertEquals(listOf("valeu"), cortesias(aviso("sim", 1), aviso("valeu", 2)))
    }

    @Test fun `vale a hora escrita e nao a ordem da leitura`() {
        assertEquals(listOf("obrigado"), cortesias(aviso("obrigado", 2), aviso("1", 1)))
        assertEquals(emptyList<String>(), cortesias(aviso("1", 2), aviso("obrigado", 1)))
    }

    @Test fun `sem o sim antes, ou com pedido ou recusa, conta`() {
        assertEquals(emptyList<String>(), cortesias(aviso("obrigado", 1), aviso("Figurinha", 2)))
        assertEquals(emptyList<String>(), cortesias(aviso("2", 1), aviso("obrigado", 2)))
        assertEquals(
            emptyList<String>(),
            cortesias(
                aviso("1", 1), aviso("quero mudar o horario para 15h", 2), aviso("obrigado, mas não", 3),
                aviso("Mensagem de voz (0:07)", 4), aviso("Foto", 5), aviso("obrigado 👎", 6),
            ),
        )
    }

    @Test fun `o sim de uma pessoa nao livra o obrigado de outra`() {
        assertEquals(emptyList<String>(), cortesias(aviso("1", 1, "Ana"), aviso("obrigado", 2, "Bia")))
    }
}
