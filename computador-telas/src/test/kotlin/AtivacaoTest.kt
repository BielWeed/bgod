// A tela de Ativação do computador, dentro da casca: código do aparelho, colar, ativar, estado e dias restantes.
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import ativacao.AtivacaoNoComputador
import com.barberflow.app.messaging.usarRobo
import com.barberflow.licensetool.ActivationIssuer
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import ligacao.EstadoDoMotor
import ligacao.MotivoDoProblema
import ligacao.Parada
import ligacao.RoboDaJanela
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.AGORA_LIGUE_O_ROBO
import telas.AINDA_NAO_ATIVADO
import telas.ATIVACAO_TITULO
import telas.ATIVADO_SEM_PRAZO
import telas.AppNoComputador
import telas.BOTAO_ATIVAR
import telas.BOTAO_COLAR
import telas.BOTAO_COPIAR
import telas.CAMPO_DO_CODIGO
import telas.CODIGO_COPIADO
import telas.CODIGO_DO_COMPUTADOR
import telas.CONFIRA_A_DATA
import telas.NADA_PARA_COLAR
import telas.diasRestantes
import telas.textoDosDias

private val PAR = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
private const val KID = "bf-teste-tela"
private val EMISSAO: Instant = Instant.parse("2027-01-06T12:00:00Z")
private val GERADOR = ActivationIssuer(KID, PAR.private as ECPrivateKey, clock = { EMISSAO })

/** A data do computador do teste; cada teste começa na emissão. */
@Volatile private var agora: Instant = EMISSAO

/** A área de transferência do teste: a de verdade é do Windows de quem roda. */
private class AreaDeMentira : ClipboardManager {
    var texto: AnnotatedString? = null
    override fun getText(): AnnotatedString? = texto
    override fun setText(annotatedString: AnnotatedString) {
        texto = annotatedString
    }
}

/** Um robô parado num estado só, que conta quem mandou ligar. */
private class RoboDaAtivacao(motor: EstadoDoMotor) : RoboDaJanela {
    var pedidosDeLigar = 0
    override val estado = MutableStateFlow(motor)

    override suspend fun ligar(): String? {
        pedidosDeLigar++
        return null
    }

    override suspend fun tentarDeNovo(): String? = ligar()
    override suspend fun desligar(): String? = null
    override suspend fun pararEEsperar(): Boolean = true
    override fun segurarOLigar(): AutoCloseable = AutoCloseable {}
    override fun pedirParaDesligar() = Unit
    override suspend fun naoDeixarDormir(): String? = null
    override suspend fun encerrar(): Boolean = true
}

@OptIn(ExperimentalTestApi::class)
private fun naAtivacao(teste: ComposeUiTest.(AtivacaoNoComputador, AreaDeMentira, Bancada) -> Unit) {
    agora = EMISSAO
    Bancada().use { bancada ->
        val ativacao = AtivacaoNoComputador(
            pasta = File(bancada.pasta, "ativacao"),
            identificador = { "3f2504e0-4f89-11d3-9a0c-0305e82c3301" },
            chaves = mapOf(KID to PAR.public),
            relogio = { agora },
            ligadoHaMs = { 1_000_000L },
        )
        val area = AreaDeMentira()
        runDesktopComposeUiTest(width = 1280, height = 768) {
            setContent {
                ComCicloDeVida {
                    CompositionLocalProvider(LocalClipboardManager provides area) {
                        AppNoComputador(
                            bancada.db,
                            bancada.context,
                            bancada.pilha,
                            estado = bancada.gravacoes,
                            ativacao = ativacao,
                        )
                    }
                }
            }
            irPara("ATIVACAO")
            esperarTexto(CODIGO_DO_COMPUTADOR)
            teste(ativacao, area, bancada)
        }
    }
}

private fun codigoNaTela(ativacao: AtivacaoNoComputador): String = ativacao.controle.view().deviceCode!!

private fun aparelho(ativacao: AtivacaoNoComputador): UUID = DeviceCode.parse(codigoNaTela(ativacao))!!

private fun botao(rotulo: String) = hasText(rotulo).and(hasClickAction()).and(hasSetTextAction().not())

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.colarEAtivar(area: AreaDeMentira, codigo: String) {
    area.texto = AnnotatedString(codigo)
    tocar(botao(BOTAO_COLAR))
    tocar(botao(BOTAO_ATIVAR))
}

private const val VEJA = "Agora veja o aviso do robô em Instalação."

private fun parado(motivo: MotivoDoProblema, desistiu: Boolean = false) =
    EstadoDoMotor(pedido = true, parada = Parada(motivo, 0, desistiu))

