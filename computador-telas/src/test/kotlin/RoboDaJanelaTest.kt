// A janela de verdade: o que a Instalação, Hoje e Clientes dizem com um robô de mentira atrás, e a entrada que abre o banco do
// usuário. Nenhum teste daqui liga robô ou ponte.
import principal.BARBER_NAO_ABRIU
import principal.ativacaoDoRobo
import ativacao.AtivacaoNoComputador
import ativacao.RecusaDoRobo
import telas.TALVEZ_NAO_SALVOU
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.AppDatabase
import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.runDesktopComposeUiTest
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.barberflow.app.messaging.ROBO_DESLIGADO_LIGUE_NA_INSTALACAO
import com.barberflow.app.messaging.ROBO_LIGA_PELA_INSTALACAO
import com.barberflow.app.messaging.desligarRobo
import com.barberflow.app.messaging.estadoDoRoboNaJanela
import com.barberflow.app.messaging.ligarRobo
import com.barberflow.app.messaging.usarRobo
import ligacao.Energia
import ligacao.EstadoDoMotor
import ligacao.MotivoDoProblema
import ligacao.Parada
import ligacao.AvisoGuardado
import ligacao.ROBO_SEM_ATIVACAO
import ligacao.RoboDaJanela
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import principal.AINDA_NAO_LIBERADO
import principal.BARBER_JA_ABERTO
import principal.OpcoesDoBarber
import principal.abrirBarber
import principal.opcoesDoBarber
import telas.AVISOS_DO_ROBO
import telas.ABRIR_COM_O_WINDOWS
import telas.AbrirOWhatsApp
import telas.CHAVE_ABRIR_COM_O_WINDOWS
import telas.DESLIGADO_NO_GERENCIADOR
import plataforma.AbrirComOWindows
import plataforma.InicioDoWindows
import telas.BOTAO_ABRIR_WHATSAPP
import telas.BOTAO_INSTALAR_WHATSAPP
import telas.WHATSAPP_NAO_ACHADO
import telas.EstadoDaInstalacao
import telas.PASSO_WHATSAPP_CONECTADO
import telas.AppNoComputador
import telas.BOTAO_DESLIGAR
import telas.BOTAO_LIGAR
import telas.BOTAO_TENTAR_DE_NOVO
import telas.DEIXE_ABERTA
import telas.InstalacaoDeVerdade
import telas.LIGANDO
import telas.PAROU_DE_TENTAR
import telas.PASSO_LIGADO
import telas.PROBLEMA_NAO_LIGADO
import telas.PROBLEMA_PAUSOU
import telas.PROBLEMA_SEM_PERMISSAO
import telas.PROBLEMA_TITULO
import telas.SELO_LIGADO
import telas.SituacaoDoWhatsApp
import telas.VOLTA_SOZINHO
import telas.WhatsAppDoWindows
import telas.horaEscrita

/** Um robô de mentira: o teste muda o estado e lê o que foi pedido. */
private class RoboDeMentira(inicial: EstadoDoMotor = EstadoDoMotor()) : RoboDaJanela {
    override val estado = MutableStateFlow(inicial)
    val pedidos = CopyOnWriteArrayList<String>()

    override suspend fun ligar(): String? = anotar("ligar")
    override suspend fun desligar(): String? = anotar("desligar")
    override suspend fun pararEEsperar(): Boolean = true.also { pedidos.add("parar") }
    override fun segurarOLigar() = AutoCloseable {}
    override fun pedirParaDesligar() {
        pedidos.add("pedir para desligar")
    }

    override suspend fun tentarDeNovo(): String? = anotar("tentar")
    override suspend fun naoDeixarDormir(): String? = anotar("dormir")
    override suspend fun encerrar(): Boolean = true.also { pedidos.add("encerrar") }

    private fun anotar(pedido: String): String? {
        pedidos.add(pedido)
        return null
    }
}

