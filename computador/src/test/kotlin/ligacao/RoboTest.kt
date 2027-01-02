package ligacao

import android.content.Context
import android.content.SharedPreferences
import androidx.room.withTransaction
import androidx.sqlite.execSQL
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BookingStore
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingSettings
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinError
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/** O motor real ligado a uma ponte de mentira que é um processo de verdade. */
class RoboTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(150)

    private lateinit var dados: File
    private lateinit var contexto: Context
    private lateinit var ajustes: MessagingSettings
    private lateinit var db: AppDatabase
    private lateinit var servidor: ServidorDaPonte
    private val avisos = CopyOnWriteArrayList<AvisoDoDono>()
    private val escopo = CoroutineScope(Dispatchers.Default)
    private var robo: Deferred<FimDoRobo>? = null
    private val processos = mutableListOf<Process>()

    private val rapidos = Tempos(juntarMs = 200, aparecerMs = 20_000, resultadoMs = 20_000, reiniciosMs = listOf(50, 50), folgaDoApertoMs = 0, juntarVelhasMs = 200, trocaMs = 300)

    @Before fun abrir() {
        dados = pasta.newFolder("dados")
        contexto = Context(dados)
        ajustes = MessagingSettings(contexto)
        ajustes.operationalEnabled = true
        ajustes.paused = false
        db = AppDatabase.open(File(dados, "barber-flow.db"))
        lojaDeManha()
        runBlocking {
            db.dao().saveService(ServiceEntity("corte", "Corte", 30, 3500))
            db.dao().saveProfessional(ProfessionalEntity("joao", "João"))
            for (dia in 1..7) db.dao().saveWorkingHours(WorkingHoursEntity("dia$dia", "joao", dia, 0, 24 * 60 - 1))
        }
        servidor = ServidorDaPonte()
    }

    @After fun fechar() {
        runBlocking { robo?.cancelAndJoin() }
        escopo.cancel()
        processos.forEach { it.destroyForcibly().waitFor(10, TimeUnit.SECONDS) }
        servidor.close()
        db.close()
        contexto.close()
    }

    // ---------- apoio ----------

    private val medidas = CopyOnWriteArrayList<String>()

    private fun ligar(
        tempos: Tempos = rapidos,
        somente: String? = null,
        memoria: SharedPreferences = contexto.getSharedPreferences("ligacao", 0),
        relogios: Relogios = Relogios(),
        permitido: () -> Boolean = { true },
        aoAvisar: (AvisoDoDono) -> Unit = { avisos.add(it) },
    ): Ponte {
        robo = escopo.async {
            Robo(
                db, ajustes, memoria, servidor.comando() + "Teste", { aoAvisar(it) }, tempos, somente, { medidas.add(it) }, relogios,
                permitido = permitido,
            ).rodar()
        }
        return aceitar()
    }

    private fun aceitar(): Ponte = Ponte(servidor.aceitar()).also { it.conexao.manda("t" to "pronto", "app" to "Teste") }

    /** A ponte vista pelo teste: numera os avisos como a `ponte.exe` (o `id` recomeça a cada execução). */
    private inner class Ponte(val conexao: Conexao) {
        private var ultimoId = 0
        private var ultima: Mandado? = null

        fun escreve(
            de: String,
            texto: String,
            aparece: Boolean = true,
            antiga: Boolean = false,
            quando: Long = System.currentTimeMillis(),
            win: Long = proximoWin++,
        ): Mandado {
            val id = ++ultimoId
            conexao.manda("t" to "msg", "id" to id, "win" to win, "quando" to quando, "de" to de, "texto" to texto, "antiga" to antiga)
            if (aparece) apareceu(id)
            return Mandado(id, win, quando).also { ultima = it }
        }

        /**
         * Espera o robô largar de vez a última mensagem. O envio gravado não basta: o motor de um contato novo ainda grava
         * depois dele, e um [segurarOBanco] nessa brecha prende o robô antes de ele ver a mensagem seguinte.
         */
        fun esperaOFim() {
            val aviso = ultima!!
            ate("o robô terminar a mensagem") { guardada("mensagens_tratadas", aviso) }
        }

        /**
         * A ponte fala em ordem e o robô trata uma linha por vez: quando ele ignora esta, de um grupo, que sai sem passar
         * pelo banco, já tratou tudo o que veio antes.
         */
        fun esperaOuvir() = ignorado(escreve("Futebol de quinta", "~ Zé\u200E: quem vai?"))

        fun apareceu(id: Int) = conexao.manda("t" to "apareceu", "id" to id)
        /** [apertou] = hora em que a ponte apertou o botão, no mesmo relógio do `quando` das mensagens. */
        fun enviado(id: Int, apertou: Long = System.currentTimeMillis()) = conexao.manda("t" to "enviado", "id" to id, "apertou" to apertou)
        fun naoEnviado(id: Int, motivo: String = SAIU_DA_TELA) = conexao.manda("t" to "nao_enviado", "id" to id, "motivo" to motivo)
        fun incerto(id: Int, apertou: Long = System.currentTimeMillis()) =
            conexao.manda("t" to "incerto", "id" to id, "motivo" to "o aviso continua na lista do Windows", "apertou" to apertou)
        fun sumiu(id: Int) = conexao.manda("t" to "sumiu", "id" to id)

        fun resposta(aviso: Mandado): String = conexao.espera(aviso.id, "resp", "ignorar").let {
            assertEquals("esperava resposta, veio ${it.getString("t")}; pedidos: ${conexao.resumo()}", "resp", it.getString("t"))
            it.getString("texto")
        }

        fun ignorado(aviso: Mandado) =
            assertEquals(conexao.resumo().toString(), "ignorar", conexao.espera(aviso.id, "resp", "ignorar").getString("t"))

        fun nada(aviso: Mandado, prazoMs: Long = 1_500): JSONObject? = conexao.talvez(aviso.id, "resp", "ignorar", prazoMs = prazoMs)

        /** Mensagem, resposta e prova do envio. Nulo quando o robô manda ignorar. */
        fun diz(de: String, texto: String): String? {
            val aviso = escreve(de, texto)
            val pedido = conexao.espera(aviso.id, "resp", "ignorar")
            if (pedido.getString("t") == "ignorar") return null
            // Antes do "enviado" a linha deste envio está incerta: o que já estava incerto antes dela fica fora da espera.
            val antigas = incertas().dropLast(1)
            enviado(aviso.id)
            gravado(antigas)
            return pedido.getString("texto")
        }

        fun ateOsHorarios(de: String) {
            contem(diz(de, "oi"), "nome")
            contem(diz(de, "Maria Silva"), "Agendar")
            contem(diz(de, "1"), "Corte")
            contem(diz(de, "1"), "/")
            contem(diz(de, "1"), ":")
        }

        fun ateOResumo(de: String) {
            ateOsHorarios(de)
            val antes = horarios().size
            contem(diz(de, "1"), "Corte")
            assertEquals("marcou antes do sim", antes, horarios().size)
        }

        /** O cliente confirma e a ponte ainda não disse o que aconteceu. */
        fun confirmaSemResultado(de: String): Mandado {
            ateOResumo(de)
            val aviso = escreve(de, "1")
            resposta(aviso)
            return aviso
        }
    }

    private class Mandado(val id: Int, val win: Long, val quando: Long)

    private var proximoWin = 100L

    private fun contem(resposta: String?, pedaco: String) =
        assertTrue("faltou \"$pedaco\" em: $resposta", resposta != null && resposta.contains(pedaco, ignoreCase = true))

    /** O fuso em que a loja dos testes está; [horaDe] lê no mesmo. */
    private lateinit var fusoDaLoja: String

    /**
     * Põe a loja num fuso em que agora são 09:00, em todos os testes. O motor usa a hora real: com a loja num fuso fixo, o
     * primeiro horário oferecido podia passar no meio do teste (o "sim" levava "Esse horário já passou"), e no fim do dia
     * sobrava um horário só.
     */
    private fun lojaDeManha() {
        val agora = java.time.LocalTime.now(java.time.ZoneOffset.UTC)
        var minutos = 9 * 60 - (agora.hour * 60 + agora.minute)
        if (minutos <= -12 * 60) minutos += 24 * 60
        fusoDaLoja = "GMT%s%02d:%02d".format(if (minutos < 0) "-" else "+", abs(minutos) / 60, abs(minutos) % 60)
        runBlocking { db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = fusoDaLoja)) }
    }

    private fun incertas() = fila().filter { it.state == "UNCERTAIN" }.map { it.id }

    /**
     * Espera o robô gravar o resultado do envio; o que vier depois já é posterior à resposta. [antigas] são linhas que
     * já estavam incertas e continuam assim para sempre.
     */
    private fun gravado(antigas: List<String> = emptyList()) {
        ate("o envio ser gravado") { incertas().all { it in antigas } }
        Thread.sleep(5)
    }

    private fun ate(oQue: String, prazoMs: Long = 15_000, condicao: () -> Boolean) {
        val fim = System.currentTimeMillis() + prazoMs
        while (!condicao()) {
            assertTrue("não aconteceu a tempo: $oQue", System.currentTimeMillis() < fim)
            Thread.sleep(10)
        }
    }

    private fun horarios() = runBlocking { db.dao().appointments().first() }
    private fun fila(): List<OutboxEntity> = runBlocking { db.dao().outboxMessages() }
    private fun confirmacao() = fila().single { it.deduplicationKey.startsWith("confirm:") }
    private fun naoEntregues() = avisos.filterIsInstance<AvisoDoDono.ConfirmacaoNaoEntregue>()
    private fun semResposta(motivo: MotivoSemResposta) = avisos.count { it == AvisoDoDono.SemResposta(motivo) }

    // ---------- conversa ----------

    @Test fun `contato novo com o nome de um cliente cadastrado pede conferencia e nada e ligado`() {
        runBlocking { db.dao().saveClient(ClientEntity("antiga", "Maria  Silvá", "34999990000")) }
        val ponte = ligar()
        val quem = "maria silva"
        fun pedemConferencia() = runBlocking {
            contatosComNomeDeCliente(db.clientesDao().allClients(), db.clientesDao().allMessagingBindings())
        }
        contem(ponte.diz(quem, "oi"), "nome")
        assertEquals(listOf(identidadeDoAviso(quem)), pedemConferencia())
        contem(ponte.diz(quem, "Maria Silva"), "Agendar")
        assertEquals("o aviso continua depois do nome", listOf(identidadeDoAviso(quem)), pedemConferencia())
        val ligada = runBlocking { db.clientesDao().allMessagingBindings() }.single()
        assertTrue("o robô não liga sozinho", ligada.clientId != "antiga")
    }

    @Test fun `depois de o dono ligar ao cliente que veio do celular o robo segue respondendo`() {
        val doCelular = "wa:" + "a".repeat(64)
        runBlocking {
            db.dao().saveClient(ClientEntity("antiga", "Maria Silva", "34999990000"))
            db.dao().saveMessagingBinding(MessagingBindingEntity(doCelular, "Maria Silva", "antiga", paused = false, lastSeenAt = 1_000))
        }
        val ponte = ligar()
        val quem = "maria silva"
        ponte.ateOResumo(quem)
        contem(ponte.diz(quem, "1"), "confirmad")
        val provas = runBlocking { db.dao().chavesDeEventos("nascida:", "nascida;") }
        assertEquals("o robô anota de que conversa o cadastro nasceu", 1, provas.size)
        val ligacao = LigarCliente(db, contexto)
        val preparo = runBlocking { ligacao.preparar(identidadeDoAviso(quem), "antiga") }
        assertTrue("$preparo", preparo is Preparo.Pronto)
        assertNull(runBlocking { ligacao.ligar(preparo as Preparo.Pronto) })

        contem(ponte.diz(quem, "oi"), "Agendar")

        val conversa = runBlocking { db.clientesDao().allMessagingBindings() }.single()
        assertEquals("antiga", conversa.clientId)
        assertFalse("parou por duas conversas", conversa.paused)
        assertEquals("antiga", horarios().single().clientId)
        assertEquals("o cadastro que o robô criou sai", listOf("antiga"), runBlocking { db.clientesDao().allClients() }.map { it.id })
    }

    /** Duas conversas bloqueadas com o mesmo nome: a que veio do celular e a daqui. */
    private fun duasBloqueadas(nome: String, doCelular: String) = runBlocking {
        for (id in listOf(doCelular, identidadeDoAviso(nome))) {
            db.dao().saveMessagingBinding(MessagingBindingEntity(id, nome, null, paused = true, lastSeenAt = 1_000, blocked = true))
        }
    }

    private fun soltaSo(daqui: Boolean) {
        val nome = "Maria Silva"
        val doCelular = "wa:" + "a".repeat(64)
        duasBloqueadas(nome, doCelular)
        runBlocking { assertTrue(ConversationBindings(db).unblock(if (daqui) identidadeDoAviso(nome) else doCelular)) }
        val ponte = ligar()
        ponte.ignorado(ponte.escreve(nome, "oi"))
        ate("avisar o dono") { semResposta(MotivoSemResposta.OUTRA_BLOQUEADA) == 1 }
        ponte.ignorado(ponte.escreve(nome, "tem horário?"))
        Thread.sleep(400)
        assertEquals("um aviso só por desbloqueio", 1, semResposta(MotivoSemResposta.OUTRA_BLOQUEADA))
    }

    @Test fun `solta so a conversa daqui e a do celular segue bloqueada avisa o dono`() = soltaSo(daqui = true)

    @Test fun `solta so a do celular e a daqui segue bloqueada avisa o dono`() = soltaSo(daqui = false)

    @Test fun `as duas seguem bloqueadas e o robo cala sem aviso`() {
        duasBloqueadas("Maria Silva", "wa:" + "a".repeat(64))
        val ponte = ligar()
        ponte.ignorado(ponte.escreve("Maria Silva", "oi"))
        Thread.sleep(600)
        assertEquals(0, semResposta(MotivoSemResposta.OUTRA_BLOQUEADA))
    }

    @Test fun `bloqueio feito depois do desbloqueio cala o robo sem pedir para desfazer`() {
        val nome = "João Silva"
        val doCelular = "wa:" + "a".repeat(64)
        val daqui = identidadeDoAviso(nome)
        runBlocking {
            db.dao().saveMessagingBinding(MessagingBindingEntity(doCelular, nome, null, paused = true, lastSeenAt = 1_000, blocked = true))
            val bindings = ConversationBindings(db)
            assertTrue(bindings.unblock(doCelular))
            db.dao().saveMessagingBinding(MessagingBindingEntity(daqui, nome, null, paused = false, lastSeenAt = 1_000))
            assertTrue(bindings.block(daqui))
        }
        val ponte = ligar()
        // O robô avisa antes de mandar ignorar: chegado o "ignorar", o aviso, se houvesse, já estaria na lista.
        ponte.ignorado(ponte.escreve(nome, "oi"))
        assertEquals(0, semResposta(MotivoSemResposta.OUTRA_BLOQUEADA))
    }

    @Test fun `conversa inteira do oi ao horario marcado`() {
        val ponte = ligar()
        assertEquals("Teste", ponte.conexao.app)
        ponte.ateOResumo(ANA)
        contem(ponte.diz(ANA, "1"), "confirmad")
        assertEquals("CONFIRMED", horarios().single().status)
        assertEquals("SENT", confirmacao().state)
        val respondidos = ponte.conexao.historico.filter { it.getString("t") == "resp" }.map { it.getInt("id") }
        assertEquals("nunca dois envios no mesmo id", respondidos, respondidos.distinct())
        assertEquals(7, respondidos.size)
        ate("avisar o dono do horário novo") { avisos.any { it is AvisoDoDono.DoRobo } }
        assertTrue(naoEntregues().isEmpty())
    }

    @Test fun `um e um seguidos juntos nao confirmam sem o cliente ver o resumo`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val primeiro = ponte.escreve(ANA, "1")
        val segundo = ponte.escreve(ANA, "1", aparece = false)
        contem(ponte.resposta(primeiro), "Corte")
        ponte.enviado(primeiro.id)
        ponte.ignorado(segundo)
        gravado()
        assertTrue("marcou sem o cliente ver o resumo", horarios().isEmpty())
        contem(ponte.diz(ANA, "1"), "confirmad")
        assertEquals(1, horarios().size)
    }

    @Test fun `um escrito antes de o resumo sair nao confirma`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val primeiro = ponte.escreve(ANA, "1")
        contem(ponte.resposta(primeiro), "Corte")
        // O cliente aperta "1" de novo enquanto o resumo ainda não saiu.
        val adiantado = ponte.escreve(ANA, "1")
        Thread.sleep(50)
        ponte.enviado(primeiro.id)
        ponte.ignorado(adiantado)
        assertTrue("marcou sem o cliente ver o resumo", horarios().isEmpty())
        contem(ponte.diz(ANA, "1"), "confirmad")
        assertEquals(1, horarios().size)
        assertEquals("número descartado sem resposta nunca é calado", 1, semResposta(MotivoSemResposta.ANTES_DA_PERGUNTA))
    }

    /** Os tempos de verdade da folga: os outros testes a desligam porque respondem em milésimos. */
    private val comFolga get() = rapidos.copy(folgaDoApertoMs = Tempos().folgaDoApertoMs)

    /** O resumo foi apertado e o cliente escreve [escrito] [depoisMs] depois, antes de a prova chegar. */
    private fun Ponte.escreveAposOAperto(escrito: String, depoisMs: Long): Mandado {
        ateOsHorarios(ANA)
        val resumo = escreve(ANA, "1")
        contem(resposta(resumo), "Corte")
        val apertou = System.currentTimeMillis()
        Thread.sleep(depoisMs)
        val cliente = escreve(ANA, escrito, aparece = false)
        Thread.sleep(50)
        enviado(resumo.id, apertou)
        apareceu(cliente.id)
        return cliente
    }

    /** O robô repetiu o resumo sem marcar; depois de o cliente poder ler, [escrito] marca. */
    private fun Ponte.perguntouDeNovo(cliente: Mandado, escrito: String) {
        val texto = resposta(cliente)
        assertTrue("marcou sem o cliente ver o resumo", horarios().isEmpty())
        // O resumo inteiro (número) ou o pedido de nova escolha (o "sim"): as duas formas do motor de perguntar de novo.
        contem(texto, "Confirmar")
        enviado(cliente.id)
        gravado()
        Thread.sleep(1_200)
        contem(diz(ANA, escrito), "confirmad")
        assertEquals(1, horarios().size)
    }

    @Test fun `um escrito dentro da folga depois do aperto pergunta de novo`() {
        val ponte = ligar(comFolga)
        ponte.perguntouDeNovo(ponte.escreveAposOAperto("1", 300), "1")
        assertEquals(0, semResposta(MotivoSemResposta.ANTES_DA_PERGUNTA))
    }

    @Test fun `um escrito depois da folga e antes da prova vale`() {
        val ponte = ligar(comFolga)
        contem(ponte.resposta(ponte.escreveAposOAperto("1", 1_300)), "confirmad")
        assertEquals(1, horarios().size)
    }

    @Test fun `um dentro da folga de um resumo incerto nao marca`() {
        val ponte = ligar(comFolga)
        ponte.ateOsHorarios(ANA)
        val resumo = ponte.escreve(ANA, "1")
        contem(ponte.resposta(resumo), "Corte")
        val apertou = System.currentTimeMillis()
        Thread.sleep(300)
        val um = ponte.escreve(ANA, "1", aparece = false)
        ponte.incerto(resumo.id, apertou)
        ponte.apareceu(um.id)
        ponte.ignorado(um)
        assertTrue(horarios().isEmpty())
        ate("avisar o dono") { semResposta(MotivoSemResposta.ANTES_DA_PERGUNTA) == 1 }
    }

    @Test fun `toque dobrado em dois nao volta do resumo`() {
        val ponte = ligar(comFolga)
        ponte.ateOsHorarios(ANA)
        val resumo = ponte.escreve(ANA, "2")
        contem(ponte.resposta(resumo), "Corte")
        val apertou = System.currentTimeMillis()
        Thread.sleep(300)
        val dobrado = ponte.escreve(ANA, "2", aparece = false)
        Thread.sleep(50)
        ponte.enviado(resumo.id, apertou)
        ponte.apareceu(dobrado.id)
        // Pede a escolha do resumo de novo; voltar traria a lista de horários, sem "Confirmar".
        contem(ponte.resposta(dobrado), "Confirmar")
        assertTrue(horarios().isEmpty())
        ponte.enviado(dobrado.id)
        gravado()
        Thread.sleep(1_200)
        contem(ponte.diz(ANA, "1"), "confirmad")
        assertEquals(1, horarios().size)
    }

    @Test fun `numero cedo no resumo so vai como esta se for o um`() {
        fun texto(escrito: String, quando: Long, noResumo: Boolean) = eventosDoLote(
            listOf(Aviso(1, 1, quando, ANA, escrito)), respondidoEm = 1_000, folgaMs = 1_000, noResumo = noResumo,
        ).eventos.single().body
        assertEquals("?", texto("2", 1_500, noResumo = true))
        assertEquals("?", texto("0", 1_500, noResumo = true))
        assertEquals("1", texto("1", 1_500, noResumo = true))
        assertEquals("2", texto("2", 2_001, noResumo = true))
        assertEquals("2", texto("2", 1_500, noResumo = false))
    }

    // 5: o "sim" entre o aperto e a prova nunca marca.
    @Test fun `sim escrito logo depois do aperto nao marca`() {
        val ponte = ligar(comFolga)
        ponte.perguntouDeNovo(ponte.escreveAposOAperto("sim", 100), "sim")
    }

    @Test fun `sim escrito depois da folga e antes da prova nao marca`() {
        val ponte = ligar(comFolga)
        ponte.perguntouDeNovo(ponte.escreveAposOAperto("sim", 1_300), "sim")
    }

    @Test fun `sim no mesmo milesimo da prova pergunta de novo`() {
        fun escolha(quando: Long) = eventosDoLote(listOf(Aviso(1, 1, quando, ANA, "sim")), respondidoEm = 1_000, provaEm = 5_000, folgaMs = 1_000)
        assertTrue(escolha(5_000).repetirPergunta)
        assertFalse(escolha(5_001).repetirPergunta)
        assertEquals(1, escolha(5_000).eventos.size)
    }

    @Test fun `sim escrito antes de o resumo sair nao marca e nao fica calado`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val primeiro = ponte.escreve(ANA, "1")
        contem(ponte.resposta(primeiro), "Corte")
        val sim = ponte.escreve(ANA, "sim", aparece = false)
        Thread.sleep(50)
        ponte.enviado(primeiro.id)
        ponte.apareceu(sim.id)
        ponte.resposta(sim)
        assertTrue("marcou sem o cliente ver o resumo", horarios().isEmpty())
        ponte.enviado(sim.id)
        gravado()
        contem(ponte.diz(ANA, "sim"), "confirmad")
        assertEquals(1, horarios().size)
    }

    @Test fun `um e um sim seguidos juntos nao marcam`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val primeiro = ponte.escreve(ANA, "1")
        val sim = ponte.escreve(ANA, "sim", aparece = false)
        ponte.resposta(primeiro)
        ponte.enviado(primeiro.id)
        ponte.ignorado(sim)
        gravado()
        assertTrue("marcou sem o cliente ver o resumo", horarios().isEmpty())
    }

    @Test fun `sim escrito entre o aperto e a prova recebe resposta`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val primeiro = ponte.escreve(ANA, "1")
        contem(ponte.resposta(primeiro), "Corte")
        val apertou = System.currentTimeMillis()
        Thread.sleep(300)
        val sim = ponte.escreve(ANA, "sim", aparece = false)
        Thread.sleep(300)
        ponte.enviado(primeiro.id, apertou)
        ponte.apareceu(sim.id)
        ponte.resposta(sim)
        // O motor confere pela hora da prova: se não marcou, repetiu a pergunta, e o próximo "sim" marca.
        if (horarios().isEmpty()) {
            ponte.enviado(sim.id)
            gravado()
            contem(ponte.diz(ANA, "sim"), "confirmad")
        }
        assertEquals(1, horarios().size)
    }

    @Test fun `numero atras de texto ainda sem resposta nao escolhe`() {
        val ponte = ligar()
        contem(ponte.diz(ANA, "oi"), "nome")
        contem(ponte.diz(ANA, "Maria Silva"), "Agendar")
        val texto = ponte.escreve(ANA, "que horas voces abrem?")
        val numero = ponte.escreve(ANA, "3", aparece = false)
        ponte.resposta(texto)
        ponte.enviado(texto.id)
        ponte.ignorado(numero)
        gravado()
        contem(ponte.diz(ANA, "1"), "Corte")
    }

    // ---------- entre gravar e entregar ----------

    @Test fun `aviso que some ou robo desligado entre gravar e entregar avisa o dono`() {
        val ponte = ligar(rapidos.copy(juntarMs = 10, conferirMs = 20))
        for (i in 1..4) {
            val nome = "Pessoa $i"
            ponte.ateOResumo(nome)
            val conversa = identidadeDoAviso(nome)
            fun confirmacoes() = fila().filter { it.conversationId == conversa && it.deduplicationKey.startsWith("confirm:") }
            val aviso = ponte.escreve(nome, "1")
            val fim = System.currentTimeMillis() + 10_000
            // Age assim que o horário aparece gravado: é o instante entre gravar e entregar.
            while (confirmacoes().isEmpty()) assertTrue("não gravou", System.currentTimeMillis() < fim)
            if (i % 2 == 0) ajustes.operationalEnabled = false else ponte.sumiu(aviso.id)
            // Às vezes o pedido já tinha saído para a ponte: ela responde que não enviou.
            if (ponte.nada(aviso, 500)?.getString("t") == "resp") ponte.naoEnviado(aviso.id, "cancelado")
            ate("avisar o dono ($i)") { naoEntregues().any { it.conversa == conversa } }
            ate("tirar da fila ($i)") { confirmacoes().none { it.state == "PENDING" } }
            ajustes.operationalEnabled = true
            ajustes.paused = false
        }
    }

    @Test fun `dois clientes ao mesmo tempo recebem cada um a sua resposta`() {
        val ponte = ligar()
        val ana = ponte.escreve(ANA, "oi")
        val bia = ponte.escreve(BIA, "oi")
        val primeira = ponte.conexao.espera(ana.id, "resp")
        Thread.sleep(400)
        ponte.enviado(primeira.getInt("id"))
        contem(ponte.resposta(bia), "nome")
        ponte.enviado(bia.id)
        gravado()
        assertEquals(2, fila().map { it.conversationId }.distinct().size)
        contem(ponte.diz(BIA, "Bia Lima"), "Agendar")
        contem(ponte.diz(ANA, "Ana Lima"), "Agendar")
    }

    @Test fun `incerto nao repete e a resposta seguinte do cliente avanca`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        ponte.diz(ANA, "Maria Silva")
        val aviso = ponte.escreve(ANA, "1")
        contem(ponte.resposta(aviso), "Corte")
        ponte.incerto(aviso.id)
        Thread.sleep(400)
        assertEquals("UNCERTAIN", fila().last().state)
        // Se o robô tratasse como falha, mandaria a lista de serviços de novo em vez dos dias.
        contem(ponte.diz(ANA, "1"), "/")
        assertEquals(1, ponte.conexao.historico.count { it.getString("t") == "resp" && it.getInt("id") == aviso.id })
    }

    // ---------- confirmação que não chegou ----------

    @Test fun `nao enviado na confirmacao avisa o dono e nao repete`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        ponte.naoEnviado(aviso.id)
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        assertEquals(listOf(AvisoDoDono.ConfirmacaoNaoEntregue(identidadeDoAviso(ANA), podeTerChegado = false)), naoEntregues())
        assertEquals("CONFIRMED", horarios().single().status)
        assertEquals("FAILED", confirmacao().state)
        assertNull(ponte.nada(aviso, 700))
    }

    @Test fun `incerto na confirmacao avisa o dono que pode ter chegado`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        ponte.incerto(aviso.id)
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        assertEquals(listOf(AvisoDoDono.ConfirmacaoNaoEntregue(identidadeDoAviso(ANA), podeTerChegado = true)), naoEntregues())
        assertEquals("UNCERTAIN", confirmacao().state)
    }

    @Test fun `aviso vencido tres vezes nao pausa o robo`() {
        val ponte = ligar()
        for (nome in listOf(ANA, BIA, "Caio Teste")) {
            val aviso = ponte.escreve(nome, "oi")
            ponte.resposta(aviso)
            ponte.naoEnviado(aviso.id)
            ate("gravar o não enviado") { fila().none { it.state == "UNCERTAIN" } }
        }
        Thread.sleep(300)
        assertFalse("aviso que saiu da tela não é defeito do aparelho", ajustes.paused)
    }

    @Test fun `aviso que o Windows nao deixa responder tres vezes pausa e avisa`() {
        val ponte = ligar()
        for (nome in listOf(ANA, BIA, "Caio Teste")) {
            val aviso = ponte.escreve(nome, "oi")
            ponte.resposta(aviso)
            ponte.naoEnviado(aviso.id, "o aviso nao tem campo de resposta")
            ate("gravar o não enviado") { fila().none { it.state == "UNCERTAIN" } }
        }
        ate("pausar por falhas") { ajustes.paused }
        ate("avisar o dono") { avisos.any { it is AvisoDoDono.RoboParou } }
    }

    // ---------- o dono mexe enquanto o pedido está na ponte ----------

    @Test fun `dono pausa o robo com o pedido na ponte e o envio e cancelado`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        ajustes.paused = true
        ponte.conexao.espera(aviso.id, "cancelar")
        ponte.naoEnviado(aviso.id, "cancelado")
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        assertEquals("FAILED", confirmacao().state)
        assertEquals("só um cancelar", 1, ponte.conexao.historico.count { it.getString("t") == "cancelar" })
    }

    @Test fun `dono bloqueia a conversa com o pedido na ponte e o envio e cancelado`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        runBlocking { assertTrue(ConversationBindings(db).block(identidadeDoAviso(ANA))) }
        ponte.conexao.espera(aviso.id, "cancelar")
        ponte.naoEnviado(aviso.id, "cancelado")
        ate("gravar o não enviado") { confirmacao().state != "UNCERTAIN" }
        ate("avisar o dono mesmo com a conversa bloqueada") { naoEntregues().size == 1 }
        assertFalse(ajustes.paused)
    }

    @Test fun `dono cancela o horario com o pedido na ponte e a confirmacao nao sai`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        runBlocking { assertTrue(BookingStore(db).cancel(horarios().single().id)) }
        ponte.conexao.espera(aviso.id, "cancelar")
        ponte.naoEnviado(aviso.id, "cancelado")
        Thread.sleep(500)
        assertEquals("CANCELLED", confirmacao().state)
        assertTrue("o dono cancelou, não há o que avisar", naoEntregues().isEmpty())
    }

    @Test fun `cancelar que chega tarde demais vale o que a ponte provou`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        ajustes.paused = true
        ponte.conexao.espera(aviso.id, "cancelar")
        ponte.enviado(aviso.id)
        ate("gravar o envio") { confirmacao().state == "SENT" }
        assertTrue(naoEntregues().isEmpty())
    }

    // ---------- aviso trocado: o WhatsApp tira o antigo quando chega um novo ----------

    private val pacientes = rapidos.copy(trocaMs = 3_000, janelaMs = 20_000)

    private fun eventos(aviso: Mandado) = runBlocking { db.dao().inboundEventCount("pc:${aviso.win}|${aviso.quando}") }

    /** O que o robô de [ligar] guarda em arquivo: lê-se mesmo com o banco segurado. */
    private fun guardada(lista: String, aviso: Mandado) =
        contexto.getSharedPreferences("ligacao", 0).getString(lista, "").orEmpty().split('\n')
            .any { it.substringAfter(' ') == "${aviso.win}|${aviso.quando}" }

    /** Espera o lote com [aviso] estar com o motor. */
    private fun esperaIrAoMotor(aviso: Mandado) = ate("a mensagem ir ao motor") { guardada("mensagens_em_andamento", aviso) }

    /** Segura o banco, para o motor ficar no meio do trabalho. */
    private fun segurarOBanco(): () -> Unit {
        val dentro = CompletableDeferred<Unit>()
        val solta = CompletableDeferred<Unit>()
        val trava = escopo.launch {
            db.withTransaction { db.dao().saveClient(com.barberflow.app.data.ClientEntity("t", "t", "")); dentro.complete(Unit); solta.await() }
        }
        runBlocking { dentro.await() }
        return { solta.complete(Unit); runBlocking { trava.join() } }
    }

    @Test fun `aviso trocado na espera continua no lote e nao marca o horario antigo`() {
        val ponte = ligar(pacientes)
        ponte.ateOResumo(ANA)
        val bia = ponte.escreve(BIA, "oi")
        ponte.resposta(bia)
        val antigo = ponte.escreve(ANA, "quero mudar o horario para 15h", aparece = false)
        val novo = ponte.escreve(ANA, "1", aparece = false)
        Thread.sleep(100)
        ponte.sumiu(antigo.id)
        ponte.enviado(bia.id)
        Thread.sleep(50)
        ponte.apareceu(novo.id)
        contem(ponte.resposta(novo), "Confirmar")
        ponte.enviado(novo.id)
        gravado()
        assertTrue(horarios().isEmpty())
        assertEquals(1, eventos(antigo))
    }

    @Test fun `aviso antigo que some antes de o novo chegar continua valendo`() {
        val ponte = ligar(pacientes)
        ponte.ateOResumo(ANA)
        val antigo = ponte.escreve(ANA, "quero mudar o horario para 15h", aparece = false)
        ponte.sumiu(antigo.id)
        Thread.sleep(600)
        val novo = ponte.escreve(ANA, "1")
        contem(ponte.resposta(novo), "Confirmar")
        ponte.enviado(novo.id)
        gravado()
        assertTrue(horarios().isEmpty())
        assertEquals(1, eventos(antigo))
    }

    @Test fun `antigo que some com o motor trabalhando volta junto com o novo`() {
        val ponte = ligar(pacientes)
        ponte.ateOResumo(ANA)
        ponte.esperaOFim()
        val soltar = segurarOBanco()
        val antigo = ponte.escreve(ANA, "quero mudar o horario para 15h")
        esperaIrAoMotor(antigo)
        ponte.sumiu(antigo.id)
        ponte.esperaOuvir()
        soltar()
        Thread.sleep(500)
        val novo = ponte.escreve(ANA, "1")
        contem(ponte.resposta(novo), "Confirmar")
        ponte.enviado(novo.id)
        gravado()
        assertTrue(horarios().isEmpty())
        assertEquals(1, eventos(antigo))
    }

    @Test fun `novo que chega depois da espera nao marca o horario antigo`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val antigo = ponte.escreve(ANA, "quero mudar o horario para 15h", aparece = false)
        ponte.sumiu(antigo.id)
        Thread.sleep(1_000)
        contem(ponte.diz(ANA, "1"), "Confirmar")
        assertTrue(horarios().isEmpty())
    }

    private val semPressa = rapidos.copy(juntoDaRespostaMs = 200)

    private fun sumiramSemAparecer() = avisos.filterIsInstance<AvisoDoDono.SemResposta>()
        .filter { it.motivo == MotivoSemResposta.SUMIU_SEM_APARECER }.map { it.quantas }

    /** O aviso do Windows entra e sai da lista sem nunca ter ficado na tela. */
    private fun Ponte.somePeloCaminho(de: String, texto: String = "Maria Silva"): Mandado =
        escreve(de, texto, aparece = false).also { sumiu(it.id) }

    @Test fun `o que apareceu na tela e sumiu porque o dono leu fica calado`() {
        val ponte = ligar(semPressa)
        ponte.diz(ANA, "oi")
        Thread.sleep(600)
        val antes = fila().size
        val lido = ponte.escreve(ANA, "Maria Silva")
        ponte.sumiu(lido.id)
        assertNull(ponte.nada(lido))
        assertEquals(antes, fila().size)
        assertEquals(0, eventos(lido))
        assertTrue(avisos.toString(), avisos.isEmpty())
    }

    @Test fun `o que sumiu sem nunca aparecer avisa o dono, sem resposta e sem o texto`() {
        val ponte = ligar(semPressa)
        ponte.diz(ANA, "oi")
        Thread.sleep(600)
        val antes = fila().size
        val sozinho = ponte.somePeloCaminho(ANA, "xyzzy plugh")
        ate("avisar o dono") { sumiramSemAparecer() == listOf(1) }
        assertNull(ponte.nada(sozinho))
        assertEquals(antes, fila().size)
        assertEquals(0, eventos(sozinho))
        assertEquals(avisos.toString(), 1, avisos.size)
    }

    /** Os relógios da marca de "já avisada", que o teste adianta e atrasa. */
    private class RelogiosDoTeste {
        val parede = AtomicLong()
        val corrido = AtomicLong()
        val relogios = Relogios({ System.currentTimeMillis() + parede.get() }, { System.nanoTime() / 1_000_000 + corrido.get() })

        fun passam(minutos: Long) {
            parede.addAndGet(minutos * 60_000)
            corrido.addAndGet(minutos * 60_000)
        }

        /** Alguém acerta o relógio do computador: o tempo de verdade não muda. */
        fun acertam(minutos: Long) {
            parede.addAndGet(minutos * 60_000)
        }

        /** O computador reinicia: o relógio corrido recomeça lá atrás, a parede só anda. */
        fun reiniciam(minutos: Long) {
            parede.addAndGet(minutos * 60_000)
            corrido.addAndGet(-10 * 60 * 60_000L)
        }
    }

    private fun Ponte.someEAvisa(de: String, quantosAvisos: Int, quando: String) {
        somePeloCaminho(de)
        ate("o aviso $quando") { sumiramSemAparecer() == List(quantosAvisos) { 1 } }
        // O aviso sai antes de a marca "já avisada" ser gravada, e a marca leva a hora do relógio do teste: quem o mexer
        // agora grava a marca com a hora nova. Sair da lista de quem falta avisar é o passo seguinte ao da marca.
        ate("gravar a marca do aviso $quando") {
            contexto.getSharedPreferences("ligacao", 0).getString("sumidas_a_avisar", "").isNullOrEmpty()
        }
    }

    private fun Ponte.someCalado(de: String, quantosAvisos: Int, quando: String) {
        somePeloCaminho(de)
        Thread.sleep(1_200)
        assertEquals(quando, List(quantosAvisos) { 1 }, sumiramSemAparecer())
    }

    @Test fun `quem sumiu sem aparecer nao repete o aviso antes do prazo`() {
        val tempo = RelogiosDoTeste()
        val ponte = ligar(semPressa, relogios = tempo.relogios)
        ponte.someEAvisa(ANA, 1, "do primeiro sumiço")
        ponte.someCalado(ANA, 1, "de novo logo em seguida")
        // Outra pessoa continua valendo.
        ponte.someEAvisa(BIA, 2, "da outra")
        tempo.passam(29)
        ponte.someCalado(ANA, 2, "antes dos 30 minutos")
        tempo.passam(2)
        ponte.someEAvisa(ANA, 3, "depois dos 30 minutos")
    }

    @Test fun `duas perdas separadas por resposta a mao geram dois avisos`() {
        val ponte = ligar(semPressa)
        ponte.someEAvisa(ANA, 1, "da primeira perda")
        // O dono responde à mão; o que o cliente escreve de volta aparece na tela e o dono lê ali. O robô não envia nada.
        val lido = ponte.escreve(ANA, "Maria Silva")
        ponte.sumiu(lido.id)
        assertNull(ponte.nada(lido))
        assertEquals(0, eventos(lido))
        ponte.someEAvisa(ANA, 2, "da segunda perda")
    }

    @Test fun `relogio atrasado ou adiantado no meio do prazo faz avisar`() {
        val tempo = RelogiosDoTeste()
        val ponte = ligar(semPressa, relogios = tempo.relogios)
        ponte.someEAvisa(ANA, 1, "do primeiro sumiço")
        tempo.acertam(-60)
        ponte.someEAvisa(ANA, 2, "com o relógio atrasado")
        tempo.acertam(120)
        ponte.someEAvisa(ANA, 3, "com o relógio adiantado")
        // Passaram 31 minutos e o relógio foi atrasado 21: na parede parecem só 10.
        tempo.passam(31)
        tempo.acertam(-21)
        ponte.someEAvisa(ANA, 4, "com o atraso menor que o tempo passado")
        tempo.reiniciam(5)
        ponte.someEAvisa(ANA, 5, "com o computador reiniciado")
    }

    @Test fun `marca do formato antigo, so com a conversa, faz avisar`() {
        contexto.getSharedPreferences("ligacao", 0).edit().putString("sumidas_ja_avisadas", identidadeDoAviso(ANA)).commit()
        val ponte = ligar(semPressa)
        ponte.someEAvisa(ANA, 1, "com a marca antiga")
        ponte.someCalado(ANA, 1, "com a marca nova no lugar da antiga")
    }

    /** A memória do programa anotando, na ordem, o que foi gravado em cada chave. */
    private class Anotada(private val real: SharedPreferences, private val aoGravar: (String, String) -> Unit) :
        SharedPreferences by real {
        override fun edit(): SharedPreferences.Editor {
            val editor = real.edit()
            return object : SharedPreferences.Editor by editor {
                override fun putString(key: String, value: String?): SharedPreferences.Editor {
                    aoGravar(key, value.orEmpty())
                    editor.putString(key, value)
                    return this
                }
            }
        }
    }

    @Test fun `o aviso devido vai para o disco antes de a mensagem contar como tratada`() {
        val gravacoes = CopyOnWriteArrayList<Pair<String, String>>()
        val anotada = Anotada(contexto.getSharedPreferences("ligacao", 0)) { chave, valor -> gravacoes.add(chave to valor) }
        val ponte = ligar(semPressa, memoria = anotada)
        val sozinho = ponte.somePeloCaminho(ANA)
        ate("avisar o dono") { sumiramSemAparecer() == listOf(1) }
        val devida = gravacoes.indexOfFirst { it.first == "sumidas_a_avisar" && identidadeDoAviso(ANA) in it.second }
        val tratada = gravacoes.indexOfFirst { it.first == "mensagens_tratadas" && "${sozinho.win}|${sozinho.quando}" in it.second }
        assertTrue("devida $devida, tratada $tratada: $gravacoes", devida >= 0 && tratada >= 0 && devida < tratada)
    }

    @Test fun `o aviso do que sumiu junto da nossa resposta sai antes de a mensagem contar como tratada`() {
        // Quantos desses avisos já tinham saído em cada gravação que dá a segunda mensagem (número 5000) por tratada.
        val jaAvisados = CopyOnWriteArrayList<Int>()
        val anotada = Anotada(contexto.getSharedPreferences("ligacao", 0)) { chave, valor ->
            if (chave == "mensagens_tratadas" && valor.split('\n').any { it.startsWith("5000|") }) {
                jaAvisados.add(semResposta(MotivoSemResposta.SUMIU_SEM_LEITURA))
            }
        }
        val ponte = ligar(memoria = anotada)
        val primeiro = ponte.escreve(ANA, "oi")
        ponte.resposta(primeiro)
        val segundo = ponte.escreve(ANA, "quero marcar amanha", aparece = false, win = 5_000)
        Thread.sleep(50)
        ponte.enviado(primeiro.id)
        ponte.sumiu(segundo.id)
        ate("dar a mensagem por tratada") { jaAvisados.isNotEmpty() }
        assertEquals("tratada antes de avisar o dono", 1, jaAvisados.first())
    }

    @Test fun `responder a pessoa nao apaga o aviso que ainda e devido`() {
        val ponte = ligar(semPressa.copy(juntarVelhasMs = 4_000))
        ponte.somePeloCaminho(ANA)
        // Dado por abandonado, o aviso fica devido enquanto junta os outros; no meio disso o robô responde a ela.
        Thread.sleep(1_200)
        contem(ponte.diz(ANA, "oi"), "nome")
        assertEquals("o aviso saiu antes da resposta: o teste não provou nada", emptyList<Int>(), sumiramSemAparecer())
        ate("o aviso devido") { sumiramSemAparecer() == listOf(1) }
    }

    @Test fun `muitos que somem juntos viram um aviso so, com quantas pessoas`() {
        val ponte = ligar()
        val todos = nomes.map { ponte.escreve(it, "oi", aparece = false) } + ponte.escreve(nomes[0], "tem horario?", aparece = false)
        todos.forEach { ponte.sumiu(it.id) }
        ate("avisar o dono") { sumiramSemAparecer().isNotEmpty() }
        Thread.sleep(1_000)
        assertEquals(listOf(nomes.size), sumiramSemAparecer())
    }

    @Test fun `aviso ainda devido quando o programa fecha sai na abertura seguinte, e uma vez so`() {
        val demorado = rapidos.copy(juntarVelhasMs = 60_000)
        val ponte = ligar(demorado)
        val sozinho = ponte.somePeloCaminho(ANA)
        // Espera o motor dar por abandonado (o "ignorar" não vem: o aviso já saiu da lista).
        Thread.sleep(1_200)
        assertEquals(emptyList<Int>(), sumiramSemAparecer())
        runBlocking { robo!!.cancelAndJoin() }
        val nova = ligar()
        ate("avisar o dono na abertura") { sumiramSemAparecer() == listOf(1) }
        nova.somePeloCaminho(ANA)
        Thread.sleep(1_200)
        assertEquals("já avisada antes de fechar de novo", listOf(1), sumiramSemAparecer())
        assertEquals(0, eventos(sozinho))
    }

    @Test fun `troca com o motor trabalhando nao perde nenhuma das duas`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        ponte.esperaOFim()
        val soltar = segurarOBanco()
        val antigo = ponte.escreve(ANA, "Maria Silva", aparece = false)
        val novo = ponte.escreve(ANA, "quero cortar o cabelo", aparece = false)
        ponte.apareceu(antigo.id)
        esperaIrAoMotor(antigo)
        ponte.sumiu(antigo.id)
        ponte.esperaOuvir()
        soltar()
        ponte.apareceu(novo.id)
        contem(ponte.resposta(novo), "Agendar")
        ponte.enviado(novo.id)
        gravado()
        assertEquals(1, eventos(antigo))
        assertEquals(1, eventos(novo))
    }

    @Test fun `mensagem nao lida que some junto da nossa resposta avisa o dono`() {
        val ponte = ligar()
        val primeiro = ponte.escreve(ANA, "oi")
        ponte.resposta(primeiro)
        val segundo = ponte.escreve(ANA, "quero marcar amanha", aparece = false)
        Thread.sleep(50)
        ponte.enviado(primeiro.id)
        ponte.sumiu(segundo.id)
        ate("avisar o dono") { semResposta(MotivoSemResposta.SUMIU_SEM_LEITURA) == 1 }
        Thread.sleep(500)
        assertEquals(1, semResposta(MotivoSemResposta.SUMIU_SEM_LEITURA))
        assertEquals("um aviso só pela mesma mensagem", emptyList<Int>(), sumiramSemAparecer())
        assertEquals(0, eventos(segundo))
    }

    // ---------- nao_enviado por troca: uma tentativa no aviso novo ----------

    @Test fun `confirmacao que nao saiu por troca sai no aviso novo`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val antigo = ponte.escreve(ANA, "1")
        val novo = ponte.escreve(ANA, "obrigado", aparece = false)
        ponte.resposta(antigo)
        ponte.naoEnviado(antigo.id, "o aviso saiu da lista antes da resposta")
        contem(ponte.resposta(novo), "confirmad")
        ponte.enviado(novo.id)
        ate("gravar o envio") { confirmacao().state == "SENT" }
        assertEquals(1, horarios().size)
        Thread.sleep(400)
        assertTrue(avisos.toString(), naoEntregues().isEmpty() && semResposta(MotivoSemResposta.NAO_ENTREGUE) == 0)
    }

    @Test fun `aviso novo gasto na segunda tentativa nao deixa a mensagem dele sem aviso`() {
        val ponte = ligar()
        val antigo = ponte.escreve(ANA, "oi")
        ponte.resposta(antigo)
        val novo = ponte.escreve(ANA, "Maria Silva", aparece = false)
        ponte.naoEnviado(antigo.id, "o aviso saiu da lista antes da resposta")
        contem(ponte.resposta(novo), "nome")
        ponte.apareceu(novo.id)
        ponte.enviado(novo.id)
        ate("avisar o dono") { semResposta(MotivoSemResposta.NAO_ENTREGUE) == 1 }
        assertEquals(1, eventos(novo))
    }

    @Test fun `a troca e tentada uma vez so`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val antigo = ponte.escreve(ANA, "1")
        val novo = ponte.escreve(ANA, "obrigado", aparece = false)
        val maisNovo = ponte.escreve(ANA, "ate la", aparece = false)
        ponte.resposta(antigo)
        ponte.naoEnviado(antigo.id, "o aviso saiu da lista antes da resposta")
        val segundo = listOf(maisNovo, novo).firstNotNullOf { aviso -> ponte.nada(aviso, 2_000)?.takeIf { it.getString("t") == "resp" }?.let { aviso } }
        ponte.naoEnviado(segundo.id, "o aviso saiu da lista antes da resposta")
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        Thread.sleep(600)
        assertEquals(2, ponte.conexao.historico.count { it.getString("t") == "resp" && "confirmad" in it.getString("texto").lowercase() })
        assertEquals("FAILED", confirmacao().state)
    }

    @Test fun `incerto nunca tenta no aviso novo`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val antigo = ponte.escreve(ANA, "1")
        val novo = ponte.escreve(ANA, "obrigado", aparece = false)
        ponte.resposta(antigo)
        ponte.incerto(antigo.id)
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        ponte.ignorado(novo)
    }

    // ---------- "mais novo" e o numero do Windows, nao a ordem em que a ponte leu ----------

    /** O cliente diz "1" no resumo: nao pode marcar, porque ele ainda nao viu resumo depois do que escreveu. */
    private fun perguntaDeNovo(resposta: String?) {
        contem(resposta, "Confirmar")
        assertTrue("marcou o horário antigo", horarios().isEmpty())
    }

    @Test fun `rajada lida fora de ordem nao marca o horario antigo`() {
        val ponte = ligar(pacientes)
        ponte.ateOResumo(ANA)
        Thread.sleep(50)
        val t = System.currentTimeMillis()
        val nova = ponte.escreve(ANA, "1", aparece = false, quando = t, win = 9001)
        val velha = ponte.escreve(ANA, "quero mudar o horario para 15h", aparece = false, quando = t - 20, win = 9000)
        ponte.sumiu(velha.id)
        Thread.sleep(50)
        ponte.apareceu(nova.id)
        perguntaDeNovo(ponte.resposta(nova))
        assertEquals(1, eventos(velha))
    }

    @Test fun `segunda tentativa vai no mais novo pelo numero do Windows`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        Thread.sleep(50)
        val t = System.currentTimeMillis()
        val obrigado = ponte.escreve(ANA, "obrigado", aparece = false, quando = t, win = 9001)
        val um = ponte.escreve(ANA, "1", quando = t - 20, win = 9000)
        ponte.resposta(um)
        ponte.naoEnviado(um.id, "o aviso saiu da lista antes da resposta")
        contem(ponte.resposta(obrigado), "confirmad")
    }

    @Test fun `aviso trocado com o motor trabalhando responde no mais novo pelo numero`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        ponte.esperaOFim()
        val soltar = segurarOBanco()
        val t = System.currentTimeMillis()
        val antigo = ponte.escreve(ANA, "Maria Silva", aparece = false, quando = t, win = 9000)
        val maisNovo = ponte.escreve(ANA, "bom dia", aparece = false, quando = t + 10, win = 9002)
        val doMeio = ponte.escreve(ANA, "tudo bem", aparece = false, quando = t + 5, win = 9001)
        // Só aparece com os três já contados: o lote que vai ao motor leva os três.
        ponte.apareceu(antigo.id)
        esperaIrAoMotor(antigo)
        ponte.sumiu(antigo.id)
        ponte.esperaOuvir()
        soltar()
        contem(ponte.resposta(maisNovo), "Agendar")
        assertNull(ponte.conexao.talvez(doMeio.id, "resp", prazoMs = 300))
    }

    /** Máquina lenta: trocado antes de ir ao motor. O robô não perde o novo, que ainda vai aparecer. */
    @Test fun `aviso trocado antes de ir ao motor e respondido no novo quando ele aparece`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        ponte.esperaOFim()
        val soltar = segurarOBanco()
        // O motor fica ocupado com a Bia: a Ana espera a vez.
        val daBia = ponte.escreve(BIA, "oi")
        esperaIrAoMotor(daBia)
        val antigo = ponte.escreve(ANA, "Maria Silva")
        val novo = ponte.escreve(ANA, "bom dia", aparece = false)
        ponte.sumiu(antigo.id)
        ponte.esperaOuvir()
        soltar()
        ponte.resposta(daBia)
        ponte.enviado(daBia.id)
        ponte.apareceu(novo.id)
        contem(ponte.resposta(novo), "Agendar")
    }

    // Numero e hora discordam: nao da para saber o que veio antes, entao pergunta de novo.
    @Test fun `hora e numero discordando nao marca`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        Thread.sleep(50)
        val t = System.currentTimeMillis()
        val um = ponte.escreve(ANA, "1", aparece = false, quando = t - 20, win = 9001)
        ponte.escreve(ANA, "quero mudar o horario para 15h", aparece = false, quando = t, win = 9000)
        ponte.apareceu(um.id)
        Thread.sleep(1_200)
        assertTrue("marcou o horário antigo", horarios().isEmpty())
    }

    @Test fun `ordem em duvida com o resumo sem prova nao marca`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val escolha = ponte.escreve(ANA, "1")
        contem(ponte.resposta(escolha), "Corte")
        ponte.incerto(escolha.id)
        Thread.sleep(1_200)
        val t = System.currentTimeMillis()
        val um = ponte.escreve(ANA, "1", aparece = false, quando = t - 20, win = 9001)
        ponte.escreve(ANA, MUDAR, aparece = false, quando = t, win = 9000)
        ponte.apareceu(um.id)
        perguntaDeNovo(ponte.resposta(um))
    }

    @Test fun `mensagem sem o numero do Windows nao se perde`() {
        val ponte = ligar()
        ponte.conexao.manda(
            "t" to "msg", "id" to 999, "quando" to System.currentTimeMillis(), "de" to ANA, "texto" to "oi", "antiga" to false,
        )
        ponte.conexao.manda("t" to "apareceu", "id" to 999)
        assertEquals("resp", ponte.conexao.espera(999, "resp", "ignorar").getString("t"))
    }

    // ---------- mensagem descartada sem leitura: o "1" seguinte nao confirma o resumo de antes ----------

    private val MUDAR = "quero mudar o horario para 15h"

    @Test fun `descartada por passar da hora nao deixa o um marcar`() {
        val ponte = ligar(rapidos.copy(janelaMs = 1_000))
        ponte.ateOResumo(ANA)
        val bia = ponte.escreve(BIA, "oi")
        ponte.resposta(bia)
        val perdida = ponte.escreve(ANA, MUDAR)
        Thread.sleep(1_800)
        ponte.enviado(bia.id)
        ponte.ignorado(perdida)
        Thread.sleep(300)
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `descartada por nao aparecer nao deixa o um marcar`() {
        val ponte = ligar(rapidos.copy(aparecerMs = 700))
        ponte.ateOResumo(ANA)
        ponte.ignorado(ponte.escreve(ANA, MUDAR, aparece = false))
        Thread.sleep(300)
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `descartada por chegar velha nao deixa o um marcar`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        ponte.ignorado(ponte.escreve(ANA, MUDAR, aparece = false, antiga = true, quando = System.currentTimeMillis() - 6_000))
        Thread.sleep(300)
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `perdida na queda da ponte nao deixa o um marcar`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        ponte.escreve(ANA, MUDAR, aparece = false)
        Thread.sleep(100)
        ponte.conexao.sair(1)
        val nova = aceitar()
        ate("avisar o dono") { semResposta(MotivoSemResposta.PERDIDA) == 1 }
        perguntaDeNovo(nova.diz(ANA, "1"))
    }

    /** Escreve as mensagens, a ponte cai antes de o motor pegar e a nova relê todas a tempo. Volta o lado novo e o último relido. */
    private fun caiEReleTudo(ponte: Ponte, vararg textos: String): Pair<Ponte, Mandado> {
        Thread.sleep(50)
        val perdidas = textos.map { it to ponte.escreve(ANA, it, aparece = false).also { Thread.sleep(5) } }
        Thread.sleep(100)
        ponte.conexao.sair(1)
        val nova = Ponte(servidor.aceitar())
        val relidas = perdidas.map { (texto, m) -> nova.escreve(ANA, texto, antiga = true, win = m.win, quando = m.quando) }
        nova.conexao.manda("t" to "pronto", "app" to "Teste")
        return nova to relidas.last()
    }

    @Test fun `obrigado depois do um, perdidos na queda e relidos, nao desfaz o um`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val (nova, obrigado) = caiEReleTudo(ponte, "1", "obrigado")
        contem(nova.resposta(obrigado), "confirmad")
        nova.enviado(obrigado.id)
        ate("gravar o envio") { confirmacao().state == "SENT" }
        assertEquals(1, horarios().size)
    }

    @Test fun `obrigado antes do um, perdidos na queda e relidos, pergunta de novo`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val (nova, um) = caiEReleTudo(ponte, "obrigado", "1")
        perguntaDeNovo(nova.resposta(um))
    }

    @Test fun `pedido depois do um, perdidos na queda e relidos, nao marca`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val (nova, pedido) = caiEReleTudo(ponte, "1", MUDAR)
        nova.conexao.espera(pedido.id, "resp", "ignorar")
        assertTrue("marcou o horário antigo", horarios().isEmpty())
    }

    @Test fun `perdida com o programa morto nao deixa o um marcar`() {
        ligar().ateOResumo(ANA)
        runBlocking { robo!!.cancelAndJoin() }
        val filho = programa(pasta.newFile("um.txt"))
        val ponte = aceitar()
        val sozinha = ponte.escreve(ANA, MUDAR, aparece = false)
        ponte.sumiu(sozinha.id)
        ate("gravar a marca") {
            dados.walkTopDown().any { it.isFile && it.name == "ligacao.json" && "${sozinha.win}|${sozinha.quando}" in it.readText() }
        }
        filho.destroyForcibly().waitFor()
        // Como numa abertura de verdade: a memória é relida do disco, não a que este processo tinha guardado.
        contexto.close()
        contexto = Context(dados)
        ajustes = MessagingSettings(contexto)
        val nova = ligar()
        Thread.sleep(500)
        perguntaDeNovo(nova.diz(ANA, "1"))
    }

    // Nao se sabe de quem e nem o que diz: nenhum resumo a espera continua valendo.
    @Test fun `aviso ilegivel nao deixa o um marcar`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        ponte.conexao.manda("t" to "ilegivel", "win" to 5_000, "quando" to System.currentTimeMillis())
        ate("avisar o dono") { semResposta(MotivoSemResposta.ILEGIVEL) == 1 }
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `descartada por erro no motor nao deixa o um marcar`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        fun sql(comando: String) = segundaConexao(File(dados, "barber-flow.db")) { it.execSQL(comando) }
        sql("CREATE TRIGGER quebra BEFORE INSERT ON inbound_events BEGIN SELECT RAISE(ABORT, 'de teste'); END")
        ponte.ignorado(ponte.escreve(ANA, MUDAR))
        ate("avisar o dono") { semResposta(MotivoSemResposta.ERRO_NO_ROBO) == 1 }
        sql("DROP TRIGGER quebra")
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `mensagem que o motor nao leu com o robo pausado nao deixa o um marcar`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        ajustes.paused = true
        ponte.ignorado(ponte.escreve(ANA, MUDAR))
        ajustes.paused = false
        Thread.sleep(300)
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `numero descartado que nao era um nao deixa o um marcar`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val escolha = ponte.escreve(ANA, "1")
        ponte.resposta(escolha)
        // "Corrigir" escrito antes de o resumo sair: o robô não usa, mas o cliente pediu para mudar.
        val cedo = ponte.escreve(ANA, "2", aparece = false)
        Thread.sleep(50)
        ponte.enviado(escolha.id)
        gravado()
        ponte.apareceu(cedo.id)
        ponte.ignorado(cedo)
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    @Test fun `resumo sem prova e mensagem descartada o um seguinte nao marca`() {
        val ponte = ligar(rapidos.copy(aparecerMs = 700))
        ponte.ateOsHorarios(ANA)
        val escolha = ponte.escreve(ANA, "1")
        contem(ponte.resposta(escolha), "Corte")
        ponte.incerto(escolha.id)
        Thread.sleep(300)
        ponte.ignorado(ponte.escreve(ANA, MUDAR, aparece = false))
        Thread.sleep(300)
        perguntaDeNovo(ponte.diz(ANA, "1"))
        // Perguntado de novo e com a pergunta entregue, o "1" seguinte vale.
        Thread.sleep(1_200)
        contem(ponte.diz(ANA, "1"), "confirmad")
    }

    // ---------- o "1" so vale sobre o que o cliente viu ----------

    // O envio do resumo ficou incerto: o cliente pode nunca ter visto. "1" e "sim" so repetem o resumo.
    @Test fun `depois de resumo incerto o um repete o resumo em vez de marcar`() {
        val ponte = ligar(rapidos.copy(folgaDoApertoMs = 1_000))
        for ((quem, texto) in listOf(ANA to "1", BIA to "sim")) {
            ponte.ateOsHorarios(quem)
            val escolha = ponte.escreve(quem, "1")
            contem(ponte.resposta(escolha), "Corte")
            ponte.incerto(escolha.id)
            Thread.sleep(1_200)
            perguntaDeNovo(ponte.diz(quem, texto))
        }
        // Perguntado de novo e com a pergunta entregue, o "1" vale.
        Thread.sleep(1_200)
        contem(ponte.diz(ANA, "1"), "confirmad")
    }

    // O texto grande demais nao chega ao motor: no mesmo lote do "1", e descartado antes de o "1" valer.
    @Test fun `texto grande demais junto do um nao deixa marcar`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        Thread.sleep(50)
        ponte.escreve(ANA, MUDAR + " x".repeat(3_000), aparece = false)
        val um = ponte.escreve(ANA, "1")
        perguntaDeNovo(ponte.resposta(um))
        val antigas = incertas().dropLast(1)
        ponte.enviado(um.id)
        gravado(antigas)
        // Perguntado uma vez so: o "1" seguinte vale.
        contem(ponte.diz(ANA, "1"), "confirmad")
    }

    /** "1" lido e atendido; o que o cliente escreveu antes dele ainda vai chegar. */
    private fun Ponte.marcaComUm(): Long {
        ateOResumo(ANA)
        val t = System.currentTimeMillis()
        Thread.sleep(100)
        val um = escreve(ANA, "1", quando = t + 90, win = 9_001)
        contem(resposta(um), "confirmad")
        val antigas = incertas().dropLast(1)
        enviado(um.id)
        gravado(antigas)
        return t
    }

    /** Se o robo responder a mensagem atrasada, a ponte prova o envio para a fila andar. */
    private fun Ponte.atende(aviso: Mandado) {
        if (conexao.talvez(aviso.id, "resp", "ignorar", prazoMs = 4_000)?.getString("t") == "resp") enviado(aviso.id)
    }

    private fun tarde() = semResposta(MotivoSemResposta.LIDA_DEPOIS_DO_HORARIO)

    @Test fun `mensagem lida depois de o horario marcado avisa o dono uma vez`() {
        val ponte = ligar()
        val t = ponte.marcaComUm()
        ponte.atende(ponte.escreve(ANA, MUDAR, quando = t + 50, win = 9_000))
        ate("avisar o dono") { tarde() == 1 }
        assertEquals(listOf("CONFIRMED"), horarios().map { it.status })
        // O que foi escrito depois do "1", e um "1" repetido de antes, nao avisam.
        ponte.atende(ponte.escreve(ANA, "1", quando = t + 60, win = 8_999))
        ponte.atende(ponte.escreve(ANA, "obrigado", win = 9_002))
        Thread.sleep(500)
        assertEquals(1, tarde())
    }

    @Test fun `mensagem velha que some sem leitura depois do horario marcado avisa uma vez so`() {
        val ponte = ligar()
        val t = ponte.marcaComUm()
        val velha = ponte.escreve(ANA, MUDAR, aparece = false, quando = t + 50, win = 9_000)
        ponte.sumiu(velha.id)
        ate("avisar o dono") { tarde() == 1 }
        Thread.sleep(300)
        assertEquals("um aviso só pela mesma mensagem", 0, semResposta(MotivoSemResposta.SUMIU_SEM_LEITURA))
        assertEquals("um aviso só pela mesma mensagem", emptyList<Int>(), sumiramSemAparecer())
        assertEquals(1, tarde())
    }

    // ---------- cliente que nao esta salvo: o aviso traz o numero como nome (numeros inventados) ----------

    private val NUMERO = "+55 34 99999-0000"
    private val OUTRO_NUMERO = "+55 34 98888-1111"

    private val FORMAS = listOf(
        "igual" to NUMERO,
        "sem hífen" to "+55 34 999990000",
        "espaço a mais" to "+55  34 99999-0000",
        "espaço inseparável" to "+55\u00A034\u00A099999-0000",
        "marcas U+202A e U+202C" to "\u202A+55 34 99999-0000\u202C",
        "marca U+200E" to "\u200E+55 34 99999-0000",
    )

    private fun clientes() = runBlocking { db.dao().clients().first() }
    private fun motorViu(m: Mandado) = runBlocking { db.dao().inboundEventCount("pc:${m.win}|${m.quando}") } > 0
    private fun registro(linha: String) = println("REGISTRO $linha")
    private fun curto(texto: String?) = texto?.replace("\n", " / ")?.take(100)

    private fun horaDe(epoca: Long) = java.time.Instant.ofEpochMilli(epoca).atZone(java.time.ZoneId.of(fusoDaLoja))
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

    /** As duas mensagens entram antes de qualquer resposta; cada resposta é provada no aviso de quem a recebeu. */
    private fun Ponte.juntos(um: Pair<String, String>, dois: Pair<String, String>): Pair<String, String> {
        val mandados = listOf(escreve(um.first, um.second), escreve(dois.first, dois.second))
        val textos = arrayOfNulls<String>(2)
        val fim = System.currentTimeMillis() + 30_000
        while (textos.any { it == null }) {
            assertTrue("as duas respostas não saíram: ${conexao.resumo()}", System.currentTimeMillis() < fim)
            mandados.forEachIndexed { i, mandado ->
                if (textos[i] != null) return@forEachIndexed
                val pedido = conexao.talvez(mandado.id, "resp", "ignorar", prazoMs = 50) ?: return@forEachIndexed
                assertEquals("resp", pedido.getString("t"))
                textos[i] = pedido.getString("texto")
                enviado(mandado.id)
            }
        }
        gravado()
        return textos[0]!! to textos[1]!!
    }

    /** Duas pessoas, mensagens intercaladas do "oi" à confirmação, escolhendo horários diferentes. */
    private fun duasConversasAoMesmoTempo(um: String, dois: String) {
        val ponte = ligar()
        fun passo(t1: String, t2: String, esperado: String): Pair<String, String> {
            val (r1, r2) = ponte.juntos(um to t1, dois to t2)
            contem(r1, esperado)
            contem(r2, esperado)
            return r1 to r2
        }
        passo("oi", "oi", "nome")
        passo("Maria Silva", "Joana Souza", "Agendar")
        passo("1", "1", "Corte")
        passo("1", "1", "/")
        passo("1", "1", ":")
        val (resumoUm, resumoDois) = passo("1", "2", "Confirmar")
        assertTrue(horarios().isEmpty())
        val (confirmaUm, confirmaDois) = passo("1", "1", "confirmad")
        contem(confirmaUm, "Maria")
        contem(confirmaDois, "Joana")
        assertTrue("resposta trocada", "Joana" !in confirmaUm && "Maria" !in confirmaDois)

        val marcados = horarios()
        assertEquals(2, marcados.size)
        val porNome = marcados.associate { marcado -> clientes().single { it.id == marcado.clientId }.name to horaDe(marcado.startsAtEpochMs) }
        assertEquals(setOf("Maria Silva", "Joana Souza"), porNome.keys)
        assertTrue("os dois no mesmo horário: $porNome", porNome.values.toSet().size == 2)
        contem(resumoUm, porNome.getValue("Maria Silva"))
        contem(resumoDois, porNome.getValue("Joana Souza"))
    }

    @Test fun `numero nao salvo vai do oi ao horario marcado com o nome respondido`() {
        val ponte = ligar()
        ponte.ateOsHorarios(NUMERO)
        val resumo = ponte.diz(NUMERO, "1")
        assertTrue("o resumo traz o número no lugar do nome: $resumo", "99999" !in resumo!!)
        assertTrue(horarios().isEmpty())
        val confirmacao = ponte.diz(NUMERO, "1")
        contem(confirmacao, "confirmad")
        contem(confirmacao, "Maria")
        assertEquals(1, horarios().size)
        val cliente = clientes().single { it.id == horarios().single().clientId }
        assertEquals("Maria Silva", cliente.name)
        registro("numero nao salvo: cliente gravado com nome='${cliente.name}' telefone='${cliente.phone}'")
    }

    @Test fun `dois numeros nao salvos ao mesmo tempo nao trocam resposta`() = duasConversasAoMesmoTempo(NUMERO, OUTRO_NUMERO)

    @Test fun `numero nao salvo e contato salvo ao mesmo tempo nao trocam resposta`() = duasConversasAoMesmoTempo(NUMERO, ANA)

    // Nenhuma forma pode ser tomada por grupo e ficar sem resposta. O resto é registro do que acontece hoje.
    @Test fun `numero escrito de formas diferentes recebe resposta`() {
        val ponte = ligar()
        ponte.ateOResumo(NUMERO)
        FORMAS.drop(1).forEach { (nome, forma) ->
            val resposta = ponte.diz(forma, "1")
            assertTrue("sem resposta: $nome", resposta != null)
            registro(
                "forma '$nome': mesma conversa=${identidadeDoAviso(forma) == identidadeDoAviso(NUMERO)}; " +
                    "'1' dela com o resumo aberto na forma igual -> ${curto(resposta)}; horarios=${horarios().size}",
            )
        }
        assertTrue("marcou por uma forma diferente", horarios().isEmpty())
    }

    @Test fun `texto de cliente comum com a marca U+200E nao e tomado por grupo`() {
        val ponte = ligar()
        ponte.diz(NUMERO, "oi")
        for (texto in listOf("\u200EMaria Silva", "oi \u200E tudo bem", "\u200E\uD83D\uDCF7 Foto")) {
            val mandado = ponte.escreve(NUMERO, texto)
            val pedido = ponte.conexao.espera(mandado.id, "resp", "ignorar")
            if (pedido.getString("t") == "resp") {
                ponte.enviado(mandado.id)
                gravado()
            }
            Thread.sleep(300)
            assertTrue("o motor não viu: tomado por grupo", motorViu(mandado))
            registro("texto com U+200E '${texto.replace("\u200E", "<200E>")}' -> ${pedido.getString("t")} ${curto(pedido.optString("texto"))}")
        }
    }

    @Test fun `no contato de teste registra quais formas do numero sao atendidas`() {
        val ponte = ligar(somente = NUMERO)
        FORMAS.forEach { (nome, forma) ->
            val mandado = ponte.escreve(forma, "oi")
            val pedido = ponte.conexao.espera(mandado.id, "resp", "ignorar")
            if (pedido.getString("t") == "resp") {
                ponte.enviado(mandado.id)
                gravado()
            }
            registro("contato de teste='$NUMERO', forma '$nome' -> ${pedido.getString("t")}")
        }
    }

    @Test fun `dono salva o contato no meio da conversa, registro`() {
        val ponte = ligar()
        ponte.ateOResumo(NUMERO)
        val noMeio = ponte.diz("João", "1")
        registro("salvo com o resumo aberto, '1' como João -> ${curto(noMeio)}; horarios=${horarios().size}")

        ponte.ateOResumo(OUTRO_NUMERO)
        contem(ponte.diz(OUTRO_NUMERO, "1"), "confirmad")
        val oi = ponte.diz("Pedro", "oi")
        registro("salvo depois de marcar, 'oi' como Pedro -> ${curto(oi)}")
        val cancelar = ponte.diz("Pedro", "quero cancelar meu horario")
        registro("Pedro: 'quero cancelar meu horario' -> ${curto(cancelar)}")
        registro("clientes=${clientes().map { it.name }}; horarios=${horarios().map { it.status }}")
    }

    /** Só registro: depois de marcado, o contato é salvo e o cliente pede para cancelar. O robô acha o horário? */
    private fun salvoDepoisDeMarcarPedeParaCancelar(titulo: String) {
        val ponte = ligar()
        ponte.ateOResumo(NUMERO)
        contem(ponte.diz(NUMERO, "1"), "confirmad")
        for (texto in listOf("quero cancelar meu horario", "Maria Silva", "quero cancelar meu horario")) {
            val resposta = ponte.diz(titulo, texto)
            registro("salvo como '$titulo', cliente: '$texto' -> ${resposta?.replace("\n", " / ")}")
        }
        registro(
            "salvo como '$titulo': clientes=${clientes().map { it.name }}; horarios=${horarios().map { it.status }}; " +
                "horario é do cliente criado pelo número=${clientes().single { it.id == horarios().single().clientId }.name}",
        )
    }

    @Test fun `salvo com o mesmo nome depois de marcar e pede para cancelar, registro`() =
        salvoDepoisDeMarcarPedeParaCancelar("Maria Silva")

    @Test fun `salvo com outro nome depois de marcar e pede para cancelar, registro`() =
        salvoDepoisDeMarcarPedeParaCancelar("Mari do bairro")

    // ---------- tempo entre o aperto e a prova ----------

    @Test fun `cada resposta registra o tempo ate a prova, sem nome nem texto`() {
        val ponte = ligar()
        val um = ponte.escreve(ANA, "oi")
        ponte.resposta(um)
        ponte.enviado(um.id, System.currentTimeMillis() - 500)
        ate("registrar") { medidas.size == 1 }
        val dois = ponte.escreve(ANA, "Maria Silva")
        ponte.resposta(dois)
        ponte.naoEnviado(dois.id, "o aviso nao ficou pronto")
        ate("registrar o segundo") { medidas.size == 2 }
        assertTrue(medidas[0], Regex("[5-9]\\d\\d enviado|\\d{4} enviado").matches(medidas[0]))
        assertEquals("- nao_enviado", medidas[1])
    }

    @Test fun `o programa grava o registro de tempo na pasta de dados`() {
        programa(pasta.newFile("um.txt"), "--ligar")
        val ponte = aceitar()
        val um = ponte.escreve(ANA, "oi")
        ponte.resposta(um)
        ponte.enviado(um.id)
        ate("gravar o registro") { File(dados, "provas.txt").let { it.isFile && it.readText().isNotBlank() } }
        assertTrue(Regex("\\d+ enviado").matches(File(dados, "provas.txt").readLines().single()))
    }

    // ---------- contato de teste e grupo: ignorados antes do motor ----------

    @Test fun `so o contato de teste chega ao motor`() {
        val ponte = ligar(somente = ANA)
        ponte.ignorado(ponte.escreve(BIA, "segredo xyzzy"))
        ponte.ignorado(ponte.escreve("$ANA ", "oi"))
        ponte.ignorado(ponte.escreve("ana teste", "oi"))
        contem(ponte.diz(ANA, "oi"), "nome")
        assertEquals(listOf(identidadeDoAviso(ANA)), fila().map { it.conversationId }.distinct())
        assertNull(runBlocking { db.dao().messagingBinding(identidadeDoAviso(BIA)) })
        assertTrue(avisos.toString(), avisos.isEmpty())
        for (arquivo in dados.walkTopDown().filter { it.isFile && !it.name.startsWith("barber-flow.db") }) {
            val conteudo = arquivo.readText()
            assertFalse(arquivo.name, "xyzzy" in conteudo || BIA in conteudo || identidadeDoAviso(BIA) in conteudo)
        }
    }

    @Test fun `mensagem de grupo e ignorada antes do motor`() {
        val ponte = ligar()
        ponte.ignorado(ponte.escreve("Futebol de quinta", "+55 34 99999-0000\u200E: bom dia pessoal"))
        ponte.ignorado(ponte.escreve("Futebol de quinta", "~ Zé\u200E: quem vai?"))
        assertTrue(fila().isEmpty())
        assertNull(runBlocking { db.dao().messagingBinding(identidadeDoAviso("Futebol de quinta")) })
        assertTrue(avisos.toString(), avisos.isEmpty())
        contem(ponte.diz(ANA, "horario: hoje"), "nome")
    }

    @Test fun `erro inesperado no motor avisa o dono na hora`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        segundaConexao(File(dados, "barber-flow.db")) {
            it.execSQL("CREATE TRIGGER quebra BEFORE INSERT ON inbound_events BEGIN SELECT RAISE(ABORT, 'de teste'); END")
        }
        ponte.ignorado(ponte.escreve(ANA, "Maria Silva"))
        ate("avisar o dono") { semResposta(MotivoSemResposta.ERRO_NO_ROBO) == 1 }
        runBlocking { robo!!.cancelAndJoin() }
        ligar()
        Thread.sleep(600)
        assertEquals(1, semResposta(MotivoSemResposta.ERRO_NO_ROBO))
        assertEquals("um aviso só", 0, semResposta(MotivoSemResposta.PERDIDA))
    }

    // ---------- aviso que some, não aparece ou é velho ----------

    @Test fun `aviso que sumiu antes do envio nao marca nada`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        val aviso = ponte.escreve(ANA, "1")
        ponte.sumiu(aviso.id)
        assertNull(ponte.nada(aviso))
        assertTrue(horarios().isEmpty())
        contem(ponte.diz(ANA, "1"), "confirmad")
    }

    @Test fun `aviso que some com o motor ja trabalhando desfaz tudo`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        ponte.esperaOFim()
        val sessao = runBlocking { db.dao().conversation(identidadeDoAviso(ANA)) }
        val dentro = CompletableDeferred<Unit>()
        val solta = CompletableDeferred<Unit>()
        val trava = escopo.launch { db.withTransaction { db.dao().saveClient(com.barberflow.app.data.ClientEntity("t", "t", "")); dentro.complete(Unit); solta.await() } }
        runBlocking { dentro.await() }
        val aviso = ponte.escreve(ANA, "1")
        esperaIrAoMotor(aviso)
        ponte.sumiu(aviso.id)
        ponte.esperaOuvir()
        solta.complete(Unit)
        runBlocking { trava.join() }
        assertNull(ponte.nada(aviso))
        assertTrue(horarios().isEmpty())
        assertEquals(sessao, runBlocking { db.dao().conversation(identidadeDoAviso(ANA)) })
        assertEquals(0, runBlocking { db.dao().inboundEventCount("pc:${aviso.win}|${aviso.quando}") })
    }

    @Test fun `aviso que nao aparece no prazo e ignorado e avisa o dono`() {
        val ponte = ligar(rapidos.copy(aparecerMs = 500))
        val aviso = ponte.escreve(ANA, "oi", aparece = false)
        ponte.ignorado(aviso)
        ate("registrar para o dono") { AvisoDoDono.SemResposta(MotivoSemResposta.NAO_APARECEU) in avisos }
        assertTrue(fila().isEmpty())
        assertTrue(runBlocking { db.dao().messagingBinding(identidadeDoAviso(ANA)) } == null)
    }

    @Test fun `quem esperou a vez alem do tempo do aviso nao entra na agenda`() {
        val ponte = ligar(rapidos.copy(janelaMs = 1_500))
        val ana = ponte.escreve(ANA, "oi")
        ponte.resposta(ana)
        val bia = ponte.escreve(BIA, "oi")
        Thread.sleep(2_500)
        ponte.enviado(ana.id)
        ponte.ignorado(bia)
        assertEquals("a mensagem da Bia não podia chegar ao motor", 1, fila().size)
        ate("avisar o dono") { AvisoDoDono.SemResposta(MotivoSemResposta.PASSOU_DA_HORA) in avisos }
    }

    @Test fun `o robo so processa quando o aviso aparece`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi", aparece = false)
        assertNull(ponte.nada(aviso, 800))
        assertTrue("processou antes de o aviso aparecer", fila().isEmpty())
        ponte.apareceu(aviso.id)
        contem(ponte.resposta(aviso), "nome")
    }

    @Test fun `aviso antigo com mais de cinco segundos nao e processado`() {
        val ponte = ligar()
        val velho = ponte.escreve(ANA, "oi", antiga = true, quando = System.currentTimeMillis() - 6_000)
        ponte.ignorado(velho)
        assertTrue(fila().isEmpty())
        val novo = ponte.escreve(BIA, "oi", antiga = true, quando = System.currentTimeMillis() - 1_000)
        contem(ponte.resposta(novo), "nome")
    }

    @Test fun `relogio do aviso um pouco adiantado espera e responde`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi", quando = System.currentTimeMillis() + 700)
        contem(ponte.resposta(aviso), "nome")
    }

    @Test fun `aviso ilegivel avisa o dono uma vez`() {
        val ponte = ligar()
        val quando = System.currentTimeMillis()
        ponte.conexao.manda("t" to "ilegivel", "win" to 7, "quando" to quando)
        ponte.conexao.manda("t" to "ilegivel", "win" to 7, "quando" to quando)
        ate("avisar o dono") { semResposta(MotivoSemResposta.ILEGIVEL) > 0 }
        Thread.sleep(300)
        assertEquals(1, semResposta(MotivoSemResposta.ILEGIVEL))
        // O Windows pode dar o mesmo número a outro aviso.
        ponte.conexao.manda("t" to "ilegivel", "win" to 7, "quando" to quando + 1)
        ate("avisar do outro") { semResposta(MotivoSemResposta.ILEGIVEL) == 2 }
    }

    @Test fun `o limite de espera da vez cabe no tempo do aviso na tela`() {
        assertEquals(5_000L, Tempos().janelaMs)
    }

    // ---------- resposta comum sem entrega ----------

    @Test fun `resposta comum nao enviada avisa o dono uma vez`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        ponte.naoEnviado(aviso.id)
        ate("avisar o dono") { semResposta(MotivoSemResposta.NAO_ENTREGUE) == 1 }
        Thread.sleep(400)
        assertEquals(1, semResposta(MotivoSemResposta.NAO_ENTREGUE))
        runBlocking { robo!!.cancelAndJoin() }
        ligar()
        Thread.sleep(400)
        assertEquals("o aviso dado não volta na abertura seguinte", 1, semResposta(MotivoSemResposta.NAO_ENTREGUE))
    }

    @Test fun `resposta que nao saiu vira aviso mesmo com o programa morto antes dele`() {
        val primeiro = programa(pasta.newFile("um.txt"))
        val ponte = aceitar()
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        // Outro aviso aberto da mesma pessoa: o programa ainda espera por ele antes de avisar o dono.
        ponte.escreve(ANA, "alô", aparece = false)
        ponte.naoEnviado(aviso.id, "o aviso nao ficou pronto")
        ate("gravar a falha") { dados.walkTopDown().any { it.isFile && it.name == "ligacao.json" && "NAO_ENTREGUE" in it.readText() } }
        primeiro.destroyForcibly().waitFor()

        val saida = pasta.newFile("dois.txt")
        programa(saida)
        aceitar()
        ate("avisar o dono") { "não saiu" in saida.readText() }
        Thread.sleep(1_500)
        assertEquals(1, saida.readLines().count { "AVISO AO DONO" in it })
    }

    @Test fun `resposta nao enviada seguida de outra que saiu nao avisa`() {
        val ponte = ligar()
        val primeiro = ponte.escreve(ANA, "oi")
        ponte.resposta(primeiro)
        val segundo = ponte.escreve(ANA, "oi de novo", aparece = false)
        Thread.sleep(100)
        ponte.naoEnviado(primeiro.id, "o aviso nao ficou pronto")
        ponte.apareceu(segundo.id)
        ponte.resposta(segundo)
        ponte.enviado(segundo.id)
        Thread.sleep(400)
        assertEquals(0, semResposta(MotivoSemResposta.NAO_ENTREGUE))
        runBlocking { robo!!.cancelAndJoin() }
        ligar()
        Thread.sleep(400)
        assertEquals("saiu outra: nada fica devendo", 0, semResposta(MotivoSemResposta.NAO_ENTREGUE))
    }

    @Test fun `resposta comum incerta avisa o dono que pode nao ter chegado`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        ponte.incerto(aviso.id)
        ate("avisar o dono") { semResposta(MotivoSemResposta.PODE_NAO_TER_CHEGADO) == 1 }
        Thread.sleep(400)
        assertEquals(1, semResposta(MotivoSemResposta.PODE_NAO_TER_CHEGADO))
        assertEquals(0, semResposta(MotivoSemResposta.NAO_ENTREGUE))
    }

    @Test fun `resposta incerta seguida de outra com prova nao avisa`() {
        val ponte = ligar()
        val primeiro = ponte.escreve(ANA, "oi")
        ponte.resposta(primeiro)
        val segundo = ponte.escreve(ANA, "Maria Silva", aparece = false)
        Thread.sleep(100)
        ponte.incerto(primeiro.id)
        ponte.apareceu(segundo.id)
        ponte.resposta(segundo)
        ponte.enviado(segundo.id)
        Thread.sleep(400)
        assertEquals(0, semResposta(MotivoSemResposta.PODE_NAO_TER_CHEGADO))
    }

    // 4: a confirmacao parada ja tem o aviso dela.

    /** O banco e a marca como ficam quando o programa morre com a confirmação na fila. */
    private fun morreuComConfirmacaoNaFila(): String {
        val conversa = identidadeDoAviso(ANA)
        runBlocking {
            db.dao().enqueue(OutboxEntity("reply:pc:5|123", conversa, "Horário confirmado", "confirm:$conversa:5"))
            db.dao().insertEvents(listOf(com.barberflow.app.data.InboundEventEntity("pc:5|123", System.currentTimeMillis())))
        }
        MemoriaCurta(contexto.getSharedPreferences("ligacao", 0), "mensagens_em_andamento", 500).guardar(listOf("$conversa 5|123"))
        return conversa
    }

    private fun abreEAvisaUmaVezSo() {
        ligar()
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        Thread.sleep(600)
        assertEquals(1, naoEntregues().size)
        assertEquals("um aviso só", emptyList<AvisoDoDono>(), avisos.filterIsInstance<AvisoDoDono.SemResposta>())
        runBlocking { robo!!.cancelAndJoin() }
        ligar()
        Thread.sleep(600)
        assertEquals("não repete a cada abertura", 1, naoEntregues().size)
        assertEquals(emptyList<AvisoDoDono>(), avisos.filterIsInstance<AvisoDoDono.SemResposta>())
    }

    private fun bloqueia(conversa: String) = runBlocking {
        ConversationBindings(db).observe(conversa, ANA, System.currentTimeMillis())
        assertTrue(ConversationBindings(db).block(conversa))
    }

    @Test fun `programa morto com a confirmacao na fila avisa uma vez so`() {
        morreuComConfirmacaoNaFila()
        abreEAvisaUmaVezSo()
    }

    // O motor nao cancela pendencia de conversa bloqueada: o aviso nao pode depender do cancelamento.
    @Test fun `conversa bloqueada com a confirmacao pendente ainda avisa o dono`() {
        bloqueia(identidadeDoAviso(ANA))
        morreuComConfirmacaoNaFila()
        abreEAvisaUmaVezSo()
        assertEquals("PENDING", confirmacao().state)
    }

    // O bloqueio cancela a pendencia sem registrar aviso nenhum.
    @Test fun `bloqueio que cancelou a confirmacao na fila ainda avisa o dono`() {
        val conversa = morreuComConfirmacaoNaFila()
        bloqueia(conversa)
        assertEquals("CANCELLED", confirmacao().state)
        abreEAvisaUmaVezSo()
    }

    @Test fun `confirmacao cancelada junto com o horario nao avisa`() {
        val conversa = identidadeDoAviso(ANA)
        runBlocking {
            db.dao().enqueue(
                OutboxEntity("reply:pc:1|1", conversa, "Horário confirmado", "confirm:$conversa:1|a:desmarcado", state = "CANCELLED"),
            )
        }
        ligar()
        Thread.sleep(600)
        assertTrue(naoEntregues().isEmpty())
    }

    @Test fun `programa morto com resposta comum pendente avisa o dono ao reabrir`() {
        val primeiro = programa(pasta.newFile("um.txt"))
        val ponte = aceitar()
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        primeiro.destroyForcibly().waitFor()

        val saida = pasta.newFile("dois.txt")
        programa(saida)
        val nova = aceitar()
        // Reaberto em menos de 5 s: o aviso ainda é "recente", e o motor não repete o que já viu.
        nova.ignorado(nova.escreve(ANA, "oi", antiga = true, win = aviso.win, quando = aviso.quando))
        ate("avisar o dono") { "ficado sem resposta" in saida.readText() }
        Thread.sleep(1_500)
        assertEquals(1, saida.readLines().count { "ficado sem resposta" in it })
    }

    // ---------- primeira abertura ----------

    @Test fun `avisos velhos na abertura viram um so com a contagem`() {
        val quando = System.currentTimeMillis() - 3_600_000
        fun velhos(ponte: Ponte) {
            repeat(20) { ponte.escreve("Velho $it", "oi", aparece = false, antiga = true, win = 700L + it, quando = quando + it) }
            repeat(5) { ponte.conexao.manda("t" to "ilegivel", "win" to 800 + it, "quando" to quando + it) }
        }
        velhos(ligar())
        ate("avisar o dono") { avisos.isNotEmpty() }
        Thread.sleep(600)
        assertEquals(listOf<AvisoDoDono>(AvisoDoDono.SemResposta(MotivoSemResposta.PERDIDA, 25)), avisos.toList())
        runBlocking { robo!!.cancelAndJoin() }
        velhos(ligar())
        Thread.sleep(900)
        assertEquals(1, avisos.size)
    }

    // ---------- mensagem perdida ----------

    @Test fun `mensagem que chegou com o programa fechado avisa o dono uma vez so`() {
        val ponte = ligar()
        val quando = System.currentTimeMillis() - 60_000
        ponte.ignorado(ponte.escreve(ANA, "oi", antiga = true, win = 900, quando = quando))
        ate("avisar o dono") { semResposta(MotivoSemResposta.PERDIDA) == 1 }
        runBlocking { robo!!.cancelAndJoin() }
        val nova = ligar()
        nova.ignorado(nova.escreve(ANA, "oi", antiga = true, win = 900, quando = quando))
        Thread.sleep(300)
        assertEquals(1, semResposta(MotivoSemResposta.PERDIDA))
    }

    @Test fun `mensagem ja tratada relida depois nao vira aviso`() {
        val curtos = rapidos.copy(antigaMs = 200)
        val ponte = ligar(curtos)
        ajustes.paused = true
        val aviso = ponte.escreve(ANA, "oi")
        ponte.ignorado(aviso)
        ajustes.paused = false
        runBlocking { robo!!.cancelAndJoin() }
        val nova = ligar(curtos)
        Thread.sleep(300)
        nova.ignorado(nova.escreve(ANA, "oi", antiga = true, win = aviso.win, quando = aviso.quando))
        Thread.sleep(300)
        assertEquals(0, semResposta(MotivoSemResposta.PERDIDA))
    }

    @Test fun `mensagem aberta quando a ponte cai e nao volta avisa o dono uma vez`() {
        val ponte = ligar()
        ponte.escreve(ANA, "oi", aparece = false)
        ponte.conexao.sair(1)
        aceitar()
        ate("avisar o dono") { semResposta(MotivoSemResposta.PERDIDA) == 1 }
        Thread.sleep(300)
        assertEquals(1, semResposta(MotivoSemResposta.PERDIDA))
    }

    @Test fun `mensagem aberta na queda e relida velha avisa uma vez`() {
        val ponte = ligar(rapidos.copy(antigaMs = 200))
        val aviso = ponte.escreve(ANA, "oi", aparece = false)
        ponte.conexao.sair(1)
        // A ponte de verdade relê a lista antes de dizer "pronto".
        val nova = Ponte(servidor.aceitar())
        Thread.sleep(300)
        nova.ignorado(nova.escreve(ANA, "oi", aparece = false, antiga = true, win = aviso.win, quando = aviso.quando))
        nova.conexao.manda("t" to "pronto", "app" to "Teste")
        // O aviso sai depois da junção das velhas: espera por ele, e só então confere que não veio outro.
        ate("avisar o dono") { avisos.isNotEmpty() }
        Thread.sleep(500)
        assertEquals(listOf<AvisoDoDono>(AvisoDoDono.SemResposta(MotivoSemResposta.PERDIDA)), avisos.toList())
    }

    @Test fun `mensagem aberta na queda e relida a tempo e respondida sem aviso`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi", aparece = false)
        ponte.conexao.sair(1)
        val nova = Ponte(servidor.aceitar())
        val relido = nova.escreve(ANA, "oi", antiga = true, win = aviso.win, quando = aviso.quando)
        nova.conexao.manda("t" to "pronto", "app" to "Teste")
        contem(nova.resposta(relido), "nome")
        nova.enviado(relido.id)
        Thread.sleep(300)
        assertEquals(0, semResposta(MotivoSemResposta.PERDIDA))
    }

    @Test fun `resposta pendente quando a ponte cai avisa o dono`() {
        val ponte = ligar()
        ponte.resposta(ponte.escreve(ANA, "oi"))
        ponte.conexao.sair(1)
        aceitar()
        ate("avisar o dono") { semResposta(MotivoSemResposta.PERDIDA) == 1 }
    }

    @Test fun `permissao perdida no meio para e avisa da mensagem aberta`() {
        val ponte = ligar()
        ponte.escreve(ANA, "oi", aparece = false)
        ponte.conexao.manda("t" to "sem_permissao")
        ponte.conexao.sair(3)
        assertEquals(FimDoRobo.SEM_PERMISSAO, runBlocking { withTimeout(10_000) { robo!!.await() } })
        assertEquals(1, semResposta(MotivoSemResposta.PERDIDA))
    }

    @Test fun `a memoria curta descarta a mais antiga`() {
        val prefs = contexto.getSharedPreferences("curta", 0)
        val memoria = MemoriaCurta(prefs, "chave", 3)
        listOf("b", "a", "d", "c").forEach { memoria.guardar(listOf(it)) }
        val lida = MemoriaCurta(prefs, "chave", 3)
        assertEquals(listOf(false, true, true, true), listOf("b", "a", "d", "c").map(lida::contem))
    }

    // ---------- queda e reinício ----------

    @Test fun `ponte caindo com resposta pendente vira incerto e a nova ponte nao repete`() {
        val ponte = ligar()
        val aviso = ponte.confirmaSemResultado(ANA)
        ponte.conexao.sair(1)
        val nova = aceitar()
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        assertEquals("UNCERTAIN", confirmacao().state)
        assertTrue(naoEntregues().single().podeTerChegado)
        // A ponte nova lê o mesmo aviso, com outro id.
        nova.ignorado(nova.escreve(ANA, "1", antiga = true, win = aviso.win, quando = aviso.quando))
        assertEquals(1, horarios().size)
        contem(nova.diz(ANA, "oi"), "Tudo certo")
    }

    @Test fun `aviso repetido depois de reiniciar o programa nao responde de novo`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        ponte.enviado(aviso.id)
        gravado()
        runBlocking { robo!!.cancelAndJoin() }
        val nova = ligar()
        nova.ignorado(nova.escreve(ANA, "oi", antiga = true, win = aviso.win, quando = aviso.quando))
        assertEquals(1, fila().size)
    }

    @Test fun `confirmacao que ficou na fila de uma queda vira aviso ao dono`() {
        val conversa = identidadeDoAviso(ANA)
        runBlocking { db.dao().enqueue(OutboxEntity("reply:pc:1|1", conversa, "Horário confirmado", "confirm:$conversa:1")) }
        ligar()
        ate("avisar o dono") { naoEntregues().isNotEmpty() }
        assertEquals("CANCELLED", confirmacao().state)
        runBlocking { robo!!.cancelAndJoin() }
        ligar()
        Thread.sleep(500)
        assertEquals("o mesmo aviso não repete a cada reinício", 1, naoEntregues().size)
    }

    @Test fun `sem permissao para com clareza e nao reinicia`() {
        val ponte = ligar()
        ponte.conexao.manda("t" to "sem_permissao")
        ponte.conexao.sair(3)
        assertEquals(FimDoRobo.SEM_PERMISSAO, runBlocking { withTimeout(10_000) { robo!!.await() } })
        assertTrue(servidor.ninguemLigaEm(700))
        assertTrue(AvisoDoDono.PonteParou(FimDoRobo.SEM_PERMISSAO) in avisos)
    }

    @Test fun `ponte que cai sempre reinicia so ate o limite`() {
        ligar(rapidos.copy(reiniciosMs = listOf(50, 100))).conexao.sair(1)
        aceitar().conexao.sair(1)
        aceitar().conexao.sair(1)
        assertEquals(FimDoRobo.PONTE_CAIU, runBlocking { withTimeout(10_000) { robo!!.await() } })
        assertTrue(servidor.ninguemLigaEm(700))
        assertTrue(AvisoDoDono.PonteParou(FimDoRobo.PONTE_CAIU) in avisos)
    }

    // ---------- freios e conteúdo ----------

    @Test fun `decima terceira resposta no minuto nao sai`() {
        val ponte = ligar()
        contem(ponte.diz(ANA, "oi"), "nome")
        contem(ponte.diz(ANA, "Maria Silva"), "Agendar")
        repeat(10) { contem(ponte.diz(ANA, "menu"), "Agendar") }
        assertNull(ponte.diz(ANA, "menu"))
        assertEquals(12, ponte.conexao.historico.count { it.getString("t") == "resp" })
        ate("avisar o dono do limite") { semResposta(MotivoSemResposta.LIMITE_DA_CONVERSA) == 1 }
        assertNull(ponte.diz(ANA, "menu"))
        Thread.sleep(400)
        assertEquals("avisa uma vez só", 1, semResposta(MotivoSemResposta.LIMITE_DA_CONVERSA))
    }

    // ---------- mídia como o WhatsApp do Windows escreve (medido em 30/12/2026) ----------

    /** A primeira é a do celular, a referência; as outras são as do Windows, que têm de dar no mesmo. */
    private val midias = listOf(
        "🎤 Mensagem de voz (0:01)", "Mensagem de voz (0:01)", "Mensagem de voz (12:34)", "Foto",
        "Figurinha", "Vídeo (0:05)", "- [CTRL + E_ Enviar por E-Mail ou Salvar PDF_Excel].pdf",
    )
    private val nomes = listOf("Ana Souza", "Bia Lima", "Carla Dias", "Duda Reis", "Eva Melo", "Fabi Luz", "Gabi Rios", "Helo Paz", "Iara Sol", "Julia Paz")

    @Test fun `tres midias seguidas nao respondem nem viram nome, como no celular`() {
        val ponte = ligar()
        midias.forEachIndexed { i, midia ->
            contem(ponte.diz(nomes[i], "oi"), "nome")
            repeat(3) { assertNull("respondeu a $midia", ponte.diz(nomes[i], midia)) }
            contem(ponte.diz(nomes[i], nomes[i]), "Agendar")
        }
    }

    @Test fun `midia no resumo nao marca e o um seguinte repete a pergunta, como no celular`() {
        val ponte = ligar()
        midias.forEachIndexed { i, midia ->
            ponte.ateOResumo(nomes[i])
            val antes = horarios().size
            assertNull("respondeu a $midia", ponte.diz(nomes[i], midia))
            val repetido = ponte.diz(nomes[i], "1")
            assertEquals("marcou com $midia no meio", antes, horarios().size)
            contem(repetido, "Corte")
            contem(ponte.diz(nomes[i], "1"), "confirmad")
            assertEquals(antes + 1, horarios().size)
        }
    }

    @Test fun `conversa nova que comeca com midia nao abre nada, como no celular`() {
        val ponte = ligar()
        midias.forEachIndexed { i, midia ->
            assertNull("respondeu a $midia", ponte.diz(nomes[i], midia))
            assertNull(runBlocking { db.dao().messagingBinding(identidadeDoAviso(nomes[i])) })
            assertNull(runBlocking { db.dao().conversation(identidadeDoAviso(nomes[i])) })
            contem(ponte.diz(nomes[i], "oi"), "nome")
        }
    }

    @Test fun `figurinha e arquivo avisam o dono como a foto, video nao`() {
        val ponte = ligar()
        contem(ponte.diz(ANA, "oi"), "nome")
        assertNull(ponte.diz(ANA, "Vídeo (0:05)"))
        assertEquals(0, semResposta(MotivoSemResposta.PODE_SER_FOTO))
        assertNull(ponte.diz(ANA, "Figurinha"))
        ate("avisar o dono da figurinha") { semResposta(MotivoSemResposta.PODE_SER_FOTO) == 1 }
        assertNull(ponte.diz(ANA, "orçamento.pdf"))
        ate("avisar o dono do arquivo") { semResposta(MotivoSemResposta.PODE_SER_FOTO) == 2 }
        contem(ponte.diz(ANA, "Maria Silva"), "Agendar")
    }

    @Test fun `foto avisa o dono uma vez por mensagem, os outros formatos nao`() {
        val ponte = ligar()
        contem(ponte.diz(ANA, "oi"), "nome")
        assertNull(ponte.diz(ANA, "📷 Foto"))
        assertNull(ponte.diz(ANA, "Mensagem de voz (0:01)"))
        assertEquals(0, semResposta(MotivoSemResposta.PODE_SER_FOTO))
        assertNull(ponte.diz(ANA, "Foto"))
        ate("avisar o dono da foto") { semResposta(MotivoSemResposta.PODE_SER_FOTO) == 1 }
        assertNull(ponte.diz(ANA, "Foto"))
        ate("avisar o dono da segunda foto") { semResposta(MotivoSemResposta.PODE_SER_FOTO) == 2 }
        // De quem nunca falou também: pode ser uma pergunta escrita.
        assertNull(ponte.diz(BIA, "Foto"))
        ate("avisar o dono da foto de quem é novo") { semResposta(MotivoSemResposta.PODE_SER_FOTO) == 3 }
        contem(ponte.diz(ANA, "Maria Silva"), "Agendar")
        assertEquals(3, semResposta(MotivoSemResposta.PODE_SER_FOTO))
    }

    @Test fun `o que so parece midia e texto e o robo responde`() {
        val ponte = ligar()
        listOf(
            "foto", "FOTO", "Foto.", "Foto do corte", "quero mandar foto", "Mensagem de voz", "mensagem de voz (0:01)",
            "Mensagem de voz (agora)", "te mandei Mensagem de voz (0:01)", "te mandei o orçamento.pdf ontem",
        ).forEachIndexed { i, texto -> assertTrue("\"$texto\" ficou sem resposta", ponte.diz(nomes[i], texto) != null) }
        assertEquals(0, semResposta(MotivoSemResposta.PODE_SER_FOTO))
    }

    @Test fun `resposta longa demais vai para o registro, com o tamanho e sem o texto`() {
        val ponte = ligar()
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        ponte.conexao.manda("t" to "longo", "id" to aviso.id, "letras" to 912)
        ponte.enviado(aviso.id)
        ate("registrar a resposta longa e a prova") { medidas.size == 2 }
        // A linha inteira: só o tipo e o tamanho, nada do cliente.
        assertEquals("longo 912", medidas[0])
        assertTrue(medidas[1], medidas[1].endsWith(" enviado"))
    }

    @Test fun `foto nao vira o nome do cliente`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        assertNull(ponte.diz(ANA, "📷 Foto"))
        assertNull(ponte.diz(ANA, "Reagiu com 👍 a: \"oi\""))
        contem(ponte.diz(ANA, "Maria Silva"), "Agendar")
        val cliente = runBlocking { db.dao().client(db.dao().messagingBinding(identidadeDoAviso(ANA))!!.clientId!!) }
        assertEquals("Maria Silva", cliente!!.name)
    }

    /**
     * RISCO CONHECIDO, sem solução decidida: o aviso do Windows só traz o nome. Duas pessoas salvas como "João" são uma
     * só conversa para o robô, e a segunda entra no cadastro e nos horários da primeira.
     */
    @Test fun `dois contatos com o mesmo nome caem na mesma conversa`() {
        val ponte = ligar()
        ponte.ateOResumo("João")
        contem(ponte.diz("João", "1"), "confirmad")
        // O segundo João não é perguntado quem é: cai na conversa já pronta do primeiro e vê o horário dele.
        contem(ponte.diz("João", "oi"), "Tudo certo")
        contem(ponte.diz("João", "0"), "Agendar")
        contem(ponte.diz("João", "2"), "Corte")
        assertEquals(1, fila().map { it.conversationId }.distinct().size)
        assertTrue(identidadeDoAviso("João").matches(Regex("wa:[0-9a-f]{64}")))
    }

    @Test fun `texto do cliente so fica no banco`() {
        val ponte = ligar()
        ponte.diz(ANA, "oi")
        ponte.diz(ANA, "Maria Silva")
        ponte.diz(ANA, "quero um corte xyzzy-segredo")
        val aviso = ponte.escreve(ANA, "outro plugh-segredo")
        ponte.resposta(aviso)
        ponte.incerto(aviso.id)
        Thread.sleep(500)
        val fora = dados.walkTopDown().filter { it.isFile && !it.name.startsWith("barber-flow.db") }.toList()
        assertTrue(fora.isNotEmpty())
        for (arquivo in fora) {
            val conteudo = arquivo.readText()
            assertFalse(arquivo.name, "xyzzy" in conteudo)
            assertFalse(arquivo.name, "plugh" in conteudo)
        }
    }

    // ---------- o programa de verdade ----------

    private fun programa(saida: File, vararg extras: String, pastaDeDados: File = dados): Process {
        val comando = javaDoTeste("ligacao.PrincipalKt", "--dados", pastaDeDados.path, "--app", "Teste", *extras, "--ponte", *servidor.comando().toTypedArray())
        return ProcessBuilder(comando).redirectErrorStream(true).redirectOutput(saida).start().also(processos::add)
    }

    @Test fun `segunda copia na mesma pasta e recusada`() {
        val primeira = programa(pasta.newFile("um.txt"))
        aceitar()
        val saida = pasta.newFile("dois.txt")
        val segunda = programa(saida)
        assertTrue(segunda.waitFor(30, TimeUnit.SECONDS))
        assertEquals(2, segunda.exitValue())
        contem(saida.readText(), "já existe um Barber aberto")
        assertTrue(servidor.ninguemLigaEm(500))
        assertTrue(primeira.isAlive)
    }

    private fun sohNoWindows() = assumeTrue(System.getProperty("os.name").startsWith("Windows"))

    @Test fun `um robo por computador, mesmo com outra pasta de dados`() {
        sohNoWindows()
        val primeira = programa(pasta.newFile("um.txt"))
        aceitar()
        val saida = pasta.newFile("dois.txt")
        val segunda = programa(saida, pastaDeDados = pasta.newFolder("outra"))
        assertTrue(segunda.waitFor(30, TimeUnit.SECONDS))
        assertEquals(saida.readText(), 2, segunda.exitValue())
        contem(saida.readText(), "já há um robô do Barber ligado neste computador")
        assertTrue(servidor.ninguemLigaEm(500))
        assertTrue(primeira.isAlive)
    }

    @Test fun `a trava do computador solta sozinha quando o programa morre`() {
        sohNoWindows()
        val primeira = programa(pasta.newFile("um.txt"))
        aceitar()
        assertNull("o robô está ligado e a trava está livre", TravaDoComputador.pegar())
        primeira.destroyForcibly().waitFor()
        TravaDoComputador.pegar()!!.close()
        programa(pasta.newFile("dois.txt"), pastaDeDados = pasta.newFolder("outra"))
        aceitar()
    }

    @Test fun `programa morto depois de entregar reabre sem repetir e avisa o dono`() {
        val primeiro = programa(pasta.newFile("um.txt"))
        val ponte = aceitar()
        ponte.ateOResumo(ANA)
        Thread.sleep(1_200) // o programa usa a folga de verdade depois do aperto
        val aviso = ponte.escreve(ANA, "1")
        ponte.resposta(aviso)
        primeiro.destroyForcibly().waitFor()
        assertEquals("UNCERTAIN", confirmacao().state)

        val saida = pasta.newFile("dois.txt")
        programa(saida)
        val nova = aceitar()
        nova.ignorado(nova.escreve(ANA, "1", antiga = true, win = aviso.win, quando = aviso.quando))
        ate("avisar o dono") { "pode não ter chegado" in saida.readText() }
        assertEquals(1, horarios().size)
        assertFalse("o aviso no terminal não leva nome nem texto", "Maria Silva" in saida.readText() || ANA in saida.readText())
    }

    @Test fun `whatsapp escondido depois do executavel tambem e recusado`() {
        val alvo = File(pasta.root, "nao-criar")
        for (extra in listOf("WhatsApp", "--nome=whatsapp business")) {
            assertEquals(64, executar(arrayOf("--dados", alvo.path, "--app", "Teste", "--ponte", "nao-existe", extra)))
        }
        assertFalse(alvo.exists())
    }

    @Test fun `o WhatsApp de verdade exige tambem o contato de teste`() {
        val alvo = File(pasta.root, "nao-criar")
        val base = arrayOf("--dados", alvo.path, "--app", "WhatsApp")
        assertEquals(64, executar(base + arrayOf("--permitir-whatsapp-real", "--ponte", "nada")))
        assertEquals(64, executar(base + arrayOf("--permitir-whatsapp-real", "--contato-de-teste", "  ", "--ponte", "nada")))
        assertEquals(64, executar(base + arrayOf("--contato-de-teste", ANA, "--ponte", "nada")))
        assertFalse(alvo.exists())
    }

    @Test fun `o contato de teste vai para a ponte e para o robo`() {
        programa(pasta.newFile("um.txt"), "--contato-de-teste", ANA, "--ligar")
        val ponte = aceitar()
        assertEquals("Teste --so $ANA", ponte.conexao.app)
        ponte.ignorado(ponte.escreve(BIA, "oi"))
        contem(ponte.resposta(ponte.escreve(ANA, "oi")), "nome")
    }

    @Test fun `o nome WhatsApp e recusado sem a opcao propria`() {
        val alvo = File(pasta.root, "nao-criar")
        for (nome in listOf("WhatsApp", "whatsapp", " WhatsApp Business ")) {
            assertEquals(64, executar(arrayOf("--dados", alvo.path, "--app", nome, "--ponte", "nada")))
        }
        assertEquals("sem o nome do aplicativo", 64, executar(arrayOf("--dados", alvo.path, "--ponte", "nada")))
        assertEquals("sem a ponte", 64, executar(arrayOf("--dados", alvo.path, "--app", "Teste")))
        assertFalse(alvo.exists())
    }

    /** A ponte travada não pode segurar quem entrega o pedido (e, com ele, a transação do banco). */
    @Test fun `ponte que nao le nao trava quem pede o envio`() {
        val ligacao = LigacaoComAPonte(javaDoTeste("ligacao.PonteSurda"))
        try {
            val texto = "a".repeat(200_000)
            val pedindo = escopo.async { repeat(20) { ligacao.responder(it, texto) } }
            runBlocking { withTimeout(5_000) { pedindo.await() } }
        } finally {
            ligacao.fechar()
        }
    }

    // ---------- travas que nenhum outro teste segura ----------

    @Test fun `ativacao que vence antes da segunda tentativa nao manda no aviso novo`() {
        val venceu = AtomicBoolean()
        val ponte = ligar(permitido = { !venceu.get() })
        val antigo = ponte.escreve(ANA, "oi")
        ponte.resposta(antigo)
        val novo = ponte.escreve(ANA, "alo", aparece = false)
        venceu.set(true)
        ponte.naoEnviado(antigo.id, "o aviso saiu da lista antes da resposta")
        ponte.apareceu(novo.id)
        ponte.ignorado(novo)
    }

    @Test fun `a segunda tentativa nunca vai para o aviso de outra pessoa`() {
        val ponte = ligar()
        val daAna = ponte.escreve(ANA, "oi")
        ponte.resposta(daAna)
        val daBia = ponte.escreve(BIA, "oi", aparece = false)
        ponte.naoEnviado(daAna.id, "o aviso saiu da lista antes da resposta")
        assertNull("a resposta da Ana foi no aviso da Bia", ponte.nada(daBia))
        ate("avisar o dono") { semResposta(MotivoSemResposta.NAO_ENTREGUE) == 1 }
    }

    @Test fun `robo cancelado com o pedido na ponte deixa a resposta como incerta, nunca na fila`() {
        val ponte = ligar()
        ponte.resposta(ponte.escreve(ANA, "oi"))
        runBlocking { robo!!.cancelAndJoin() }
        assertEquals("voltar para a fila mandaria a mesma resposta de novo", "UNCERTAIN", fila().single().state)
    }

    @Test fun `confirmacao nao entregue cujo aviso nao gravou e avisada de novo`() {
        val recusou = AtomicBoolean()
        val ponte = ligar(aoAvisar = {
            if (it is AvisoDoDono.ConfirmacaoNaoEntregue && recusou.compareAndSet(false, true)) error("disco cheio")
            avisos.add(it)
        })
        ponte.naoEnviado(ponte.confirmaSemResultado(ANA).id)
        ate("tentar avisar") { recusou.get() }
        ponte.conexao.sair(1)
        aceitar()
        ate("avisar na tentativa seguinte") { naoEntregues().size == 1 }
    }

    @Test fun `sem o numero do Windows nao ha certeza de qual veio antes`() {
        val semNumero = Aviso(1, 0, 1_000, ANA, "sim")
        val um = Aviso(2, 500, 2_000, ANA, "1")
        assertTrue(podeSerMaisNovo(semNumero, um))
        assertTrue(podeSerMaisNovo(um, semNumero))
        assertFalse("com os dois números a ordem é certa", podeSerMaisNovo(Aviso(3, 400, 1_000, ANA, "sim"), um))
    }

    @Test fun `sim sem o numero do Windows junto do um no resumo nao marca`() {
        val ponte = ligar()
        ponte.ateOResumo(ANA)
        Thread.sleep(50)
        val t = System.currentTimeMillis()
        ponte.conexao.manda("t" to "msg", "id" to 999, "quando" to t - 20, "de" to ANA, "texto" to "sim", "antiga" to false)
        val um = ponte.escreve(ANA, "1", quando = t)
        perguntaDeNovo(ponte.resposta(um))
    }

    /** O nome é o que os outros programas (o `ligar.ps1` dos kits) procuram antes de abrir. */
    @Test fun `a trava do robo vale no computador inteiro, com o nome combinado`() {
        sohNoWindows()
        val nossa = TravaDoComputador.pegar()!!
        try {
            val outra = Kernel32.INSTANCE.CreateMutex(null, false, "Global\\BarberFlowRoboDoComputador")
            val erro = Kernel32.INSTANCE.GetLastError()
            if (outra != null) Kernel32.INSTANCE.CloseHandle(outra)
            assertEquals(WinError.ERROR_ALREADY_EXISTS, erro)
        } finally {
            nossa.close()
        }
    }

    // ---------- riscos achados na leitura de 02/01/2027 ----------

    @Test fun `numero descartado no mesmo lote do um nao deixa marcar`() {
        val ponte = ligar()
        ponte.ateOsHorarios(ANA)
        val escolha = ponte.escreve(ANA, "1")
        ponte.resposta(escolha)
        // "Corrigir" escrito antes de o resumo sair: o robô não usa, mas o cliente pediu para mudar.
        ponte.escreve(ANA, "2", aparece = false)
        Thread.sleep(50)
        ponte.enviado(escolha.id)
        gravado()
        Thread.sleep(50)
        perguntaDeNovo(ponte.diz(ANA, "1"))
    }

    /**
     * Ativação que vence logo depois de o motor perguntar por ela pela primeira vez, no lote que chegar depois de
     * [armada]: a conferência de antes do motor passou, e todas as seguintes dizem não.
     */
    private class VenceNoMotor {
        val armada = AtomicBoolean()
        private val loteNovo = AtomicBoolean()
        private val venceu = AtomicBoolean()

        fun vale(): Boolean {
            if (armada.get()) {
                val noMotor = Thread.currentThread().stackTrace.any { "OperationalMessageProcessor" in it.className }
                if (!noMotor) {
                    loteNovo.set(true)
                } else if (loteNovo.get() && armada.compareAndSet(true, false)) {
                    venceu.set(true)
                    return true
                }
            }
            return !venceu.get()
        }
    }

    @Test fun `ativacao que vence com o lote no motor nao marca o horario`() {
        val ativacao = VenceNoMotor()
        val ponte = ligar(permitido = ativacao::vale)
        ponte.ateOResumo(ANA)
        ativacao.armada.set(true)
        ponte.ignorado(ponte.escreve(ANA, "1"))
        assertTrue("marcou horário sem ativação", horarios().isEmpty())
        ate("avisar o dono") { semResposta(MotivoSemResposta.NAO_ENTREGUE) == 1 }
        assertTrue(naoEntregues().isEmpty())
    }

    @Test fun `ativacao que vence com o lote no motor avisa o dono da mensagem comum`() {
        val ativacao = VenceNoMotor()
        val ponte = ligar(permitido = ativacao::vale)
        ativacao.armada.set(true)
        ponte.ignorado(ponte.escreve(ANA, "oi"))
        ate("avisar o dono") { semResposta(MotivoSemResposta.NAO_ENTREGUE) == 1 }
    }

    @Test fun `aviso de resposta que o disco recusou e tentado de novo sem reabrir o programa`() {
        val recusou = AtomicBoolean()
        val ponte = ligar(aoAvisar = {
            if (recusou.compareAndSet(false, true)) error("disco cheio")
            avisos.add(it)
        })
        val aviso = ponte.escreve(ANA, "oi")
        ponte.resposta(aviso)
        ponte.naoEnviado(aviso.id, "o aviso nao ficou pronto")
        ate("tentar avisar") { recusou.get() }
        ponte.conexao.sair(1)
        aceitar()
        ate("avisar na tentativa seguinte") { semResposta(MotivoSemResposta.NAO_ENTREGUE) == 1 }
    }

    private companion object {
        const val ANA = "Ana Teste"
        const val BIA = "Bia Teste"
        const val SAIU_DA_TELA = "o aviso saiu da tela antes da resposta"
    }
}
