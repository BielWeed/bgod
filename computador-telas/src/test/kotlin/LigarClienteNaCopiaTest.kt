// A cópia depois de o dono ligar a conversa daqui ao cliente que veio do celular. Só dados inventados.
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.contatos.isContactPreBlock
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.SendResult
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import ligacao.LigarCliente
import ligacao.Preparo
import ligacao.chaveDaProva
import ligacao.identidadeDoAviso
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import telas.CopiaDeSeguranca

private const val NOME = "Maria Silva"
private val DO_CELULAR = "wa:" + "a".repeat(64)
private val AQUI = identidadeDoAviso(NOME)
private val AGORA = AGORA_DOS_DESENHOS.toInstant().toEpochMilli()

private fun semearELigar(bancada: Bancada) = runBlocking {
    val dao = bancada.db.dao()
    dao.saveService(ServiceEntity("corte", "Corte", 30, 3500))
    dao.saveProfessional(ProfessionalEntity("joao", "João"))
    dao.saveClient(ClientEntity("antiga", NOME, "34999990000"))
    dao.saveClient(ClientEntity("novo", NOME, "", source = "whatsapp"))
    dao.saveMessagingBinding(MessagingBindingEntity(DO_CELULAR, NOME, "antiga", paused = false, lastSeenAt = AGORA - 86_400_000))
    dao.saveMessagingBinding(MessagingBindingEntity(AQUI, NOME, "novo", paused = false, lastSeenAt = AGORA - 60_000))
    dao.insertAppointment(AppointmentEntity("h1", "novo", "joao", "corte", AGORA + 86_400_000, AGORA + 88_200_000, "CONFIRMED", 3500))
    dao.insertEvent(InboundEventEntity(chaveDaProva(AQUI, "novo"), AGORA))
    val ligacao = LigarCliente(bancada.db, bancada.context, { AGORA })
    val preparo = ligacao.preparar(AQUI, "antiga")
    assertTrue(preparo is Preparo.Pronto, "$preparo")
    assertNull(ligacao.ligar(preparo as Preparo.Pronto))
}

private fun copiaDeSeguranca(bancada: Bancada) = CopiaDeSeguranca(bancada.db, bancada.context, SEM_ROBO)

private fun conversasDe(bancada: Bancada) =
    runBlocking { bancada.db.clientesDao().allMessagingBindings() }.map { it.conversationId to it.clientId }

private fun donosDosHorarios(bancada: Bancada) = runBlocking { bancada.db.dao().appointments().first() }.map { it.clientId }

private fun marcasDe(bancada: Bancada) = runBlocking { bancada.db.dao().chavesDeEventos("trocada:", "trocada;") }

private fun comLigacaoFeita(teste: (Bancada, File) -> Unit) {
    val usuario = Files.createTempDirectory("barberflow-usuario-").toFile()
    try {
        Bancada(comExemplo = false).use { bancada ->
            semearELigar(bancada)
            teste(bancada, File(usuario, "copia.json"))
        }
    } finally {
        usuario.deleteRecursively()
    }
}

private fun conferirComoNoCelular(arquivo: File) {
    val conversas = JsonParser.parseString(arquivo.readText()).asJsonObject
        .getAsJsonObject("tables").getAsJsonArray("messaging_bindings").map { it.asJsonObject }
    assertEquals(listOf(DO_CELULAR), conversas.map { it.get("conversationId").asString })
    assertEquals("antiga", conversas.single().get("clientId").asString)
    assertFalse(arquivo.readText().contains("trocada:"), "a cópia levada ao celular não leva a marca")
    assertFalse(arquivo.readText().contains("nascida:"), "nem a prova, que lá ninguém mantém em dia")
    Bancada(comExemplo = false).use { celular ->
        runBlocking { LocalDataTransfer(celular.db, context = celular.context).restoreJson(arquivo.readText(), celular.context) }
        assertEquals(listOf<Pair<String, String?>>(DO_CELULAR to "antiga"), conversasDe(celular))
        assertEquals(listOf("antiga"), donosDosHorarios(celular))
    }
}

private fun noCelular(arquivo: File, teste: (Bancada) -> Unit) {
    Bancada(comExemplo = false).use { celular ->
        runBlocking { LocalDataTransfer(celular.db, context = celular.context).restoreJson(arquivo.readText(), celular.context) }
        teste(celular)
    }
}