private val ZONA = ZoneId.of("America/Sao_Paulo")
private class WhatsAppDeMentira(@Volatile var instaladoAgora: Boolean?) : AbrirOWhatsApp {
    val pedidos = CopyOnWriteArrayList<String>()
    override fun abrir(): Boolean = true.also { pedidos.add("abrir") }
    override fun instalado(): Boolean? = instaladoAgora
    override fun instalar(): Boolean = true.also { pedidos.add("loja") }
}

private val PROGRAMA = File("C:/Programas/Barber Flow/Barber Flow.exe")

/** O registro de mentira: o do Windows de quem roda nunca é tocado. */
private class InicioDeMentira : InicioDoWindows {
    @Volatile var comando: String? = null
    @Volatile var marca: ByteArray? = null
    override fun comando(nome: String): String? = comando
    override fun gravar(nome: String, comando: String) {
        this.comando = comando
    }

    override fun apagar(nome: String) {
        comando = null
    }

    override fun marcaDoGerenciador(nome: String): ByteArray? = marca
}

private val AGORA = AGORA_DOS_DESENHOS.toInstant().toEpochMilli()
private val AS_0912 = AGORA_DOS_DESENHOS.withHour(9).withMinute(12).toInstant().toEpochMilli()

private fun tela(robo: RoboDaJanela) = InstalacaoDeVerdade(robo, { true }, ZONA) { AGORA }

private fun parado(motivo: MotivoDoProblema, desistiu: Boolean = false, detalhe: String? = null) =
    EstadoDoMotor(pedido = true, parada = Parada(motivo, AS_0912, desistiu, detalhe))

/** Uma ativação só do teste, na pasta dele: a do usuário desta máquina nunca é lida. */
private fun ativacaoDeTeste(casa: File) = AtivacaoNoComputador(
    pasta = File(casa, "ativacao"),
    identificador = { "3f2504e0-4f89-11d3-9a0c-0305e82c3301" },
)

private val SEM_ENERGIA = object : Energia {
    override fun manter() = false
    override fun soltar() = Unit
}

@OptIn(ExperimentalTestApi::class)
class RoboDaJanelaTest {
    @get:Rule val teto = Timeout.seconds(150)

    @Test
    fun `a traducao nunca diz WhatsApp conectado nem ligado sem o robo respondendo`() {
        val robo = RoboDeMentira(EstadoDoMotor(pedido = true, ultimaMensagem = AS_0912))
        val estado = runBlocking { tela(robo).estado.first() }
        assertEquals(SituacaoDoWhatsApp.NAO_VERIFICADO, estado.whatsapp)
        assertFalse(estado.roboLigado)
        assertTrue(estado.tentando)
        assertTrue("09:12" in estado.notaDoWhatsApp!!)
        assertNull(estado.problema)

        robo.estado.value = EstadoDoMotor(
            pedido = true, respondendo = true, acordado = true,
            avisos = listOf(AvisoGuardado(AS_0912, "primeiro"), AvisoGuardado(AS_0912, "um cliente precisa falar com você")),
        )
        val ligado = runBlocking { tela(robo).estado.first() }
        assertTrue(ligado.roboLigado)
        assertTrue(ligado.semDormir)
        assertFalse(ligado.tentando)
        assertEquals(SituacaoDoWhatsApp.NAO_VERIFICADO, ligado.whatsapp)
        assertEquals(listOf("09:12: Um cliente precisa falar com você.", "09:12: Primeiro."), ligado.avisos)
    }

    @Test
    fun `a hora de outro dia vem com o dia`() {
        assertEquals("09:12", horaEscrita(AS_0912, AGORA, ZONA))
        assertEquals("09:12 de 06/01", horaEscrita(AS_0912, AGORA + 24 * 3_600_000, ZONA))
    }

