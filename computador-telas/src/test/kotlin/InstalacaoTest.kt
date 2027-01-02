// A Instalação do computador: diz só o que a interface informa, e o que é de exemplo se apresenta como exemplo.
import kotlin.test.assertTrue
import ligacao.MotivoDoProblema
import telas.AcoesDaInstalacao
import telas.DEIXE_ABERTA
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AVISO_DOS_DOIS
import telas.AppNoComputador
import telas.BOTAO_ABRIR_WHATSAPP
import telas.BOTAO_DESLIGAR
import telas.BOTAO_LIGAR
import telas.BOTAO_NAO_DORMIR
import telas.BOTAO_TENTAR_DE_NOVO
import telas.ControleDaInstalacao
import telas.DESLIGUE_ANTES
import telas.ESPERE_UM_INSTANTE
import telas.EXEMPLO_ABRIR_WHATSAPP
import telas.EXEMPLO_LIGAR
import telas.EXEMPLO_NAO_DORMIR
import telas.EXEMPLO_WHATSAPP_NAO_VERIFICADO
import telas.EstadoDaInstalacao
import telas.FICA_NO_CELULAR
import telas.NAO_DEU
import telas.NO_CELULAR
import telas.PASSO_LIGADO
import telas.PASSO_LIGAR
import telas.PASSO_WHATSAPP_CONECTADO
import telas.PROBLEMA_LIMITE
import telas.PROBLEMA_NAO_LIGADO
import telas.PROBLEMA_TITULO
import telas.ProblemaDoRobo
import telas.SELO_FEITO
import telas.SELO_LIGADO
import telas.SELO_NAO_VERIFICADO
import telas.SituacaoDoWhatsApp
import telas.VOLTA_SOZINHO

internal val TUDO_POR_FAZER = EstadoDaInstalacao(SituacaoDoWhatsApp.NAO_CONECTADO, roboLigado = false, semDormir = false)

/** Uma interface de mentira: o teste muda o estado e lê o que a tela pediu. */
internal class ControleDeTeste(inicial: EstadoDaInstalacao) : ControleDaInstalacao {
    override val estado = MutableStateFlow(inicial)
    override val acoes = AcoesDaInstalacao()
    val pedidos = CopyOnWriteArrayList<String>()
    var aoLigar: suspend () -> String? = { null }

    override suspend fun abrirWhatsApp(): String? = anotar("abrir")

    override suspend fun testarAvisos(): String? = anotar("testar avisos")

    override suspend fun abrirAjustesDosAvisos(): String? = anotar("abrir ajustes")

    override suspend fun ligar(): String? {
        anotar("ligar")
        return aoLigar()
    }

    override suspend fun ligarSo(contato: String): String? {
        anotar("ligar só $contato")
        return aoLigar()
    }

    override suspend fun desligar(): String? = anotar("desligar")

    override suspend fun tentarDeNovo(): String? = anotar("tentar")

    override suspend fun naoDeixarDormir(): String? = anotar("dormir")

    private fun anotar(pedido: String): String? {
        pedidos.add(pedido)
        return null
    }
}

/** A casca inteira, já na Instalação, com a interface dada. */
@OptIn(ExperimentalTestApi::class)
internal fun comInstalacao(controle: ControleDaInstalacao, teste: ComposeUiTest.() -> Unit) {
    Bancada().use { bancada ->
        runDesktopComposeUiTest(width = 1280, height = 768) {
            setContent {
                ComCicloDeVida {
                    AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes, instalacao = controle)
                }
            }
            irPara("INSTALACAO")
            esperarTexto("3 passos rápidos.")
            teste()
        }
    }
}

private fun botao(rotulo: String) = hasText(rotulo).and(hasClickAction())

@OptIn(ExperimentalTestApi::class)
class InstalacaoTest {
    @get:Rule val teto = Timeout.seconds(120)

