import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import com.barberflow.app.clientesconversas.ClientesTextos
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.junit.Test
import telas.PASSO_WHATSAPP_CONECTADO
import telas.PROBLEMA_TITULO
import telas.ProblemaDoRobo
import telas.SituacaoDoWhatsApp

/** Grava as imagens da prova. Só roda quando pedido: `-Pcapturas=<pasta>`. */
@OptIn(ExperimentalTestApi::class)
class CapturasTest {
    private val pasta = System.getProperty("barberflow.capturas")?.let(::File)

    private fun ComposeUiTest.gravar(nome: String) {
        waitForIdle()
        // Tira o ponteiro de cima do menu, senão o item clicado sai na captura com o sombreado de passar o mouse.
        onAllNodes(isRoot())[0].performMouseInput { moveTo(Offset(width - 4f, 4f)) }
        waitForIdle()
        // A primeira raiz é a janela inteira; as folhas são desenhadas sobre a mesma superfície.
        val imagem = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        pasta!!.mkdirs()
        ImageIO.write(imagem, "png", File(pasta, "$nome.png"))
    }

    @Test
    fun capturas() {
        assumeTrue(pasta != null)
        naCasca {
            esperarTexto("Marcos Vieira")
            esperarTexto("2 conversas precisam de você")
            gravar("hoje")
            irPara("CLIENTES")
            esperarTexto("André Souza")
            esperarTexto(ClientesTextos.ROBO_DESLIGADO)
            gravar("clientes")
            onNodeWithText("Bruno Lima").performClick()
            esperarTexto(ClientesTextos.BOTAO_EDITAR)
            gravar("ficha")
            irPara("HOJE")
        }
        naCasca {
            irPara("INSTALACAO")
            esperarTexto("3 passos rápidos.")
            gravar("instalacao")
            irPara("AGENDA")
            esperarTexto("Semana")
            gravar("agenda")
            tocarTexto("Novo agendamento")
            esperarTexto("Confirmar agendamento")
            gravar("novo-agendamento")
            irPara("BARBEARIA")
            esperarTexto("+ Adicionar")
            gravar("barbearia")
        }
        // O estado do desenho 3 (WhatsApp conectado, robô desligado) e o problema do desenho 4, com a interface de teste.
        val doDesenho = TUDO_POR_FAZER.copy(whatsapp = SituacaoDoWhatsApp.CONECTADO)
        comInstalacao(ControleDeTeste(doDesenho)) {
            esperarTexto(PASSO_WHATSAPP_CONECTADO)
            gravar("instalacao-como-no-desenho")
        }
        comInstalacao(ControleDeTeste(doDesenho.copy(roboLigado = true, problema = ProblemaDoRobo("09:12")))) {
            esperarTexto(PROBLEMA_TITULO)
            gravar("cartao-problema")
        }
    }
}
