package com.barberflow.app.messaging

import android.content.BroadcastReceiver
import android.os.Bundle
import androidx.room.RoomDatabase
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.OutboxEntity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** O botão "Já atendi, devolver ao robô" quando o banco demora e o prazo do Android acaba no meio da gravação. */
class DevolverComBancoOcupadoTest : BarberWaitingTestBase() {
    private val nothingDone = "nada foi feito"
    private val held = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val depth = ThreadLocal.withInitial { 0 }

    /** Este fio está na gravação que devolve a conversa: o Room também abre transações próprias, em outro fio, depois de cada gravação. */
    private val returning = ThreadLocal.withInitial { false }

    /** Qual comando do banco fica preso: recebe o texto e quantas transações estão abertas naquele fio. */
    @Volatile private var holdAt: ((String, Int) -> Boolean)? = null

    override fun prepare(builder: RoomDatabase.Builder<AppDatabase>) {
        builder.setQueryCallback(
            RoomDatabase.QueryCallback { sql, _ ->
                if (sql.startsWith("BEGIN")) depth.set(depth.get()!! + 1)
                if (sql == "END TRANSACTION") depth.set(depth.get()!! - 1)
                if (sql.startsWith(DELETE_SESSION)) returning.set(true)
                if (depth.get() == 0) returning.set(false)
                if (holdAt?.invoke(sql, depth.get()!!) == true) {
                    holdAt = null
                    held.countDown()
                    release.await(20, TimeUnit.SECONDS)
                }
            },
            Executor { it.run() },
        )
    }

    @After fun resetReceiver() {
        release.countDown()
        ReturnToRobotReceiver.resetForTest()
    }

    /** Um toque entregue como o Android entrega; o que volta termina quando o aplicativo responde a ele. */
    private fun tap(): Future<*> {
        val pending = ReflectionHelpers.callStaticMethod<BroadcastReceiver.PendingResult>(
            ShadowBroadcastPendingResult::class.java, "create",
            ClassParameter.from(Int::class.javaPrimitiveType, 0), ClassParameter.from(String::class.java, null),
            ClassParameter.from(Bundle::class.java, null), ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        val receiver = ReturnToRobotReceiver()
        ReflectionHelpers.callInstanceMethod<Any?>(
            receiver, "setPendingResult", ClassParameter.from(BroadcastReceiver.PendingResult::class.java, pending),
        )
        receiver.onReceive(context, ReturnToRobotReceiver.intentFor(context, chat))
        return ReflectionHelpers.callInstanceMethod(Shadow.extract(pending), "getFuture")
    }

    /** Toca no botão com 1,5 s para gravar (o Android é respondido aos 8 s), prende o banco em [at] e só solta depois que o prazo acabou e o Android foi avisado. */
    private fun tapWhileTheDatabaseIsHeld(at: (String, Int) -> Boolean) {
        runBlocking {
            clientSays("ask", "atendente", 0)
            db.dao().enqueue(OutboxEntity("reply:c1", chat, "Horário confirmado", "confirm:c1|a:apt1"))
        }
        assertNotNull(posted())
        val clockCalls = AtomicInteger()
        ReturnToRobotReceiver.elapsedClock = { if (clockCalls.getAndIncrement() == 0) 0L else 6_500L }
        ReturnToRobotReceiver.databaseProvider = { db }
        lateinit var work: Thread
        ReturnToRobotReceiver.background = { task -> work = Thread(task).apply { start() } }
        holdAt = at
        val answered = tap()
        assertTrue("o banco precisa prender a gravação", held.await(10, TimeUnit.SECONDS))
        // O Android encerra o aplicativo que não responde: o prazo vale mesmo com o banco ainda preso.
        answered.get(15, TimeUnit.SECONDS)
        Thread.sleep(300)
        release.countDown()
        work.join(10_000)
        assertFalse(work.isAlive)
        // A gravação solta (sem o conserto ela termina depois) já acabou quando esta, atrás dela na fila do banco, roda.
        runBlocking { db.runCommittedTransaction<Unit>({ false }, {}) { } }
    }

    private fun logged(text: String) = ShadowLog.getLogsForTag("ReturnToRobotReceiver").any { text in it.msg }

    @Test(timeout = 60_000)
    fun `devolvida depois do prazo tira o aviso, conta a confirmacao perdida e nao registra que nada foi feito`() {
        tapWhileTheDatabaseIsHeld { sql, open -> sql == "TRANSACTION SUCCESSFUL" && open == 1 && returning.get()!! }
        runBlocking {
            assertNull("a conversa foi devolvida", db.dao().conversation(chat))
            assertEquals("CANCELLED", db.dao().outboxMessage("reply:c1")?.state)
        }
        assertNull("o aviso de quem espera precisa sair", posted())
        assertTrue("o dono precisa saber da confirmação perdida", settings.isConfirmationWarningRecorded("reply:c1"))
        assertFalse("o registro não pode dizer que nada foi feito", logged(nothingDone))
    }

    @Test(timeout = 60_000)
    fun `segundo toque na fila atras de um banco preso tambem responde ao Android no prazo`() {
        runBlocking { clientSays("ask", "atendente", 0) }
        ReturnToRobotReceiver.databaseProvider = { db }
        // O trabalho de verdade tem um fio só: o segundo toque nem começa enquanto o primeiro espera o banco.
        holdAt = { sql, open -> sql == "TRANSACTION SUCCESSFUL" && open == 1 && returning.get()!! }
        val first = tap()
        assertTrue(held.await(10, TimeUnit.SECONDS))
        val second = tap()
        first.get(15, TimeUnit.SECONDS)
        second.get(5, TimeUnit.SECONDS)
        assertEquals("o banco ainda estava preso", 1L, release.count)
        // Os dois trabalhos acabam antes de o banco do teste fechar.
        release.countDown()
        val idle = CountDownLatch(1)
        ReturnToRobotReceiver.background(Runnable { idle.countDown() })
        assertTrue(idle.await(15, TimeUnit.SECONDS))
        assertNull("o primeiro toque devolveu", posted())
    }

    @Test(timeout = 60_000)
    fun `prazo que acaba antes de gravar deixa tudo como estava`() {
        tapWhileTheDatabaseIsHeld { sql, _ -> sql.startsWith(DELETE_SESSION) }
        runBlocking {
            assertEquals("HUMAN", db.dao().conversation(chat)?.step)
            assertEquals("PENDING", db.dao().outboxMessage("reply:c1")?.state)
        }
        assertNotNull("quem espera continua avisado", posted())
        assertFalse(settings.isConfirmationWarningRecorded("reply:c1"))
        assertTrue(logged(nothingDone))
    }

    private companion object {
        const val DELETE_SESSION = "DELETE FROM conversation_sessions WHERE conversationId"
    }
}