    @Test
    fun `com problema ou ligando da para desligar e nada diz ligado`() {
        val robo = RoboDeMentira(EstadoDoMotor(pedido = true))
        comInstalacao(tela(robo)) {
            esperarTexto(LIGANDO)
            assertEquals(0, quantos(SELO_LIGADO))
            assertEquals(0, onAllNodes(hasText(BOTAO_LIGAR).and(hasClickAction())).fetchSemanticsNodes().size)
            tocar(hasText(BOTAO_DESLIGAR).and(hasClickAction()))
            ate("o pedido de desligar") { robo.pedidos.contains("desligar") }

            robo.estado.value = parado(MotivoDoProblema.SEM_VER_O_WHATSAPP)
            esperarTexto(PROBLEMA_TITULO)
            esperarTexto("Desde 09:12 o robô não responde ninguém.")
            esperarTexto(VOLTA_SOZINHO)
            assertEquals(0, quantos(LIGANDO))
            assertEquals(1, onAllNodes(hasText(BOTAO_DESLIGAR).and(hasClickAction())).fetchSemanticsNodes().size)

            robo.estado.value = parado(MotivoDoProblema.SEM_VER_O_WHATSAPP, desistiu = true)
            esperarTexto(PAROU_DE_TENTAR)
            robo.estado.value = parado(MotivoDoProblema.SEM_PERMISSAO, desistiu = true)
            esperarTexto(PROBLEMA_SEM_PERMISSAO)
            robo.estado.value = parado(MotivoDoProblema.PAUSOU_SOZINHO)
            esperarTexto(PROBLEMA_PAUSOU)
            tocar(hasText(BOTAO_TENTAR_DE_NOVO).and(hasClickAction()))
            ate("o pedido de tentar") { robo.pedidos.contains("tentar") }
            robo.estado.value = parado(MotivoDoProblema.NAO_LIGADO, detalhe = ROBO_SEM_ATIVACAO)
            esperarTexto(PROBLEMA_NAO_LIGADO)
            esperarTexto(ROBO_SEM_ATIVACAO)
            assertEquals(0, quantos(SELO_LIGADO))

            robo.estado.value = EstadoDoMotor(pedido = true, respondendo = true, avisos = listOf(AvisoGuardado(AS_0912, "aviso de teste")))
            esperarTexto(PASSO_LIGADO)
            esperarTexto(DEIXE_ABERTA)
            esperarTexto(AVISOS_DO_ROBO)
            esperarTexto("09:12: Aviso de teste.")
        }
    }

    @Test
    fun `Hoje e Clientes leem o robo da janela`() {
        Bancada(comExemplo = false).use { bancada ->
            val robo = RoboDeMentira(EstadoDoMotor(pedido = true, respondendo = true))
            fun lido() = runBlocking { estadoDoRoboNaJanela(bancada.db, bancada.context, AGORA) }
            assertFalse(lido().isActive)
            usarRobo(bancada.context, robo).use {
                assertTrue(lido().isActive)
                robo.estado.value = parado(MotivoDoProblema.SEM_VER_O_WHATSAPP)
                assertFalse(lido().isActive)
                assertFalse(lido().paused, "ponte caída não é pausa: o dono precisa poder desligar")
                robo.estado.value = parado(MotivoDoProblema.PAUSOU_SOZINHO)
                assertFalse(lido().isActive)
                assertTrue(lido().paused)
                robo.estado.value = EstadoDoMotor()
                assertTrue(lido().paused)

                val liga = runBlocking { ligarRobo(bancada.context) }
                assertEquals(ROBO_LIGA_PELA_INSTALACAO, liga.mensagem)
                assertTrue(liga.aviso)
                assertTrue(robo.pedidos.isEmpty(), "Clientes não liga o robô sem o sim da Instalação")
                assertFalse(desligarRobo(bancada.context).aviso)
                assertEquals(listOf("pedir para desligar"), robo.pedidos.toList())
            }
            assertFalse(lido().isActive)
        }
    }

    @Test
    fun `a faixa de Hoje diz respondendo com o robo e desligado quando ele cai`() {
        val robo = RoboDeMentira(EstadoDoMotor(pedido = true, respondendo = true))
        Bancada().use { bancada ->
            usarRobo(bancada.context, robo).use {
                runDesktopComposeUiTest(width = 1280, height = 768) {
                    setContent { ComCicloDeVida { AppNoComputador(bancada.db, bancada.context, bancada.pilha, estado = bancada.gravacoes) } }
                    esperarTexto("Robô respondendo no WhatsApp", parte = true)
                    robo.estado.value = parado(MotivoDoProblema.SEM_VER_O_WHATSAPP)
                    esperarTexto("Robô desligado no WhatsApp")
                }
            }
        }
    }

