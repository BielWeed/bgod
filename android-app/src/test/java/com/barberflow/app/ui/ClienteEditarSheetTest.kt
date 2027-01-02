package com.barberflow.app.ui

import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.clientesconversas.ClienteEditarSheet
import com.barberflow.app.clientesconversas.PodeRemover
import com.barberflow.app.clientesconversas.podeRemoverDe
import com.barberflow.app.clientesconversas.sanitizeClientName
import com.barberflow.app.clientesconversas.textoRemocaoRecusada
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.data.scopedReminderRequestKey
import com.barberflow.app.history.reminderRequestKey
import com.barberflow.app.screens.ScreenHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A folha de cadastrar e editar cliente, com o "Remover cliente" no pé (telas 04g, 04h e 04i). Banco de verdade em memória:
 * a remoção e o salvamento são conferidos no que ficou gravado. Agora são 09:10 de 20/12/2026.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ClienteEditarSheetTest : ClientesSheetHarness() {
    private var aberta by mutableStateOf(true)
    private val usouCliente = mutableListOf<String>()

    private val gustavo = cliente("Gustavo Reis", source = "whatsapp")
    private val bruno = cliente("Bruno Lima", "(34) 99702-3344")

    /** [remocao] nulo: calcula dos horários semeados (o que a tela faz). */
    private fun abrir(cliente: ClientEntity?, remocao: PodeRemover? = null, nomeNoWhatsApp: String? = null) {
        aberta = true
        val regra = remocao ?: cliente?.let { podeRemoverDe(it.id, horariosNoBanco, agora) } ?: PodeRemover.Pode
        val todos = clientesNoBanco.toList()
        val dele = conversasDoBanco().filter { it.clientId != null && it.clientId == cliente?.id }
        mostrar {
            if (aberta) {
                ClienteEditarSheet(
                    cliente = cliente,
                    clientes = todos,
                    nomeNoWhatsApp = nomeNoWhatsApp,
                    conversasDoCliente = dele,
                    remocao = regra,
                    zone = zone,
                    db = db,
                    acoes = acoes,
                    host = hostAgora(),
                    onFechar = { aberta = false },
                    onUsarCliente = { usouCliente += it },
                )
            }
        }
    }

    // ---- 04g: editar e remover quem nunca teve horário -------------------------------------------------------------------

    @Test
    fun `edit of a client that never had an appointment shows remover cliente and the hint`() {
        semear(listOf(gustavo))
        abrir(gustavo, nomeNoWhatsApp = "Gustavo Reis")
        mostra(
            "Editar cliente", "Nome", "Telefone",
            "No WhatsApp aparece como “Gustavo Reis”. Mudar o nome aqui não muda isso: o robô continua reconhecendo.",
            "Salvar cliente", "Remover cliente", "Só dá para remover quem nunca teve horário.", "Cancelar",
        )
        assertEquals("Gustavo Reis", valorDoCampo("Nome"))
        // Telefone vazio: o campo mostra "Sem telefone" (04g); o teste de salvar abaixo prova que o valor guardado continua vazio.
        assertEquals("Sem telefone", textoDesenhadoDoCampo("Telefone"))
        val campoTelefone = roots().asReversed().flatMap { it.walk().toList() }.first { no ->
            no.config.contains(SemanticsActions.SetText) &&
                no.walk().any { filho -> filho.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Telefone" } }
        }
        assertEquals("Sem telefone", campoTelefone.config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun `remove asks remover gustavo reis and removes only him`() {
        semear(listOf(gustavo, bruno))
        abrir(gustavo)
        clicar("Remover cliente")
        mostra(
            "Remover Gustavo Reis?",
            "Ele sai de Clientes. Se escrever de novo, volta a aparecer em “Pessoas sem cadastro” e o robô pergunta o nome.",
            "Cancelar", "Remover",
        )
        assertNotNull("só perguntar não remove", clienteNoBanco(gustavo.id))

        clicar("Cancelar")
        settle()
        assertNotNull(clienteNoBanco(gustavo.id))
        assertTrue(aberta)

        clicar("Remover cliente")
        clicar("Remover")
        esperar("o cliente saiu do banco") { clienteNoBanco(gustavo.id) == null }
        esperar("a folha fechou") { !aberta }
        assertNotNull("os outros ficam", clienteNoBanco(bruno.id))
        assertEquals(listOf("Cliente removido."), mensagens.toList())
    }

    // ---- 04i: recusas ---------------------------------------------------------------------------------------------------------

    @Test
    fun `edit of client with history shows the refusal band and no remover link`() {
        semear(listOf(bruno), horarios = listOf(horaDe(bruno.id, "10:00", "2026-12-03")))
        abrir(bruno)
        mostra("Editar cliente", "Tem horários ou lembretes no histórico. Não dá para remover.", "Salvar cliente")
        assertEquals("com telefone o campo mostra o número, não o aviso", "(34) 99702-3344", textoDesenhadoDoCampo("Telefone"))
        naoMostra("Remover cliente", "Só dá para remover quem nunca teve horário.")
    }

    @Test
    fun `edit of client with a future appointment says the real day`() {
        semear(listOf(bruno), horarios = listOf(horaDe(bruno.id, "15:00", "2026-12-22")))
        abrir(bruno)
        mostra("Tem horário em 22/12. Não dá para remover.")
        naoMostra("Remover cliente")
    }

    @Test
    fun `a cancelled appointment still blocks removal and says history`() {
        semear(listOf(bruno), horarios = listOf(horaDe(bruno.id, "15:00", "2026-12-22", status = "CANCELLED")))
        abrir(bruno)
        mostra("Tem horários ou lembretes no histórico. Não dá para remover.")
        naoMostra("Remover cliente")
    }

    @Test
    fun `removal refused at the moment of the action keeps the client and shows the reason`() {
        semear(listOf(gustavo))
        abrir(gustavo) // a folha abre dizendo que pode remover...
        mostra("Remover cliente")
        // ...mas um horário entra antes do toque (o robô agendou): quem decide é a transação, não a tela.
        runBlocking { db.dao().insertAppointment(horaDe(gustavo.id, "15:00", "2026-12-22")) }
        clicar("Remover cliente")
        clicar("Remover")
        esperar("a recusa aparece na folha") { texts().contains("Tem horário em 22/12. Não dá para remover.") }
        assertNotNull("o cliente continua cadastrado", clienteNoBanco(gustavo.id))
        assertTrue("a folha continua aberta", aberta)
        naoMostra("Remover cliente")
    }

    @Test
    fun `removal refused when client only appears in a reminder keeps the client and shows the history reason`() {
        val horarioBruno = horaDe(bruno.id, "15:00", "2026-12-22")
        semear(listOf(gustavo, bruno), horarios = listOf(horarioBruno))
        val due = horarioBruno.startsAtEpochMs - 3_600_000L
        runBlocking {
            db.dao().insertReminder(
                ReminderEntity(
                    id = "r-gustavo",
                    appointmentId = horarioBruno.id,
                    dueAtEpochMs = due,
                    status = "DONE",
                    requestKey = scopedReminderRequestKey(reminderRequestKey(horarioBruno.id, due), gustavo.id, horarioBruno.startsAtEpochMs),
                    appointmentStartsAtEpochMs = horarioBruno.startsAtEpochMs,
                ),
            )
        }
        abrir(gustavo)
        clicar("Remover cliente")
        clicar("Remover")
        esperar("a recusa aparece na folha") { texts().contains("Tem horários ou lembretes no histórico. Não dá para remover.") }
        assertNotNull("o cliente continua cadastrado", clienteNoBanco(gustavo.id))
        assertTrue("a folha continua aberta", aberta)
        naoMostra("Remover cliente")
    }

    @Test
    fun `remove of a client with a conversation lets the robot ask the name again`() {
        val conversaGustavo = conversa("g1", "Gustavo", gustavo)
        semear(listOf(gustavo), listOf(conversaGustavo))
        abrir(gustavo)
        clicar("Remover cliente")
        clicar("Remover")
        esperar("o cliente saiu") { clienteNoBanco(gustavo.id) == null }
        // A conversa ficou, sem cliente: a próxima mensagem cai em "não é cliente" e o robô pergunta o nome.
        assertNull(binding(conversaGustavo.conversationId)?.clientId)
        assertEquals("a conversa nunca tem de apontar para um cliente que não existe", 0, conversasDoBanco().count { it.clientId == gustavo.id })
    }

    @Test
    fun `remove of a blocked client says he stays blocked and never promises an answer`() {
        val bloqueada = conversa("g1", "Gustavo", gustavo).copy(blocked = true, paused = true)
        semear(listOf(gustavo), listOf(bloqueada))
        abrir(gustavo)
        clicar("Remover cliente")
        mostra("Ele sai de Clientes, mas continua bloqueado: o robô não responde. Para mudar isso, desbloqueie em Bloqueados.")
        clicar("Remover")
        esperar("o cliente saiu") { clienteNoBanco(gustavo.id) == null }
        assertTrue("remover não desbloqueia", binding(bloqueada.conversationId)!!.blocked)
    }

    @Test
    fun `remove of a client with one blocked and one active conversation tells them apart`() {
        semear(listOf(gustavo), listOf(conversa("g1", "Gustavo", gustavo).copy(blocked = true, paused = true), conversa("g2", "Gustavo Reis", gustavo)))
        abrir(gustavo)
        clicar("Remover cliente")
        mostra("Ele sai de Clientes. A conversa bloqueada continua bloqueada. Na que está ativa, o robô volta a perguntar o nome.")
    }

    // ---- Cadastrar e salvar (o formulário que morava na tela) ----------------------------------------------------------------

    @Test
    fun `new client without a name says informe o nome and does not save`() {
        abrir(null)
        mostra("Novo cliente", "Adicionar cliente")
        clicar("Adicionar cliente")
        mostra("Informe o nome do cliente.")
        assertTrue("nada foi gravado", clientesDoBanco().isEmpty())
        assertTrue(aberta)
    }

    @Test
    fun `new client is saved trimmed and the sheet closes`() {
        abrir(null)
        digitar("Nome", "  Lucas Andrade ")
        digitar("Telefone", "(34) 99450-7781")
        clicar("Adicionar cliente")
        esperar("gravou o cliente") { clientesDoBanco().any { it.name == "Lucas Andrade" } }
        esperar("a folha fechou") { !aberta }
        assertEquals(listOf("Cliente salvo."), mensagens.toList())
    }

    @Test
    fun `new client name sanitizes invisible chars nbsp line breaks and preserves emoji surrogate pairs`() {
        assertEquals("Ana", sanitizeClientName("\u200DAna"))
        assertEquals("Ana", sanitizeClientName("\u200D".repeat(120) + "Ana"))
        assertEquals("Ana 👨‍🦰", sanitizeClientName("Ana 👨‍🦰"))
        assertEquals("Corte 👨‍🦰", sanitizeClientName("Corte 👨‍🦰"))
        assertEquals("Ana \u2702\uFE0F", sanitizeClientName("Ana \u2702\uFE0F"))
        assertEquals("", sanitizeClientName("\uFE0F"))

        abrir(null)
        for (invalido in listOf("\u200B\u200C\uFEFF\u00A0\n\r", "\u200D", "\u2028\u2029")) {
            digitar("Nome", invalido)
            clicar("Adicionar cliente")
            mostra("Informe o nome do cliente.")
            assertTrue("nome só com caracteres invisíveis não pode salvar", clientesDoBanco().isEmpty())
        }

        digitar("Nome", "  João\u200B\u00A0\u00A0Silva\r\nNeto  ")
        clicar("Adicionar cliente")
        esperar("nome sanitizado foi gravado") { clientesDoBanco().any { it.name == "João Silva Neto" } }
        esperar("a folha fechou") { !aberta }

        fechaHarness()
        abrir(null)
        val prefixo = "A".repeat(119)
        digitar("Nome", prefixo + "\uD83D\uDC88")
        clicar("Adicionar cliente")
        esperar("nome longo foi truncado sem partir emoji") { clientesDoBanco().any { it.name == prefixo } }
        assertTrue(
            "nenhum cliente deve ficar com surrogate solto",
            clientesDoBanco().none { c -> c.name.lastOrNull()?.isHighSurrogate() == true },
        )
    }

    @Test
    fun `edit saves the new name and keeps the client id`() {
        semear(listOf(bruno))
        abrir(bruno)
        digitar("Nome", "Bruno Lima Souza")
        clicar("Salvar cliente")
        esperar("o nome mudou") { clienteNoBanco(bruno.id)?.name == "Bruno Lima Souza" }
        assertEquals("(34) 99702-3344", clienteNoBanco(bruno.id)?.phone)
        esperar("a folha fechou") { !aberta }
    }

    @Test
    fun `saving a client without phone keeps the phone empty and never saves the sem telefone text`() {
        semear(listOf(gustavo))
        abrir(gustavo)
        digitar("Nome", "Gustavo Reis Neto")
        clicar("Salvar cliente")
        esperar("o nome mudou") { clienteNoBanco(gustavo.id)?.name == "Gustavo Reis Neto" }
        assertEquals("", clienteNoBanco(gustavo.id)?.phone)
    }

    @Test
    fun `phone of another client asks use that client or save anyway`() {
        val maria = cliente("Maria Souza", "(34) 99811-2020")
        semear(listOf(maria, bruno))
        abrir(bruno)
        digitar("Telefone", "(34) 99811-2020")
        clicar("Salvar cliente")
        mostra("Já existe um cliente com esse telefone: Maria Souza.", "Usar esse cliente", "Salvar mesmo assim")
        assertEquals("ainda não gravou", "(34) 99702-3344", clienteNoBanco(bruno.id)?.phone)

        clicar("Usar esse cliente")
        assertEquals(listOf("Maria Souza"), usouCliente)

        clicar("Salvar mesmo assim")
        esperar("gravou mesmo assim") { clienteNoBanco(bruno.id)?.phone == "(34) 99811-2020" }
    }

    // ---- Ocupado ---------------------------------------------------------------------------------------------------------------------

    @Test
    fun `sheet cannot be dismissed while busy and every writing button is off`() {
        semear(listOf(gustavo))
        abrir(gustavo)
        ocupado = true
        Snapshot.sendApplyNotifications()
        settle()
        assertTrue(desligado("Salvar cliente"))
        assertTrue(desligado("Remover cliente"))
        assertTrue(desligado("Cancelar"))

        val folha = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        assertNotNull(folha)
        folha!!.onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue(folha.isShowing)
        roots().last().walk()
            .filter { it.config.contains(SemanticsActions.Dismiss) }
            .forEach { it.config[SemanticsActions.Dismiss].action?.invoke() }
        settle()
        assertTrue(folha.isShowing)
        assertTrue(aberta)

        ocupado = false
        Snapshot.sendApplyNotifications()
        settle()
        assertFalse(desligado("Salvar cliente"))
    }

    @Test
    fun `edit of client with a future appointment in another year shows day month and year`() {
        semear(listOf(bruno), horarios = listOf(horaDe(bruno.id, "15:00", "2027-01-05")))
        abrir(bruno)
        mostra("Tem horário em 05/01/2027. Não dá para remover.")
        naoMostra("Remover cliente")
    }

    @Test
    fun `removal refused at action time for another year shows year and respects schedule timezone`() {
        semear(listOf(gustavo))
        abrir(gustavo)
        mostra("Remover cliente")
        runBlocking { db.dao().insertAppointment(horaDe(gustavo.id, "15:00", "2027-01-05")) }
        clicar("Remover cliente")
        clicar("Remover")
        esperar("a recusa com ano aparece na folha") { texts().contains("Tem horário em 05/01/2027. Não dá para remover.") }
        assertNotNull("o cliente continua cadastrado", clienteNoBanco(gustavo.id))
        assertTrue("a folha continua aberta", aberta)

        // Virada do ano: 01:30 UTC de 01/01/2027 ainda é 2026 em São Paulo.
        val edge = Instant.parse("2027-01-01T01:30:00Z").toEpochMilli()
        val jan5Utc = LocalDateTime.of(2027, 1, 5, 15, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(
            "Tem horário em 05/01/2027. Não dá para remover.",
            textoRemocaoRecusada(PodeRemover.TemFuturo(jan5Utc), zone, edge),
        )
        assertEquals(
            "Tem horário em 05/01. Não dá para remover.",
            textoRemocaoRecusada(PodeRemover.TemFuturo(jan5Utc), ZoneId.of("UTC"), edge),
        )
    }

    @Test
    fun `ClienteEditarSheet does not call execute when inFlight is already true`() {
        semear(listOf(gustavo))
        aberta = true
        val executionState = OperationalExecutionState().apply { inFlight.set(true) }
        var executed = 0
        mostrar {
            if (aberta) {
                CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                    ClienteEditarSheet(
                        cliente = gustavo,
                        clientes = clientesNoBanco.toList(),
                        nomeNoWhatsApp = null,
                        conversasDoCliente = emptyList(),
                        remocao = PodeRemover.Pode,
                        zone = zone,
                        db = db,
                        acoes = acoes,
                        host = ScreenHost(
                            busy = false,
                            execute = { executed += 1 },
                            navigate = {},
                            onOpenAppointment = {},
                        ),
                        onFechar = { aberta = false },
                        onUsarCliente = {},
                    )
                }
            }
        }
        mostra("Editar cliente", "Salvar cliente")
        clicar("Salvar cliente")
        assertEquals("com inFlight=true não deve chamar host.execute", 0, executed)
        assertTrue("a folha continua aberta", aberta)
    }

    @Test
    fun `ClienteEditarSheet rethrows save error to host when sheet is disposed during save`() {
        semear(listOf(bruno))
        aberta = true
        val escopo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val erroRelancado = AtomicReference<Throwable?>(null)
        val terminou = AtomicBoolean(false)
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        val sqlDb = db.openHelper.writableDatabase
        sqlDb.execSQL("CREATE TRIGGER fail_clients_update BEFORE UPDATE ON clients BEGIN SELECT RAISE(ABORT, 'falha simulada'); END")
        try {
            mostrar {
                if (aberta) {
                    ClienteEditarSheet(
                        cliente = bruno,
                        clientes = clientesNoBanco.toList(),
                        nomeNoWhatsApp = null,
                        conversasDoCliente = emptyList(),
                        remocao = PodeRemover.Pode,
                        zone = zone,
                        db = db,
                        acoes = acoes,
                        host = ScreenHost(
                            busy = false,
                            execute = { bloco ->
                                escopo.launch {
                                    try {
                                        mensagens += bloco()
                                    } catch (erro: Throwable) {
                                        erroRelancado.set(erro)
                                    } finally {
                                        terminou.set(true)
                                    }
                                }
                            },
                            navigate = {},
                            onOpenAppointment = {},
                        ),
                        onFechar = { aberta = false },
                        onUsarCliente = {},
                    )
                }
            }
            mostra("Editar cliente", "Salvar cliente")
            digitar("Nome", "Bruno Atualizado")
            val blocker = thread { db.runInTransaction { holding.countDown(); hold.await(10, TimeUnit.SECONDS) } }
            try {
                assertTrue(holding.await(10, TimeUnit.SECONDS))
                clicar("Salvar cliente")
                Thread.sleep(100)
                aberta = false
                Snapshot.sendApplyNotifications()
                settle()
            } finally {
                hold.countDown()
                blocker.join(10_000)
            }
            esperar("a falha do salvamento deve concluir após a folha desmontar") { terminou.get() }
            val erro = erroRelancado.get()
            assertTrue("com a folha desmontada, a falha deve ser relançada ao host (foi: $erro)", erro is Exception && erro !is CancellationException)
            assertTrue("o aviso vazio da folha não deve ir para o host: $mensagens", mensagens.isEmpty())
        } finally {
            sqlDb.execSQL("DROP TRIGGER IF EXISTS fail_clients_update")
            escopo.cancel()
        }
    }

    @Test
    fun `ClienteEditarSheet rethrows refusal notice to host when sheet is disposed during refused removal`() {
        semear(listOf(gustavo))
        aberta = true
        val escopo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val erroRelancado = AtomicReference<Throwable?>(null)
        val terminou = AtomicBoolean(false)
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        try {
            mostrar {
                if (aberta) {
                    ClienteEditarSheet(
                        cliente = gustavo,
                        clientes = clientesNoBanco.toList(),
                        nomeNoWhatsApp = null,
                        conversasDoCliente = emptyList(),
                        remocao = PodeRemover.Pode,
                        zone = zone,
                        db = db,
                        acoes = acoes,
                        host = ScreenHost(
                            busy = false,
                            execute = { bloco ->
                                escopo.launch {
                                    try {
                                        mensagens += bloco()
                                    } catch (erro: Throwable) {
                                        erroRelancado.set(erro)
                                    } finally {
                                        terminou.set(true)
                                    }
                                }
                            },
                            navigate = {},
                            onOpenAppointment = {},
                        ),
                        onFechar = { aberta = false },
                        onUsarCliente = {},
                    )
                }
            }
            mostra("Remover cliente")
            runBlocking { db.dao().insertAppointment(horaDe(gustavo.id, "15:00", "2026-12-22")) }
            clicar("Remover cliente")
            val blocker = thread { db.runInTransaction { holding.countDown(); hold.await(10, TimeUnit.SECONDS) } }
            try {
                assertTrue(holding.await(10, TimeUnit.SECONDS))
                clicar("Remover")
                Thread.sleep(100)
                aberta = false
                Snapshot.sendApplyNotifications()
                settle()
            } finally {
                hold.countDown()
                blocker.join(10_000)
            }
            esperar("a recusa de remoção deve concluir após a folha desmontar") { terminou.get() }
            val erro = erroRelancado.get()
            assertTrue("com a folha desmontada, a recusa deve ser relançada como FeedbackNotice (foi: $erro)", erro is FeedbackNotice)
            assertEquals("Tem horário em 22/12. Não dá para remover.", erro?.message)
            assertTrue("não deve enviar mensagem vazia ao host: $mensagens", mensagens.isEmpty())
            assertNotNull("o cliente continua cadastrado", clienteNoBanco(gustavo.id))
        } finally {
            escopo.cancel()
        }
    }
}
