package ligacao

import android.content.Context
import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.MessagingSettings
import com.sun.jna.Native
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import plataforma.PreferenciasEmArquivo

/** Um "robô por computador" de mentira: o teste não disputa o objeto de verdade do Windows com outro programa. */
private class TravaFalsa {
    @Volatile var presa = false
    fun pegar(): AutoCloseable? = synchronized(this) {
        if (presa) return null
        presa = true
        AutoCloseable { synchronized(this) { presa = false } }
    }
}

private class EnergiaFalsa(private val aceita: Boolean = true) : Energia {
    val chamadas = CopyOnWriteArrayList<String>()
    override fun manter(): Boolean {
        chamadas.add("manter")
        return aceita
    }

    override fun soltar() {
        chamadas.add("soltar")
    }
}

/** Sai sem fechar a ponte (que nunca lê nada): só o gancho de saída a encerra. */
object SaiSemFechar {
    @JvmStatic fun main(args: Array<String>) {
        System.setProperty("barberflow.classpath", System.getProperty("java.class.path"))
        LigacaoComAPonte(javaDoTeste("ligacao.PonteSurda"))
        // No Windows o console (conhost) também aparece como filho e morre sozinho: o que interessa é o java da ponte.
        val daPonte = ProcessHandle.current().children().filter { "java" in it.info().command().orElse("") }.findFirst()
        println(daPonte.get().pid())
        System.out.flush()
        kotlin.system.exitProcess(0)
    }
}