    @Test
    fun `a ficha do cliente manda ligar na Instalacao`() {
        assertEquals(ROBO_DESLIGADO_LIGUE_NA_INSTALACAO, tela(RoboDeMentira()).textoDoRoboDesligado)
    }

    @Test
    fun `Abrir o WhatsApp pede ao Windows o endereco whatsapp e conta quando nao deu`() {
        val pedidos = mutableListOf<List<String>>()
        assertTrue(WhatsAppDoWindows { pedidos.add(it) }.abrir())
        assertEquals(listOf(listOf("rundll32", "url.dll,FileProtocolHandler", "whatsapp:")), pedidos)
        assertFalse(WhatsAppDoWindows { error("sem rundll32") }.abrir())
        assertNotNull(runBlocking { InstalacaoDeVerdade(RoboDeMentira(), { false }).abrirWhatsApp() })
        assertNull(runBlocking { tela(RoboDeMentira()).abrirWhatsApp() })
    }

    @Test
    fun `WhatsApp da loja nao achado e desconectado - abrir continua, com instalar junto, e se corrige sozinha`() {
        val whatsApp = WhatsAppDeMentira(instaladoAgora = false)
        comInstalacao(InstalacaoDeVerdade(RoboDeMentira(), whatsApp, ZONA) { AGORA }) {
            esperarTexto(WHATSAPP_NAO_ACHADO)
            assertEquals(1, quantos(BOTAO_ABRIR_WHATSAPP))
            tocar(hasText(BOTAO_INSTALAR_WHATSAPP).and(hasClickAction()))
            ate("o pedido da loja") { "loja" in whatsApp.pedidos }

            whatsApp.instaladoAgora = true
            ate("a oferta de instalar sair") { quantos(BOTAO_INSTALAR_WHATSAPP) == 0 }
            assertEquals(1, quantos(BOTAO_ABRIR_WHATSAPP))
        }
        assertEquals(listOf("loja"), whatsApp.pedidos.toList())
    }

    @Test
    fun `conectado, mesmo sem achar o da loja, nao oferece instalar`() {
        val conectado = EstadoDaInstalacao(SituacaoDoWhatsApp.CONECTADO, roboLigado = false, semDormir = false, semWhatsApp = true)
        comInstalacao(ControleDeTeste(conectado)) {
            esperarTexto(PASSO_WHATSAPP_CONECTADO)
            assertEquals(0, quantos(BOTAO_INSTALAR_WHATSAPP))
        }
    }

    @Test
    fun `sem achar o da loja o pedido de abrir sai mesmo assim, e sem saber fica como antes`() {
        val falta = WhatsAppDeMentira(instaladoAgora = false)
        val semEle = InstalacaoDeVerdade(RoboDeMentira(), falta, ZONA) { AGORA }
        assertEquals(WHATSAPP_NAO_ACHADO, runBlocking { semEle.abrirWhatsApp() })
        assertEquals(listOf("abrir"), falta.pedidos.toList())

        val duvida = WhatsAppDeMentira(instaladoAgora = null)
        val semSaber = InstalacaoDeVerdade(RoboDeMentira(), duvida, ZONA) { AGORA }
        assertFalse(runBlocking { semSaber.estado.first() }.semWhatsApp)
        assertNull(runBlocking { semSaber.abrirWhatsApp() })
        assertEquals(listOf("abrir"), duvida.pedidos.toList())
    }

