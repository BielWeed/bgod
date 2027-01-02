package ativacao

import android.util.AtomicFile
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationProblem
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.FileActivationStore
import com.barberflow.app.licensing.LicenseVerifier
import com.barberflow.licensetool.ActivationIssuer
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

private const val MAQUINA = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
private const val OUTRA_MAQUINA = "9b2d7c11-7a20-4c5e-8e0f-1d2a3b4c5d6e"
private const val KID = "bf-teste-computador"

/** Quarta, 6 de janeiro de 2027, 09:00 em São Paulo. O teste de 7 dias dali vale até o fim do dia 13. */
private val EMISSAO: Instant = Instant.parse("2027-01-06T12:00:00Z")

private fun parDeTeste(): KeyPair =
    KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

/** Par descartável: nasce no teste e some com ele. A chave de venda nunca entra aqui. */
private val PAR = parDeTeste()

private fun gerador(emitidoEm: Instant = EMISSAO, par: KeyPair = PAR) =
    ActivationIssuer(KID, par.private as ECPrivateKey, clock = { emitidoEm })

class AtivacaoNoComputadorTest {
    private val pastas = mutableListOf<File>()
    private var agora: Instant = EMISSAO
    private var ligadoHaMs = 1_000_000L

    private fun pastaNova(): File = Files.createTempDirectory("bf-ativacao-").toFile().also { pastas.add(it) }

    @After
    fun apagar() {
        pastas.forEach { it.deleteRecursively() }
    }

    /** Um programa aberto nesta [pasta], num computador com este identificador. Cada chamada é um "abrir de novo". */
    private fun abrir(pasta: File, maquina: String? = MAQUINA) = AtivacaoNoComputador(
        pasta = pasta,
        identificador = { maquina },
        chaves = mapOf(KID to PAR.public),
        relogio = { agora },
        ligadoHaMs = { ligadoHaMs },
    )

    private fun AtivacaoNoComputador.ligarControle(): ActivationController = controle.also { runBlocking { it.initialize() } }

    private fun AtivacaoNoComputador.colar(codigo: String): ActivationResult {
        val c = ligarControle()
        return runBlocking { c.activate(codigo) }
    }

    private fun AtivacaoNoComputador.resposta(): LicencaDoRobo = runBlocking { podeLigarORobo() }

    private fun AtivacaoNoComputador.idDaTela(): UUID = assertNotNullE(DeviceCode.parse(ligarControle().view().deviceCode!!))

    private fun <T : Any> assertNotNullE(valor: T?): T {
        assertNotNull(valor)
        return valor!!
    }

    /** O relógio anda certo de 20 em 20 horas até [fim], com o programa conferindo a cada passo. */
    private fun AtivacaoNoComputador.passarOTempoAte(fim: Instant) {
        while (agora.isBefore(fim)) {
            val passo = minOf(Duration.ofHours(20), Duration.between(agora, fim))
            agora = agora.plus(passo)
            ligadoHaMs += passo.toMillis()
            resposta()
        }
    }

    // ---- o código do computador ----

    @Test
    fun codigoEstavelDepoisDeReabrirENoMesmoFormatoDoGerador() {
        val pasta = pastaNova()
        val primeiro = abrir(pasta).ligarControle().view().deviceCode!!
        // Outra pasta (programa reinstalado, pasta apagada) e o identificador escrito de outro jeito: o mesmo código.
        val depois = abrir(pastaNova(), "  ${MAQUINA.uppercase()}  ").ligarControle().view().deviceCode!!
        assertEquals(primeiro, depois)
        assertTrue(primeiro, Regex("([0-9A-HJKMNP-TV-Z]{4}-){6}[0-9A-HJKMNP-TV-Z]{4}").matches(primeiro))
        assertNotNull("o gerador do dono precisa aceitar", DeviceCode.parse(primeiro))
    }