    @Test
    fun `a Instalacao de exemplo nao diz que nada esta feito, ligado ou conectado`() = naCasca {
        irPara("INSTALACAO")
        esperarTexto(EXEMPLO_WHATSAPP_NAO_VERIFICADO)
        onNodeWithTag("menu-INSTALACAO").assertIsSelected()
        assertEquals(1, quantos(SELO_NAO_VERIFICADO))
        assertEquals(1, quantos(PASSO_LIGAR))
        assertEquals(1, quantos(AVISO_DOS_DOIS))
        assertEquals(0, quantos(SELO_FEITO))
        assertEquals(0, quantos(SELO_LIGADO))
        assertEquals(0, quantos("conectado", parte = true))
        assertEquals(0, quantos(PASSO_LIGADO))
    }

    @Test
    fun `cada botao do exemplo explica em uma frase que nada de real aconteceu`() = naCasca {
        irPara("INSTALACAO")
        esperarTexto(EXEMPLO_WHATSAPP_NAO_VERIFICADO)
        for ((rotulo, frase) in listOf(
            BOTAO_ABRIR_WHATSAPP to EXEMPLO_ABRIR_WHATSAPP,
            BOTAO_LIGAR to EXEMPLO_LIGAR,
            BOTAO_NAO_DORMIR to EXEMPLO_NAO_DORMIR,
        )) {
            tocar(botao(rotulo))
            esperarTexto(frase)
            // A faixa cobre o pé da tela: fecha antes do próximo botão.
            onNodeWithText(frase).performClick()
            ate("a faixa fechar") { quantos(frase) == 0 }
        }
        assertEquals(0, quantos(SELO_FEITO))
        assertEquals(0, quantos(SELO_LIGADO))
    }

    @Test
    fun `Ligar na faixa de Hoje leva a Instalacao`() = naCasca {
        esperarTexto("Robô desligado no WhatsApp")
        onNodeWithText("Robô desligado no WhatsApp").performClick()
        esperarTexto(EXEMPLO_WHATSAPP_NAO_VERIFICADO)
        onNodeWithTag("menu-INSTALACAO").assertIsSelected()
    }