    @Test
    fun `abrir junto com o Windows vem desligado, liga, desliga e mostra o que o Windows tem`() {
        val inicio = InicioDeMentira()
        val controle = InstalacaoDeVerdade(RoboDeMentira(), { true }, ZONA, AbrirComOWindows(inicio, PROGRAMA)) { AGORA }
        comInstalacao(controle) {
            fun ligada() = onAllNodes(hasTestTag(CHAVE_ABRIR_COM_O_WINDOWS).and(isOn())).fetchSemanticsNodes().isNotEmpty()
            esperarTexto(ABRIR_COM_O_WINDOWS)
            assertFalse(ligada())
            assertNull(inicio.comando)

            tocar(hasTestTag(CHAVE_ABRIR_COM_O_WINDOWS))
            ate("a chave ligada") { ligada() }
            assertEquals("\"${PROGRAMA.path}\"", inicio.comando)

            tocar(hasTestTag(CHAVE_ABRIR_COM_O_WINDOWS))
            ate("a chave desligada") { !ligada() }
            assertNull(inicio.comando)

            // Ligado de novo e depois desligado por fora, no Gerenciador de Tarefas: a chave acompanha.
            tocar(hasTestTag(CHAVE_ABRIR_COM_O_WINDOWS))
            ate("a chave ligada outra vez") { ligada() }
            inicio.marca = byteArrayOf(3)
            esperarTexto(DESLIGADO_NO_GERENCIADOR)
            assertFalse(ligada())
        }
    }

    @Test
    fun `o que o Windows recusa vira frase, e fora do programa instalado nao ha chave`() {
        val inicio = InicioDeMentira().apply { marca = byteArrayOf(3) }
        val travado = InstalacaoDeVerdade(RoboDeMentira(), { true }, ZONA, AbrirComOWindows(inicio, PROGRAMA)) { AGORA }
        assertEquals(DESLIGADO_NO_GERENCIADOR, runBlocking { travado.abrirComOWindows(true) })

        val semPrograma = InstalacaoDeVerdade(RoboDeMentira(), { true }, ZONA, AbrirComOWindows(inicio, null)) { AGORA }
        assertNull(runBlocking { semPrograma.estado.first() }.comOWindows)
        assertNull(runBlocking { tela(RoboDeMentira()).estado.first() }.comOWindows)
    }

    @Test
    fun `no WhatsApp de verdade o robo so liga com a opcao e um contato de teste`() {
        val casa = Files.createTempDirectory("barberflow-opcoes-").toFile()
        val ponte = File(casa, "ponte.exe").apply { writeText("de mentira") }
        fun opcoes(vararg args: String) = opcoesDoBarber(
            arrayOf(*args),
            propriedade = { if (it == "compose.application.resources.dir") casa.path else null },
            ambiente = { casa.path },
        )
        // Quem lê é leiga: a recusa diz o próximo passo.
        assertTrue(AINDA_NAO_LIBERADO.endsWith("Não precisa fazer nada agora."))
        assertEquals(AINDA_NAO_LIBERADO, opcoes()!!.recusa)
        assertEquals(AINDA_NAO_LIBERADO, opcoes("--permitir-whatsapp-real")!!.recusa)
        assertEquals(AINDA_NAO_LIBERADO, opcoes("--contato-de-teste", "Fulano")!!.recusa)
        val liberado = opcoes("--permitir-whatsapp-real", "--contato-de-teste", "Fulano")!!
        assertNull(liberado.recusa)
        assertEquals(listOf(ponte.path, "WhatsApp", "--so", "Fulano"), liberado.comandoDaPonte)
        assertEquals(File(casa, "BarberFlow/dados"), liberado.pasta)
        assertNull(opcoes("--contato-de-teste"))
        assertNull(opcoes("--dados", "C:/outra"))
        assertNull(OpcoesDoBarber(casa, null).comandoDaPonte)
        casa.deleteRecursively()
    }

    @Test
    fun `banco ou arquivo do robo que nao abre vira aviso, e nenhuma janela aparece`() {
        val estragos = listOf<(File) -> Unit>(
            { File(it, "barber-flow.db").writeText("isto nao e um banco de dados. ".repeat(300)) },
            // Uma pasta no lugar do arquivo: não há como ler.
            { File(it, "ligacao.json").mkdirs() },
            { File(it, "robo_do_computador.json").mkdirs() },
        )
        for (estragar in estragos) {
            val casa = Files.createTempDirectory("barberflow-quebrado-").toFile()
            estragar(casa)
            val avisos = mutableListOf<String>()
            var janelas = 0
            val saida = abrirBarber(
                OpcoesDoBarber(casa, ponte = null), avisos::add, ativacaoDeTeste(casa), energia = SEM_ENERGIA,
                pegarTrava = { AutoCloseable {} },
            ) { _, _, _, _ -> janelas++ }
            assertEquals(1, saida, casa.list().orEmpty().joinToString())
            assertEquals(listOf(BARBER_NAO_ABRIU), avisos)
            assertEquals(0, janelas)
            casa.deleteRecursively()
        }
    }

