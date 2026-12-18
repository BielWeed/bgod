package com.barberflow.app.messaging

import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.ServiceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** numero digitado do menu que ESTA na tela, com o menu reconstruido ainda na fila. */
class MenuRebuildRaceTest : BarberWaitingTestBase() {
    @Test fun `added service - number typed from the menu on screen keeps the service the client saw`() = runBlocking {
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500))
        clientSays("r1", "oi", 0)
        clientSays("r2", "1", 1)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Barba"))
        db.dao().saveService(ServiceEntity("acab", "Acabamento", 10, 1000))
        t = clock + 2 * 60_000L
        proc().process(batch(event("r3", "barba", t - 1), event("r4", "1", t)))
        val session = db.dao().conversation(chat)
        assertEquals("o cliente viu 1 = Barba", "beard", session?.service)
    }

    @Test fun `deactivated service - number typed from the menu on screen is never silently remapped`() = runBlocking {
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500))
        clientSays("d1", "oi", 0)
        clientSays("d2", "1", 1)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Barba"))
        db.dao().saveService(ServiceEntity("beard", "Barba", 20, 2500, active = false))
        t = clock + 2 * 60_000L
        proc().process(batch(event("d3", "barba", t - 1), event("d4", "1", t)))
        val session = db.dao().conversation(chat)
        assertTrue("nao pode virar Corte calado: ${sent().last()}", session?.service != "cut" || sent().last().contains("mudou"))
    }

    @Test fun `update day - name typed after a 0_5_11 question with a pending retry is accepted`() = runBlocking {
        val fresh = "wa:" + "f".repeat(64)
        bindings.observe(fresh, "Visitante", clock)
        clientSays("u1", "Oi", 0, fresh)
        assertTrue(sent().last().contains("qual é o seu *nome*"))
        // Linha como a 0.5.11 gravava: chave reply:<evento>, sem o prefixo askname:.
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET deduplicationKey='reply:u1' WHERE id='reply:u1'")
        db.dao().enqueue(OutboxEntity("reply:u2", fresh, "Me manda só o seu nome", "reply:u2", attempts = 1))
        t = clock + 60_000L
        proc().process(batch(event("u3", "Maria", t), chatId = fresh))
        val clientId = requireNotNull(bindings.get(fresh)?.clientId)
        val client = requireNotNull(db.dao().client(clientId))
        assertTrue("Maria deveria ser aceita", client.nameConfirmed)
    }
}