/** O motor da janela ligado ao robô real e a uma ponte de mentira que é um processo de verdade. */
class MotorDoRoboTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(150)

    private lateinit var dados: File
    private lateinit var contexto: Context
    private lateinit var ajustes: MessagingSettings
    private lateinit var db: AppDatabase
    private lateinit var servidor: ServidorDaPonte
    private val motores = mutableListOf<MotorDoRobo>()
    private val trava = TravaFalsa()
    private val energia = EnergiaFalsa()
    @Volatile private var ativado = true

    private val rapidos = Tempos(juntarMs = 200, aparecerMs = 20_000, resultadoMs = 20_000, reiniciosMs = listOf(50, 50), folgaDoApertoMs = 0, juntarVelhasMs = 200, trocaMs = 300)
    private val prazos = PrazosDoMotor(prontaMs = 30_000, pararMs = 12_000, cancelarMs = 4_000, olharMs = 50, conferirAtivacaoMs = 3_600_000)

    @Before fun abrir() {
        dados = pasta.newFolder("dados")
        contexto = Context(dados)
        ajustes = MessagingSettings(contexto)
        db = AppDatabase.open(File(dados, "barber-flow.db"))
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
            db.dao().saveService(ServiceEntity("corte", "Corte", 30, 3500))
            db.dao().saveProfessional(ProfessionalEntity("joao", "João"))
            for (dia in 1..7) db.dao().saveWorkingHours(WorkingHoursEntity("dia$dia", "joao", dia, 0, 24 * 60 - 1))
        }
        servidor = ServidorDaPonte()
    }

    @After fun fechar() {
        runBlocking { motores.forEach { it.encerrar() } }
        servidor.close()
        db.close()
        contexto.close()
    }

    // ---------- apoio ----------

    private fun motor(
        tempos: Tempos = rapidos,
        prazos: PrazosDoMotor = this.prazos,
        ponte: List<String>? = servidor.comando() + "Teste",
        recusa: String? = null,
        energia: Energia = this.energia,
        podeLigar: () -> Boolean = { ativado },
        conferencia: suspend () -> Licenca = { Licenca(podeLigar()) },
        soUmContato: Boolean = false,
        forma: String = "",
    ) = MotorDoRobo(
        db, contexto, ponte, Ativacao(conferencia, podeLigar), energia,
        recusa = recusa, pegarTrava = trava::pegar, tempos = tempos, prazos = prazos,
        soUmContato = soUmContato, forma = forma,
    ).also(motores::add)

    private fun MotorDoRobo.agora() = estado.value

    private fun ate(oque: String, condicao: () -> Boolean) {
        val fim = System.currentTimeMillis() + 20_000
        while (!condicao()) {
            if (System.currentTimeMillis() > fim) throw AssertionError("não aconteceu: $oque; estado: ${motores.map { it.agora() }}")
            Thread.sleep(20)
        }
    }

    /** A ponte que o robô acabou de abrir, sem dizer nada ainda. */
    private fun aberta(): Conexao = servidor.aceitar()

    private fun Conexao.pronta() = manda("t" to "pronto", "app" to "Teste")

    private var ultimoId = 0
    private var proximoWin = 100L

    private fun Conexao.escreve(de: String, texto: String, antiga: Boolean = false, quando: Long = System.currentTimeMillis(), win: Long = proximoWin++): Int {
        val id = ++ultimoId
        manda("t" to "msg", "id" to id, "win" to win, "quando" to quando, "de" to de, "texto" to texto, "antiga" to antiga)
        manda("t" to "apareceu", "id" to id)
        return id
    }

    private fun Conexao.enviado(id: Int) = manda("t" to "enviado", "id" to id, "apertou" to System.currentTimeMillis())

    private fun Conexao.pedido(id: Int): String = espera(id, "resp", "ignorar").getString("t")

    private fun ligado(motor: MotorDoRobo): Conexao {
        assertNull(runBlocking { motor.ligar() })
        val ponte = aberta()
        ponte.pronta()
        ate("o robô responder") { motor.agora().respondendo }
        return ponte
    }

    /** Os programas java que este teste iniciou e ainda vivem (o console do Windows não conta). */
    private fun filhos() = ProcessHandle.current().descendants()
        .filter { it.isAlive && "java" in it.info().command().orElse("") }.count()

    private fun semFilhos() = ate("nenhum processo sobrar") { filhos() == 0L }

    private fun linhaDaSaida() = runBlocking { db.dao().outboxMessages() }.single()

    // ---------- ligar ----------

    @Test fun nasceDesligadoENaoAbreAPonte() {
        val motor = motor()
        runBlocking { motor.religarSeEscolhido() }
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertFalse(motor.agora().pedido)
        assertFalse(motor.agora().respondendo)
        assertNull(motor.agora().parada)
        assertFalse(ajustes.operationalEnabled)
    }

    @Test fun soDizQueRespondeComAPonteProntaEContaOAplicativoVigiado() {
        val motor = motor()
        assertNull(runBlocking { motor.ligar() })
        val ponte = aberta()
        assertEquals("Teste", ponte.app)
        Thread.sleep(300)
        assertTrue(motor.agora().pedido)
        assertFalse("disse que responde sem a ponte pronta", motor.agora().respondendo)
        assertNull("ligando não é problema", motor.agora().parada)
        ponte.pronta()
        ate("o robô responder") { motor.agora().respondendo }
        assertTrue(trava.presa)
    }

    @Test fun semAtivacaoRecusaPonteAusenteEConferenciaQueQuebraNaoLigam() {
        ativado = false
        assertEquals(ROBO_SEM_ATIVACAO, runBlocking { motor().ligar() })
        assertEquals(ROBO_SEM_ATIVACAO, runBlocking { motor(podeLigar = { error("ativação quebrada") }).ligar() })
        ativado = true
        assertEquals("não liberado", runBlocking { motor(recusa = "não liberado").ligar() })
        assertEquals(ROBO_FALTA_PONTE, runBlocking { motor(ponte = null).ligar() })
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertFalse(ajustes.operationalEnabled)
        assertFalse(trava.presa)
        assertFalse(motores.last().agora().pedido)
    }

    @Test fun cincoCliquesJuntosSobemUmaPonteSo() {
        val motor = motor()
        runBlocking { (1..5).map { async(Dispatchers.Default) { motor.ligar() } }.awaitAll() }
        aberta().pronta()
        ate("o robô responder") { motor.agora().respondendo }
        // Com a ponte já de pé, outro clique também não pode trocar o robô por um segundo.
        assertNull(runBlocking { motor.ligar() })
        assertTrue("subiu outra ponte: resposta em dobro", servidor.ninguemLigaEm(2_000))
        assertTrue(motor.agora().respondendo)
    }

    @Test fun segundoRoboNaoLigaEnquantoOPrimeiroEstaLigado() {
        val primeiro = motor()
        ligado(primeiro)
        val outraPasta = Context(pasta.newFolder("outra"))
        val segundo = MotorDoRobo(
            db, outraPasta, servidor.comando() + "Teste", Ativacao({ Licenca(true) }, { true }), EnergiaFalsa(),
            pegarTrava = trava::pegar, tempos = rapidos, prazos = prazos,
        )
        motores.add(segundo)
        assertEquals(ROBO_OUTRO_LIGADO, runBlocking { segundo.ligar() })
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertFalse(segundo.agora().pedido)
        runBlocking { primeiro.desligar() }
        assertNull(runBlocking { segundo.ligar() })
        aberta()
        runBlocking { segundo.encerrar() }
        outraPasta.close()
    }

    @Test fun ligarQueDesisteSoltaATravaDoComputadorNaHora() {
        lateinit var motor: MotorDoRobo
        // Quem solta: o próprio Ligar (verdadeiro) ou o Desligar que ficou na fila. Pela fila não há como distinguir de fora.
        val soltouPeloLigar = CopyOnWriteArrayList<Boolean>()
        motor = MotorDoRobo(
            db, contexto, servidor.comando() + "Teste", Ativacao({ Licenca(true) }, { true }), energia,
            pegarTrava = {
                // Já com a trava e antes da gravação: é a fresta em que a dona manda desligar.
                motor.pedirParaDesligar()
                AutoCloseable { soltouPeloLigar.add(Thread.currentThread().stackTrace.any { it.methodName == "ligarAgora" }) }
            },
            tempos = rapidos, prazos = prazos,
        ).also(motores::add)
        assertNull(runBlocking { motor.ligar() })
        // Entra na fila depois do Desligar pendente: na volta, quem tinha de soltar já soltou.
        runBlocking { motor.desligar() }
        assertEquals(listOf(true), soltouPeloLigar.toList())
        assertTrue(servidor.ninguemLigaEm(500))
    }

    @Test fun escolhaQueNaoGravaNaoLiga() {
        // A pasta no lugar do arquivo temporário faz toda gravação das escolhas falhar.
        assertTrue(File(dados, "robo_do_computador.json.novo").mkdirs())
        val motor = motor()
        assertEquals(ROBO_NAO_GRAVOU, runBlocking { motor.ligar() })
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertFalse(trava.presa)
        assertTrue(ajustes.paused)
    }

    // ---------- versão de teste: um contato só ----------

    @Test fun naVersaoDeTesteSemContatoNaoLigaENaoAbreAPonte() {
        val motor = motor(soUmContato = true)
        assertEquals(ROBO_FALTA_CONTATO, runBlocking { motor.ligar() })
        assertEquals(ROBO_FALTA_CONTATO, runBlocking { motor.ligarSo("   ") })
        assertEquals(ROBO_CONTATO_INVALIDO, runBlocking { motor.ligarSo("Teste \"Robo\"") })
        assertEquals(ROBO_CONTATO_INVALIDO, runBlocking { motor.ligarSo("Teste\\") })
        assertEquals(ROBO_CONTATO_INVALIDO, runBlocking { motor.ligarSo("Teste\nRobo") })
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertFalse(motor.agora().pedido)
        assertFalse(trava.presa)
        assertTrue(motor.agora().soUmContato)
        assertNull(motor.agora().contato)
    }

    @Test fun naVersaoDeTesteONomeVaiNoSoDaPonteENinguemMaisERespondido() {
        val motor = motor(soUmContato = true)
        assertNull(runBlocking { motor.ligarSo("  Teste Robo  ") })
        val ponte = aberta()
        assertEquals("Teste --so Teste Robo", ponte.app)
        ponte.pronta()
        ate("o robô responder") { motor.agora().respondendo }
        assertEquals("Teste Robo", motor.agora().contato)
        // A ponte de verdade nem entregaria esta; se entregar, o robô também a larga sem ler.
        assertEquals("ignorar", ponte.pedido(ponte.escreve("Outra Pessoa", "oi")))
        val doTeste = ponte.escreve("Teste Robo", "oi")
        assertEquals("resp", ponte.pedido(doTeste))
        ponte.enviado(doTeste)
        ate("a resposta ser dada por enviada") { runBlocking { db.dao().outboxMessages() }.any { it.state == "SENT" } }
        assertEquals(1, runBlocking { db.dao().outboxMessages() }.size)
    }

    @Test fun naVersaoDeTesteOContatoNaoTrocaComORoboLigado() {
        val motor = motor(soUmContato = true)
        assertNull(runBlocking { motor.ligarSo("Ana") })
        aberta().pronta()
        ate("o robô responder") { motor.agora().respondendo }
        assertEquals(ROBO_TROQUE_DESLIGANDO, runBlocking { motor.ligarSo("Bia") })
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertEquals("Ana", motor.agora().contato)
        assertNull(runBlocking { motor.desligar() })
        assertNull(runBlocking { motor.ligarSo("Bia") })
        assertEquals("Teste --so Bia", aberta().app)
    }

    @Test fun naVersaoDeTesteReabrirReligaSoParaOMesmoContato() {
        val primeiro = motor(soUmContato = true)
        assertNull(runBlocking { primeiro.ligarSo("Ana") })
        assertEquals("Teste --so Ana", aberta().app)
        assertTrue(runBlocking { primeiro.encerrar() })
        val segundo = motor(soUmContato = true)
        runBlocking { segundo.religarSeEscolhido() }
        assertEquals("Teste --so Ana", aberta().app)
    }

    @Test fun foraDaVersaoDeTesteNaoSeLigaPorNome() {
        assertEquals(ROBO_NAO_DEU, runBlocking { motor().ligarSo("Ana") })
        assertTrue(servidor.ninguemLigaEm(1_500))
    }

    // ---------- atualizar (mesma forma) e trocar de forma ----------

    /** O que o programa anterior deixou na pasta de dados, que fica ao instalar por cima. */
    private fun ficouGravado(ligadoCom: String?, ligado: Boolean = true) {
        val editor = contexto.getSharedPreferences(ARQUIVO_DAS_ESCOLHAS, Context.MODE_PRIVATE).edit()
            .putBoolean("deixar_ligado", ligado).putString("contato_de_teste", "Ana")
        if (ligadoCom != null) editor.putString("ligado_com", ligadoCom)
        assertTrue(editor.commit())
        ajustes.operationalEnabled = true
        ajustes.paused = false
    }

    private fun naoReligaEAvisa(motor: MotorDoRobo) {
        runBlocking { motor.religarSeEscolhido() }
        assertTrue("religou sozinho depois de trocar de forma", servidor.ninguemLigaEm(1_500))
        assertFalse(motor.agora().pedido)
        assertTrue("desligado em silêncio", motor.agora().desligadoPelaTroca)
        assertFalse(trava.presa)
    }

    @Test fun atualizarAMesmaFormaVoltaLigado() {
        // A marca que a versão anterior gravava levava a versão e a hora da instalação.
        ficouGravado("venda|1.0.0|1700000000000")
        val novo = motor(forma = "venda")
        runBlocking { novo.religarSeEscolhido() }
        aberta()
        assertFalse(novo.agora().desligadoPelaTroca)
        assertTrue(novo.agora().pedido)
    }

    @Test fun atualizarAVersaoDeTesteVoltaLigadoParaOMesmoContato() {
        ficouGravado("teste|0.1.3|1700000000000")
        val novo = motor(soUmContato = true, forma = "teste")
        runBlocking { novo.religarSeEscolhido() }
        assertEquals("Teste --so Ana", aberta().app)
        assertFalse(novo.agora().desligadoPelaTroca)
    }

    @Test fun trocarDeFormaExigeOCliqueEDizNaTela() {
        ficouGravado("teste|0.1.3|1")
        val novo = motor(forma = "venda")
        naoReligaEAvisa(novo)
        assertTrue(runBlocking { novo.encerrar() })
        // Reaberto, continua avisando; voltar à forma anterior sem ter clicado também exige o clique.
        naoReligaEAvisa(motor(forma = "venda"))
        val antigo = motor(soUmContato = true, forma = "teste")
        naoReligaEAvisa(antigo)

        assertNull(runBlocking { antigo.ligar() })
        aberta()
        assertFalse(antigo.agora().desligadoPelaTroca)
        assertTrue(runBlocking { antigo.encerrar() })
        val deNovo = motor(soUmContato = true, forma = "teste")
        runBlocking { deNovo.religarSeEscolhido() }
        aberta()
        assertFalse(deNovo.agora().desligadoPelaTroca)
    }

    @Test fun escolhaSemMarcaContaComoOutraForma() {
        ficouGravado(ligadoCom = null)
        naoReligaEAvisa(motor(forma = "venda"))
    }

    @Test fun quemTinhaDesligadoNaoRecebeAvisoAoTrocarDeForma() {
        ficouGravado("teste|0.1.3|1", ligado = false)
        val novo = motor(forma = "venda")
        runBlocking { novo.religarSeEscolhido() }
        assertTrue(servidor.ninguemLigaEm(500))
        assertFalse(novo.agora().desligadoPelaTroca)
    }

    @Test fun programaTravadoNaoMandaClicarEmLigar() {
        ficouGravado("venda")
        val travado = motor(recusa = "não liberado", forma = "travado")
        runBlocking { travado.religarSeEscolhido() }
        assertFalse(travado.agora().desligadoPelaTroca)
        assertTrue(runBlocking { travado.encerrar() })
        // De volta à forma de venda, o clique é pedido.
        naoReligaEAvisa(motor(forma = "venda"))
    }

    @Test fun comODiscoRecusandoATrocaContinuaAvisando() {
        ficouGravado("teste")
        assertTrue(File(dados, "robo_do_computador.json.novo").mkdirs())
        naoReligaEAvisa(motor(forma = "venda"))
    }

    // ---------- a ponte cai ----------

    @Test fun aPonteCaiOProblemaApareceComAHoraVoltaESome() {
        val motor = motor()
        val ponte = ligado(motor)
        val antes = System.currentTimeMillis()
        ponte.sair(1)
        ate("o problema aparecer") { motor.agora().parada != null }
        val parada = motor.agora().parada!!
        assertFalse(motor.agora().respondendo)
        assertEquals(MotivoDoProblema.SEM_VER_O_WHATSAPP, parada.motivo)
        assertFalse(parada.desistiu)
        assertTrue(parada.desde in antes..System.currentTimeMillis())
        val segunda = aberta()
        assertEquals(parada.desde, motor.agora().parada?.desde)
        assertFalse(motor.agora().respondendo)
        segunda.pronta()
        ate("voltar a responder") { motor.agora().respondendo }
        assertNull(motor.agora().parada)
    }

    @Test fun aPonteNaoVoltaORoboDesisteMostraESoVoltaNoTentarDeNovo() {
        val motor = motor()
        val ponte = ligado(motor)
        ponte.sair(1)
        ate("o problema aparecer") { motor.agora().parada != null }
        val desde = motor.agora().parada!!.desde
        aberta().sair(1)
        aberta().sair(1)
        ate("desistir") { motor.agora().parada?.desistiu == true }
        assertEquals(desde, motor.agora().parada?.desde)
        assertEquals(MotivoDoProblema.SEM_VER_O_WHATSAPP, motor.agora().parada?.motivo)
        assertFalse(motor.agora().respondendo)
        assertTrue(motor.agora().pedido)
        assertTrue(motor.agora().avisos.any { "caiu várias vezes" in it.frase })
        assertFalse("robô parado não segura a trava", trava.presa)
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertNull(runBlocking { motor.tentarDeNovo() })
        aberta().pronta()
        ate("voltar a responder") { motor.agora().respondendo }
    }

    @Test fun tentarDeNovoComORoboAindaTentandoNaoSobeOutro() {
        val motor = motor(tempos = rapidos.copy(reiniciosMs = listOf(3_000)))
        ligado(motor).sair(1)
        ate("o problema aparecer") { motor.agora().parada != null }
        assertEquals(ROBO_JA_TENTANDO, runBlocking { motor.tentarDeNovo() })
        aberta()
        assertTrue(servidor.ninguemLigaEm(1_500))
    }

    @Test fun ponteQueNaoFicaProntaNoPrazoViraProblema() {
        val motor = motor(prazos = prazos.copy(prontaMs = 800))
        runBlocking { motor.ligar() }
        aberta()
        ate("o problema aparecer") { motor.agora().parada?.motivo == MotivoDoProblema.SEM_VER_O_WHATSAPP }
        assertFalse(motor.agora().respondendo)
    }

    @Test fun permissaoRetiradaApareceAntesMesmoDeAPonteSairENaoSeInsiste() {
        val motor = motor()
        val ponte = ligado(motor)
        ponte.manda("t" to "sem_permissao")
        ate("a tela saber") { motor.agora().parada?.motivo == MotivoDoProblema.SEM_PERMISSAO }
        assertFalse(motor.agora().respondendo)
        ponte.sair(3)
        ate("desistir") { motor.agora().parada?.desistiu == true }
        assertEquals(MotivoDoProblema.SEM_PERMISSAO, motor.agora().parada?.motivo)
        assertTrue(servidor.ninguemLigaEm(1_500))
    }

    @Test fun ponteQueRecusaDePartidaNaoEChamadaDeNovo() {
        val motor = motor()
        runBlocking { motor.ligar() }
        aberta().sair(2)
        ate("a recusa aparecer") { motor.agora().parada?.motivo == MotivoDoProblema.PONTE_RECUSOU }
        assertTrue(motor.agora().parada!!.desistiu)
        assertTrue("insistiu numa recusa", servidor.ninguemLigaEm(2_000))
    }

    @Test fun ponteTravadaNaoRespondeOBatimentoEEReaberta() {
        val motor = motor(tempos = rapidos.copy(batimentoMs = 500, batimentosPerdidos = 6))
        val ponte = ligado(motor)
        assertNotNull("não perguntou nada à ponte", ponte.talvez(0, "ignorar", prazoMs = 5_000))
        val segunda = servidor.aceitar(10_000)
        ate("o problema aparecer") { motor.agora().parada != null }
        assertFalse(motor.agora().respondendo)
        segunda.close()
    }

    @Test fun ponteQueRespondeOBatimentoContinua() {
        val motor = motor(tempos = rapidos.copy(batimentoMs = 500, batimentosPerdidos = 6))
        val ponte = ligado(motor)
        repeat(15) {
            assertNotNull(ponte.talvez(0, "ignorar", prazoMs = 5_000))
            ponte.manda("t" to "erro", "id" to 0, "motivo" to "id desconhecido")
        }
        assertTrue(motor.agora().respondendo)
        assertNull(motor.agora().parada)
    }

    // ---------- pausa ----------

    @Test fun tresFalhasDeEnvioPausamATelaMostraESoOCliqueTira() {
        val motor = motor()
        val ponte = ligado(motor)
        for (nome in listOf("Ana", "Bia", "Caio")) {
            val id = ponte.escreve(nome, "oi")
            assertEquals("resp", ponte.pedido(id))
            ponte.manda("t" to "nao_enviado", "id" to id, "motivo" to "o Windows falhou")
        }
        ate("a pausa aparecer") { motor.agora().parada?.motivo == MotivoDoProblema.PAUSOU_SOZINHO }
        assertFalse(motor.agora().respondendo)
        // A pausa aparece antes do aviso: quem lê logo em seguida ainda não o vê.
        ate("o aviso da pausa") { motor.agora().avisos.any { "pausou por segurança" in it.frase } }
        // Fechar e abrir de novo não tira a pausa de segurança.
        runBlocking { motor.encerrar() }
        val depois = motor()
        runBlocking { depois.religarSeEscolhido() }
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertEquals(MotivoDoProblema.PAUSOU_SOZINHO, depois.agora().parada?.motivo)
        assertTrue(ajustes.paused)
        assertNull(runBlocking { depois.tentarDeNovo() })
        aberta().pronta()
        ate("voltar a responder") { depois.agora().respondendo }
    }

    @Test fun limiteDaHoraAparece() {
        val motor = motor()
        ligado(motor)
        ajustes.pauseForGlobalHourlyLimit()
        ate("o limite aparecer") { motor.agora().parada?.motivo == MotivoDoProblema.LIMITE_DA_HORA }
        assertFalse(motor.agora().respondendo)
    }

    // ---------- ativação ----------

    @Test fun ativacaoQueVenceComORoboLigadoNadaEntraNadaSaiEORoboPara() {
        val motor = motor()
        val ponte = ligado(motor)
        ativado = false
        val id = ponte.escreve("Ana", "oi")
        assertEquals("respondeu sem ativação", "ignorar", ponte.pedido(id))
        ate("o robô parar") { motor.agora().parada?.motivo == MotivoDoProblema.NAO_LIGADO }
        assertEquals(ROBO_SEM_ATIVACAO, motor.agora().parada?.detalhe)
        assertFalse(motor.agora().respondendo)
        assertTrue(motor.agora().avisos.any { "sem resposta" in it.frase })
        assertEquals(0, runBlocking { db.dao().outboxMessages().size })
        semFilhos()
        assertFalse(trava.presa)
    }

    @Test fun aConferenciaDeTempoEmTempoParaORoboMesmoSemMensagem() {
        val motor = motor(prazos = prazos.copy(conferirAtivacaoMs = 200))
        ligado(motor)
        ativado = false
        ate("o robô parar") { motor.agora().parada?.motivo == MotivoDoProblema.NAO_LIGADO }
        semFilhos()
    }

    @Test fun ativacaoQueVenceEntreAMensagemEOEnvioNaoDeixaSair() {
        // Verdadeira em toda conferência, menos na de quem vai pedir o envio à ponte.
        val motor = motor(podeLigar = { Thread.currentThread().stackTrace.none { "Envio" in it.className } })
        val ponte = ligado(motor)
        val id = ponte.escreve("Ana", "oi")
        assertEquals("saiu resposta sem ativação", "ignorar", ponte.pedido(id))
        assertEquals("o motor não chegou a gerar a resposta", 1, runBlocking { db.dao().outboxMessages().size })
    }

    // ---------- desligar e fechar ----------

    @Test fun desligarFechaAPonteGravaAEscolhaESoltaATrava() {
        val motor = motor()
        ligado(motor)
        assertNull(runBlocking { motor.desligar() })
        semFilhos()
        assertFalse(trava.presa)
        assertTrue(ajustes.paused)
        assertFalse(motor.agora().pedido)
        assertNull(motor.agora().parada)
        val depois = motor()
        runBlocking { depois.religarSeEscolhido() }
        assertTrue(servidor.ninguemLigaEm(1_500))
    }

    @Test fun pararEEsperarVoltaSoComOProcessoDaPonteFechado() {
        val motor = motor()
        ligado(motor)
        assertTrue(runBlocking { motor.pararEEsperar() })
        assertEquals(0L, filhos())
        assertFalse(motor.agora().pedido)
    }

    @Test fun pedirParaDesligarCalaNaHora() {
        val motor = motor()
        ligado(motor)
        motor.pedirParaDesligar()
        assertTrue(ajustes.paused)
        assertFalse(motor.agora().respondendo)
        semFilhos()
    }

    @Test fun fecharMantemAEscolhaEAProximaAberturaReliga() {
        val motor = motor()
        ligado(motor)
        assertTrue(runBlocking { motor.encerrar() })
        semFilhos()
        assertFalse(trava.presa)
        assertFalse(ajustes.paused)
        assertEquals(ROBO_FECHANDO, runBlocking { motor.ligar() })
        val depois = motor()
        runBlocking { depois.religarSeEscolhido() }
        aberta().pronta()
        ate("religado") { depois.agora().respondendo }
    }

    @Test fun religarSemAtivacaoMostraPorQueENaoAbreAPonte() {
        val motor = motor()
        ligado(motor)
        runBlocking { motor.encerrar() }
        ativado = false
        val depois = motor()
        runBlocking { depois.religarSeEscolhido() }
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertEquals(MotivoDoProblema.NAO_LIGADO, depois.agora().parada?.motivo)
        assertEquals(ROBO_SEM_ATIVACAO, depois.agora().parada?.detalhe)
        assertTrue(depois.agora().pedido)
        assertFalse(depois.agora().respondendo)
    }

    @Test fun mensagemRespondidaNaoERespondidaDeNovoDepoisDeDesligarELigar() {
        val motor = motor()
        val ponte = ligado(motor)
        val quando = System.currentTimeMillis()
        val id = ponte.escreve("Ana", "oi", quando = quando, win = 7)
        assertEquals("resp", ponte.pedido(id))
        ponte.enviado(id)
        ate("o envio ser gravado") { runBlocking { db.dao().outboxMessages() }.any { it.state == "SENT" } }
        runBlocking { motor.desligar() }
        semFilhos()
        val outra = ligado(motor)
        // O aviso continua na lista do Windows quando a ponte nova a lê.
        val repetido = outra.escreve("Ana", "oi", antiga = true, quando = quando, win = 7)
        assertEquals("resposta em dobro", "ignorar", outra.pedido(repetido))
        assertEquals(1, runBlocking { db.dao().outboxMessages().size })
    }

    @Test fun fecharComEnvioEmCursoEsperaOResultadoEGrava() {
        val motor = motor()
        val ponte = ligado(motor)
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
        runBlocking {
            val fechando = async(Dispatchers.Default) { motor.encerrar() }
            delay(800)
            assertFalse("fechou com o envio em curso", fechando.isCompleted)
            ponte.enviado(id)
            assertTrue(withTimeout(10_000) { fechando.await() })
        }
        assertEquals("SENT", linhaDaSaida().state)
        semFilhos()
    }

    @Test fun fecharComEnvioParadoCancelaNaPonteEAvisaODono() {
        val motor = motor(prazos = prazos.copy(cancelarMs = 500))
        val ponte = ligado(motor)
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
        runBlocking {
            val fechando = async(Dispatchers.Default) { motor.encerrar() }
            assertNotNull("não pediu para cancelar", ponte.talvez(id, "cancelar", prazoMs = 8_000))
            ponte.manda("t" to "nao_enviado", "id" to id, "motivo" to "cancelado")
            assertTrue(withTimeout(10_000) { fechando.await() })
        }
        assertFalse(linhaDaSaida().state == "SENT")
        semFilhos()
        assertTrue("o dono não soube", motor().agora().avisos.any { "não saiu" in it.frase })
    }

    @Test fun quemPediuDesligarESaiuDaTelaNaoDeixaODesligarPelaMetade() {
        val motor = motor()
        val ponte = ligado(motor)
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
        runBlocking {
            val tela = launch(Dispatchers.Default) { motor.desligar() }
            delay(200)
            tela.cancelAndJoin()
        }
        ponte.manda("t" to "nao_enviado", "id" to id, "motivo" to "cancelado")
        semFilhos()
        ate("a trava soltar") { !trava.presa }
    }

    // ---------- parar com o banco preso ----------

    /**
     * Prende o banco, como uma gravação da tela, com um envio esperando a prova: o robô não consegue gravar o resultado e
     * não acaba. A consulta do andamento fica para depois ([Tempos.conferirMs]): ela é uma leitura e poderia ser cancelada.
     */
    private fun comOBancoPreso(teste: suspend (MotorDoRobo) -> Unit): MotorDoRobo {
        val motor = motor(tempos = rapidos.copy(conferirMs = 15_000), prazos = prazos.copy(pararMs = 1_500, cancelarMs = 500))
        val ponte = ligado(motor)
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
        runBlocking {
            val preso = CompletableDeferred<Unit>()
            val solta = CompletableDeferred<Unit>()
            val tela = launch(Dispatchers.IO) {
                db.withTransaction {
                    preso.complete(Unit)
                    solta.await()
                }
            }
            preso.await()
            ponte.enviado(id)
            try {
                teste(motor)
            } finally {
                solta.complete(Unit)
            }
            tela.join()
        }
        return motor
    }

    @Test fun paradaComOBancoPresoNaoDizQueParouNemSobeOutroRobo() {
        val motor = comOBancoPreso { motor ->
            assertFalse(motor.pararEEsperar())
            assertFalse("a segunda parada disse que parou com o robô vivo", motor.pararEEsperar())
            assertEquals(ROBO_AINDA_PARANDO, motor.ligar())
            assertEquals(ROBO_AINDA_PARANDO, motor.tentarDeNovo())
            assertEquals(ROBO_AINDA_PARANDO, motor.desligar())
            assertTrue("a trava soltou com o robô vivo", trava.presa)
            assertFalse(motor.agora().respondendo)
            assertTrue("subiu outra ponte: resposta em dobro", servidor.ninguemLigaEm(1_500))
        }
        ate("acabar de parar") { runBlocking { motor.pararEEsperar() } }
        assertFalse(trava.presa)
        semFilhos()
    }

    @Test fun encerrarDuasVezesComOBancoPresoDevolveFalsoAteORoboAcabar() {
        val motor = comOBancoPreso { motor ->
            assertFalse(motor.encerrar())
            assertFalse("o banco seria fechado por baixo do robô", motor.encerrar())
            assertFalse(motor.agora().respondendo)
            assertTrue(trava.presa)
        }
        ate("encerrar de vez") { runBlocking { motor.encerrar() } }
        assertFalse(trava.presa)
        semFilhos()
    }

    @Test fun aTravaSoltaSozinhaQuandoORoboPresoAcaba() {
        comOBancoPreso { motor ->
            assertFalse(motor.pararEEsperar())
            assertTrue(trava.presa)
        }
        ate("a trava soltar sem ninguém clicar") { !trava.presa }
        semFilhos()
    }

    /**
     * Um Ligar preso na conferência e um Desligar clicado no meio. Olha cada gravação dos ajustes: depois que o Desligar
     * calou, a pausa não pode sair nem por um instante.
     */
    private fun desligarNoMeioDeUmLigar(jaLigado: Boolean) {
        val segurar = AtomicBoolean()
        val chegou = CompletableDeferred<Unit>()
        val portao = CompletableDeferred<Unit>()
        val motor = motor(conferencia = {
            if (segurar.get()) {
                chegou.complete(Unit)
                portao.await()
            }
            Licenca(true)
        })
        if (jaLigado) ligado(motor)
        segurar.set(true)
        val calou = CompletableDeferred<Unit>()
        val despausou = AtomicBoolean()
        runBlocking {
            val naFrente = async(Dispatchers.Default) { motor.ligar() }
            chegou.await()
            val arquivo = contexto.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE) as PreferenciasEmArquivo
            val parar = arquivo.ouvir {
                if (ajustes.paused) {
                    calou.complete(Unit)
                } else if (calou.isCompleted) {
                    despausou.set(true)
                }
                Unit
            }
            val desligando = async(Dispatchers.Default) { motor.desligar() }
            // A fila está ocupada: quem calou foi o clique, antes da vez dele.
            withTimeout(10_000) { calou.await() }
            assertFalse("a fila não estava ocupada", desligando.isCompleted)
            portao.complete(Unit)
            assertNull(naFrente.await())
            assertNull(desligando.await())
            parar()
        }
        assertFalse("o Ligar de antes tirou a pausa do Desligar", despausou.get())
        assertTrue(ajustes.paused)
        assertFalse(motor.agora().pedido)
        assertFalse(trava.presa)
        semFilhos()
    }

    @Test fun desligarDuranteUmLigarComORoboRodandoNuncaTiraAPausa() = desligarNoMeioDeUmLigar(jaLigado = true)

    @Test fun desligarDuranteOPrimeiroLigarNaoLigaNada() {
        desligarNoMeioDeUmLigar(jaLigado = false)
        assertTrue("subiu a ponte depois do Desligar", servidor.ninguemLigaEm(1_500))
    }

    @Test fun tentativaQueVenceDuranteARestauracaoEMarcadaDeNovo() {
        val motor = comDataErrada()
        ligado(motor)
        ativado = false
        ate("parar") { motor.agora().parada?.voltaSozinho == true }
        val segurando = motor.segurarOLigar()
        ativado = true
        assertTrue("ligou durante a restauração", servidor.ninguemLigaEm(1_000))
        segurando.close()
        aberta().pronta()
        ate("voltar sem clique") { motor.agora().respondendo }
    }

    @Test fun duranteARestauracaoDaCopiaNadaLigaORobo() {
        val motor = motor()
        ligado(motor)
        val segurando = motor.segurarOLigar()
        assertEquals("o clique tirou a pausa da restauração", ROBO_RESTAURANDO, runBlocking { motor.ligar() })
        assertTrue(runBlocking { motor.pararEEsperar() })
        assertEquals(ROBO_RESTAURANDO, runBlocking { motor.ligar() })
        assertEquals(ROBO_RESTAURANDO, runBlocking { motor.tentarDeNovo() })
        runBlocking { motor.religarSeEscolhido() }
        assertTrue(servidor.ninguemLigaEm(1_500))
        assertTrue(ajustes.paused)
        assertFalse(trava.presa)
        segurando.close()
        segurando.close()
        ligado(motor)
    }

    @Test fun soltarDuasVezesAMesmaSeguraNaoSoltaASeguinte() {
        val motor = motor()
        val primeira = motor.segurarOLigar()
        primeira.close()
        primeira.close()
        val segunda = motor.segurarOLigar()
        assertEquals("ligou com o banco sendo trocado", ROBO_RESTAURANDO, runBlocking { motor.ligar() })
        segunda.close()
        assertTrue(servidor.ninguemLigaEm(500))
    }

    @Test fun avisoQueODiscoRecusaApareceNaTelaNaHoraESemRepetir() {
        val motor = motor()
        val ponte = ligado(motor)
        // A pasta no lugar do arquivo temporário faz toda gravação dos avisos falhar.
        val preso = File(dados, "robo_do_computador.json.novo")
        assertTrue(preso.mkdirs())
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
        ponte.manda("t" to "nao_enviado", "id" to id, "motivo" to "o aviso nao ficou pronto")
        ate("a dona ver o aviso") { motor.agora().avisos.any { "não saiu" in it.frase } }
        assertTrue(preso.delete())
        // No fim da sessão da ponte o robô tenta de novo o aviso que o disco recusou.
        ponte.sair(1)
        val segunda = aberta()
        fun gravados() = PreferenciasEmArquivo(File(dados, "robo_do_computador.json")).getString("avisos", "").orEmpty()
        ate("gravar no disco") { "não saiu" in gravados() }
        assertEquals(1, gravados().split('\n').count { "não saiu" in it })
        segunda.close()
    }

    @Test fun avisosDeClientesDiferentesNaoSeApagamQuandoODiscoRecusa() {
        val motor = motor(tempos = rapidos.copy(aparecerMs = 500))
        val ponte = ligado(motor)
        assertTrue(File(dados, "robo_do_computador.json.novo").mkdirs())
        // Mensagem que nunca aparece na tela: um aviso que o robô dá uma vez só.
        for ((id, nome) in listOf(91 to "Ana", 92 to "Bia")) {
            ponte.manda("t" to "msg", "id" to id, "win" to id, "quando" to System.currentTimeMillis(), "de" to nome, "texto" to "oi", "antiga" to false)
        }
        ate("os dois avisos na tela") { motor.agora().avisos.count { "não apareceu" in it.frase } == 2 }
    }

    /** O aviso de desbloqueio pela metade é igual para qualquer cliente: trocar a linha apagaria a de outro. */
    @Test fun soTrocaALinhaOAvisoQueNaoApagaODeOutroCliente() {
        assertFalse(trocaALinha(AvisoDoDono.SemResposta(MotivoSemResposta.OUTRA_BLOQUEADA)))
        assertFalse(trocaALinha(AvisoDoDono.SemResposta(MotivoSemResposta.PERDIDA)))
        assertTrue(trocaALinha(AvisoDoDono.SemResposta(MotivoSemResposta.NAO_ENTREGUE)))
        assertTrue(trocaALinha(AvisoDoDono.ConfirmacaoNaoEntregue("conversa", false)))
    }

    /** O Ligar clicado depois passa na frente do Desligar que ficou na fila: o clique mais novo é o que vale. */
    @Test fun ligarClicadoDepoisDePedirParaDesligarValeMesmoPassandoNaFrente() {
        val armado = AtomicBoolean()
        val conferiu = CountDownLatch(1)
        val motor = motor(
            prazos = prazos.copy(olharMs = 3_600_000),
            conferencia = {
                if (armado.get()) conferiu.countDown()
                Licenca(true)
            },
        )
        val ponte = ligado(motor)
        val arquivo = contexto.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE) as PreferenciasEmArquivo
        runBlocking {
            var religando: Deferred<String?>? = null
            val clicou = AtomicBoolean()
            // Na gravação da pausa, antes de o Desligar entrar na fila: o Ligar já pega a vez.
            val parar = arquivo.ouvir {
                if (ajustes.paused && clicou.compareAndSet(false, true)) {
                    armado.set(true)
                    religando = async(Dispatchers.Default) { motor.ligar() }
                    conferiu.await(10, TimeUnit.SECONDS)
                }
                Unit
            }
            motor.pedirParaDesligar()
            parar()
            assertNull(religando!!.await())
            // Entra na fila depois do Desligar pendente.
            motor.religarSeEscolhido()
        }
        assertTrue("o Desligar antigo desfez o Ligar", motor.agora().pedido)
        assertFalse(ajustes.paused)
        ate("continuar respondendo") { motor.agora().respondendo }
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
    }

    @Test fun semOOuvinteLigadoATelaNaoDizQueResponde() {
        val motor = motor()
        ligado(motor)
        ajustes.setListenerConnected(false)
        ate("deixar de dizer que responde") { !motor.agora().respondendo }
    }

    @Test fun tentarDeNovoSemConseguirATravaDizPorQueEmVezDeFicarLigando() {
        val motor = motor()
        ligado(motor).sair(3)
        ate("desistir") { motor.agora().parada?.desistiu == true && !trava.presa }
        val deOutro = checkNotNull(trava.pegar())
        assertEquals(ROBO_OUTRO_LIGADO, runBlocking { motor.tentarDeNovo() })
        assertEquals(MotivoDoProblema.NAO_LIGADO, motor.agora().parada?.motivo)
        assertEquals(ROBO_OUTRO_LIGADO, motor.agora().parada?.detalhe)
        deOutro.close()
    }

    @Test fun ativacaoQueVenceComOPedidoNaPonteAvisaQueARespostaNaoSaiu() {
        val motor = motor()
        val ponte = ligado(motor)
        val id = ponte.escreve("Ana", "oi")
        assertEquals("resp", ponte.pedido(id))
        ativado = false
        assertNotNull("não pediu para cancelar", ponte.talvez(id, "cancelar", prazoMs = 8_000))
        ponte.manda("t" to "nao_enviado", "id" to id, "motivo" to "cancelado")
        ate("a dona saber que não saiu") { motor.agora().avisos.any { "não saiu" in it.frase } }
    }

    // ---------- recusa da ativação que passa sozinha ----------

    private val dataErrada: suspend () -> Licenca = {
        if (ativado) Licenca(true) else Licenca(false, "confira a data", tentarDeNovoSozinho = true)
    }

    private fun comDataErrada() = motor(prazos = prazos.copy(conferirAtivacaoMs = 200), conferencia = dataErrada)

    @Test fun recusaQuePassaSozinhaParaORoboEEleVoltaSemClique() {
        val motor = comDataErrada()
        ligado(motor)
        ativado = false
        ate("parar e dizer por quê") { motor.agora().parada?.detalhe == "confira a data" }
        assertEquals(MotivoDoProblema.NAO_LIGADO, motor.agora().parada?.motivo)
        assertTrue(motor.agora().parada?.voltaSozinho == true)
        assertTrue(motor.agora().pedido)
        assertFalse(motor.agora().respondendo)
        semFilhos()
        ativado = true
        aberta().pronta()
        ate("voltar sem clique") { motor.agora().respondendo }
        assertNull(motor.agora().parada)
    }

    @Test fun desligarCancelaAVoltaSozinha() {
        val motor = comDataErrada()
        ligado(motor)
        ativado = false
        ate("parar") { motor.agora().parada?.voltaSozinho == true }
        assertNull(runBlocking { motor.desligar() })
        ativado = true
        assertTrue("voltou depois de desligado", servidor.ninguemLigaEm(1_500))
        assertFalse(motor.agora().pedido)
        assertNull(motor.agora().parada)
    }

    @Test fun naAberturaARecusaQuePassaSozinhaTambemVolta() {
        val antes = motor()
        ligado(antes)
        assertTrue(runBlocking { antes.encerrar() })
        ativado = false
        val motor = comDataErrada()
        runBlocking { motor.religarSeEscolhido() }
        assertTrue(motor.agora().parada?.voltaSozinho == true)
        assertTrue(servidor.ninguemLigaEm(700))
        ativado = true
        aberta().pronta()
        ate("voltar sem clique") { motor.agora().respondendo }
    }

    @Test fun recusaQueNaoPassaSozinhaNaoEInsistida() {
        val motor = motor(prazos = prazos.copy(conferirAtivacaoMs = 200))
        ligado(motor)
        ativado = false
        ate("parar") { motor.agora().parada?.motivo == MotivoDoProblema.NAO_LIGADO }
        assertFalse(motor.agora().parada?.voltaSozinho == true)
        semFilhos()
        ativado = true
        assertTrue("religou sem ninguém pedir", servidor.ninguemLigaEm(1_500))
    }

    // ---------- não dormir ----------

    @Test fun naoDormirValeSoEnquantoORoboEstaLigado() {
        val motor = motor()
        assertEquals(DORMIR_QUANDO_LIGAR, runBlocking { motor.naoDeixarDormir() })
        assertTrue(energia.chamadas.isEmpty())
        assertFalse(motor.agora().acordado)
        ligado(motor)
        ate("ficar acordado") { motor.agora().acordado }
        runBlocking { motor.desligar() }
        assertFalse(motor.agora().acordado)
        assertEquals(listOf("manter", "soltar"), energia.chamadas.toList())
    }

    @Test fun roboQueDesisteSoltaOComputadorParaDormir() {
        val motor = motor()
        ligado(motor).sair(3)
        runBlocking { motor.naoDeixarDormir() }
        ate("desistir") { motor.agora().parada?.desistiu == true }
        assertFalse(motor.agora().acordado)
        assertTrue(energia.chamadas.isEmpty() || energia.chamadas.last() == "soltar")
    }

    @Test fun windowsQueRecusaNaoEContadoComoAcordado() {
        val motor = motor(energia = EnergiaFalsa(aceita = false))
        ligado(motor)
        assertEquals(DORMIR_RECUSADO, runBlocking { motor.naoDeixarDormir() })
        assertFalse(motor.agora().acordado)
    }

    @Test fun oPedidoAoWindowsSaiDaMesmaLinhaDeExecucaoSemMexerNaTela() {
        val chamadas = CopyOnWriteArrayList<Pair<Int, String>>()
        val energia = EnergiaDoWindows { estado ->
            chamadas.add(estado to Thread.currentThread().name)
            1
        }
        assertTrue(energia.manter())
        energia.soltar()
        assertEquals(listOf(0x80000001.toInt(), 0x80000000.toInt()), chamadas.map { it.first })
        assertEquals(setOf("manter-acordado"), chamadas.map { it.second }.toSet())
        assertFalse(EnergiaDoWindows { 0 }.manter())
    }

    /** Só repõe o estado normal (`ES_CONTINUOUS` sozinho): prova que a chamada existe sem mudar nada no computador. */
    @Test fun aChamadaDoWindowsExiste() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        assertTrue(Native.load("kernel32", KernelDaEnergia::class.java).SetThreadExecutionState(0x80000000.toInt()) != 0)
    }

    // ---------- um programa por pasta, sem processo órfão ----------

    @Test fun umProgramaPorPastaTambemContraORoboDeLinhaDeComando() {
        val alvo = pasta.newFolder("uma")
        val primeira = TravaDaPasta.pegar(alvo)
        assertNotNull(primeira)
        assertNull(TravaDaPasta.pegar(alvo))
        val linha = arrayOf("--dados", alvo.path, "--app", "Teste", "--ponte") + servidor.comando()
        assertEquals("o robô de linha de comando entrou na pasta em uso", 2, executar(linha))
        primeira!!.close()
        TravaDaPasta.pegar(alvo)!!.close()
    }

    @Test fun sairSemFecharNaoDeixaAPonteParaTras() {
        val programa = ProcessBuilder(javaDoTeste("ligacao.SaiSemFechar")).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val pid = programa.inputStream.bufferedReader().readLine().toLong()
        assertTrue(programa.waitFor(30, TimeUnit.SECONDS))
        val fim = System.currentTimeMillis() + 10_000
        while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) {
            if (System.currentTimeMillis() > fim) {
                ProcessHandle.of(pid).ifPresent { it.destroyForcibly() }
                throw AssertionError("a ponte ficou órfã")
            }
            Thread.sleep(100)
        }
    }
}