    @Test
    fun `a volta sozinha chega a tela`() {
        val parada = Parada(MotivoDoProblema.NAO_LIGADO, AS_0912, voltaSozinho = true)
        val robo = RoboDeMentira(EstadoDoMotor(pedido = true, parada = parada))
        assertTrue(runBlocking { tela(robo).estado.first() }.problema!!.voltaSozinho)
    }

    @Test
    fun `fechar a janela so encerra o robo quando ele foi pedido`() {
        val robo = RoboDeMentira()
        val controle = tela(robo)
        assertNull(controle.encerramento())
        robo.estado.value = EstadoDoMotor(pedido = true, respondendo = true)
        assertTrue(runBlocking { controle.encerramento()!!.invoke() })
        assertEquals(listOf("encerrar"), robo.pedidos.toList())
    }

    @Test
    fun `se o banco nao fecha, a entrada avisa que a ultima alteracao pode nao ter sido salva`() {
        val casa = Files.createTempDirectory("barberflow-sem-fechar-").toFile()
        val avisos = mutableListOf<String>()
        val saida = abrirBarber(
            OpcoesDoBarber(casa, ponte = null), avisos::add, ativacaoDeTeste(casa), energia = SEM_ENERGIA,
            pegarTrava = { AutoCloseable {} }, fecharOBanco = { passos -> passos(); false },
        ) { _, _, _, _ -> }
        assertEquals(1, saida)
        assertEquals(listOf(TALVEZ_NAO_SALVOU), avisos)
        casa.deleteRecursively()
    }

    @Test
    fun `a entrada de verdade guarda o banco, nasce desligada e nao abre duas vezes`() {
        val casa = Files.createTempDirectory("barberflow-entrada-").toFile()
        val opcoes = OpcoesDoBarber(casa, ponte = null)
        val avisos = mutableListOf<String>()
        var vistas = 0
        val daMaquina = ativacaoDeTeste(casa)
        fun abrir(dentro: (AppDatabase, Context) -> Unit) = abrirBarber(
            opcoes, avisos::add, daMaquina, energia = SEM_ENERGIA, pegarTrava = { AutoCloseable {} },
        ) { db, context, motor, _ ->
            vistas++
            assertFalse(motor.estado.value.pedido)
            assertFalse(motor.estado.value.respondendo)
            dentro(db, context)
        }
        assertEquals(0, abrir { db, context ->
            runBlocking { db.dao().saveClient(ClientEntity("cliente", "Cliente Inventado", "")) }
            assertEquals(2, abrir { _, _ -> })
            // A janela de verdade é a única que Hoje e Clientes leem.
            assertEquals(ROBO_LIGA_PELA_INSTALACAO, runBlocking { ligarRobo(context) }.mensagem)
        })
        assertEquals(1, vistas)
        assertEquals(listOf(BARBER_JA_ABERTO), avisos)
        assertEquals(0, abrir { db, _ ->
            val guardados = runBlocking { db.dao().clients().first() }
            assertEquals(listOf("cliente"), guardados.map { it.id }, "o banco do usuário tem de ficar")
        })
        assertEquals(2, vistas)
        val semCodigo = ativacaoDoRobo(daMaquina)
        val resposta = runBlocking { semCodigo.podeLigar() }
        assertFalse(resposta.pode, "sem a ativação feita o robô não liga por esta entrada")
        assertEquals(RecusaDoRobo.NAO_ATIVADO.frase, resposta.motivo)
        assertFalse(resposta.tentarDeNovoSozinho)
        assertFalse(semCodigo.podeResponderAgora())
        casa.deleteRecursively()
    }
}
