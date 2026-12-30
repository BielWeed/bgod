package com.barberflow.app.messaging

import android.app.Notification
import android.app.Person
import android.database.MatrixCursor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.Step
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BookingStore
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ParsersOmpCoordinator0587Test : BarberWaitingTestBase() {

    private fun person(name: String? = null, key: String? = null, uri: String? = null): Person =
        Person.Builder().setName(name).setKey(key).setUri(uri).build()

    private fun messagingNotification(
        user: Person,
        messages: List<Notification.MessagingStyle.Message>,
        shortcutId: String? = "chat-0587",
    ): Notification {
        val style = Notification.MessagingStyle(user).setGroupConversation(false)
        messages.forEach { style.addMessage(it) }
        return Notification.Builder(RuntimeEnvironment.getApplication(), "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcutId)
            .setStyle(style)
            .build()
    }

    private fun wrapDbWithBotSettingsHook(
        delegate: SupportSQLiteDatabase,
        counter: AtomicInteger,
        overrideForCall: (Int) -> String?,
    ): SupportSQLiteDatabase = Proxy.newProxyInstance(
        SupportSQLiteDatabase::class.java.classLoader,
        arrayOf(SupportSQLiteDatabase::class.java),
    ) { _, method, args ->
        if (method.name == "query" && args != null && args.isNotEmpty()) {
            val sql = when (val first = args[0]) {
                is SupportSQLiteQuery -> first.sql
                is String -> first
                else -> null
            }?.lowercase(Locale.ROOT)
            if (sql != null && sql.contains("from bot_settings")) {
                val callIndex = counter.incrementAndGet()
                val overrideTimezone = overrideForCall(callIndex)
                if (overrideTimezone != null) {
                    return@newProxyInstance MatrixCursor(arrayOf("singleton", "paused", "timezone")).apply {
                        addRow(arrayOf<Any>(1, 0, overrideTimezone))
                    }
                }
            }
        }
        try {
            if (args == null) method.invoke(delegate) else method.invoke(delegate, *args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    } as SupportSQLiteDatabase

    private suspend fun withHookedCoordinatorDb(
        block: suspend (AppDatabase, AtomicInteger, ((Int) -> String?) -> Unit) -> Unit,
    ) {
        val counter = AtomicInteger(0)
        val hookRef = AtomicReference<(Int) -> String?>({ null })
        val hookedDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .openHelperFactory { config ->
                val delegate = FrameworkSQLiteOpenHelperFactory().create(config)
                Proxy.newProxyInstance(
                    SupportSQLiteOpenHelper::class.java.classLoader,
                    arrayOf(SupportSQLiteOpenHelper::class.java),
                ) { _, method, args ->
                    val result = try {
                        if (args == null) method.invoke(delegate) else method.invoke(delegate, *args)
                    } catch (e: InvocationTargetException) {
                        throw e.targetException ?: e
                    }
                    if ((method.name == "getWritableDatabase" || method.name == "getReadableDatabase") &&
                        result is SupportSQLiteDatabase
                    ) {
                        wrapDbWithBotSettingsHook(result, counter) { call -> hookRef.get()(call) }
                    } else {
                        result
                    }
                } as SupportSQLiteOpenHelper
            }
            .build()
        try {
            hookedDb.dao().saveSettings(BotSettingsEntity(paused = false, timezone = "America/Sao_Paulo"))
            hookedDb.dao().saveService(ServiceEntity("cut", "Corte", 30, 3500))
            hookedDb.dao().saveProfessional(ProfessionalEntity("barber", "João"))
            // Segundo barbeiro, sem expediente: com um so o robo nao pergunta com quem agendar.
            hookedDb.dao().saveProfessional(ProfessionalEntity("barber2", "Pedro"))
            hookedDb.dao().saveClient(ClientEntity("client", "Maria", "", source = null, nameConfirmed = true))
            hookedDb.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
            block(hookedDb, counter) { nextHook ->
                counter.set(0)
                hookRef.set(nextHook)
            }
        } finally {
            hookedDb.close()
        }
    }

    // ---------- 1. NotificationParser: key/uri acima de MAX_IDENTITY ou blank ----------

    @Test
    fun `legacy parser rejects non homonymous sender with oversized or blank identity`() {
        val self = person(name = "Barbearia Central", key = "self-key")
        val invalidCandidates = listOf(
            person(name = "Carlos", key = "k".repeat(1025)),
            person(name = "Carlos", uri = "tel:" + "1".repeat(1021)),
            person(name = "Carlos", uri = "name:" + "a".repeat(1024)),
            person(name = "Carlos", key = "   "),
            person(name = "Carlos", uri = "   "),
            person(name = "Carlos", key = "valid-key", uri = "tel:" + "1".repeat(1021)),
            person(name = "Carlos", key = "k".repeat(1025), uri = "tel:+5511999999999"),
        )
        for (candidate in invalidCandidates) {
            val notif = messagingNotification(
                user = self,
                messages = listOf(Notification.MessagingStyle.Message("Oi", 1_000L, candidate)),
            )
            assertNull(NotificationParser.parse("com.whatsapp.w4b", "k-invalid-id", notif, 2_000L))
        }

        // Controle positivo: limites exatos de MAX_IDENTITY (1024) e remetente anonimo real continuam aceitos.
        val validCandidates = listOf(
            person(name = "Carlos", key = "k".repeat(1024)),
            person(name = "Carlos", uri = "tel:" + "1".repeat(1020)),
            person(name = "Carlos"),
        )
        for (candidate in validCandidates) {
            val notif = messagingNotification(
                user = self,
                messages = listOf(Notification.MessagingStyle.Message("Oi", 1_000L, candidate)),
            )
            assertNotNull(NotificationParser.parse("com.whatsapp.w4b", "k-valid-id", notif, 2_000L))
        }
    }

    @Test
    fun `legacy parser rejects whole batch when earlier non homonymous message has oversized identity`() {
        val self = person(name = "Barbearia Central", key = "self-key")
        val validClient = person(name = "Carlos", key = "client-key")
        val badEarlierList = listOf(
            person(name = "Carlos", key = "k".repeat(1025)),
            person(name = "Carlos", uri = "tel:" + "1".repeat(1021)),
            person(name = "Carlos", uri = "name:" + "a".repeat(1024)),
        )
        for (badEarlier in badEarlierList) {
            val notif = messagingNotification(
                user = self,
                messages = listOf(
                    Notification.MessagingStyle.Message("Primeira", 1_000L, badEarlier),
                    Notification.MessagingStyle.Message("Segunda", 2_000L, validClient),
                ),
            )
            assertNull(NotificationParser.parse("com.whatsapp.w4b", "k-bad-earlier", notif, 3_000L))
        }
    }

    // ---------- 2. PersistentConversationCoordinator: leitura unica de businessZone() ----------

    @Test
    fun `coordinator reads businessZone once on appointments invalid input even if timezone flips`() = runBlocking {
        withHookedCoordinatorDb { hookedDb, counter, setHook ->
            val start = clock + 60 * 60_000L
            assertTrue(
                BookingStore(hookedDb).reserve(
                    AppointmentEntity("appt-1", "client", "barber", "cut", start, start + 30 * 60_000L, "CONFIRMED"),
                ),
            )
            val coordinator = PersistentConversationCoordinator(hookedDb, pauseGate = { false })
            coordinator.process("ap-1", "chat-ap", "client", "agendamentos", clock)

            setHook { call -> if (call == 1) null else "Not/AZone" }
            val result = coordinator.process("ap-2", "chat-ap", "client", "texto invalido", clock)

            assertEquals(1, counter.get())
            assertEquals(Step.SERVICE, result.session.step)
            assertFalse(result.reply.orEmpty().contains("Não consegui consultar os horários agora."))
        }
    }

    @Test
    fun `coordinator preserves review step when first businessZone read is invalid even if next read is valid`() = runBlocking {
        withHookedCoordinatorDb { hookedDb, counter, setHook ->
            val coordinator = PersistentConversationCoordinator(hookedDb, pauseGate = { false })
            coordinator.process("tz-1", "chat-tz", "client", "oi", clock)
            coordinator.process("tz-2", "chat-tz", "client", "1", clock)
            coordinator.process("tz-3", "chat-tz", "client", "1", clock)
            coordinator.process("tz-4", "chat-tz", "client", "1", clock)
            coordinator.process("tz-5", "chat-tz", "client", "1", clock)
            val review = coordinator.process("tz-6", "chat-tz", "client", "1", clock)
            assertEquals(Step.REVIEW, review.session.step)

            setHook { call -> if (call == 1) "Not/AZone" else "America/Sao_Paulo" }
            val confirmed = coordinator.process("tz-7", "chat-tz", "client", "1", clock)

            assertEquals(1, counter.get())
            assertEquals(Step.REVIEW, confirmed.session.step)
            assertTrue(confirmed.reply.orEmpty().contains("Não consegui consultar os horários agora."))
            assertTrue(hookedDb.dao().appointments().first().isEmpty())
        }
    }

    @Test
    fun `coordinator reschedule confirm preserves review step when first businessZone read is invalid`() = runBlocking {
        withHookedCoordinatorDb { hookedDb, counter, setHook ->
            val originalStart = clock + 60 * 60_000L
            assertTrue(
                BookingStore(hookedDb).reserve(
                    AppointmentEntity("orig", "client", "barber", "cut", originalStart, originalStart + 30 * 60_000L, "CONFIRMED"),
                ),
            )
            val coordinator = PersistentConversationCoordinator(hookedDb, pauseGate = { false })
            coordinator.process("rs-1", "chat-rs", "client", "agendamentos", clock)
            coordinator.process("rs-2", "chat-rs", "client", "1", clock)
            coordinator.process("rs-3", "chat-rs", "client", "1", clock)
            coordinator.process("rs-4", "chat-rs", "client", "1", clock)
            val review = coordinator.process("rs-5", "chat-rs", "client", "1", clock)
            assertEquals(Step.REVIEW, review.session.step)

            setHook { call -> if (call == 1) "Not/AZone" else "America/Sao_Paulo" }
            val confirmed = coordinator.process("rs-6", "chat-rs", "client", "1", clock)

            assertEquals(1, counter.get())
            assertEquals(Step.REVIEW, confirmed.session.step)
            assertTrue(confirmed.reply.orEmpty().contains("Não consegui consultar os horários agora."))
            assertEquals(originalStart, hookedDb.dao().appointment("orig")!!.startsAtEpochMs)
        }
    }

    @Test
    fun `coordinator undelivered review uses initial zone even if subsequent timezone reads fail`() = runBlocking {
        withHookedCoordinatorDb { hookedDb, _, setHook ->
            val coordinator = PersistentConversationCoordinator(hookedDb, operational = true, pauseGate = { false })
            coordinator.process("ud-1", "chat-ud", "client", "oi", clock)
            coordinator.process("ud-2", "chat-ud", "client", "1", clock)
            coordinator.process("ud-3", "chat-ud", "client", "1", clock)
            coordinator.process("ud-4", "chat-ud", "client", "1", clock)
            coordinator.process("ud-5", "chat-ud", "client", "1", clock)
            val review = coordinator.process("ud-6", "chat-ud", "client", "1", clock)
            assertEquals(Step.REVIEW, review.session.step)

            hookedDb.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = 'FAILED' WHERE conversationId = 'chat-ud'")
            setHook { call -> if (call == 1) null else "Not/AZone" }

            val next = coordinator.process(
                "ud-7",
                "chat-ud",
                "client",
                "oi",
                clock,
                preservePendingPrompt = true,
            )
            assertEquals(Step.REVIEW, next.session.step)
            assertFalse(next.reply.orEmpty().contains("Não consegui consultar os horários agora."))
        }
    }

    // ---------- 3. OperationalMessageProcessor: limpeza de observedLeftWaiting ----------

    @Test(timeout = 30_000)
    fun `runObserveWithLabelBlockDelivery clears observedLeftWaiting on normal exit`() = runBlocking {
        val leftWaitingSeen = CopyOnWriteArrayList<String>()
        val observedLeft = mutableListOf(chat)
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
            onOwnerNotice = { notice ->
                leftWaitingSeen += (notice as OwnerNotice.LeftWaiting).conversationId
            },
        )
        processor.runObserveWithLabelBlockDelivery(
            observe = { },
            observedLeftWaiting = observedLeft,
            labelBlockedClientId = { null },
            labelBlockedConfirmations = { emptyList() },
        )
        assertEquals(listOf(chat), leftWaitingSeen.toList())
        assertTrue(observedLeft.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `runObserveWithLabelBlockDelivery clears observedLeftWaiting when observe throws runtime exception`() = runBlocking {
        val leftWaitingSeen = CopyOnWriteArrayList<String>()
        val observedLeft = mutableListOf<String>()
        val boom = IllegalStateException("obs-runtime-boom")
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
            onOwnerNotice = { notice ->
                leftWaitingSeen += (notice as OwnerNotice.LeftWaiting).conversationId
            },
        )
        val caught = try {
            processor.runObserveWithLabelBlockDelivery(
                observe = {
                    observedLeft += chat
                    throw boom
                },
                observedLeftWaiting = observedLeft,
                labelBlockedClientId = { null },
                labelBlockedConfirmations = { emptyList() },
            )
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertSame(boom, caught)
        assertTrue(leftWaitingSeen.isEmpty())
        assertTrue(observedLeft.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `runObserveWithLabelBlockDelivery clears observedLeftWaiting on observe cancellation`() = runBlocking {
        val leftWaitingSeen = CopyOnWriteArrayList<String>()
        val observedLeft = mutableListOf<String>()
        val cancel = CancellationException("obs-cancel-0587")
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
            onOwnerNotice = { notice ->
                leftWaitingSeen += (notice as OwnerNotice.LeftWaiting).conversationId
            },
        )
        val caught = try {
            processor.runObserveWithLabelBlockDelivery(
                observe = {
                    observedLeft += chat
                    throw cancel
                },
                observedLeftWaiting = observedLeft,
                labelBlockedClientId = { null },
                labelBlockedConfirmations = { emptyList() },
            )
            null
        } catch (e: CancellationException) {
            e
        }
        assertSame(cancel, caught)
        assertEquals(listOf(chat), leftWaitingSeen.toList())
        assertTrue(observedLeft.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `runObserveWithLabelBlockDelivery clears observedLeftWaiting when blocked lookup throws`() = runBlocking {
        val observedLeft = mutableListOf<String>()
        val boom = IllegalStateException("blocked-lookup-boom")
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = gated,
            enabled = { !settings.paused },
            now = { t },
            settings = settings,
        )
        val caught = try {
            processor.runObserveWithLabelBlockDelivery(
                observe = { observedLeft += chat },
                observedLeftWaiting = observedLeft,
                labelBlockedClientId = { null },
                labelBlockedConfirmations = { throw boom },
            )
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertSame(boom, caught)
        assertTrue(observedLeft.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `concurrent runObserveWithLabelBlockDelivery keeps separate observedLeftWaiting lists isolated`() = runBlocking {
        withTimeout(15_000) {
            val otherChat = "wa:" + "b".repeat(64)
            val leftWaitingSeen = CopyOnWriteArrayList<String>()
            val listA = mutableListOf<String>()
            val listB = mutableListOf<String>()
            val enteredA = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            val boomB = IllegalStateException("obs-b-boom")
            val processor = OperationalMessageProcessor(
                db = db,
                adapter = gated,
                enabled = { !settings.paused },
                now = { t },
                settings = settings,
                onOwnerNotice = { notice ->
                    leftWaitingSeen += (notice as OwnerNotice.LeftWaiting).conversationId
                },
            )
            val jobA = async(Dispatchers.IO) {
                processor.runObserveWithLabelBlockDelivery(
                    observe = {
                        listA += chat
                        enteredA.complete(Unit)
                        releaseA.await()
                    },
                    observedLeftWaiting = listA,
                    labelBlockedClientId = { null },
                    labelBlockedConfirmations = { emptyList() },
                )
            }
            enteredA.await()
            val caughtB = try {
                processor.runObserveWithLabelBlockDelivery(
                    observe = {
                        listB += otherChat
                        throw boomB
                    },
                    observedLeftWaiting = listB,
                    labelBlockedClientId = { null },
                    labelBlockedConfirmations = { emptyList() },
                )
                null
            } catch (e: IllegalStateException) {
                e
            }
            assertSame(boomB, caughtB)
            assertTrue(listB.isEmpty())
            assertEquals(listOf(chat), listA.toList())

            releaseA.complete(Unit)
            jobA.await()
            assertTrue(listA.isEmpty())
            assertEquals(listOf(chat), leftWaitingSeen.toList())
        }
    }
}
