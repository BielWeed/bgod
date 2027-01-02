// A junção da ativação com o robô: a mesma instância para a janela e para o robô, e vencida ela cala. Nenhum teste daqui
// liga ponte ou robô: a trava do computador é recusada antes de qualquer processo nascer.
import ativacao.AtivacaoNoComputador
import ativacao.RecusaDoRobo
import com.barberflow.licensetool.ActivationIssuer
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import ligacao.Energia
import ligacao.ROBO_FALTA_CONTATO
import ligacao.ROBO_OUTRO_LIGADO
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import principal.AINDA_NAO_LIBERADO
import principal.Forma
import principal.OpcoesDoBarber
import principal.abrirBarber
import principal.ativacaoDoRobo

/** Par descartável: nasce no teste e some com ele. */
private val PAR_DA_JUNCAO = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
private const val KID_DA_JUNCAO = "bf-teste-juncao"
private val EMITIDO: Instant = Instant.parse("2027-01-06T12:00:00Z")

private val SEM_ENERGIA_NA_JUNCAO = object : Energia {
    override fun manter() = false
    override fun soltar() = Unit
}

/** Um computador de mentira: o relógio e o "ligado há quanto tempo" são do teste. */
private class Maquina(val casa: File) {
    var agora: Instant = EMITIDO
    var ligadoHaMs = 1_000_000L

    val ativacao = AtivacaoNoComputador(
        pasta = File(casa, "ativacao"),
        identificador = { "3f2504e0-4f89-11d3-9a0c-0305e82c3301" },
        chaves = mapOf(KID_DA_JUNCAO to PAR_DA_JUNCAO.public),
        relogio = { agora },
        ligadoHaMs = { ligadoHaMs },
    )

    /** Cola um teste de 7 dias, como a tela faz, e devolve quando ele vence. */
    fun colarTeste(): Instant = runBlocking {
        ativacao.controle.initialize()
        val aparelho = DeviceCode.parse(ativacao.controle.view().deviceCode!!)!!
        val emitido = ActivationIssuer(KID_DA_JUNCAO, PAR_DA_JUNCAO.private as ECPrivateKey, clock = { EMITIDO }).issueTrial(aparelho)
        ativacao.controle.activate(emitido.token)
        assertTrue(ativacao.podeLigarORobo().pode)
        emitido.expiresAt
    }

    /** Anda certo, de 20 em 20 horas, com o programa conferindo: não é um salto de data. */
    fun passarAte(fim: Instant) {
        while (agora.isBefore(fim)) {
            val passo = minOf(Duration.ofHours(20), Duration.between(agora, fim))
            agora = agora.plus(passo)
            ligadoHaMs += passo.toMillis()
            runBlocking { ativacao.podeLigarORobo() }
        }
    }
}

private fun naMaquina(teste: (Maquina) -> Unit) {
    val casa = Files.createTempDirectory("barberflow-juncao-").toFile()
    try {
        teste(Maquina(casa))
    } finally {
        casa.deleteRecursively()
    }
}

/** A forma de venda, para sobrar só a ativação. A ponte não existe e nunca é chamada. */
private fun liberado(casa: File) = OpcoesDoBarber(casa, ponte = File(casa, "ponte-que-nao-existe.exe"), forma = Forma.VENDA)

class JuncaoAtivacaoTest {
    @get:Rule val teto = Timeout.seconds(150)

    @Test
    fun `a janela e o robo recebem a mesma ativacao, e o codigo colado na janela vale na hora para o robo`() = naMaquina { maquina ->
        var vistas = 0
        val saida = abrirBarber(
            liberado(maquina.casa), {}, maquina.ativacao, energia = SEM_ENERGIA_NA_JUNCAO, pegarTrava = { null },
        ) { _, _, motor, daJanela ->
            vistas++
            assertSame(maquina.ativacao, daJanela)
            assertEquals(RecusaDoRobo.NAO_ATIVADO.frase, runBlocking { motor.ligar() })
            maquina.colarTeste()
            // Passou pela ativação e parou na trava seguinte: outro robô "ligado" no computador.
            assertEquals(ROBO_OUTRO_LIGADO, runBlocking { motor.ligar() })
        }
        assertEquals(0, saida)
        assertEquals(1, vistas)
    }

