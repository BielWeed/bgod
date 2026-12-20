package com.barberflow.app.contatos

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * O robô reconhece quem o dono já trouxe dos contatos na PRIMEIRA mensagem. Só nomes do elenco inventado do desenho.
 * Quando o assunto é "quem pode ser reconhecido", o teste de cada borda diz o que NÃO pode acontecer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReconhecerNaPrimeiraMensagemTest {
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val fake = FakeMessagingAdapter()
    private val clock = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val chat = "wa:" + "a".repeat(64)
    private val chat2 = "wa:" + "b".repeat(64)

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        bindings = ConversationBindings(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
    }

    @After fun tearDown() = db.close()

    private fun processor() = OperationalMessageProcessor(db, fake, { true }, now = { clock })
    private fun batch(id: String, label: String, key: String, body: String = "oi") =
        OperationalBatch(id, OperationalIdentitySource.SHORTCUT, label, listOf(OperationalEvent(key, body, clock, own = false)))
    private suspend fun contato(id: String, nome: String, origem: OrigemCliente, phone: String = "34 99877-1203") =
        db.dao().saveClient(ClientEntity(id, nome, phone, source = encodeOrigem(origem)))
    private suspend fun marcador(semente: String, nome: String, clientId: String? = null): String {
        val id = preBlockId(semente)
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(id, nome, clientId, paused = true, lastSeenAt = 0, blocked = true, pausedAt = 0),
        )
        return id
    }
    private suspend fun clientCount() = db.dao().clients().first().size

    @Test fun `pre-blocked name is born blocked and the robot stays silent`() = runBlocking {
        db.dao().saveClient(ClientEntity("bruno", "Bruno Lima", "34 99811-2020", source = encodeOrigem(OrigemCliente.Contatos("Bruno Lima"))))
        val marcadorId = marcador("lookup-bruno", "Bruno Lima", clientId = "bruno")

        // O WhatsApp põe marca invisível e caixa diferente: a chave de nome é a mesma.
        processor().process(batch(chat, "\u200Ebruno  LIMA", "e1"))

        val nasceu = bindings.get(chat)!!
        assertTrue(nasceu.blocked)
        assertTrue(nasceu.paused)
        assertEquals("bruno", nasceu.clientId)
        assertTrue("conversa de verdade tem hora: não pode parecer marcador", nasceu.lastSeenAt > 0)
        assertFalse(isContactPreBlock(nasceu))
        assertNull("o marcador é apagado", bindings.get(marcadorId))
        assertTrue(db.clientesDao().contactPreBlocks().isEmpty())
        assertTrue("robô calado", fake.sent.isEmpty())
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertNull(db.dao().conversation(chat))
        assertEquals("nenhum cliente novo", 1, clientCount())

        // Segunda mensagem: continua bloqueado e calado.
        processor().process(batch(chat, "Bruno Lima", "e2", "tem horário?"))
        assertTrue(bindings.get(chat)!!.blocked)
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `imported contact is linked once and the robot greets by name without asking`() = runBlocking {
        contato("gustavo", "Gustavo Reis", OrigemCliente.Contatos(nomeNoWhatsApp = "Gustavo Reis", apelido = "Gu do gelo"))

        processor().process(batch(chat, "Gustavo Reis", "e1"))

        val ligada = bindings.get(chat)!!
        assertEquals("gustavo", ligada.clientId)
        assertFalse(ligada.paused)
        assertFalse(ligada.blocked)
        assertEquals("Gustavo Reis", ligada.displayLabel)
        assertEquals("nenhum cliente novo", 1, clientCount())
        // O nome pendente some; o apelido fica.
        assertEquals(OrigemCliente.Contatos(null, "Gu do gelo"), decodeOrigem(db.dao().client("gustavo")!!.source))
        assertEquals(1, fake.sent.size)
        assertTrue("cumprimenta pelo nome: ${fake.sent[0].second}", fake.sent[0].second.contains("Gustavo"))
        assertNotEquals("ASK_NAME", db.dao().conversation(chat)?.step)
    }

    @Test fun `imported contact without alias ends with plain contatos source`() = runBlocking {
        contato("renato", "Renato Dias", OrigemCliente.Contatos("Renato Dias"))
        bindings.observe(chat, "Renato Dias", clock)
        assertEquals("contatos", db.dao().client("renato")!!.source)
        assertEquals("renato", bindings.get(chat)!!.clientId)
    }

    @Test fun `contact matched by alias is linked too`() = runBlocking {
        contato("marcos", "Marcos Silva", OrigemCliente.Contatos(nomeNoWhatsApp = "Marcos S.", apelido = "Marquinhos"))
        bindings.observe(chat, "marquinhos", clock)
        assertEquals("marcos", bindings.get(chat)!!.clientId)
    }

    @Test fun `two imported clients with the same name never link`() = runBlocking {
        contato("rafael-1", "Rafael", OrigemCliente.Contatos("Rafael"), phone = "34 99111-0001")
        contato("rafael-2", "Rafael", OrigemCliente.Contatos("rafael"), phone = "34 99111-0002")

        bindings.observe(chat, "Rafael", clock)

        assertNull(bindings.get(chat)!!.clientId)
        assertFalse(bindings.get(chat)!!.blocked)
        assertEquals(OrigemCliente.Contatos("Rafael"), decodeOrigem(db.dao().client("rafael-1")!!.source))
        assertEquals(OrigemCliente.Contatos("rafael"), decodeOrigem(db.dao().client("rafael-2")!!.source))
    }

    @Test fun `name of one client equal to alias of another is ambiguous and never links`() = runBlocking {
        contato("a", "Carlos Mendes", OrigemCliente.Contatos(nomeNoWhatsApp = "Carlos Mendes"), phone = "34 99111-0003")
        contato("b", "Diego Costa", OrigemCliente.Contatos(nomeNoWhatsApp = "Diego Costa", apelido = "Carlos Mendes"), phone = "34 99111-0004")
        bindings.observe(chat, "Carlos Mendes", clock)
        assertNull(bindings.get(chat)!!.clientId)
    }

    @Test fun `manual client named Maria is still never linked`() = runBlocking {
        db.dao().saveClient(ClientEntity("maria-manual", "Maria", ""))
        db.dao().saveClient(ClientEntity("maria-robo", "Maria", "", source = "whatsapp", nameConfirmed = false))
        // Cliente dos contatos SEM nome pendente (nome repetido na hora de trazer): nenhuma ligação automática.
        contato("maria-contatos", "Maria", OrigemCliente.Contatos())

        bindings.observe(chat, "Maria", clock)

        assertNull(bindings.get(chat)!!.clientId)
        assertEquals(3, clientCount())
    }

    @Test fun `label starting with tilde or phone-like never links`() = runBlocking {
        contato("thiago", "Thiago", OrigemCliente.Contatos("~Thiago"), phone = "34 99111-0005")
        contato("fone", "Fulano", OrigemCliente.Contatos("+55 34 99877-1203"), phone = "34 99111-0006")
        contato("conv", "Conversa", OrigemCliente.Contatos("Conversa"), phone = "34 99111-0007")
        val m1 = marcador("lookup-til", "~Thiago")
        val m2 = marcador("lookup-fone", "+55 34 99877-1203")
        val m3 = marcador("lookup-conv", "Conversa")

        bindings.observe(chat, "~Thiago", clock)
        bindings.observe("wa:" + "c".repeat(64), "+55 34 99877-1203", clock)
        bindings.observe("wa:" + "d".repeat(64), "\u202A+55\u00A034\u00A099877-1203\u202C", clock)
        bindings.observe("wa:" + "e".repeat(64), "Conversa", clock)
        bindings.observe("wa:" + "f".repeat(64), "", clock)

        for (id in listOf(chat, "wa:" + "c".repeat(64), "wa:" + "d".repeat(64), "wa:" + "e".repeat(64), "wa:" + "f".repeat(64))) {
            val b = bindings.get(id)!!
            assertNull(id, b.clientId)
            assertFalse(id, b.blocked)
        }
        for (m in listOf(m1, m2, m3)) assertNotNull("marcador intacto", bindings.get(m))
        assertEquals(OrigemCliente.Contatos("~Thiago"), decodeOrigem(db.dao().client("thiago")!!.source))
    }

    @Test fun `second conversation with the same name becomes a new unconfirmed client`() = runBlocking {
        contato("gustavo", "Gustavo Reis", OrigemCliente.Contatos("Gustavo Reis"))
        processor().process(batch(chat, "Gustavo Reis", "e1"))
        assertEquals("gustavo", bindings.get(chat)!!.clientId)

        processor().process(batch(chat2, "Gustavo Reis", "e2"))

        val segunda = bindings.get(chat2)!!
        assertNotEquals("gustavo", segunda.clientId)
        val novo = db.dao().client(segunda.clientId!!)!!
        assertEquals("whatsapp", novo.source)
        assertFalse(novo.nameConfirmed)
        assertEquals("gustavo", bindings.get(chat)!!.clientId)
        assertEquals(2, clientCount())
    }

    @Test fun `observe of an existing conversation never runs recognition`() = runBlocking {
        bindings.observe(chat, "Paulo Freitas", clock - 1000)
        contato("paulo", "Paulo Freitas", OrigemCliente.Contatos("Paulo Freitas"))
        val m = marcador("lookup-paulo", "Paulo Freitas", clientId = "paulo")

        bindings.observe(chat, "Paulo Freitas", clock)

        val b = bindings.get(chat)!!
        assertNull(b.clientId)
        assertFalse(b.blocked)
        assertEquals(clock, b.lastSeenAt)
        assertNotNull("marcador intacto", bindings.get(m))
        assertEquals(OrigemCliente.Contatos("Paulo Freitas"), decodeOrigem(db.dao().client("paulo")!!.source))
    }

    @Test fun `recognition runs before the quota of 100 unknown conversations`() = runBlocking {
        repeat(100) { i ->
            bindings.observe("wa:" + "%064x".format(i + 1), "Desconhecido $i", clock - 1000)
        }
        // Cota cheia: um desconhecido novo continua sem vaga (comportamento de hoje).
        bindings.observe(chat2, "Estranho", clock)
        assertNull(bindings.get(chat2))

        contato("lucas", "Lucas Andrade", OrigemCliente.Contatos("Lucas Andrade"))
        marcador("lookup-gelo", "Distribuidora Gelo")
        bindings.observe(chat, "Lucas Andrade", clock)
        bindings.observe("wa:" + "9".repeat(64), "Distribuidora Gelo", clock)

        assertEquals("lucas", bindings.get(chat)!!.clientId)
        assertTrue(bindings.get("wa:" + "9".repeat(64))!!.blocked)
    }

    @Test fun `homonymous pre-blocks are born blocked without a client and consume only one marker`() = runBlocking {
        db.dao().saveClient(ClientEntity("x", "Rodrigo Alves", ""))
        db.dao().saveClient(ClientEntity("y", "Rodrigo Alves", ""))
        marcador("lookup-x", "Rodrigo Alves", clientId = "x")
        marcador("lookup-y", "Rodrigo Alves", clientId = "y")

        bindings.observe(chat, "Rodrigo Alves", clock)

        val b = bindings.get(chat)!!
        assertTrue(b.blocked)
        assertNull("sem certeza de quem é, não guarda cliente", b.clientId)
        assertEquals(1, db.clientesDao().contactPreBlocks().size)
    }

    @Test fun `two pre-blocks of the same client are the same block and both go away`() = runBlocking {
        db.dao().saveClient(ClientEntity("mae", "Mãe", ""))
        marcador("lookup-mae", "Mãe", clientId = "mae")
        marcador("cliente:mae", "Mãe", clientId = "mae")

        bindings.observe(chat, "Mãe", clock)

        assertEquals("mae", bindings.get(chat)!!.clientId)
        assertTrue(bindings.get(chat)!!.blocked)
        assertTrue(db.clientesDao().contactPreBlocks().isEmpty())
    }

    @Test fun `pre-block whose client was deleted is born blocked without client`() = runBlocking {
        marcador("lookup-fantasma", "Felipe Ramos", clientId = "apagado")
        bindings.observe(chat, "Felipe Ramos", clock)
        val b = bindings.get(chat)!!
        assertTrue(b.blocked)
        assertNull(b.clientId)
    }

    @Test fun `pre-block wins over an imported contact with the same name`() = runBlocking {
        contato("andre", "André Souza", OrigemCliente.Contatos("André Souza"))
        marcador("lookup-andre", "André Souza", clientId = "andre")

        bindings.observe(chat, "André Souza", clock)

        assertTrue(bindings.get(chat)!!.blocked)
        assertEquals("andre", bindings.get(chat)!!.clientId)
        // O cliente não foi tocado: continua esperando.
        assertEquals(OrigemCliente.Contatos("André Souza"), decodeOrigem(db.dao().client("andre")!!.source))
    }

    @Test fun `client that already has any conversation is never linked again`() = runBlocking {
        contato("diego", "Diego Costa", OrigemCliente.Contatos("Diego Costa"))
        // Conversa bloqueada pelo dono (outra) ligada ao cliente.
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chat2, "Diego", "diego", paused = true, lastSeenAt = clock - 5000, blocked = true),
        )
        bindings.observe(chat, "Diego Costa", clock)
        assertNull(bindings.get(chat)!!.clientId)
        assertEquals(OrigemCliente.Contatos("Diego Costa"), decodeOrigem(db.dao().client("diego")!!.source))
    }

    @Test fun `client with its own pre-block under another label is not linked`() = runBlocking {
        contato("carlos", "Carlos Mendes", OrigemCliente.Contatos("Carlos Mendes"))
        marcador("lookup-carlos", "Carlos M.", clientId = "carlos")
        bindings.observe(chat, "Carlos Mendes", clock)
        assertNull(bindings.get(chat)!!.clientId)
        assertFalse(bindings.get(chat)!!.blocked)
    }

    @Test fun `recognition twice is idempotent`() = runBlocking {
        contato("lucas", "Lucas Andrade", OrigemCliente.Contatos("Lucas Andrade"))
        bindings.observe(chat, "Lucas Andrade", clock)
        val primeira = bindings.get(chat)!!
        bindings.observe(chat, "Lucas Andrade", clock + 10)
        assertEquals(primeira.clientId, bindings.get(chat)!!.clientId)
        assertEquals(1, clientCount())
        assertEquals(1, db.clientesDao().bindingsOfClientAll("lucas").size)
    }
}