/** Ativa com o robô da janela em [motor]: a tela diz [lembrete] (nulo: nada além do "Pronto!") e não liga nada. */
@OptIn(ExperimentalTestApi::class)
private fun ativarCom(motor: EstadoDoMotor, lembrete: String?) = naAtivacao { ativacao, area, bancada ->
    val robo = RoboDaAtivacao(motor)
    usarRobo(bancada.context, robo).use {
        colarEAtivar(area, GERADOR.issueTrial(aparelho(ativacao)).token)
        val pronto = "Pronto! Teste grátis ativado até quarta-feira, 13/01."
        esperarTexto(listOfNotNull(pronto, lembrete).joinToString(" "))
        waitForIdle()
    }
    assertEquals(0, robo.pedidosDeLigar)
}

@OptIn(ExperimentalTestApi::class)
class AtivacaoTest {
    @get:Rule val teto = Timeout.seconds(120)

    @Test
    fun `o menu abre a Ativacao com o codigo deste computador, que o botao copia`() = naAtivacao { ativacao, area, _ ->
        onNodeWithTag("menu-ATIVACAO").assertIsSelected()
        onNodeWithTag("menu-INSTALACAO").assertIsNotSelected()
        esperarTexto(AINDA_NAO_ATIVADO)
        assertEquals(1, quantos(codigoNaTela(ativacao)))
        tocar(botao(BOTAO_COPIAR))
        esperarTexto(CODIGO_COPIADO)
        assertEquals(codigoNaTela(ativacao), area.texto?.text)
    }

    @Test
    fun `o teste de 7 dias colado mostra ate quando vale e quantos dias faltam`() = naAtivacao { ativacao, area, _ ->
        colarEAtivar(area, GERADOR.issueTrial(aparelho(ativacao)).token)
        esperarTexto("Teste grátis até quarta-feira, 13/01")
        esperarTexto("Faltam 7 dias.")
        esperarTexto("Pronto! Teste grátis ativado até quarta-feira, 13/01. Agora ligue o robô em Instalação.")
        assertEquals(0, quantos(AINDA_NAO_ATIVADO))
        assertTrue(runBlocking { ativacao.podeLigarORobo() }.pode)
        // Continua dando para colar a renovação.
        assertEquals(1, quantos(CAMPO_DO_CODIGO))
    }

    @Test
    fun `com o robo desligado a tela manda ligar em Instalacao`() = ativarCom(EstadoDoMotor(), AGORA_LIGUE_O_ROBO)

    // O outro lado é o teste acima: sem a trava, a mesma situação manda ligar.
    @Test
    fun `com a trava do WhatsApp de verdade a tela nao manda ligar`() = ativarCom(
        EstadoDoMotor(travado = true),
        "O robô ainda não está liberado nesta versão de teste.",
    )

    @Test
    fun `com o robo que nao ligou e nao volta sozinho a tela manda tentar de novo`() = ativarCom(
        EstadoDoMotor(pedido = true, parada = Parada(MotivoDoProblema.NAO_LIGADO, 0)),
        "Agora abra Instalação e clique em “Tentar de novo”.",
    )

    // Nos casos abaixo a Instalação não tem o botão de ligar: só o de desligar.

    @Test
    fun `com o robo conectando a tela nao manda nada`() = ativarCom(EstadoDoMotor(pedido = true), null)

    @Test
    fun `na pausa pelo limite da hora a tela nao manda nada`() = ativarCom(
        EstadoDoMotor(pedido = true, parada = Parada(MotivoDoProblema.LIMITE_DA_HORA, 0)),
        null,
    )

    @Test
    fun `com o robo que volta sozinho a tela nao manda nada`() = ativarCom(
        EstadoDoMotor(pedido = true, parada = Parada(MotivoDoProblema.NAO_LIGADO, 0, voltaSozinho = true)),
        null,
    )

    @Test
    fun `sem ver o WhatsApp e ainda tentando a tela nao manda nada`() = ativarCom(parado(MotivoDoProblema.SEM_VER_O_WHATSAPP), null)

    @Test
    fun `sem ver o WhatsApp e desistido a tela manda ver a Instalacao`() =
        ativarCom(parado(MotivoDoProblema.SEM_VER_O_WHATSAPP, desistiu = true), VEJA)

    @Test
    fun `sem permissao a tela manda ver a Instalacao`() = ativarCom(parado(MotivoDoProblema.SEM_PERMISSAO), VEJA)