/** Como o dono desbloqueando tudo o que aparece em Bloqueados. */
private fun desbloquearTudo(bancada: Bancada) = runBlocking {
    bancada.db.clientesDao().allMessagingBindings().filter { it.blocked && !isContactPreBlock(it) }
        .forEach { assertTrue(ConversationBindings(bancada.db).unblock(it.conversationId)) }
}

private fun conversasDoCliente(bancada: Bancada) =
    runBlocking { bancada.db.clientesDao().bindingsOfClientAll("antiga") }.map { it.conversationId }

/** A pessoa escreve ao motor do celular; devolve o texto de cada resposta. */
private fun escreve(bancada: Bancada, conversa: String): List<String> = runBlocking {
    bancada.db.dao().saveSettings(BotSettingsEntity(paused = false))
    val enviadas = mutableListOf<String>()
    val enviar = object : MessagingAdapter {
        override suspend fun send(conversationId: String, body: String): SendResult {
            enviadas.add(body)
            return SendResult.Sent
        }
    }
    // Depois do instante em que a restauração ou o desbloqueio voltou a ouvir a conversa.
    Thread.sleep(20)
    OperationalMessageProcessor(bancada.db, enviar, { true }).process(
        OperationalBatch(
            conversa,
            OperationalIdentitySource.SHORTCUT,
            NOME,
            listOf(OperationalEvent("ev-${System.nanoTime()}", "oi", System.currentTimeMillis(), own = false)),
        ),
    )
    enviadas
}

/** A pessoa escreve e o motor do celular responde. */
private fun responde(bancada: Bancada, conversa: String) =
    assertTrue(escreve(bancada, conversa).isNotEmpty(), "a mensagem ficou sem resposta")

private fun conversaDe(bancada: Bancada, id: String) = runBlocking { requireNotNull(bancada.db.dao().messagingBinding(id)) }

/** A dona assume a conversa daqui, sem pedido de barbeiro. [pausadaEm] zero: só sai com "Devolver". */
private fun pausarAqui(bancada: Bancada, pausadaEm: Long) {
    val daqui = conversaDe(bancada, AQUI)
    runBlocking { bancada.db.dao().saveMessagingBinding(daqui.copy(paused = true, pausedAt = pausadaEm)) }
}

class LigarClienteNaCopiaTest {
    @get:Rule val prazo: Timeout = Timeout.seconds(180)

    @Test
    fun `a cópia devolve a conversa do celular ao cliente, sem a marca, e o banco em uso não muda`() = comLigacaoFeita { bancada, arquivo ->
        val tabelas = listOf("clients", "messaging_bindings", "appointments", "inbound_events")
        val antes = retrato(bancada.db, tabelas)

        val feita = runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }

