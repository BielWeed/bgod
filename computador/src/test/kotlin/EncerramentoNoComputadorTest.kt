package com.barberflow.app.contrato

import androidx.room.useWriterConnection
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.conversation.OutboxSend
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.SendResult
import com.barberflow.app.messaging.runCommittedTransaction
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

/**
 * O robô encerrado no meio do trabalho, com a transação DESTE aparelho (`plataforma/Transacao.kt`, que não é a do Android):
 * resposta nem presa nem em dobro, e nada de pós-commit para o que o banco recusou. No celular quem prova o mesmo são
 * `CanceladoDuranteAGravacaoTest` e `RespostaPresaNoEnvioTest`.
 */
class EncerramentoNoComputadorTest {
    @get:Rule val pasta = TemporaryFolder()
    @get:Rule val limite: Timeout = Timeout.seconds(60)
    private lateinit var db: AppDatabase

    @Before fun abrir() {
        db = AppDatabase.open(File(pasta.root, "barber-flow.db"))
        runBlocking { ContratoDoMotor.cadastrarBarbearia(db) }
    }

    @After fun fechar() { db.close() }

    private fun gravarResposta() = runBlocking {
        db.dao().enqueue(OutboxEntity("resposta", ContratoDoMotor.CONVERSA, "Olá!", "reply:resposta"))
    }

    private fun linha() = runBlocking { requireNotNull(db.dao().outboxMessage("resposta")) }

    private fun despachante(adaptador: MessagingAdapter, naPausa: () -> Unit = {}) =
        OutboxDispatcher(db, adaptador, pauseGate = { naPausa(); false })

    /** Roda [bloco] num escopo que ele mesmo cancela, como o do robô, e espera acabar. */
    private fun noRobo(bloco: suspend (CoroutineScope) -> Unit) = runBlocking {
        val robo = CoroutineScope(Job() + Dispatchers.IO)
        var falha: Throwable? = null
        robo.launch {
            try {
                bloco(robo)
            } catch (cancelado: CancellationException) {
                throw cancelado
            } catch (outra: Throwable) {
                falha = outra
            }
        }.join()
        assertNull(falha)
    }

    /** Marca como o adaptador do computador (`Robo.Envio`): controla o aperto e só diz que apertou na hora de mandar à ponte. */
    private fun adaptadorInterrompido(robo: CoroutineScope, mandouAPonte: Boolean) = object : MessagingAdapter {
        override suspend fun send(conversationId: String, body: String): SendResult {
            val envio = currentCoroutineContext()[OutboxSend]!!
            envio.tracksSendStart.set(true)
            if (mandouAPonte) envio.sendStarted.set(true)
            robo.cancel()
            awaitCancellation()
        }
    }

    private fun sairUmaVezSo() {
        val adaptador = FakeMessagingAdapter()
        runBlocking {
            assertEquals(SendResult.Sent, despachante(adaptador).dispatch("resposta"))
            despachante(adaptador).dispatch("resposta")
        }
        assertEquals(1, adaptador.sent.size)
    }

    @Test fun `encerrado na reivindicacao a resposta volta para a fila e sai uma vez`() {
        gravarResposta()
        val adaptador = FakeMessagingAdapter()
        var cancelou = false
        noRobo { robo -> despachante(adaptador) { if (!cancelou) { cancelou = true; robo.cancel() } }.dispatch("resposta") }
        assertTrue(cancelou)
        assertTrue(adaptador.sent.isEmpty())
        assertEquals("PENDING", linha().state)
        assertEquals("não gasta tentativa", 0, linha().attempts)
        sairUmaVezSo()
    }

    @Test fun `encerrado antes de mandar a ponte a resposta volta para a fila`() {
        gravarResposta()
        noRobo { despachante(adaptadorInterrompido(it, mandouAPonte = false)).dispatch("resposta") }
        assertEquals("PENDING", linha().state)
        assertEquals("não gasta tentativa", 0, linha().attempts)
        sairUmaVezSo()
    }

    @Test fun `encerrado depois de mandar a ponte fica incerta e nunca sai de novo`() {
        gravarResposta()
        noRobo { despachante(adaptadorInterrompido(it, mandouAPonte = true)).dispatch("resposta") }
        assertEquals("UNCERTAIN", linha().state)
        val depois = FakeMessagingAdapter()
        runBlocking { despachante(depois).dispatch("resposta") }
        assertTrue(depois.sent.isEmpty())
        assertEquals("UNCERTAIN", linha().state)
    }

    /**
     * Com a conferência adiada, a chave estrangeira só falha no COMMIT, depois de o bloco terminar bem. Um por teste: depois
     * dele a conexão fica com a transação aberta.
     */
    private fun commitQueFalha(encerrando: Boolean): Throwable? {
        var blocoTerminou = false
        var posCommit = false
        var seguiu = false
        var erro: Throwable? = null
        noRobo { robo ->
            try {
                db.runCommittedTransaction<Unit>(needsPostCommit = { true }, postCommit = { posCommit = true }) {
                    db.useWriterConnection { c -> c.usePrepared("PRAGMA defer_foreign_keys = ON") { it.step() } }
                    db.dao().insertReminder(ReminderEntity("orfao", "nao-existe", 1, "PENDING", "chave"))
                    if (encerrando) robo.cancel()
                    blocoTerminou = true
                }
                seguiu = true
            } catch (falha: Throwable) {
                erro = falha
            }
        }
        assertTrue("quem tem de falhar é o COMMIT, e não o bloco: $erro", blocoTerminou)
        assertFalse("o banco recusou a gravação", posCommit)
        assertFalse(seguiu)
        return erro
    }

    @Test fun `commit que falha chega ao chamador e nao roda o pos-commit`() {
        val erro = commitQueFalha(encerrando = false)
        assertNotNull(erro)
        assertFalse("$erro", erro is CancellationException)
    }

    @Test fun `commit que falha com o robo sendo encerrado nao roda o pos-commit`() {
        commitQueFalha(encerrando = true)
    }
}