    @Test
    fun outraMaquinaTemOutroCodigo() {
        val pasta = pastaNova()
        assertNotEquals(
            abrir(pasta).ligarControle().view().deviceCode,
            abrir(pasta, OUTRA_MAQUINA).ligarControle().view().deviceCode,
        )
    }

    @Test
    fun semIdentificadorNadaLigaENadaQuebra() {
        for (ruim in listOf(null, "", "   ", "00000000-0000-0000-0000-000000000000", "{FFFFFFFF-FFFF-FFFF-FFFF-FFFFFFFFFFFF}")) {
            val programa = abrir(pastaNova(), ruim)
            assertEquals("$ruim", ActivationResult.NO_DEVICE_ID, programa.colar(gerador().issue(UUID.randomUUID())))
            assertNull("$ruim", programa.controle.view().deviceCode)
            assertEquals(LicencaDoRobo(RecusaDoRobo.SEM_CODIGO_DO_COMPUTADOR), programa.resposta())
        }
        val queLanca = AtivacaoNoComputador(
            pasta = pastaNova(),
            identificador = { error("registro bloqueado") },
            chaves = mapOf(KID to PAR.public),
            relogio = { agora },
            ligadoHaMs = { ligadoHaMs },
        )
        assertEquals(LicencaDoRobo(RecusaDoRobo.SEM_CODIGO_DO_COMPUTADOR), queLanca.resposta())
    }

    // ---- ativar ----

    @Test
    fun semCodigoNaoLiga() {
        assertEquals(LicencaDoRobo(RecusaDoRobo.NAO_ATIVADO), abrir(pastaNova()).resposta())
    }

