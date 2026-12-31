package com.barberflow.app.contrato

import androidx.room.withTransaction
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import com.barberflow.app.messaging.runCommittedTransaction
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/**
 * O que o motor tem de fazer em QUALQUER aparelho. Este arquivo é compilado pelo teste do app (Android) e pelo teste do
 * computador: a mesma conversa e as mesmas regras de transação rodam nos dois.
 */
object ContratoDoMotor {
    val CONVERSA = "wa:" + "c".repeat(64)
    /** Quarta-feira, 09:00 em São Paulo. */
    val AGORA = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()

    suspend fun cadastrarBarbearia(db: AppDatabase) {
        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
        db.dao().saveService(ServiceEntity("corte", "Corte", 30, 3500))
        db.dao().saveProfessional(ProfessionalEntity("joao", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("quarta", "joao", 3, 9 * 60, 18 * 60))
    }

    /** Uma conversa de cliente: cada mensagem é um lote, como no WhatsApp; devolve a resposta que o robô enviou. */
    class Cliente(private val db: AppDatabase, private val nome: String = "Maria", val conversa: String = CONVERSA) {
        private var relogio = AGORA
        private var sequencia = 0
        val adaptador = FakeMessagingAdapter()
        val transcricao = mutableListOf<String>()

        fun proximoLote(texto: String): OperationalBatch {
            relogio += 1_000
            return OperationalBatch(
                conversa,
                OperationalIdentitySource.SHORTCUT,
                nome,
                listOf(OperationalEvent("${conversa.takeLast(4)}-${sequencia++}", texto, relogio, own = false)),
            )
        }

        suspend fun processar(lote: OperationalBatch): String? {
            val antes = adaptador.sent.size
            OperationalMessageProcessor(db, adaptador, { true }, now = { relogio }).process(lote)
            val novas = adaptador.sent.drop(antes).joinToString("\n---\n") { it.second }
            transcricao += "> ${lote.events.single().body}\n$novas"
            return novas.ifEmpty { null }
        }

        suspend fun diz(texto: String): String? = processar(proximoLote(texto))
    }

    /**
     * "oi" -> nome -> serviço -> dia -> horário -> confirmar. Cliente novo: o robô pergunta o nome antes do menu.
     * Para antes da confirmação quando [confirmar] é falso.
     */
    suspend fun conversarAteMarcar(cliente: Cliente, confirmar: Boolean = true) {
        val pergunta = requireNotNull(cliente.diz("oi"))
        assertTrue(pergunta, pergunta.contains("nome"))
        val menu = requireNotNull(cliente.diz("Maria Silva"))
        assertTrue(menu, menu.contains("Agendar"))
        val servicos = requireNotNull(cliente.diz("1"))
        assertTrue(servicos, servicos.contains("Corte"))
        val dias = requireNotNull(cliente.diz("1"))
        assertTrue(dias, dias.contains("16/09"))
        val horarios = requireNotNull(cliente.diz("1"))
        assertTrue(horarios, horarios.contains("09:30"))
        val resumo = requireNotNull(cliente.diz("1"))
        assertTrue(resumo, resumo.contains("Corte") && resumo.contains("09:30"))
        if (!confirmar) return
        val confirmado = requireNotNull(cliente.diz("1"))
        assertTrue(confirmado, confirmado.contains("09:30"))
    }

    suspend fun conferirHorarioGravado(db: AppDatabase) {
        val marcado = db.dao().appointments().first().single()
        val esperado = Instant.ofEpochMilli(AGORA).atZone(ZoneId.of("America/Sao_Paulo"))
            .withHour(9).withMinute(30).withSecond(0).withNano(0).toInstant().toEpochMilli()
        assertEquals("CONFIRMED", marcado.status)
        assertEquals(esperado, marcado.startsAtEpochMs)
        assertEquals(esperado + 30 * 60_000L, marcado.endsAtEpochMs)
        assertEquals("corte", marcado.serviceId)
        assertEquals("joao", marcado.professionalId)
        assertEquals(3500L, marcado.priceCents)
        assertNotNull(db.dao().client(marcado.clientId))
    }

    /**
     * A gravação da resposta falha DEPOIS de o horário já ter sido inserido na mesma transação: nada pode ficar. O banco
     * volta a aceitar e a mesma mensagem, reprocessada, marca uma vez só. [sql] executa um comando direto no banco.
     */
    suspend fun falhaNoMeioNaoGravaNada(db: AppDatabase, sql: suspend (String) -> Unit) {
        val cliente = Cliente(db)
        conversarAteMarcar(cliente, confirmar = false)
        val sessaoAntes = db.dao().conversation(CONVERSA)
        val saidasAntes = db.dao().outboxMessages()
        val confirmacao = cliente.proximoLote("1")
        // O gatilho só dispara com o horário já inserido: prova que a falha veio no meio, não antes da primeira escrita.
        sql(
            "CREATE TRIGGER falha_no_meio BEFORE INSERT ON outbox WHEN (SELECT COUNT(*) FROM appointments) > 0 " +
                "BEGIN SELECT RAISE(ABORT, 'falha no meio'); END",
        )
        val erro = runCatching { cliente.processar(confirmacao) }.exceptionOrNull()
        assertNotNull("a confirmação tinha de falhar", erro)
        assertTrue(erro.toString(), generateSequence(erro) { it.cause }.any { it.message.orEmpty().contains("falha no meio") })
        assertTrue(db.dao().appointments().first().isEmpty())
        assertEquals(sessaoAntes, db.dao().conversation(CONVERSA))
        assertEquals(saidasAntes, db.dao().outboxMessages())
        assertEquals(0, db.dao().inboundEventCount(confirmacao.events.single().eventKey))
        assertEquals(0, db.dao().auditEvents().first().size)

        sql("DROP TRIGGER falha_no_meio")
        assertNotNull(cliente.processar(confirmacao))
        conferirHorarioGravado(db)
        assertNull(cliente.processar(confirmacao))
        assertEquals(1, db.dao().appointments().first().size)
    }

    /** A notificação repetida (ou dois disparos ao mesmo tempo) não marca duas vezes nem responde duas vezes. */
    suspend fun mesmaConfirmacaoAoMesmoTempoMarcaUmaVez(db: AppDatabase) = coroutineScope {
        val cliente = Cliente(db)
        conversarAteMarcar(cliente, confirmar = false)
        val confirmacao = cliente.proximoLote("1")
        val antes = cliente.adaptador.sent.size
        List(2) { async(Dispatchers.Default) { cliente.processar(confirmacao) } }.awaitAll()
        assertEquals(antes + 1, cliente.adaptador.sent.size)
        conferirHorarioGravado(db)
    }

    /** Dois clientes confirmam o mesmo horário juntos: um leva, o outro não. */
    suspend fun doisClientesNoMesmoHorario(db: AppDatabase) = coroutineScope {
        val maria = Cliente(db, "Maria")
        val pedro = Cliente(db, "Pedro", "wa:" + "d".repeat(64))
        conversarAteMarcar(maria, confirmar = false)
        conversarAteMarcar(pedro, confirmar = false)
        val respostas = listOf(maria, pedro)
            .map { cliente -> async(Dispatchers.Default) { cliente.diz("1") } }
            .awaitAll()
        conferirHorarioGravado(db)
        assertEquals("os dois recebem resposta: $respostas", 2, respostas.filterNotNull().size)
        assertEquals(respostas.toString(), 1, listOf(maria, pedro).count { db.dao().conversation(it.conversa)?.step == "COMPLETE" })
    }

    // --- Regras de transação que o motor usa sem dizer: as do Android ---

    suspend fun excecaoDesfazTudo(db: AppDatabase) {
        val erro = runCatching {
            db.withTransaction {
                db.dao().saveClient(ClientEntity("a", "Ana", ""))
                assertNotNull("a própria transação lê o que escreveu", db.dao().client("a"))
                error("quebrou")
            }
        }.exceptionOrNull()
        assertEquals("quebrou", erro?.message)
        assertNull(db.dao().client("a"))
    }

    suspend fun aninhadaQueDaCertoGravaUmaVez(db: AppDatabase) {
        val valor = db.withTransaction {
            db.dao().saveClient(ClientEntity("fora", "Fora", ""))
            db.withTransaction {
                assertNotNull(db.dao().client("fora"))
                db.dao().saveClient(ClientEntity("dentro", "Dentro", ""))
            }
            7
        }
        assertEquals(7, valor)
        assertNotNull(db.dao().client("fora"))
        assertNotNull(db.dao().client("dentro"))
    }

    /** No Android, uma transação de dentro que falha condena a de fora, mesmo com a exceção capturada. */
    suspend fun aninhadaQueFalhaCondenaADeFora(db: AppDatabase) {
        val valor = db.withTransaction {
            db.dao().saveClient(ClientEntity("fora", "Fora", ""))
            runCatching { db.withTransaction { db.dao().saveClient(ClientEntity("dentro", "Dentro", "")); error("dentro") } }
            db.dao().saveClient(ClientEntity("depois", "Depois", ""))
            "segue"
        }
        assertEquals("segue", valor)
        assertNull(db.dao().client("fora"))
        assertNull(db.dao().client("dentro"))
        assertNull(db.dao().client("depois"))
    }

    suspend fun umaEscritaPorVez(db: AppDatabase) = coroutineScope {
        val ordem = mutableListOf<String>()
        val primeiraDentro = CompletableDeferred<Unit>()
        val primeira = async {
            db.withTransaction {
                ordem += "1 entrou"
                db.dao().saveClient(ClientEntity("contador", "1", ""))
                primeiraDentro.complete(Unit)
                delay(150)
                ordem += "1 saiu"
            }
        }
        val segunda = async {
            primeiraDentro.await()
            db.withTransaction {
                ordem += "2 entrou"
                val atual = requireNotNull(db.dao().client("contador")).name.toInt()
                db.dao().saveClient(ClientEntity("contador", (atual + 1).toString(), ""))
            }
        }
        primeira.await()
        segunda.await()
        assertEquals(listOf("1 entrou", "1 saiu", "2 entrou"), ordem)
        assertEquals("2", db.dao().client("contador")?.name)
    }

    suspend fun canceladaNoMeioDesfaz(db: AppDatabase) = coroutineScope {
        val dentro = CompletableDeferred<Unit>()
        var depoisDoCommit = false
        val trabalho = launch {
            db.runCommittedTransaction<Unit>(needsPostCommit = { true }, postCommit = { depoisDoCommit = true }) {
                db.dao().saveClient(ClientEntity("cancelada", "Cancelada", ""))
                dentro.complete(Unit)
                awaitCancellation()
            }
        }
        dentro.await()
        trabalho.cancelAndJoin()
        assertNull(db.dao().client("cancelada"))
        assertEquals(false, depoisDoCommit)
    }

    /** Cancelamento que chega com o bloco já terminando: grava e roda o pós-commit (é o que o `runCommittedTransaction` supõe). */
    suspend fun canceladaNoFimGravaERodaOPosCommit(db: AppDatabase) = coroutineScope {
        var depoisDoCommit = false
        var seguiuDepois = false
        lateinit var trabalho: Job
        trabalho = launch {
            try {
                db.runCommittedTransaction<Unit>(needsPostCommit = { true }, postCommit = { depoisDoCommit = true }) {
                    db.dao().saveClient(ClientEntity("no-fim", "No fim", ""))
                    trabalho.cancel()
                }
                seguiuDepois = true
            } catch (cancelada: CancellationException) {
                throw cancelada
            }
        }
        trabalho.join()
        assertNotNull(db.dao().client("no-fim"))
        assertTrue(depoisDoCommit)
        assertEquals(false, seguiuDepois)
    }

    /** A chave estrangeira do lembrete continua valendo (não há lembrete de horário que não existe). */
    suspend fun chaveEstrangeiraVale(db: AppDatabase) {
        val erro = runCatching { db.dao().insertReminder(ReminderEntity("r", "nao-existe", 1, "PENDING", "chave")) }
        assertTrue("o banco aceitou um lembrete órfão", erro.isFailure)
    }
}
