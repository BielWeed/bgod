package ligacao

import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.data.scopedReminderRequestKey
import com.barberflow.app.messaging.CLIENT_LINKED_ELSEWHERE_MESSAGE
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

private const val AGORA = 1_800_000_000_000L
private const val HORA = 3_600_000L
private const val NOME = "Maria Silva"

/** Como o identificador que o celular grava: não sai do nome que o computador vê. */
private val DO_CELULAR = "wa:" + "a".repeat(64)
private val AQUI = identidadeDoAviso(NOME)

private val ANTIGA = ClientEntity("antiga", NOME, "34999990000")
private val DO_ROBO = ClientEntity("novo", NOME, "", source = "whatsapp", nameConfirmed = true)

private fun horario(id: String, cliente: String, inicio: Long, status: String = "CONFIRMED") =
    AppointmentEntity(id, cliente, "joao", "corte", inicio, inicio + HORA / 2, status)

private fun conversa(id: String, rotulo: String, cliente: String?) =
    MessagingBindingEntity(id, rotulo, cliente, paused = false, lastSeenAt = 5_000)

/** Ligar, pela mão do dono, a conversa daqui ao cliente que veio do celular. */
class LigarClienteTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(120)

    private lateinit var db: AppDatabase
    private lateinit var contexto: Context

    @Before fun abrir() {
        val dados = pasta.newFolder("dados")
        contexto = Context(dados)
        db = AppDatabase.open(File(dados, "barber-flow.db"))
    }

    @After fun fechar() {
        db.close()
        contexto.close()
    }

    private fun semear(
        antiga: ClientEntity = ANTIGA,
        doContato: ClientEntity = DO_ROBO,
        horarios: List<AppointmentEntity> = listOf(
            horario("h-novo", "novo", AGORA + 24 * HORA),
            horario("h-velho", "novo", AGORA - 24 * HORA, "CANCELLED"),
        ),
        /** O que o robô grava quando cria o cadastro de quem escreveu aqui. */
        prova: Boolean = true,
    ) = runBlocking {
        db.dao().saveClient(antiga)
        db.dao().saveClient(doContato)
        db.dao().saveMessagingBinding(conversa(DO_CELULAR, NOME, antiga.id))
        db.dao().saveMessagingBinding(conversa(AQUI, NOME, doContato.id))
        horarios.forEach { db.dao().insertAppointment(it) }
        if (prova) db.dao().insertEvent(InboundEventEntity(chaveDaProva(AQUI, doContato.id), AGORA))
    }

    private fun pedidoDeBarbeiro(conversa: String, cliente: String) = runBlocking {
        db.dao().saveConversation(
            ConversationSessionEntity(conversa, cliente, "HUMAN", null, null, null, null, false, AGORA - 60_000, "k"),
        )
    }

    private fun ligacao(antesDeGravar: () -> Unit = {}) = LigarCliente(db, contexto, { AGORA }, antesDeGravar)

    private fun preparar(cliente: String = "antiga", conversa: String = AQUI) = runBlocking { ligacao().preparar(conversa, cliente) }

    private fun pronto(cliente: String = "antiga") = preparar(cliente) as Preparo.Pronto

    private fun ligar(pronto: Preparo.Pronto) = runBlocking { ligacao().ligar(pronto) }

    private fun conversas() = runBlocking { db.clientesDao().allMessagingBindings() }.sortedBy { it.conversationId }

    private fun horarios() = runBlocking { db.dao().appointments().first() }.associate { it.id to it.clientId }

    private fun cadastros() = runBlocking { db.clientesDao().allClients() }.map { it.id }.sorted()

    private fun marcas() = runBlocking { db.dao().chavesDeEventos("trocada:", "trocada;") }.sorted()

    private fun estado() = listOf(
        runBlocking { db.clientesDao().allClients() }.sortedBy { it.id },
        conversas(),
        runBlocking { db.dao().appointments().first() }.sortedBy { it.id },
        marcas(),
        runBlocking { db.dao().conversation(AQUI) },
    )

    private fun recusa(motivo: String) {
        val antes = estado()
        val preparo = preparar()
        assertTrue("esperava recusa, veio $preparo", preparo is Preparo.Recusado)
        val dito = (preparo as Preparo.Recusado).motivo
        assertTrue(dito, dito.contains(motivo))
        assertEquals(antes, estado())
    }

    @Test fun `liga, leva os horarios e desliga a conversa do celular`() {
        semear()
        assertNull(ligar(pronto()))

        assertEquals(listOf(AQUI), conversas().map { it.conversationId })
        assertEquals("antiga", conversas().single().clientId)
        assertEquals(mapOf("h-novo" to "antiga", "h-velho" to "antiga"), horarios())
        assertEquals("o cadastro do robô, já vazio, sai", listOf("antiga"), cadastros())
        val marca = marcas().single()
        assertEquals(TrocaDeConversa(DO_CELULAR, "antiga", NOME), lerTroca(marca))
        assertEquals(5_000L, runBlocking { db.dao().inboundEventAt(marca) })
    }

    @Test fun `antes de confirmar diz que a pessoa passa a ver os horarios do cliente`() {
        semear()
        val aviso = pronto().aviso
        assertTrue(aviso, aviso.contains("passa a ver os horários de $NOME"))
        assertEquals("perguntar não muda nada", listOf(DO_CELULAR, AQUI).sorted(), conversas().map { it.conversationId })
        assertTrue(marcas().isEmpty())
    }

    @Test fun `a pergunta nomeia os dois cadastros, conta os horarios e diz que o de origem sai`() {
        semear(
            doContato = DO_ROBO.copy(name = "Mari"),
            horarios = listOf(
                horario("h-novo", "novo", AGORA + 24 * HORA),
                horario("h-passado", "novo", AGORA - 48 * HORA),
                horario("h-velho", "novo", AGORA - 24 * HORA, "CANCELLED"),
            ),
        )
        val aviso = pronto().aviso
        for (parte in listOf(
            "cadastro “Mari”",
            "“$NOME”",
            "3 horários (1 por vir, 1 que já passou, 1 cancelado)",
            "O cadastro “Mari” sai da lista",
            "no celular",
        )) assertTrue("faltou $parte em: $aviso", aviso.contains(parte))
    }

    @Test fun `sem prova de que o cadastro nasceu desta conversa, so a ligacao troca`() {
        semear(doContato = DO_ROBO.copy(name = "Mari"), prova = false)
        val pedido = pronto()
        for (parte in listOf("“Mari”", "“$NOME”", "2 horários", "continua na lista", "não dá para confirmar")) {
            assertTrue("faltou $parte em: ${pedido.aviso}", pedido.aviso.contains(parte))
        }

        assertNull(ligar(pedido))

        assertEquals(mapOf("h-novo" to "novo", "h-velho" to "novo"), horarios())
        assertEquals(listOf("antiga", "novo"), cadastros())
        assertEquals("antiga", conversas().single().clientId)
    }

    @Test fun `corrigir uma ligacao errada nao leva o historico de outra pessoa`() {
        val souza = ClientEntity("souza", "Ana Souza", "", source = "whatsapp", nameConfirmed = true)
        val lima = ClientEntity("lima", "Ana Lima", "34911112222")
        runBlocking {
            db.dao().saveClient(souza)
            db.dao().saveClient(lima)
            // Ana Souza nasceu da conversa dela, que já não existe. A daqui foi ligada a ela por engano.
            db.dao().insertEvent(InboundEventEntity(chaveDaProva(identidadeDoAviso("Ana Souza"), "souza"), AGORA))
            db.dao().saveMessagingBinding(conversa(AQUI, NOME, "souza"))
            db.dao().insertAppointment(horario("h-1", "souza", AGORA + 24 * HORA))
            db.dao().insertAppointment(horario("h-2", "souza", AGORA - 24 * HORA))
        }

        val pedido = pronto("lima")
        for (parte in listOf("“Ana Souza”", "“Ana Lima”", "2 horários", "continua na lista")) {
            assertTrue("faltou $parte em: ${pedido.aviso}", pedido.aviso.contains(parte))
        }
        assertNull(ligar(pedido))

        assertEquals(mapOf("h-1" to "souza", "h-2" to "souza"), horarios())
        assertEquals(listOf("lima", "souza"), cadastros())
    }

    @Test fun `cadastro que ja foi de outra conversa perde a prova`() {
        semear()
        val outra = identidadeDoAviso("Outra Pessoa")
        runBlocking {
            db.dao().saveMessagingBinding(conversa(outra, "Outra Pessoa", "novo"))
            db.clientesDao().deleteMessagingBinding(outra)
        }

        assertNull(ligar(pronto()))

        assertEquals(mapOf("h-novo" to "novo", "h-velho" to "novo"), horarios())
        assertEquals(listOf("antiga", "novo"), cadastros())
    }

    @Test fun `lembrete, mesmo cancelado, mantem o cadastro de origem e a pergunta diz`() {
        semear()
        runBlocking {
            db.dao().insertReminder(
                ReminderEntity("l1", "h-novo", AGORA + HORA, "CANCELLED", scopedReminderRequestKey("pedido", "novo")),
            )
        }
        val pedido = pronto()
        assertTrue(pedido.aviso, pedido.aviso.contains("há lembrete nele"))
        assertNull(ligar(pedido))

        assertEquals(listOf("antiga", "novo"), cadastros())
        assertEquals(mapOf("h-novo" to "antiga", "h-velho" to "antiga"), horarios())
    }

    @Test fun `pedido de barbeiro na conversa do celular recusa`() {
        semear()
        pedidoDeBarbeiro(DO_CELULAR, "antiga")
        recusa("Devolver ao robô")
    }

    @Test fun `pedido de barbeiro nesta conversa recusa`() {
        semear()
        pedidoDeBarbeiro(AQUI, "novo")
        recusa("pediu para falar com você")
    }

    @Test fun `cliente com conversa bloqueada recusa`() {
        semear()
        runBlocking { db.dao().saveMessagingBinding(conversa(DO_CELULAR, NOME, "antiga").copy(blocked = true, paused = true)) }
        recusa("bloqueada")
    }

    @Test fun `o pedido de barbeiro feito aqui vai com a conversa do celular`() {
        semear()
        assertNull(ligar(pronto()))
        pedidoDeBarbeiro(AQUI, "antiga")

        runBlocking { devolverConversasDoCelular(db) }

        val pedido = runBlocking { db.dao().conversation(DO_CELULAR) }
        assertEquals("HUMAN", pedido?.step)
        assertEquals("antiga", pedido?.clientId)
        assertNull(runBlocking { db.dao().conversation(AQUI) })
    }

    @Test fun `repetir a acao nao muda mais nada`() {
        semear()
        val pedido = pronto()
        assertNull(ligar(pedido))
        val depois = estado()

        assertNotNull(ligar(pedido))
        assertEquals(Preparo.CaminhoDeSempre, preparar())
        assertEquals(depois, estado())
    }

    @Test fun `queda no meio nao grava nada pela metade`() {
        semear()
        val antes = estado()
        val pedido = pronto()

        val motivo = runBlocking { ligacao { throw IllegalStateException("caiu") }.ligar(pedido) }

        assertNotNull(motivo)
        assertEquals(antes, estado())
    }

    @Test fun `dois horarios na mesma hora recusam`() {
        semear()
        runBlocking { db.dao().insertAppointment(horario("h-antiga", "antiga", AGORA + 24 * HORA + 60_000)) }
        recusa("mesma hora")
    }

    @Test fun `quem esta escolhendo o horario agora nao e ligado no meio`() {
        semear()
        fun sessao(quando: Long) = ConversationSessionEntity(AQUI, "novo", "DATE", "corte", "joao", null, null, false, quando, "k")
        runBlocking { db.dao().saveConversation(sessao(AGORA - 60_000)) }
        recusa("marcando um horário")

        // Largou no meio há horas: não há atendimento em andamento.
        runBlocking { db.dao().saveConversation(sessao(AGORA - 3 * HORA)) }
        assertNull(ligar(pronto()))
    }

    @Test fun `conversa do celular esperando o dono recusa`() {
        semear()
        runBlocking { db.dao().saveMessagingBinding(conversa(DO_CELULAR, NOME, "antiga").copy(paused = true)) }
        recusa("Devolver ao robô")
    }

    @Test fun `cliente que ja tem outra conversa deste computador recusa`() {
        semear()
        runBlocking { db.dao().saveMessagingBinding(conversa(identidadeDoAviso("Mariazinha"), "Mariazinha", "antiga")) }
        recusa(CLIENT_LINKED_ELSEWHERE_MESSAGE)
    }

    @Test fun `cadastro mudado entre a pergunta e a confirmacao nao liga`() {
        semear()
        val pedido = pronto()
        runBlocking { db.dao().saveClient(ANTIGA.copy(phone = "34988887777")) }
        val antes = estado()

        val motivo = ligar(pedido)

        assertTrue("$motivo", motivo != null && motivo.contains("mudaram"))
        assertEquals(antes, estado())
    }

    @Test fun `horario marcado entre a pergunta e a confirmacao nao liga`() {
        semear()
        val pedido = pronto()
        runBlocking { db.dao().insertAppointment(horario("h-outro", "novo", AGORA + 48 * HORA)) }
        val antes = estado()

        assertNotNull(ligar(pedido))
        assertEquals(antes, estado())
    }

    @Test fun `cadastro de verdade ligado por engano fica com os horarios dele`() {
        semear(doContato = ClientEntity("novo", "Pedro Souza", "34911110000"))
        assertNull(ligar(pronto()))

        assertEquals(mapOf("h-novo" to "novo", "h-velho" to "novo"), horarios())
        assertEquals(listOf("antiga", "novo"), cadastros())
        assertEquals("antiga", conversas().single().clientId)
    }

    @Test fun `corrigir depois nao leva embora o historico de quem veio do celular sem telefone`() {
        semear(
            antiga = ClientEntity("antiga", NOME, "", source = "whatsapp", nameConfirmed = true),
            horarios = listOf(horario("h-antiga", "antiga", AGORA - 48 * HORA)),
        )
        assertNull(ligar(pronto()))
        runBlocking { db.dao().saveClient(ClientEntity("outra", "Joana Prado", "34911110000")) }

        assertNull(ligar(pronto("outra")))

        assertEquals(mapOf("h-antiga" to "antiga"), horarios())
        assertEquals("outra", conversas().single().clientId)
    }

    @Test fun `conversa do celular que a marca nao saberia guardar nao e desligada`() {
        semear()
        runBlocking {
            db.clientesDao().deleteMessagingBinding(DO_CELULAR)
            db.dao().saveMessagingBinding(conversa("outro-formato", NOME, "antiga"))
        }
        val antes = estado()

        assertNotNull(ligar(pronto()))

        assertEquals(antes, estado())
    }

    @Test fun `conversa que nao nasceu aqui segue o caminho de sempre`() {
        semear()
        assertEquals(Preparo.CaminhoDeSempre, preparar("novo", DO_CELULAR))
    }

    @Test fun `a conversa do celular volta como era e a marca some, mesmo repetindo`() {
        semear()
        assertNull(ligar(pronto()))

        repeat(2) {
            runBlocking { devolverConversasDoCelular(db) }
            val volta = conversas().single()
            assertEquals(DO_CELULAR, volta.conversationId)
            assertEquals(NOME, volta.displayLabel)
            assertEquals("antiga", volta.clientId)
            assertEquals(false, volta.paused || volta.blocked)
            assertTrue(marcas().isEmpty())
        }
    }

    @Test fun `bloqueio feito aqui vai junto com a conversa do celular`() {
        semear()
        assertNull(ligar(pronto()))
        runBlocking { db.dao().saveMessagingBinding(conversas().single().copy(blocked = true, paused = true)) }

        runBlocking { devolverConversasDoCelular(db) }

        val doCelular = conversas().single { it.conversationId == DO_CELULAR }
        assertTrue(doCelular.blocked && doCelular.paused)
        val daqui = conversas().single { it.conversationId == AQUI }
        assertTrue("o bloqueio daqui continua", daqui.blocked)
        assertNull("e sai do cliente, que fica com uma conversa só", daqui.clientId)
    }

    @Test fun `marca que nao se entende sai sem derrubar a copia`() {
        semear()
        runBlocking {
            db.dao().insertEvent(InboundEventEntity("trocada:lixo", 1))
            assertTrue(temMarcaSoDaqui(db))
            devolverConversasDoCelular(db)
        }
        assertTrue(marcas().isEmpty())
        assertEquals(2, conversas().size)
    }
}
