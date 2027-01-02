import java.awt.Rectangle
import kotlin.test.assertEquals
import org.junit.Test
import telas.dentroDaTela

class CaberNaTelaTest {
    /** 1366x768 com a barra de tarefas embaixo. */
    private val notebook = Rectangle(0, 0, 1366, 728)

    @Test
    fun `quem ja cabe nao muda`() {
        val janela = Rectangle(40, 30, 1000, 600)
        assertEquals(janela, dentroDaTela(janela, notebook))
    }

    @Test
    fun `o tamanho de fabrica num notebook perde so a altura que sobra`() {
        assertEquals(Rectangle(40, 0, 1280, 728), dentroDaTela(Rectangle(40, 40, 1280, 800), notebook))
    }

    @Test
    fun `a 150 por cento a tela tem 910x485 e a janela ocupa ela toda`() {
        val util = Rectangle(0, 0, 910, 485)
        assertEquals(util, dentroDaTela(Rectangle(26, 26, 1280, 800), util))
    }

    @Test
    fun `janela que cabe mas passa da borda volta para dentro`() {
        assertEquals(Rectangle(366, 128, 1000, 600), dentroDaTela(Rectangle(500, 300, 1000, 600), notebook))
    }

    @Test
    fun `barra de tarefas no alto ou a esquerda e segunda tela a esquerda`() {
        assertEquals(Rectangle(60, 40, 800, 600), dentroDaTela(Rectangle(0, 0, 800, 600), Rectangle(60, 40, 1306, 728)))
        val aEsquerda = Rectangle(-1920, 0, 1920, 1040)
        assertEquals(Rectangle(-1920, 0, 1280, 800), dentroDaTela(Rectangle(-2000, -10, 1280, 800), aEsquerda))
    }
}
