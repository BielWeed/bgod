package com.barberflow.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.HistoryDataFlows
import com.barberflow.app.OperationalApp
import com.barberflow.app.OperationalDataFlows
import com.barberflow.app.OperationsHistoryPanel
import com.barberflow.app.resolveHistoryZone
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.AuditEventEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ReminderEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.scopedReminderRequestKey
import com.barberflow.app.diagnostics.DiagnosticOutboxCounts
import com.barberflow.app.hasClientsFlow
import com.barberflow.app.history.buildHistoryScreenModel
import com.barberflow.app.history.collectHistoryReferencedAppointmentIds
import com.barberflow.app.history.collectHistoryReferencedClientIds
import com.barberflow.app.screens.OUTBOX_FLOW_RETRY_DELAY_MS
import com.barberflow.app.screens.combineInstallationHealth
import com.barberflow.app.screens.outboxCountsResilientFlow
import com.barberflow.app.screens.readDeviceHealthSnapshot
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.theme.BarberTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import org.robolectric.shadows.ShadowDialog

/**
 * Cobertura da Onda B (`porte-0582-ui-reativa`):
 * - `OperationalDataFlows.from(db).conversations()` restrito a `step = 'HUMAN'`;
 * - `HistoryPresentation`: helpers de IDs referenciados e equivalência com `buildHistoryScreenModel`;
 * - `HistoryDataFlows.from(db).loadScoped`: fatia > 500 IDs, escopo mínimo e reatividade;
 * - `OperationsHistoryPanel`: `HistoryErrorCard` em erro, propagação de `CancellationException`;
 * - `OnboardingPanel.hasClientsFlow`: `SELECT 1 FROM clients LIMIT 1` sem `SELECT *`;
 * - `InstalacaoScreen`: `combineInstallationHealth` e `outboxCountsResilientFlow`;
 * - `AlertDialog`s de `OperationsHistoryPanel` e `BarbeariaScreen` em `w320dp` com `fontScale = 2.0f`.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class UiReativa0582Test : ShellHarness() {

    override val semAnimacao = true

    private fun seedBasicCatalog(nowMs: Long = System.currentTimeMillis()) = runBlocking {
        val dao = db.dao()
        dao.saveService(ServiceEntity("s1", "Corte", 30, 4_000L, active = true))
        dao.saveProfessional(ProfessionalEntity("p1", "Lucas", active = true))
        dao.saveClient(ClientEntity("c1", "Mateus", "5511999990001"))
        val start = nowMs + 3_600_000L
        dao.insertAppointment(
            AppointmentEntity("a1", "c1", "p1", "s1", start, start + 1_800_000L, "CONFIRMED", 4_000L),
        )
        dao.insertReminder(
            ReminderEntity(
                id = "r1",
                appointmentId = "a1",
                dueAtEpochMs = start - 900_000L,
                status = "PENDING",
                requestKey = scopedReminderRequestKey("rk-1", "c1", start),
                appointmentStartsAtEpochMs = start,
            ),
        )
    }

    private fun findButtonNode(activity: ShellTestActivity, label: String): SemanticsNode? {
        return roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            val role = node.config.getOrNull(SemanticsProperties.Role)
            val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
            role == Role.Button && text == label && node.config.getOrNull(SemanticsActions.OnClick) != null
        }
    }

    private fun assertButtonMinHeightDp(activity: ShellTestActivity, label: String, minDp: Float = 47.5f) {
        val node = findButtonNode(activity, label)
            ?: error("Botão '$label' não encontrado. Textos visíveis: ${texts(activity)}")
        val heightDp = node.boundsInRoot.height / activity.resources.displayMetrics.density
        assertTrue(
            "Botão '$label' tem altura ${heightDp}dp (< ${minDp}dp) em w320dp 2,0x",
            heightDp >= minDp,
        )
    }

    private fun clickFirstSwitch(activity: ShellTestActivity) {
        val toggle = roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Role) == Role.Switch &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        } ?: error("Switch não encontrado. Textos visíveis: ${texts(activity)}")
        toggle.config[SemanticsActions.OnClick].action?.invoke()
        settle()
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun settleComponent(activity: ComponentActivity) {
        var i = 0
        while (i < 4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val windows = listOf(activity.window.decorView) +
                ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
            windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
            i++
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun componentTexts(activity: ComponentActivity): List<String> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun clickComponentButton(activity: ComponentActivity, label: String) {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        val button = windows.asReversed()
            .mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
            .flatMap { it.walk().toList() }
            .firstOrNull { node ->
                val role = node.config.getOrNull(SemanticsProperties.Role)
                val text = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
                role == Role.Button && text == label && node.config.getOrNull(SemanticsActions.OnClick) != null
            } ?: error("Botão '$label' não encontrado. Textos visíveis: ${componentTexts(activity)}")
        button.config[SemanticsActions.OnClick].action?.invoke()
        settleComponent(activity)
    }

    @Test
    fun `operationalDataFlows conversations returns only HUMAN ordered by updatedAt desc and id`() = runBlocking {
        val dao = db.dao()
        dao.saveConversation(
            ConversationSessionEntity("conv-service", "c1", "SERVICE", null, null, null, null, false, 9_000L, "k1"),
        )
        dao.saveConversation(
            ConversationSessionEntity("conv-human-b", "c1", "HUMAN", null, null, null, null, false, 5_000L, "k2"),
        )
        dao.saveConversation(
            ConversationSessionEntity("conv-human-a", "c1", "HUMAN", null, null, null, null, false, 5_000L, "k3"),
        )
        dao.saveConversation(
            ConversationSessionEntity("conv-human-new", "c1", "HUMAN", null, null, null, null, false, 8_000L, "k4"),
        )

        val rows = OperationalDataFlows.from(db).conversations().first()
        assertEquals(listOf("conv-human-new", "conv-human-a", "conv-human-b"), rows.map { it.conversationId })
    }

    @Test
    fun `history referenced id helpers handle empty, overrides and missing appointment`() {
        val now = 1_760_000_000_000L
        assertTrue(collectHistoryReferencedAppointmentIds(emptyList(), emptyList()).isEmpty())
        assertTrue(collectHistoryReferencedClientIds(emptyList(), emptyList(), emptyMap(), emptyList()).isEmpty())

        val future = AppointmentEntity("a-future", "c-future", "p1", "s1", now + 60_000L, now + 120_000L, "CONFIRMED")
        val past = AppointmentEntity("a-past", "c-past", "p1", "s1", now - 120_000L, now - 60_000L, "CANCELLED")
        val reminder = ReminderEntity(
            id = "r1",
            appointmentId = "a-past",
            dueAtEpochMs = now - 30_000L,
            status = "PENDING",
            requestKey = scopedReminderRequestKey("rk", "c-override", past.startsAtEpochMs),
            appointmentStartsAtEpochMs = past.startsAtEpochMs,
        )
        val eventWithBooking = AuditEventEntity("e1", "CANCELLED", "a-past", now - 10_000L)
        val eventWithoutBooking = AuditEventEntity("e2", "BOOKED", null, now - 5_000L)

        val neededAppointments = collectHistoryReferencedAppointmentIds(listOf(reminder), listOf(eventWithBooking, eventWithoutBooking))
        assertEquals(setOf("a-past"), neededAppointments)

        val neededClients = collectHistoryReferencedClientIds(
            visibleReminders = listOf(reminder),
            visibleEvents = listOf(eventWithBooking, eventWithoutBooking),
            appointmentsById = mapOf("a-past" to past),
            futureAppointments = listOf(future),
        )
        assertEquals(setOf("c-future", "c-override", "c-past"), neededClients)
    }

    @Test
    fun `buildHistoryScreenModel matches scoped appointments and clients including overrides`() {
        val now = 1_760_000_000_000L
        val zone = ZoneId.of("America/Sao_Paulo")
        val future = AppointmentEntity("a1", "c1", "p1", "s1", now + 3_600_000L, now + 5_400_000L, "CONFIRMED")
        val past = AppointmentEntity("a2", "c2", "p1", "s1", now - 7_200_000L, now - 5_400_000L, "CANCELLED")
        val unreferenced = AppointmentEntity("a3", "c3", "p1", "s1", now - 14_400_000L, now - 12_600_000L, "CANCELLED")
        val clients = listOf(
            ClientEntity("c1", "Lucas", "11999990001"),
            ClientEntity("c2", "Rafael", "11999990002"),
            ClientEntity("c3", "Ignored", "11999990003"),
            ClientEntity("c4", "Override", "11999990004"),
        )
        val reminders = listOf(
            ReminderEntity(
                id = "r1",
                appointmentId = "a2",
                dueAtEpochMs = now - 60_000L,
                status = "PENDING",
                requestKey = scopedReminderRequestKey("rk-over", "c4", past.startsAtEpochMs),
                appointmentStartsAtEpochMs = past.startsAtEpochMs,
            ),
        )
        val events = listOf(
            AuditEventEntity("e1", "CANCELLED", "a2", now - 30_000L),
        )

        val full = buildHistoryScreenModel(listOf(future, past, unreferenced), reminders, events, clients, now, zone)
        val scoped = buildHistoryScreenModel(
            appointments = listOf(future, past),
            reminders = reminders,
            audit = events,
            clients = listOf(clients[0], clients[1], clients[3]),
            nowEpochMs = now,
            zone = zone,
        )
        assertEquals(full, scoped)
        assertEquals("Override", scoped.reminders.single().clientName)
        assertEquals("Rafael", scoped.events.single().clientName)
        assertEquals(listOf("a1"), scoped.futureBookings.map { it.appointmentId })
    }

    @Test
    fun `historyDataFlows loadScoped chunks over 500 ids and excludes unreferenced rows`() = runBlocking {
        val dao = db.dao()
        val now = 1_760_000_000_000L
        dao.saveService(ServiceEntity("s1", "Corte", 30, 4_000L))
        dao.saveProfessional(ProfessionalEntity("p1", "Barbeiro"))
        dao.saveClient(ClientEntity("c-unused", "Nao Usado", "11900000000"))
        val total = 550
        val events = ArrayList<AuditEventEntity>(total)
        val reminders = ArrayList<ReminderEntity>(total)
        var i = 0
        while (i < total) {
            val cid = "c-$i"
            val aid = "a-$i"
            val starts = now - (i + 1) * 60_000L
            dao.saveClient(ClientEntity(cid, "Cliente $i", "11999${i.toString().padStart(6, '0')}"))
            dao.insertAppointment(AppointmentEntity(aid, cid, "p1", "s1", starts, starts + 1_800_000L, "CANCELLED"))
            if (i < 100) {
                reminders.add(
                    ReminderEntity("r-$i", aid, starts - 300_000L, "DONE", "rk-bulk-$i", starts),
                )
            }
            events.add(AuditEventEntity("e-$i", "CANCELLED", aid, now - i * 1_000L))
            i++
        }
        dao.insertAppointment(
            AppointmentEntity("a-unused", "c-unused", "p1", "s1", now - 99_999_999L, now - 99_000_000L, "CANCELLED"),
        )
        val flows = HistoryDataFlows.from(db)
        val loadScoped = requireNotNull(flows.loadScoped)
        val (appointments, clients) = loadScoped(reminders, events, now)

        assertTrue("Agendamento futuro/referenciado precisa estar presente", appointments.any { it.id == "a-0" })
        assertFalse("Agendamento passado não referenciado não deve carregar", appointments.any { it.id == "a-unused" })
        assertFalse("Cliente não referenciado não deve carregar", clients.any { it.id == "c-unused" })
        assertEquals(100, appointments.size)
        assertEquals(100, clients.size)

        // Acima de 500 IDs diretos via BarberDao (chunked(500) sem estourar SQL variables)
        val allIds = (0 until total).map { "a-$it" }
        val allClientIds = (0 until total).map { "c-$it" }
        assertEquals(total, dao.appointmentsByIds(allIds).size)
        assertEquals(total, dao.clientsByIds(allClientIds).size)
    }

    @Test
    fun `operationsHistoryPanel shows error card when loadScoped throws exception and retries`() {
        val attempts = AtomicInteger(0)
        val flows = HistoryDataFlows(
            appointments = { flowOf(emptyList()) },
            displayReminders = { flowOf(emptyList()) },
            auditEvents = { flowOf(emptyList()) },
            clients = { flowOf(emptyList()) },
            settings = { flowOf(BotSettingsEntity(paused = true)) },
            tableInvalidations = { flowOf(Unit) },
            loadScoped = { _, _, _ ->
                if (attempts.incrementAndGet() == 1) error("falha simulada")
                emptyList<AppointmentEntity>() to emptyList()
            },
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                BarberTheme {
                    OperationsHistoryPanel(db = db, dataFlows = flows)
                }
            }
            settleComponent(activity)
            val texts1 = componentTexts(activity)
            assertTrue("Deve mostrar cartão de erro: $texts1", texts1.any { it.contains("Não deu para ler os lembretes") })
            assertTrue("Deve mostrar botão Tentar de novo: $texts1", texts1.contains("Tentar de novo"))
            assertEquals(1, attempts.get())
            clickComponentButton(activity, "Tentar de novo")
            assertEquals(2, attempts.get())
            val texts2 = componentTexts(activity)
            assertFalse("Cartão de erro deve sumir após retry com sucesso: $texts2", texts2.any { it.contains("Não deu para ler os lembretes") })
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test
    fun `operationsHistoryPanel propagates CancellationException without showing error card`() {
        val flows = HistoryDataFlows(
            appointments = { flowOf(emptyList()) },
            displayReminders = { flowOf(emptyList()) },
            auditEvents = { flowOf(emptyList()) },
            clients = { flowOf(emptyList()) },
            settings = { flowOf(BotSettingsEntity(paused = true)) },
            tableInvalidations = { flowOf(Unit) },
            loadScoped = { _, _, _ -> throw CancellationException("cancelado") },
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                BarberTheme {
                    OperationsHistoryPanel(db = db, dataFlows = flows)
                }
            }
            settleComponent(activity)
            val texts = componentTexts(activity)
            assertFalse("CancellationException não deve virar cartão de erro: $texts", texts.any { it.contains("Não deu para ler os lembretes") })
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test
    fun `hasClientsFlow uses SELECT 1 LIMIT 1 and tracks insert and delete`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val queries = CopyOnWriteArrayList<String>()
        val observedDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback({ sql, _ -> queries.add(sql) }, Executor { it.run() })
            .build()
        try {
            val emissions = Channel<Boolean>(Channel.UNLIMITED)
            val collector = launch {
                hasClientsFlow(observedDb).collect { emissions.send(it) }
            }
            try {
                assertFalse(withTimeout(5_000L) { emissions.receive() })
                observedDb.dao().saveClient(ClientEntity("c1", "Diego", "11999990001"))
                assertTrue(withTimeout(5_000L) { emissions.receive() })
                observedDb.openHelper.writableDatabase.execSQL("DELETE FROM clients WHERE id = 'c1'")
                observedDb.invalidationTracker.refreshVersionsAsync()
                assertFalse(withTimeout(5_000L) { emissions.receive() })
            } finally {
                collector.cancelAndJoin()
            }

            assertTrue(
                "Esperava consulta leve SELECT 1 FROM clients LIMIT 1, viu: $queries",
                queries.any { it.contains("SELECT 1 FROM clients LIMIT 1", ignoreCase = true) },
            )
            assertFalse(
                "Não deve executar SELECT * FROM clients: $queries",
                queries.any { it.contains("SELECT * FROM clients", ignoreCase = true) },
            )
        } finally {
            observedDb.close()
        }
    }

    @Test
    fun `readDeviceHealthSnapshot returns null batteryRestricted when PowerManager throws without failing`() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val throwingContext = object : ContextWrapper(base) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.POWER_SERVICE) throw SecurityException("bloqueado") else super.getSystemService(name)
        }
        val snapshot = readDeviceHealthSnapshot(throwingContext)
        assertNull(snapshot.batteryRestricted)
        assertEquals(0, snapshot.dismissedConfirmations)
        val combined = combineInstallationHealth(
            outboxLoaded = true,
            outbox = DiagnosticOutboxCounts(pending = 0L, sent = 1L, failed = 0L, uncertain = 0L, cancelled = 0L, unknown = 0L),
            outboxFailed = false,
            deviceLoaded = true,
            batteryRestricted = snapshot.batteryRestricted,
            dismissedConfirmations = snapshot.dismissedConfirmations,
            deviceFailed = false,
        )
        assertFalse(combined.failed)
        assertNull(combined.batteryRestricted)
        assertEquals(1L, combined.outbox?.sent)
        assertEquals(3_000L, OUTBOX_FLOW_RETRY_DELAY_MS)
    }

    @Test
    fun `combineInstallationHealth keeps CHECKING until both sources load and surfaces failure`() {
        val counts = DiagnosticOutboxCounts(pending = 1, sent = 2, failed = 0, uncertain = 0, cancelled = 0, unknown = 0)
        val loadingOutbox = combineInstallationHealth(
            outboxLoaded = false,
            outbox = null,
            outboxFailed = false,
            deviceLoaded = true,
            batteryRestricted = false,
            dismissedConfirmations = 0,
            deviceFailed = false,
        )
        assertNull(loadingOutbox.outbox)
        assertFalse(loadingOutbox.failed)

        val loadingDevice = combineInstallationHealth(
            outboxLoaded = true,
            outbox = counts,
            outboxFailed = false,
            deviceLoaded = false,
            batteryRestricted = null,
            dismissedConfirmations = 0,
            deviceFailed = false,
        )
        assertNull(loadingDevice.outbox)
        assertFalse(loadingDevice.failed)

        val ready = combineInstallationHealth(
            outboxLoaded = true,
            outbox = counts,
            outboxFailed = false,
            deviceLoaded = true,
            batteryRestricted = true,
            dismissedConfirmations = 2,
            deviceFailed = false,
        )
        assertEquals(counts, ready.outbox)
        assertEquals(true, ready.batteryRestricted)
        assertEquals(2, ready.dismissedConfirmations)
        assertFalse(ready.failed)

        val failed = combineInstallationHealth(
            outboxLoaded = true,
            outbox = counts,
            outboxFailed = true,
            deviceLoaded = true,
            batteryRestricted = false,
            dismissedConfirmations = 0,
            deviceFailed = false,
        )
        assertTrue(failed.failed)
        assertNull(failed.outbox)
    }

    @Test
    fun `outboxCountsResilientFlow retries on Exception and rethrows CancellationException and Error`() = runBlocking {
        val attempts = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val values = outboxCountsResilientFlow(
            sourceFactory = {
                flow {
                    if (attempts.incrementAndGet() == 1) {
                        error("erro transitorio")
                    }
                    emit(7)
                }
            },
            retryDelayMs = 1L,
            ioDispatcher = Dispatchers.Unconfined,
            onFailure = { failures.incrementAndGet() },
        ).take(1).toList()
        assertEquals(listOf(7), values)
        assertEquals(2, attempts.get())
        assertEquals(1, failures.get())

        try {
            outboxCountsResilientFlow<Int>(
                sourceFactory = { flow { throw CancellationException("parou") } },
                retryDelayMs = 1L,
                ioDispatcher = Dispatchers.Unconfined,
                onFailure = { fail("não deve chamar onFailure em cancelamento") },
            ).first()
            fail("Esperava CancellationException")
        } catch (_: CancellationException) {
            // esperado
        }

        try {
            outboxCountsResilientFlow<Int>(
                sourceFactory = { flow { throw AssertionError("fatal") } },
                retryDelayMs = 1L,
                ioDispatcher = Dispatchers.Unconfined,
                onFailure = { fail("não deve chamar onFailure em Error") },
            ).first()
            fail("Esperava AssertionError")
        } catch (_: AssertionError) {
            // esperado
        }
    }

    @Test
    fun `operationsHistoryPanel dialogs fit w320dp 2x with 48dp buttons`() {
        seedBasicCatalog()
        ShellTestActivity.fontScale = 2.0f
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.HISTORICO)))
        activity.shows("Escolher horário", "Cancelar")

        activity.click("Escolher horário")
        activity.shows("Fechar")
        assertButtonMinHeightDp(activity, "Fechar")
        activity.click("Fechar")
        activity.doesNotShow("Fechar")

        // Aguarda a janela de segurança rememberLugarDaLinha(1 -> 0) após fechar o diálogo (igual ScreenDefectsTest).
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ESPERA_MUDANCA_LUGAR_MS))
        settle()
        activity.click("Cancelar")
        activity.shows("Cancelar este lembrete?", "Cancelar lembrete", "Manter")
        assertButtonMinHeightDp(activity, "Cancelar lembrete")
        assertButtonMinHeightDp(activity, "Manter")
    }

    @Test
    fun `barbeariaScreen deactivate service dialog fits w320dp 2x with 48dp buttons`() {
        seedBasicCatalog()
        ShellTestActivity.fontScale = 2.0f
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
        activity.shows("Corte", "Lucas")

        activity.click("Corte")
        clickFirstSwitch(activity)
        activity.shows("Desativar serviço?", "Desativar", "Cancelar")
        assertButtonMinHeightDp(activity, "Desativar")
        assertButtonMinHeightDp(activity, "Cancelar")
        activity.click("Cancelar")
    }

    @Test
    fun `barbeariaScreen deactivate professional dialog fits w320dp 2x with 48dp buttons`() {
        seedBasicCatalog()
        ShellTestActivity.fontScale = 2.0f
        val activity = launch(AppNavigationState().navigate(Destination.Tab(MainTab.BARBEARIA)))
        activity.shows("Corte", "Lucas")

        activity.click("Lucas")
        clickFirstSwitch(activity)
        activity.shows("Desativar profissional?", "Desativar", "Cancelar")
        assertButtonMinHeightDp(activity, "Desativar")
        assertButtonMinHeightDp(activity, "Cancelar")
        activity.click("Cancelar")
    }

    @Test
    fun `outboxCountsFlow emits live updates when outbox rows change`() = runBlocking {
        val dao = db.dao()
        val empty = dao.outboxCountsFlow().first()
        assertEquals(0L, empty.pending)
        assertEquals(0L, empty.failed)

        dao.enqueue(OutboxEntity("o1", "conv-1", "Olá", "dedup-1", state = "PENDING"))
        val withPending = dao.outboxCountsFlow().first { it.pending == 1L }
        assertEquals(1L, withPending.pending)

        dao.cancelOutboxById("o1")
        val afterCancel = dao.outboxCountsFlow().first { it.cancelled == 1L }
        assertEquals(0L, afterCancel.pending)
        assertEquals(1L, afterCancel.cancelled)
    }

    @Test
    fun `historyDataFlows from defaults futureAppointmentsLimit to 101 and clamps negative to 0`() = runBlocking {
        val dao = db.dao()
        val now = 1_760_000_000_000L
        dao.saveService(ServiceEntity("s1", "Corte", 30, 4_000L))
        dao.saveProfessional(ProfessionalEntity("p1", "Barbeiro"))
        for (i in 0 until 120) {
            val cid = "cf-$i"
            val aid = "af-${i.toString().padStart(3, '0')}"
            val starts = now + (i + 1) * 60_000L
            dao.saveClient(ClientEntity(cid, "Cliente $i", "11988${i.toString().padStart(6, '0')}"))
            dao.insertAppointment(AppointmentEntity(aid, cid, "p1", "s1", starts, starts + 1_800_000L, "CONFIRMED"))
        }

        val defaultFlows = HistoryDataFlows.from(db)
        val (defaultAppointments, defaultClients) = requireNotNull(defaultFlows.loadScoped)(emptyList(), emptyList(), now)
        assertEquals(101, defaultAppointments.size)
        assertEquals(101, defaultClients.size)

        val expandedFlows = HistoryDataFlows.from(db, futureAppointmentsLimit = 200)
        val (expandedAppointments, expandedClients) = requireNotNull(expandedFlows.loadScoped)(emptyList(), emptyList(), now)
        assertEquals(120, expandedAppointments.size)
        assertEquals(120, expandedClients.size)

        val clampedFlows = HistoryDataFlows.from(db, futureAppointmentsLimit = -5)
        val (clampedAppointments, clampedClients) = requireNotNull(clampedFlows.loadScoped)(emptyList(), emptyList(), now)
        assertTrue(clampedAppointments.isEmpty())
        assertTrue(clampedClients.isEmpty())
    }

    @Test
    fun `resolveHistoryZone normalizes null and invalid timezones to America Sao_Paulo`() {
        assertEquals(ZoneId.of("America/Sao_Paulo"), resolveHistoryZone(null))
        assertEquals(ZoneId.of("America/Sao_Paulo"), resolveHistoryZone("Invalid/Zone"))
        assertEquals(ZoneId.of("America/Sao_Paulo"), resolveHistoryZone("America/Sao_Paulo"))
        assertEquals(ZoneId.of("America/Manaus"), resolveHistoryZone("America/Manaus"))
    }

    @Test
    fun `operationsHistoryPanel deduplicates unchanged reminders audit and zone while keeping tableInvalidations live`() {
        val calls = AtomicInteger(0)
        val remindersFlow = MutableSharedFlow<List<ReminderEntity>>(replay = 1, extraBufferCapacity = 4)
        val auditFlow = MutableSharedFlow<List<AuditEventEntity>>(replay = 1, extraBufferCapacity = 4)
        val settingsFlow = MutableSharedFlow<BotSettingsEntity?>(replay = 1, extraBufferCapacity = 4)
        val invalidationsFlow = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 4)
        val initialReminder = ReminderEntity("r1", "a1", 10_000L, "PENDING", "rk-1", 20_000L)
        val initialAudit = AuditEventEntity("e1", "BOOKED", "a1", 5_000L)
        remindersFlow.tryEmit(listOf(initialReminder))
        auditFlow.tryEmit(listOf(initialAudit))
        settingsFlow.tryEmit(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
        invalidationsFlow.tryEmit(Unit)

        val flows = HistoryDataFlows(
            appointments = { flowOf(emptyList()) },
            displayReminders = { remindersFlow },
            auditEvents = { auditFlow },
            clients = { flowOf(emptyList()) },
            settings = { settingsFlow },
            tableInvalidations = { invalidationsFlow },
            loadScoped = { _, _, _ ->
                calls.incrementAndGet()
                emptyList<AppointmentEntity>() to emptyList()
            },
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                BarberTheme {
                    OperationsHistoryPanel(db = db, dataFlows = flows)
                }
            }
            awaitCalls(activity, calls, expected = 1)

            // Mesmo timezone (outro campo alterado), null e inválido -> todos resolvem para America/Sao_Paulo.
            settingsFlow.tryEmit(BotSettingsEntity(paused = false, timezone = "America/Sao_Paulo"))
            settingsFlow.tryEmit(null)
            settingsFlow.tryEmit(BotSettingsEntity(paused = false, timezone = "Invalid/Zone"))
            // Novas instâncias estruturalmente iguais em lembretes e auditoria.
            remindersFlow.tryEmit(listOf(initialReminder.copy()))
            auditFlow.tryEmit(listOf(initialAudit.copy()))
            settleComponent(activity)
            Thread.sleep(80)
            settleComponent(activity)
            assertEquals(1, calls.get())

            // tableInvalidations NÃO tem distinctUntilChanged: precisa disparar nova carga.
            invalidationsFlow.tryEmit(Unit)
            awaitCalls(activity, calls, expected = 2)

            // Mudança real de fuso precisa disparar nova carga.
            settingsFlow.tryEmit(BotSettingsEntity(paused = false, timezone = "America/Manaus"))
            awaitCalls(activity, calls, expected = 3)
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    private fun awaitCalls(
        activity: ComponentActivity,
        calls: AtomicInteger,
        expected: Int,
        timeoutMs: Long = 5_000L,
    ) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (calls.get() < expected && System.nanoTime() < deadline) {
            settleComponent(activity)
            if (calls.get() < expected) Thread.sleep(15)
        }
        settleComponent(activity)
        assertEquals(expected, calls.get())
    }
}