        assertTrue(feita.deuCerto, feita.mensagem)
        assertEquals(antes, retrato(bancada.db, tabelas))
        conferirComoNoCelular(arquivo)
    }

    @Test
    fun `bloqueada aqui, no celular desbloqueada sobra uma conversa só e ela é respondida`() = comLigacaoFeita { bancada, arquivo ->
        runBlocking { assertTrue(ConversationBindings(bancada.db).block(AQUI)) }
        assertTrue(runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }.deuCerto)

        noCelular(arquivo) { celular ->
            assertEquals(listOf(DO_CELULAR), conversasDoCliente(celular))
            desbloquearTudo(celular)
            assertEquals(listOf(DO_CELULAR), conversasDoCliente(celular))
            responde(celular, DO_CELULAR)
        }
    }

    @Test
    fun `bloqueada aqui e restaurada aqui, desbloqueada também não sobra conversa no cliente`() = comLigacaoFeita { bancada, arquivo ->
        runBlocking { assertTrue(ConversationBindings(bancada.db).block(AQUI)) }
        val copia = copiaDeSeguranca(bancada)
        assertTrue(runBlocking { copia.fazerCopia(arquivo) }.deuCerto)
        val voltou = runBlocking { copia.restaurar(arquivo) }
        assertTrue(voltou.deuCerto, voltou.mensagem)

        desbloquearTudo(bancada)

        assertEquals(listOf(DO_CELULAR), conversasDoCliente(bancada))
        responde(bancada, AQUI)
    }

    @Test
    fun `quem pediu o barbeiro aqui chega ao celular ainda pedindo`() = comLigacaoFeita { bancada, arquivo ->
        runBlocking {
            bancada.db.dao().saveConversation(
                ConversationSessionEntity(AQUI, "antiga", "HUMAN", null, null, null, null, false, System.currentTimeMillis(), "k"),
            )
        }
        assertTrue(runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }.deuCerto)

        noCelular(arquivo) { celular ->
            assertEquals("HUMAN", runBlocking { celular.db.dao().conversation(DO_CELULAR) }?.step)
        }
    }

    @Test
    fun `a pausa de uma hora, sem pedido de barbeiro, chega ao celular e lá o robô não responde`() =
        comLigacaoFeita { bancada, arquivo ->
            pausarAqui(bancada, System.currentTimeMillis())
            assertTrue(runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }.deuCerto)

            noCelular(arquivo) { celular ->
                assertTrue(conversaDe(celular, DO_CELULAR).paused)
                assertTrue(conversaDe(celular, DO_CELULAR).pausedAt > 0, "a pausa de uma hora continua vencendo")
                assertEquals(emptyList<String>(), escreve(celular, DO_CELULAR))
                assertTrue(conversaDe(celular, DO_CELULAR).paused)
            }
        }

    @Test
    fun `a pausa sem prazo chega ao celular sem prazo`() = comLigacaoFeita { bancada, arquivo ->
        pausarAqui(bancada, 0)
        assertTrue(runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }.deuCerto)

        noCelular(arquivo) { celular ->
            assertTrue(conversaDe(celular, DO_CELULAR).paused)
            assertEquals(0L, conversaDe(celular, DO_CELULAR).pausedAt)
            assertEquals(emptyList<String>(), escreve(celular, DO_CELULAR))
        }
    }

    @Test
    fun `a parada que o robô fez sozinho, por não entender, chega ao celular com a hora de voltar`() =
        comLigacaoFeita { bancada, arquivo ->
            // Como o motor deixa na 3ª mensagem não entendida: não pausada, com a hora, a contagem cheia e à espera do barbeiro.
            val agora = System.currentTimeMillis()
            val daqui = conversaDe(bancada, AQUI)
            runBlocking {
                bancada.db.dao().saveMessagingBinding(
                    daqui.copy(invalidStreak = OperationalMessageProcessor.LOOP_BREAKER_LIMIT, pausedAt = agora),
                )
                bancada.db.dao().saveConversation(
                    ConversationSessionEntity(AQUI, "antiga", "HUMAN", null, null, null, null, false, agora, "k"),
                )
            }
            assertTrue(runBlocking { copiaDeSeguranca(bancada).fazerCopia(arquivo) }.deuCerto)

            noCelular(arquivo) { celular ->
                val dele = conversaDe(celular, DO_CELULAR)
                assertEquals(OperationalMessageProcessor.LOOP_BREAKER_LIMIT, dele.invalidStreak)
                assertTrue(dele.pausedAt > 0, "sem a hora a parada não volta sozinha")
                assertEquals("HUMAN", runBlocking { celular.db.dao().conversation(DO_CELULAR) }?.step)
                // Para quem espera o barbeiro o celular manda um lembrete e se cala: nunca o menu.
                assertEquals(listOf(HumanWaiting.REMINDER), escreve(celular, DO_CELULAR))
                assertEquals(emptyList<String>(), escreve(celular, DO_CELULAR))
                assertEquals("HUMAN", runBlocking { celular.db.dao().conversation(DO_CELULAR) }?.step)
            }
        }

    @Test
    fun `a cópia do dia também sai pronta para o celular`() = comLigacaoFeita { bancada, _ ->
        val doDia = runBlocking { copiaDeSeguranca(bancada).copiaDoDia() }!!
        conferirComoNoCelular(doDia)
    }

    @Test
    fun `restaurar no computador não deixa duas conversas, e a cópia de antes devolve a ligação`() = comLigacaoFeita { bancada, arquivo ->
        val copia = copiaDeSeguranca(bancada)
        assertTrue(runBlocking { copia.fazerCopia(arquivo) }.deuCerto)

        val voltou = runBlocking { copia.restaurar(arquivo) }

        assertTrue(voltou.deuCerto, voltou.mensagem)
        assertEquals(listOf<Pair<String, String?>>(DO_CELULAR to "antiga"), conversasDe(bancada))
        assertEquals(listOf("antiga"), donosDosHorarios(bancada))

        // A cópia guardada antes de restaurar é o retrato deste computador: com a ligação e com a marca.
        val desfeito = runBlocking { copia.restaurar(requireNotNull(voltou.copiaDeAntes)) }

        assertTrue(desfeito.deuCerto, desfeito.mensagem)
        assertEquals(listOf<Pair<String, String?>>(AQUI to "antiga"), conversasDe(bancada))
        assertEquals(1, marcasDe(bancada).size)
    }
}