    @Test
    fun testeDeSeteDiasDoGeradorLigaEContinuaDepoisDeReabrir() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        assertEquals(ActivationResult.ACTIVATED, programa.colar(gerador().issueTrial(programa.idDaTela()).token))
        assertEquals(LicencaDoRobo(null), programa.resposta())
        assertEquals(LicencaDoRobo(null), abrir(pasta).resposta())
    }

    @Test
    fun vendaPermanenteLigaMesmoComRelogioErrado() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        assertEquals(ActivationResult.ACTIVATED, programa.colar(gerador().issue(programa.idDaTela())))
        for (instante in listOf("1990-01-01T00:00:00Z", "2099-01-01T00:00:00Z")) {
            agora = Instant.parse(instante)
            assertTrue(instante, abrir(pasta).resposta().pode)
        }
    }

    @Test
    fun planoPagoVenceEAvisaPorQue() {
        val programa = abrir(pastaNova())
        val pago = gerador().issuePaid(programa.idDaTela(), 1)
        assertEquals(ActivationResult.ACTIVATED, programa.colar(pago.token))
        assertTrue(programa.resposta().pode)
        programa.passarOTempoAte(pago.expiresAt.plusSeconds(1))
        assertEquals(LicencaDoRobo(RecusaDoRobo.PLANO_ACABOU), programa.resposta())
    }

    @Test
    fun codigoJaVencidoERecusadoNaHoraDeColar() {
        val programa = abrir(pastaNova())
        val teste = gerador().issueTrial(programa.idDaTela())
        agora = teste.expiresAt
        assertEquals(ActivationResult.TRIAL_EXPIRED, programa.colar(teste.token))
        assertFalse(programa.resposta().pode)
    }

    // ---- assinatura e aparelho ----

    @Test
    fun assinaturaAdulteradaOuDeOutraChaveERecusada() {
        val programa = abrir(pastaNova())
        val id = programa.idDaTela()
        val bom = gerador().issueTrial(id).token
        val partes = bom.split('.')
        val assinatura = Base64.getUrlDecoder().decode(partes[2])
        assinatura[10] = (assinatura[10].toInt() xor 1).toByte()
        val comAssinaturaTrocada =
            "${partes[0]}.${partes[1]}.${Base64.getUrlEncoder().withoutPadding().encodeToString(assinatura)}"
        // Mesmo cabeçalho e assinatura, com o vencimento esticado para 2099.
        val claims = JSONObject(String(Base64.getUrlDecoder().decode(partes[1]))).put("expiresAt", "2099-01-01T00:00:00Z")
        val esticado =
            "${partes[0]}.${Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())}.${partes[2]}"
        val deOutraChave = gerador(par = parDeTeste()).issue(id)
        for (codigo in listOf(comAssinaturaTrocada, esticado, deOutraChave, "qualquer coisa", "")) {
            assertEquals(codigo, ActivationResult.INVALID_CODE, programa.colar(codigo))
        }
        assertFalse(programa.resposta().pode)
    }

    @Test
    fun codigoDoCelularNaoAtivaOComputadorNemOContrario() {
        val pasta = pastaNova()
        // Mesmo texto de identificador nos dois lados, de propósito: o que separa os códigos é o nome do programa.
        val doCelular = DeviceCode.deviceIdFor(MAQUINA, "com.barberflow.app")
        val programa = abrir(pasta)
        val doComputador = programa.idDaTela()
        assertNotEquals(doCelular, doComputador)

        for (vendaDoCelular in listOf(gerador().issue(doCelular), gerador().issueTrial(doCelular).token)) {
            assertEquals(ActivationResult.WRONG_DEVICE, programa.colar(vendaDoCelular))
        }
        assertFalse(programa.resposta().pode)

        val celular = ActivationController(FileActivationStore(File(pastaNova(), "activation.v1")), LicenseVerifier(mapOf(KID to PAR.public))) { doCelular }
        runBlocking {
            celular.initialize()
            assertEquals(ActivationResult.WRONG_DEVICE, celular.activate(gerador().issue(doComputador)))
        }
        assertFalse(celular.view().automationAllowed)
    }

    @Test
    fun codigoDoRevisorDaLojaNaoValeNoComputador() {
        val programa = abrir(pastaNova())
        val revisor = gerador().issuePaid(DeviceCode.REVIEW_DEVICE_ID, 12).token
        assertNotEquals(ActivationResult.ACTIVATED, programa.colar(revisor))
        assertFalse(programa.resposta().pode)
    }

    @Test
    fun arquivoCopiadoParaOutroComputadorNaoVale() {
        val origem = pastaNova()
        val programa = abrir(origem)
        programa.colar(gerador().issue(programa.idDaTela()))
        assertTrue(programa.resposta().pode)

        val destino = pastaNova()
        origem.copyRecursively(destino, overwrite = true)
        val outro = abrir(destino, OUTRA_MAQUINA)
        assertEquals(LicencaDoRobo(RecusaDoRobo.DE_OUTRO_APARELHO), outro.resposta())
        assertEquals(ActivationProblem.WRONG_DEVICE, outro.controle.view().problem)
    }

    // ---- arquivos ----

    @Test
    fun arquivoCorrompidoTravaEColarDeNovoConserta() {
        val estragos = listOf(ByteArray(0), byteArrayOf(-1, -2, -3), ByteArray(40_000) { 'a'.code.toByte() }, "lixo".toByteArray())
        for ((numero, estrago) in estragos.withIndex()) {
            val pasta = pastaNova()
            val inicial = abrir(pasta)
            val codigo = gerador().issueTrial(inicial.idDaTela()).token
            inicial.colar(codigo)
            File(pasta, "activation.v1").writeBytes(estrago)
            val reaberto = abrir(pasta)
            assertFalse("estrago $numero", reaberto.resposta().pode)
            assertEquals("estrago $numero", ActivationResult.ACTIVATED, reaberto.colar(codigo))
            assertTrue("estrago $numero", reaberto.resposta().pode)
        }
    }

    @Test
    fun arquivoDaAtivacaoApagadoPedeOCodigoDeNovoSemDevolverDias() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        val teste = gerador().issueTrial(programa.idDaTela())
        programa.colar(teste.token)
        programa.passarOTempoAte(teste.expiresAt.plusSeconds(1))
        assertTrue(File(pasta, "activation.v1").delete())
        agora = EMISSAO
        val reaberto = abrir(pasta)
        assertEquals(LicencaDoRobo(RecusaDoRobo.NAO_ATIVADO), reaberto.resposta())
        assertEquals(ActivationResult.TRIAL_EXPIRED, reaberto.colar(teste.token))
    }

    @Test
    fun gravacaoInterrompidaNaoEstragaOQueValiaNemAtivaNada() {
        val pasta = pastaNova()
        // Queda no meio da primeira gravação: só o provisório existe.
        File(pasta, "activation.v1.new").writeText("metade")
        assertEquals(LicencaDoRobo(RecusaDoRobo.NAO_ATIVADO), abrir(pasta).resposta())
        val programa = abrir(pasta)
        assertEquals(ActivationResult.ACTIVATED, programa.colar(gerador().issue(programa.idDaTela())))
        // Queda no meio de uma gravação por cima: o que valia continua valendo.
        File(pasta, "activation.v1.new").writeText("metade")
        assertTrue(abrir(pasta).resposta().pode)
    }

    @Test
    fun doisColandoAoMesmoTempoNaoRebaixamOPermanente() {
        repeat(20) {
            val pasta = pastaNova()
            val programa = abrir(pasta)
            val id = programa.idDaTela()
            val controle = programa.controle
            runBlocking {
                val permanente = async(Dispatchers.Default) { controle.activate(gerador().issue(id)) }
                val teste = async(Dispatchers.Default) { controle.activate(gerador().issueTrial(id).token) }
                permanente.await()
                teste.await()
            }
            agora = Instant.parse("2099-01-01T00:00:00Z")
            assertTrue(abrir(pasta).resposta().pode)
            agora = EMISSAO
        }
    }

    // ---- relógio ----

    @Test
    fun voltarORelogioDepoisDeVencidoNaoRevive() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        val teste = gerador().issueTrial(programa.idDaTela())
        programa.colar(teste.token)
        programa.passarOTempoAte(teste.expiresAt.plusSeconds(1))
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), programa.resposta())
        agora = EMISSAO
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), programa.resposta())
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(pasta).resposta())
    }

    @Test
    fun voltarORelogioNoMeioDoTesteNaoDevolveDias() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issueTrial(programa.idDaTela()).token)
        val seisDiasDepois = EMISSAO.plus(Duration.ofDays(6))
        programa.passarOTempoAte(seisDiasDepois)
        agora = EMISSAO
        val reaberto = abrir(pasta)
        assertTrue(reaberto.resposta().pode)
        assertEquals(seisDiasDepois, reaberto.controle.effectiveNow())
    }

    @Test
    fun dataAdiantadaPorEnganoNaoQueimaOPlano() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issueTrial(programa.idDaTela()).token)
        agora = EMISSAO.plus(Duration.ofDays(30))
        ligadoHaMs += 1_000
        assertEquals(LicencaDoRobo(RecusaDoRobo.DATA_SUSPEITA), programa.resposta())
        agora = EMISSAO.plus(Duration.ofHours(1))
        ligadoHaMs += 1_000
        assertTrue(programa.resposta().pode)
        assertTrue(abrir(pasta).resposta().pode)
    }

    @Test
    fun dataAdiantadaQueFicaDePeSeisHorasPassaAValer() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issueTrial(programa.idDaTela()).token)
        agora = EMISSAO.plus(Duration.ofDays(30))
        programa.resposta()
        agora = agora.plus(Duration.ofHours(6))
        ligadoHaMs += Duration.ofHours(6).toMillis()
        programa.resposta()
        agora = EMISSAO
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(pasta).resposta())
    }

    /** Um teste que já venceu, com as duas marcas do relógio gravadas, e o relógio voltado para o primeiro dia. */
    private fun testeVencidoComRelogioVoltado(pasta: File) {
        val programa = abrir(pasta)
        val teste = gerador().issueTrial(programa.idDaTela())
        programa.colar(teste.token)
        programa.passarOTempoAte(teste.expiresAt.plusSeconds(1))
        agora = EMISSAO
    }

    private fun apagarRelogio(pasta: File, prefixo: String) {
        val arquivos = pasta.listFiles()!!.filter { it.isFile && it.name.startsWith(prefixo) }
        assertTrue("nada para apagar com $prefixo", arquivos.isNotEmpty())
        arquivos.forEach { assertTrue(it.delete()) }
    }

    @Test
    fun apagarSoUmaDasMarcasDoRelogioNaoDevolveOTeste() {
        val semAPrimeira = pastaNova()
        testeVencidoComRelogioVoltado(semAPrimeira)
        apagarRelogio(semAPrimeira, "activation-clock")
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(semAPrimeira).resposta())

        val semASegunda = pastaNova()
        testeVencidoComRelogioVoltado(semASegunda)
        apagarRelogio(File(semASegunda, "marca"), "marca")
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(semASegunda).resposta())
    }

    /**
     * Limite que sobra sem servidor: quem acha e apaga as DUAS marcas e volta a data recupera o teste. (O outro: voltar
     * a data menos de 6 h depois de abrir já vencido; ver [dataAdiantadaPorEnganoNaoQueimaOPlano].)
     */
    @Test
    fun limiteConhecidoApagarAsDuasMarcasDoRelogioDevolveOTeste() {
        val pasta = pastaNova()
        testeVencidoComRelogioVoltado(pasta)
        apagarRelogio(pasta, "activation-clock")
        apagarRelogio(File(pasta, "marca"), "marca")
        assertTrue(abrir(pasta).resposta().pode)
    }

    @Test
    fun quemFoiTravadoPeloRelogioVoltaComUmCodigoNovo() {
        val pasta = pastaNova()
        testeVencidoComRelogioVoltado(pasta)
        val programa = abrir(pasta)
        val pago = gerador().issuePaid(programa.idDaTela(), 1)
        assertEquals(ActivationResult.ACTIVATED, programa.colar(pago.token))
        assertTrue(programa.resposta().pode)
    }

    @Test
    fun planoQueVenceComORoboLigadoParaDeResponderNaHora() {
        val programa = abrir(pastaNova())
        assertFalse("antes de perguntar se pode ligar", programa.podeResponderAgora())
        val teste = gerador().issueTrial(programa.idDaTela())
        programa.colar(teste.token)
        assertTrue(programa.resposta().pode)
        assertTrue(programa.podeResponderAgora())
        agora = teste.expiresAt.minusSeconds(1)
        assertTrue(programa.podeResponderAgora())
        agora = teste.expiresAt
        assertFalse(programa.podeResponderAgora())
    }

    @Test
    fun ativacaoPermanenteEmDiscoObjetoNovoRespondeSimSemClique() {
        val pasta = pastaNova()
        val primeiro = abrir(pasta)
        primeiro.colar(gerador().issue(primeiro.idDaTela()))
        val pergunta = runBlocking { abrir(pasta).prepararParaORobo() }
        assertTrue(pergunta())
        assertFalse("sem preparar, não", abrir(pasta).podeResponderAgora())
    }

    @Test
    fun aPerguntaDoRoboNaoGravaNoDisco() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issueTrial(programa.idDaTela()).token)
        val pergunta = runBlocking { programa.prepararParaORobo() }
        val marca = File(pasta, "activation-clock.v1")
        val antes = marca.readText()
        agora = EMISSAO.plus(Duration.ofHours(5))
        assertTrue(pergunta())
        assertEquals(antes, marca.readText())
    }

    @Test
    fun oTempoParaConfirmarADataContaMesmoFechandoEAbrindoOPrograma() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issueTrial(programa.idDaTela()).token)
        agora = EMISSAO.plus(Duration.ofDays(30))
        programa.resposta()
        // Fechou o programa e abriu seis horas depois, sem desligar o computador.
        agora = agora.plus(Duration.ofHours(6))
        ligadoHaMs += Duration.ofHours(6).toMillis()
        abrir(pasta).resposta()
        agora = EMISSAO
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(pasta).resposta())
    }

    @Test
    fun quedaNoMeioDaGravacaoNaoApagaAAtivacao() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issue(programa.idDaTela()))
        // A força cai no meio da gravação seguinte: nem terminou nem desfez.
        val saida = AtomicFile(File(pasta, "activation.v1")).startWrite()
        saida.write("metade".toByteArray())
        saida.close()
        assertTrue(abrir(pasta).resposta().pode)
    }

    @Test
    fun apagarSoAPrimeiraMarcaDoSaltoNaoZeraAEspera() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issueTrial(programa.idDaTela()).token)
        agora = EMISSAO.plus(Duration.ofDays(30))
        programa.resposta()
        apagarRelogio(pasta, "activation-clock-jump")
        agora = agora.plus(Duration.ofHours(6))
        ligadoHaMs += Duration.ofHours(6).toMillis()
        abrir(pasta).resposta()
        agora = EMISSAO
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(pasta).resposta())
    }

    @Test
    fun oTempoLigadoNaoEAHoraDoRelogio() {
        // A hora do relógio, em milissegundos, passa de 50 anos; nenhum computador fica 400 dias ligado.
        val ligadoHa = ligadoHaQuantoTempoMs()
        assertTrue("$ligadoHa", ligadoHa in 0 until Duration.ofDays(400).toMillis())
    }

    @Test
    fun foraDoWindowsNaoSeInventaUmIdentificador() {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"))
        assertNull(MachineGuidDoWindows().ler())
    }

    /** O `doUsuario` não recebe pasta de teste: confere-se onde ele guardaria, sem ler nem gravar nada. */
    @Test
    fun aAtivacaoDoUsuarioGuardaASegundaMarcaEmOutraPasta() {
        fun campo(de: Any, nome: String): Any = de.javaClass.getDeclaredField(nome).apply { isAccessible = true }.get(de)!!
        val relogioGuardado = campo(AtivacaoNoComputador.doUsuario.controle, "clockStore")
        val (primeira, segunda) = listOf("primeiro", "segundo").map { campo(campo(relogioGuardado, it), "file") as File }
        val casa = System.getProperty("user.home")
        assertEquals(File(pastaDaAtivacao(System.getenv("LOCALAPPDATA"), casa), "activation-clock.v1"), primeira)
        assertEquals(File(pastaDaMarcaDoRelogio(System.getenv("APPDATA"), casa), "marca.v1"), segunda)
    }

    /** Um teste a um minuto de vencer, com as duas marcas gravadas; no vencimento a segunda recusa a gravação. */
    private fun venceComASegundaMarcaPresa(pasta: File): AtivacaoNoComputador {
        val programa = abrir(pasta)
        val teste = gerador().issueTrial(programa.idDaTela())
        programa.colar(teste.token)
        programa.passarOTempoAte(teste.expiresAt.minusSeconds(60))
        // Uma pasta no lugar do provisório (com algo dentro, para não ser varrida) faz a gravação falhar.
        val preso = File(pasta, "marca/marca.v1.new")
        assertTrue(File(preso, "dentro").mkdirs())
        programa.passarOTempoAte(teste.expiresAt.plusSeconds(1))
        assertTrue(preso.deleteRecursively())
        return programa
    }

    private fun semAPrimeiraMarcaEComADataVoltada(pasta: File) {
        apagarRelogio(pasta, "activation-clock")
        agora = EMISSAO
        assertEquals(LicencaDoRobo(RecusaDoRobo.TESTE_ACABOU), abrir(pasta).resposta())
    }

    @Test
    fun marcaQueNaoGravouNoVencimentoEGravadaNaRodadaSeguinte() {
        val pasta = pastaNova()
        venceComASegundaMarcaPresa(pasta).resposta()
        semAPrimeiraMarcaEComADataVoltada(pasta)
    }

    @Test
    fun marcaQueFicouParaTrasERegravadaAoAbrirDeNovo() {
        val pasta = pastaNova()
        venceComASegundaMarcaPresa(pasta)
        // Fechou antes da rodada seguinte.
        abrir(pasta).resposta()
        semAPrimeiraMarcaEComADataVoltada(pasta)
    }

    /** O salto já confirmado que não pôde ser apagado não pode dar à próxima data errada a espera já andada. */
    @Test
    fun saltoJaConfirmadoQueSobrouNaoEncurtaAEsperaDaDataErradaSeguinte() {
        val pasta = pastaNova()
        val programa = abrir(pasta)
        programa.colar(gerador().issuePaid(programa.idDaTela(), 6).token)
        // A segunda marca não grava mais, e o salto salvo nunca é apagado.
        assertTrue(File(pasta, "marca/marca.v1.new/dentro").mkdirs())
        fun depois(horas: Long, quem: AtivacaoNoComputador) {
            agora = agora.plus(Duration.ofHours(horas))
            ligadoHaMs += Duration.ofHours(horas).toMillis()
            quem.resposta()
        }
        val hoje = EMISSAO.plus(Duration.ofDays(30))
        agora = hoje
        programa.resposta()
        depois(5, programa)
        depois(1, programa) // confirmado: a data está certa
        // O computador religa com a data errada, depois do fim do plano, e fica assim uma hora.
        ligadoHaMs = 1_000
        agora = EMISSAO.plus(Duration.ofDays(800))
        val religado = abrir(pasta)
        religado.resposta()
        depois(1, religado)
        agora = hoje.plus(Duration.ofHours(7))
        assertTrue("o plano pago foi dado como vencido", abrir(pasta).resposta().pode)
    }

    // ---- as peças do computador ----

    @Test
    fun aChavePublicaEAMesmaDoAplicativo() {
        val doAplicativo = JSONObject(File(System.getProperty("barberflow.chavesDoApp")).readText().trimStart('\uFEFF'))
        val embutidas = chavesDoAplicativo()
        assertEquals(doAplicativo.keys().asSequence().toSet(), embutidas.keys)
        for ((kid, chave) in embutidas) {
            assertEquals(doAplicativo.getString(kid), Base64.getEncoder().encodeToString(chave.encoded))
            assertEquals(256, (chave as ECPublicKey).params.order.bitLength())
        }
        assertFalse("bf-teste-2026-09-a" in embutidas)
    }

    @Test
    fun chaveIlegivelNaoLiberaNada() {
        for (ruim in listOf("", "{}", "nada", """{"a":"b"}""", " ".repeat(20_000))) {
            assertEquals(ruim.take(20), emptyMap<String, Any>(), lerChaves(ruim))
        }
    }

    @Test
    fun aAtivacaoFicaNumaPastaSoDelaForaDosDadosDoPrograma() {
        assertEquals(File("C:\\Local", "BarberFlow-Ativacao"), pastaDaAtivacao("C:\\Local", "C:\\Users\\x"))
        assertEquals(File(File("C:\\Users\\x", "AppData/Local"), "BarberFlow-Ativacao"), pastaDaAtivacao(null, "C:\\Users\\x"))
        assertEquals(pastaDaAtivacao(null, "C:\\Users\\x"), pastaDaAtivacao("  ", "C:\\Users\\x"))
        assertEquals(File("C:\\Roaming", "BarberFlow-Marca"), pastaDaMarcaDoRelogio("C:\\Roaming", "C:\\Users\\x"))
        assertEquals(
            File(File("C:\\Users\\x", "AppData/Roaming"), "BarberFlow-Marca"),
            pastaDaMarcaDoRelogio(null, "C:\\Users\\x"),
        )
    }
}