    @Test
    fun `ativacao vencida impede ligar e responder`() = naMaquina { maquina ->
        val doRobo = ativacaoDoRobo(maquina.ativacao)
        val prazo = maquina.colarTeste()
        assertTrue(runBlocking { doRobo.podeLigar() }.pode)
        assertTrue(doRobo.podeResponderAgora())

        maquina.passarAte(prazo.plusSeconds(1))

        // A pergunta rápida, a de antes de cada resposta, já diz não sozinha.
        assertFalse(doRobo.podeResponderAgora())
        val resposta = runBlocking { doRobo.podeLigar() }
        assertFalse(resposta.pode)
        assertEquals(RecusaDoRobo.TESTE_ACABOU.frase, resposta.motivo)
        assertFalse(resposta.tentarDeNovoSozinho)
        abrirBarber(
            liberado(maquina.casa), {}, maquina.ativacao, energia = SEM_ENERGIA_NA_JUNCAO, pegarTrava = { null },
        ) { _, _, motor, _ ->
            assertEquals(RecusaDoRobo.TESTE_ACABOU.frase, runBlocking { motor.ligar() })
            assertFalse(motor.estado.value.respondendo)
        }
    }

    @Test
    fun `prazo vencido so por data ainda nao confirmada e tentado de novo sozinho`() = naMaquina { maquina ->
        maquina.colarTeste()
        maquina.agora = EMITIDO.plus(Duration.ofDays(30))
        maquina.ligadoHaMs += 1_000
        val resposta = runBlocking { ativacaoDoRobo(maquina.ativacao).podeLigar() }
        assertFalse(resposta.pode)
        assertEquals(RecusaDoRobo.DATA_SUSPEITA.frase, resposta.motivo)
        assertTrue(resposta.tentarDeNovoSozinho)
    }

    @Test
    fun `ativacao ilegivel nao liga e e tentada de novo sozinha`() = naMaquina { maquina ->
        // Arquivo vazio: o que pode sobrar de uma queda de luz no meio da gravação.
        val pasta = File(maquina.casa, "ativacao").apply { mkdirs() }
        File(pasta, "activation.v1").writeText("")
        val resposta = runBlocking { ativacaoDoRobo(maquina.ativacao).podeLigar() }
        assertFalse(resposta.pode)
        assertEquals(RecusaDoRobo.SEM_LEITURA.frase, resposta.motivo)
        assertTrue(resposta.tentarDeNovoSozinho)
    }

    @Test
    fun `ativar nao abre o programa travado, e na de teste ainda falta o nome do contato`() = naMaquina { maquina ->
        maquina.colarTeste()
        // Montagem travada: ativado ou não, o robô não liga, e a ponte iria sem --so, que ela mesma recusa.
        val fechado = liberado(maquina.casa).copy(forma = Forma.TRAVADO)
        assertEquals(AINDA_NAO_LIBERADO, fechado.recusa)
        assertFalse("--so" in fechado.comandoDaPonte!!)
        abrirBarber(fechado, {}, maquina.ativacao, energia = SEM_ENERGIA_NA_JUNCAO, pegarTrava = { null }) { _, _, motor, _ ->
            // A tela de Ativação lê isto para não mandar ligar.
            assertTrue(motor.estado.value.travado)
            assertEquals(AINDA_NAO_LIBERADO, runBlocking { motor.ligar() })
        }
        abrirBarber(
            liberado(maquina.casa).copy(forma = Forma.TESTE), {}, maquina.ativacao, energia = SEM_ENERGIA_NA_JUNCAO,
            pegarTrava = { null },
        ) { _, _, motor, _ ->
            assertFalse(motor.estado.value.travado)
            assertTrue(motor.estado.value.soUmContato)
            assertEquals(ROBO_FALTA_CONTATO, runBlocking { motor.ligar() })
            // Com o nome passa por tudo e para na trava seguinte: "outro robô ligado".
            assertEquals(ROBO_OUTRO_LIGADO, runBlocking { motor.ligarSo("Contato Inventado") })
        }
        abrirBarber(
            liberado(maquina.casa), {}, maquina.ativacao, energia = SEM_ENERGIA_NA_JUNCAO, pegarTrava = { null },
        ) { _, _, motor, _ ->
            assertFalse(motor.estado.value.travado)
            assertFalse(motor.estado.value.soUmContato)
        }
        assertNull(liberado(maquina.casa).recusa)
    }

    @Test
    fun `a de teste tambem exige a ativacao`() = naMaquina { maquina ->
        abrirBarber(
            liberado(maquina.casa).copy(forma = Forma.TESTE), {}, maquina.ativacao, energia = SEM_ENERGIA_NA_JUNCAO,
            pegarTrava = { null },
        ) { _, _, motor, _ ->
            assertEquals(RecusaDoRobo.NAO_ATIVADO.frase, runBlocking { motor.ligarSo("Contato Inventado") })
        }
    }
}