    @Test
    fun `Feito e ligado so aparecem quando a interface informa`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER)
        comInstalacao(controle) {
            assertEquals(0, quantos(SELO_FEITO))
            controle.estado.value = TUDO_POR_FAZER.copy(whatsapp = SituacaoDoWhatsApp.CONECTADO)
            esperarTexto(PASSO_WHATSAPP_CONECTADO)
            assertEquals(1, quantos(SELO_FEITO))
            assertEquals(0, quantos(BOTAO_ABRIR_WHATSAPP))

            tocar(botao(BOTAO_LIGAR))
            ate("o pedido de ligar chegar") { controle.pedidos.contains("ligar") }
            // Pedir não é estar ligado: só o estado muda a tela.
            assertEquals(0, quantos(SELO_LIGADO))
            controle.estado.value = controle.estado.value.copy(roboLigado = true)
            esperarTexto(PASSO_LIGADO)
            assertEquals(1, quantos(SELO_LIGADO))
            // O mesmo texto é o título da tela, que fica: conta só o que se clica.
            assertEquals(0, onAllNodes(botao(BOTAO_LIGAR)).fetchSemanticsNodes().size)
            tocar(botao(BOTAO_DESLIGAR))
            ate("o pedido de desligar chegar") { controle.pedidos.contains("desligar") }

            controle.estado.value = controle.estado.value.copy(semDormir = true)
            ate("o botão de não dormir sair") { quantos(BOTAO_NAO_DORMIR) == 0 }
            assertEquals(2, quantos(SELO_FEITO))
            assertEquals(listOf("ligar", "desligar"), controle.pedidos.toList())
        }
    }

    @Test
    fun `com problema o passo do robo nao mostra visto nem Ligado, e o Desligar fica`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER.copy(problema = ProblemaDoRobo("09:12")))
        comInstalacao(controle) {
            esperarTexto(PROBLEMA_TITULO)
            // O cartão do problema também numera os passos dele: conta os "2" antes de o robô constar como ligado.
            val numeros = quantos("2")
            controle.estado.value = controle.estado.value.copy(roboLigado = true)
            ate("o Desligar aparecer") { onAllNodes(botao(BOTAO_DESLIGAR)).fetchSemanticsNodes().size == 1 }
            assertEquals(0, quantos(PASSO_LIGADO))
            assertEquals(0, quantos(SELO_LIGADO))
            assertEquals(0, quantos(DEIXE_ABERTA))
            assertEquals(1, quantos(PASSO_LIGAR))
            // O número continua no lugar do visto.
            assertEquals(numeros, quantos("2"))
            assertEquals(0, onAllNodes(botao(BOTAO_LIGAR)).fetchSemanticsNodes().size)
            tocar(botao(BOTAO_DESLIGAR))
            ate("o pedido de desligar chegar") { controle.pedidos.contains("desligar") }
        }
    }

    @Test
    fun `trocar de tela nao corta o Ligar nem perde a frase do erro`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER)
        val resposta = CompletableDeferred<String?>()
        controle.aoLigar = { resposta.await() }
        comInstalacao(controle) {
            tocar(botao(BOTAO_LIGAR))
            ate("o pedido de ligar chegar") { controle.pedidos.contains("ligar") }
            irPara("CLIENTES")
            ate("sair da Instalação") { quantos(NO_CELULAR) == 0 }
            assertTrue(controle.acoes.ocupado, "sair da tela cortou o pedido")
            resposta.complete("Frase de erro inventada.")
            ate("o pedido acabar") { !controle.acoes.ocupado }
            irPara("INSTALACAO")
            esperarTexto("Frase de erro inventada.")
        }
    }

    @Test
    fun `clique durante outro pedido manda esperar, e o Desligar nunca se perde`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER)
        val resposta = CompletableDeferred<String?>()
        controle.aoLigar = { resposta.await() }
        comInstalacao(controle) {
            tocar(botao(BOTAO_LIGAR))
            ate("o pedido de ligar chegar") { controle.pedidos.contains("ligar") }
            tocar(botao(BOTAO_NAO_DORMIR))
            esperarTexto(ESPERE_UM_INSTANTE)
            assertEquals(listOf("ligar"), controle.pedidos.toList())
            // A faixa cobre o pé da tela: fecha antes do próximo botão.
            onNodeWithText(ESPERE_UM_INSTANTE).performClick()
            ate("a faixa fechar") { quantos(ESPERE_UM_INSTANTE) == 0 }
            controle.estado.value = TUDO_POR_FAZER.copy(tentando = true)
            tocar(botao(BOTAO_DESLIGAR))
            ate("o pedido de desligar chegar") { controle.pedidos.contains("desligar") }
            assertTrue(controle.acoes.ocupado)
            resposta.complete(null)
            ate("os pedidos acabarem") { !controle.acoes.ocupado }
        }
    }

    @Test
    fun `quando o computador volta sozinho o cartao diz, e o Desligar que ele cita esta ali`() {
        // O título confere que o cartão já é o do estado novo antes de procurar a frase.
        val queVoltam = listOf(
            PROBLEMA_NAO_LIGADO to
                ProblemaDoRobo("09:12", MotivoDoProblema.NAO_LIGADO, detalhe = "Confira a data.", voltaSozinho = true),
            PROBLEMA_TITULO to ProblemaDoRobo("09:12", MotivoDoProblema.SEM_VER_O_WHATSAPP),
            PROBLEMA_LIMITE to ProblemaDoRobo("09:12", MotivoDoProblema.LIMITE_DA_HORA),
        )
        val controle = ControleDeTeste(TUDO_POR_FAZER)
        comInstalacao(controle) {
            queVoltam.forEachIndexed { i, (titulo, problema) ->
                controle.estado.value = TUDO_POR_FAZER.copy(problema = problema, tentando = true)
                esperarTexto(titulo)
                assertEquals(1, quantos(VOLTA_SOZINHO), titulo)
                tocar(botao(BOTAO_DESLIGAR))
                ate("o pedido de desligar") { controle.pedidos.count { it == "desligar" } == i + 1 }
            }
            controle.estado.value = TUDO_POR_FAZER.copy(problema = queVoltam[1].second.copy(desistiu = true), tentando = true)
            ate("quem desistiu não promete voltar") { quantos(VOLTA_SOZINHO) == 0 }
        }
        assertTrue("“$BOTAO_DESLIGAR”" in VOLTA_SOZINHO)
    }

    @Test
    fun `escolher No celular tira o botao de ligar e nao pede nada`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER)
        comInstalacao(controle) {
            tocar(hasText(NO_CELULAR))
            esperarTexto(FICA_NO_CELULAR)
            assertEquals(0, onAllNodes(botao(BOTAO_LIGAR)).fetchSemanticsNodes().size)
            assertEquals(emptyList<String>(), controle.pedidos.toList())

            controle.estado.value = TUDO_POR_FAZER.copy(roboLigado = true)
            esperarTexto(DESLIGUE_ANTES)
            assertEquals(1, onAllNodes(botao(BOTAO_DESLIGAR)).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun `o cartao do problema mostra desde quando, chama a interface e nada diz conectado`() {
        val controle = ControleDeTeste(
            TUDO_POR_FAZER.copy(whatsapp = SituacaoDoWhatsApp.CONECTADO, problema = ProblemaDoRobo("09:12")),
        )
        comInstalacao(controle) {
            esperarTexto(PROBLEMA_TITULO)
            esperarTexto("Desde 09:12 o robô não responde ninguém.")
            esperarTexto("depois das 09:12", parte = true)
            assertEquals(0, quantos(PASSO_WHATSAPP_CONECTADO))
            // Um botão só de abrir o WhatsApp: o do cartão.
            assertEquals(1, onAllNodes(botao(BOTAO_ABRIR_WHATSAPP)).fetchSemanticsNodes().size)
            tocar(botao(BOTAO_ABRIR_WHATSAPP))
            tocar(botao(BOTAO_TENTAR_DE_NOVO))
            ate("os dois pedidos") { controle.pedidos.size == 2 }
            assertEquals(listOf("abrir", "tentar"), controle.pedidos.toList())

            controle.estado.value = controle.estado.value.copy(problema = null)
            ate("o cartão sair") { quantos(PROBLEMA_TITULO) == 0 }
            esperarTexto(PASSO_WHATSAPP_CONECTADO)
        }
    }

    @Test
    fun `segundo clique enquanto a acao roda nao repete o pedido`() {
        val solta = CompletableDeferred<Unit>()
        val controle = ControleDeTeste(TUDO_POR_FAZER).apply { aoLigar = { solta.await(); null } }
        comInstalacao(controle) {
            tocar(botao(BOTAO_LIGAR))
            tocar(botao(BOTAO_LIGAR))
            tocar(botao(BOTAO_NAO_DORMIR))
            assertEquals(listOf("ligar"), controle.pedidos.toList())
            solta.complete(Unit)
            waitForIdle()
            tocar(botao(BOTAO_NAO_DORMIR))
            ate("a ação seguinte rodar") { controle.pedidos.size == 2 }
        }
    }

    @Test
    fun `acao que estoura vira uma frase e a tela continua de pe`() {
        val controle = ControleDeTeste(TUDO_POR_FAZER).apply { aoLigar = { error("ponte quebrada") } }
        comInstalacao(controle) {
            tocar(botao(BOTAO_LIGAR))
            esperarTexto(NAO_DEU)
            assertEquals(1, quantos(PASSO_LIGAR))
        }
    }
}