    @Test
    fun `na pausa de seguranca a tela manda ver a Instalacao`() = ativarCom(parado(MotivoDoProblema.PAUSOU_SOZINHO), VEJA)

    @Test
    fun `com a ponte que recusou a tela manda ver a Instalacao`() =
        ativarCom(parado(MotivoDoProblema.PONTE_RECUSOU, desistiu = true), VEJA)

    @Test
    fun `renovar com o robo respondendo nao manda nada`() =
        ativarCom(EstadoDoMotor(pedido = true, respondendo = true), null)

    @Test
    fun `a venda permanente tira o campo de colar`() = naAtivacao { ativacao, area, _ ->
        colarEAtivar(area, GERADOR.issue(aparelho(ativacao)))
        esperarTexto(ATIVADO_SEM_PRAZO)
        ate("o campo sair") { quantos(CAMPO_DO_CODIGO) == 0 }
        assertEquals(0, quantos("Faltam", parte = true))
    }

    @Test
    fun `codigo invalido ou do celular avisa e nada e ativado`() = naAtivacao { ativacao, area, _ ->
        tocar(botao(BOTAO_COLAR))
        esperarTexto(NADA_PARA_COLAR)
        colarEAtivar(area, "isto não é um código")
        esperarTexto("Código inválido. Confira se copiou o código inteiro.")
        colarEAtivar(area, GERADOR.issue(DeviceCode.deviceIdFor("0123456789abcdef", "com.barberflow.app")))
        esperarTexto("Este código é de outro aparelho. Mande o código deste computador para quem te vendeu.")
        assertEquals(1, quantos(AINDA_NAO_ATIVADO))
        assertTrue(!runBlocking { ativacao.podeLigarORobo() }.pode)
    }

    @Test
    fun `com a data adiantada o codigo pago parece vencido e a tela manda conferir a data`() = naAtivacao { ativacao, area, _ ->
        val pago = GERADOR.issuePaid(aparelho(ativacao), 1).token
        agora = EMISSAO.plus(Duration.ofDays(730))
        colarEAtivar(area, pago)
        esperarTexto("Este código já venceu. Peça um novo para quem te vendeu. $CONFIRA_A_DATA")
        // Corrigida a data, o MESMO código vale.
        agora = EMISSAO
        colarEAtivar(area, pago)
        esperarTexto("Pronto! Plano pago ativado até", parte = true)
        assertTrue(runBlocking { ativacao.podeLigarORobo() }.pode)
    }

    @Test
    fun `com a data atrasada a tela nao conta dias e manda conferir a data`() = naAtivacao { ativacao, area, _ ->
        agora = Instant.parse("2019-01-01T12:00:00Z")
        colarEAtivar(area, GERADOR.issueTrial(aparelho(ativacao)).token)
        esperarTexto("Teste grátis até quarta-feira, 13/01")
        esperarTexto(CONFIRA_A_DATA)
        assertEquals(0, quantos("Faltam", parte = true))
    }

    @Test
    fun `o Esc leva da Ativacao a Instalacao`() = naAtivacao { _, _, bancada ->
        assertTrue(runOnUiThread { bancada.pilha.voltar() })
        esperarTexto("3 passos rápidos.")
        onNodeWithTag("menu-INSTALACAO").assertIsSelected()
        onNodeWithTag("menu-ATIVACAO").assertIsNotSelected()
        assertEquals(0, quantos(CODIGO_DO_COMPUTADOR))
    }

    @Test
    fun `sem ativacao a janela nao oferece a tela`() = naCasca {
        esperarTexto("Marcos Vieira")
        assertEquals(0, quantos(ATIVACAO_TITULO))
    }

    @Test
    fun `os dias sao de calendario no fuso do negocio e nunca negativos`() {
        val sp = ZoneId.of("America/Sao_Paulo")
        val fim = Instant.parse("2027-01-14T02:59:59Z") // 13/01 às 23:59:59 em São Paulo
        assertEquals(7, diasRestantes(fim, EMISSAO, sp))
        assertEquals(1, diasRestantes(fim, Instant.parse("2027-01-13T02:59:00Z"), sp))
        assertEquals(0, diasRestantes(fim, Instant.parse("2027-01-13T03:00:00Z"), sp))
        assertEquals(0, diasRestantes(fim, Instant.parse("2027-02-01T00:00:00Z"), sp))
        assertEquals("Termina hoje.", textoDosDias(0))
        assertEquals("Falta 1 dia.", textoDosDias(1))
        assertEquals("Faltam 7 dias.", textoDosDias(7))
    }
}
