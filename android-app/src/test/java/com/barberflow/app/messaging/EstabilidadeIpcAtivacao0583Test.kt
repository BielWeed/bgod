package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.DeadObjectException
import android.os.Looper
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.RobotStatusAttentionRow
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.update.ManifestReading
import com.barberflow.app.update.SharedPrefsUpdateCheckStore
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateCheckReceiver
import com.barberflow.app.update.UpdateConfiguration
import com.barberflow.app.update.UpdateRuntime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class EstabilidadeIpcAtivacao0583Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val app: Application get() = context as Application

    private val originalWatchdogBackground = RobotWatchdog.background
    private val originalWatchdogElapsed = RobotWatchdog.elapsedClock
    private val originalWatchdogClock = RobotWatchdog.clock
    private val originalLicense = robotLicenseProvider

    private class PrefixSecretBox : SecretBox {
        override fun encrypt(plaintext: String): String = "${BlindWindowNotice.ENCRYPTED_PREFIX}$plaintext"
        override fun decrypt(ciphertext: String): String = ciphertext.removePrefix(BlindWindowNotice.ENCRYPTED_PREFIX)
    }

    private fun testUpdateConfig(): UpdateConfiguration = UpdateConfiguration(
        manifestUrl = "https://updates.example.test/manifest.json",
        publicKey = Base64.getEncoder().encodeToString(
            KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair().public.encoded,
        ),
    )

    @Before
    fun setUp() {
        ReturnToRobotReceiver.resetForTest()
        UpdateBackgroundCheck.resetForTest()
        UpdateRuntime.resetForTest()
        RobotWatchdog.background = originalWatchdogBackground
        RobotWatchdog.elapsedClock = originalWatchdogElapsed
        RobotWatchdog.clock = originalWatchdogClock
        robotLicenseProvider = originalLicense
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        ReturnToRobotReceiver.resetForTest()
        UpdateBackgroundCheck.resetForTest()
        UpdateRuntime.resetForTest()
        RobotWatchdog.background = originalWatchdogBackground
        RobotWatchdog.elapsedClock = originalWatchdogElapsed
        RobotWatchdog.clock = originalWatchdogClock
        robotLicenseProvider = originalLicense
        BlindWindowNotice(context).clear()
    }

    // ---- #14: invalidação de statusCountsCaches via DataMaintenanceLock.addMaintenanceHook ----

    @Test
    fun `status counts cache is invalidated by DataMaintenanceLock notifyMaintenanceReset and skips stale write`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also {
            it.openHelper.writableDatabase
        }
        try {
            val fetchCalls = AtomicInteger(0)
            var currentRows = listOf(
                RobotStatusAttentionRow(
                    blocked = false,
                    clientId = "c-1",
                    paused = true,
                    invalidStreak = 0,
                    pausedAt = 10_000L,
                    sessionStep = null,
                    rowCount = 1,
                ),
            )
            val fetch: suspend () -> List<RobotStatusAttentionRow> = {
                fetchCalls.incrementAndGet()
                currentRows
            }

            // 1) Primeira leitura popula cache.
            assertEquals(1, readConversationStatusCounts(db, now = 20_000L, monotonicNowMs = 1_000L, fetchRows = fetch).needsYou)
            assertEquals(1, fetchCalls.get())

            // 2) Segunda leitura dentro do TTL usa cache.
            assertEquals(1, readConversationStatusCounts(db, now = 20_000L, monotonicNowMs = 1_500L, fetchRows = fetch).needsYou)
            assertEquals(1, fetchCalls.get())

            // 3) Reset/restore invalida via maintenanceHook registrado por addMaintenanceHook.
            currentRows = emptyList()
            DataMaintenanceLock.notifyMaintenanceReset()
            assertEquals(0, readConversationStatusCounts(db, now = 20_000L, monotonicNowMs = 2_000L, fetchRows = fetch).needsYou)
            assertEquals(2, fetchCalls.get())

            // 4) Reset concorrente durante fetch (após TTL da leitura anterior) impede gravação de valor obsoleto no cache.
            val staleRows = listOf(
                RobotStatusAttentionRow(
                    blocked = false,
                    clientId = "c-stale",
                    paused = true,
                    invalidStreak = 0,
                    pausedAt = 10_000L,
                    sessionStep = null,
                    rowCount = 3,
                ),
            )
            val afterTtl = 2_000L + STATUS_COUNTS_CACHE_MAX_TTL_MS
            val racing = readConversationStatusCounts(
                db = db,
                now = 20_000L,
                monotonicNowMs = afterTtl,
                fetchRows = {
                    fetchCalls.incrementAndGet()
                    DataMaintenanceLock.notifyMaintenanceReset()
                    staleRows
                },
            )
            assertEquals(3, racing.needsYou)
            assertEquals(3, fetchCalls.get())

            assertEquals(0, readConversationStatusCounts(db, now = 20_000L, monotonicNowMs = afterTtl + 100L, fetchRows = fetch).needsYou)
            assertEquals(4, fetchCalls.get())
        } finally {
            db.close()
        }
    }

    // ---- #8(b): desconto de tempo de fila do orçamento goAsync() ----

    @Test
    fun `ReturnToRobotReceiver skips database work when queue wait exhausts goAsync budget`() {
        val elapsed = AtomicLong(1_000L)
        val dbOpens = AtomicInteger(0)
        val queued = mutableListOf<Runnable>()
        ReturnToRobotReceiver.elapsedClock = { elapsed.get() }
        ReturnToRobotReceiver.databaseProvider = {
            dbOpens.incrementAndGet()
            error("não deve abrir o banco quando o orçamento acabou")
        }
        ReturnToRobotReceiver.background = { task -> queued += task }

        val chatId = "wa:" + "a".repeat(64)
        ReturnToRobotReceiver().onReceive(context, ReturnToRobotReceiver.intentFor(context, chatId))
        assertEquals(1, queued.size)

        // Simula 8 s de fila antes do worker começar.
        elapsed.set(9_000L)
        queued.single().run()

        assertEquals(0, dbOpens.get())
    }

    @Test
    fun `UpdateCheckReceiver skips manifest fetch when queue wait exhausts safe goAsync budget`() {
        val elapsed = AtomicLong(500L)
        val fetches = AtomicInteger(0)
        val queued = mutableListOf<Runnable>()
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testUpdateConfig() }
        UpdateRuntime.clockMillis = { 1_800_000_000_000L }
        UpdateRuntime.installedVersionCodeProvider = { 1 }
        UpdateBackgroundCheck.elapsedClock = { elapsed.get() }
        UpdateBackgroundCheck.manifestReader = { _, _, _ ->
            fetches.incrementAndGet()
            ManifestReading.withoutStamp(null)
        }
        UpdateBackgroundCheck.alarmBackground = { task -> queued += task }

        UpdateCheckReceiver().onReceive(context, Intent(UpdateBackgroundCheck.ACTION_CHECK))
        assertEquals(1, queued.size)

        // Fila consumiu todo o SAFE_RECEIVER_BUDGET_MS (7,5 s): não deve disparar rede.
        elapsed.set(500L + UpdateBackgroundCheck.SAFE_RECEIVER_BUDGET_MS)
        queued.single().run()

        assertEquals(0, fetches.get())
    }

    @Test
    fun `UpdateBackgroundCheck does not advance check or success timestamps when budget ends after fetch`() {
        val store = SharedPrefsUpdateCheckStore(context)
        val initialCheckMs = 1_800_000_000_000L
        val initialSuccessMs = 1_800_000_000_000L
        val initialFailureMs = 1_799_999_000_000L
        store.writeLastBackgroundCheckMs(initialCheckMs)
        store.writeLastBackgroundSuccessMs(initialSuccessMs)
        store.writeLastBackgroundFailureMs(initialFailureMs)

        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testUpdateConfig() }
        UpdateRuntime.clockMillis = { initialCheckMs + 2 * UpdateBackgroundCheck.INTERVAL_MS }
        UpdateRuntime.installedVersionCodeProvider = { 1 }

        // Caso 1 (:217-219): orçamento acaba logo após o fetch (antes de admitReading / checkIfDue concluir).
        val elapsed1 = AtomicLong(0L)
        UpdateBackgroundCheck.elapsedClock = { elapsed1.get() }
        UpdateBackgroundCheck.manifestReader = { _, _, _ ->
            elapsed1.set(800L) // restam 200 ms < MIN_PUBLISH_BUDGET_MS (250 ms)
            ManifestReading.withoutStamp(null)
        }
        assertFalse(UpdateBackgroundCheck.runIfDue(context, maxTimeoutMs = 1_000L))
        assertEquals(initialCheckMs, store.readLastBackgroundCheckMs())
        assertEquals(initialSuccessMs, store.readLastBackgroundSuccessMs())
        assertEquals(initialFailureMs, store.readLastBackgroundFailureMs())

        // Caso 2 (:233-241): orçamento passa em remainingAfterFetchMs, mas acaba em remainingBeforePublishMs.
        val clockCalls = AtomicInteger(0)
        UpdateBackgroundCheck.elapsedClock = {
            when (clockCalls.incrementAndGet()) {
                1, 2 -> 0L // runStartedElapsed e remainingAfterFetchMs (1000 ms >= 250 ms)
                else -> 800L // remainingBeforePublishMs (200 ms < 250 ms)
            }
        }
        UpdateBackgroundCheck.manifestReader = { _, _, _ -> ManifestReading.withoutStamp(null) }
        assertFalse(UpdateBackgroundCheck.runIfDue(context, maxTimeoutMs = 1_000L))
        assertEquals(initialCheckMs, store.readLastBackgroundCheckMs())
        assertEquals(initialSuccessMs, store.readLastBackgroundSuccessMs())
        assertEquals(initialFailureMs, store.readLastBackgroundFailureMs())
    }

    @Test
    fun `RobotWatchdogReceiver discounts queue wait from update budget while still running watchdog`() {
        val elapsed = AtomicLong(2_000L)
        val fetches = AtomicInteger(0)
        val queued = mutableListOf<Runnable>()
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        robotLicenseProvider = { true }
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testUpdateConfig() }
        UpdateRuntime.clockMillis = { 1_800_000_000_000L }
        UpdateRuntime.installedVersionCodeProvider = { 1 }
        UpdateBackgroundCheck.elapsedClock = { elapsed.get() }
        UpdateBackgroundCheck.manifestReader = { _, _, _ ->
            fetches.incrementAndGet()
            ManifestReading.withoutStamp(null)
        }
        RobotWatchdog.elapsedClock = { elapsed.get() }
        RobotWatchdog.clock = { 1_800_000_000_000L }
        RobotWatchdog.background = { task -> queued += task }

        RobotWatchdogReceiver().onReceive(context, Intent(RobotWatchdog.ACTION_TICK))
        assertEquals(1, queued.size)

        // Fila consumiu todo o SAFE_RECEIVER_BUDGET_MS (7,5 s): vigia roda (rearma nextTickAt), mas não dispara fetch de atualização.
        elapsed.set(2_000L + UpdateBackgroundCheck.SAFE_RECEIVER_BUDGET_MS)
        queued.single().run()

        assertEquals(0, fetches.get())
        assertTrue("vigia deve continuar executando e rearmando mesmo sem orçamento para atualização", RobotWatchState(context).nextTickAt > 0L)
    }

    // ---- #8(d): salto de relógio para trás em BlindWindowNotice e OperationalEventAge ----

    @Test
    fun `BlindWindowNotice retryPending discards future window beyond tolerance and keeps small clock rollback`() {
        val clockMs = AtomicLong(1_000_000_000L)
        val notice = BlindWindowNotice(
            context = context,
            now = { clockMs.get() },
            secretBox = PrefixSecretBox(),
            notifier = { _, _ -> throw SecurityException("bloqueado") },
        )
        assertTrue(notice.record(windowFrom = 1_000_000_000L, conversationId = "wa:" + "b".repeat(64), displayName = "Ana"))
        // Consome o agendamento inicial: falha na entrega deixa scheduledPost == null e post_pending == true.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))

        // Recuo pequeno (<= 10 min): ainda mantém a pendência e reagenda.
        clockMs.set(1_000_000_000L - FUTURE_GENERATION_TOLERANCE_MS)
        assertTrue(notice.retryPending())

        // Recuo grande (> 10 min): descarta pendência futura obsoleta e apaga post_pending.
        clockMs.set(1_000_000_000L - FUTURE_GENERATION_TOLERANCE_MS - 1L)
        assertFalse(notice.retryPending())
        val prefs = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("post_pending", true))

        // Relógio negativo extremo / zero (nova janela para não cair no curto-circuito de janela já registrada): descarta sem overflow.
        val secondWindow = 1_000_000_000L + 60_000L
        clockMs.set(secondWindow)
        assertTrue(notice.record(windowFrom = secondWindow, conversationId = "wa:" + "b".repeat(64), displayName = "Ana"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
        clockMs.set(Long.MIN_VALUE)
        assertFalse(notice.retryPending())
        assertFalse(prefs.getBoolean("post_pending", true))
    }

    @Test
    fun `OperationalEventAge tolerates small backward clock and rejects future window beyond tolerance`() {
        val from = 1_000_000_000L
        val until = from + 30 * 60_000L
        val eventTime = from + 10 * 60_000L

        // Recuo pequeno (dentro de FUTURE_GENERATION_TOLERANCE_MS): permanece ativa e bornInBlindWindow aceita.
        val smallRollbackNow = until - 2 * 60_000L
        assertTrue(OperationalEventAge.blindWindowActive(from, until, smallRollbackNow))
        assertTrue(
            OperationalEventAge.bornInBlindWindow(
                timestamp = eventTime,
                receivedAt = smallRollbackNow,
                now = smallRollbackNow,
                blindFrom = from,
                blindUntil = until,
            ),
        )

        // Salto grande para trás (> FUTURE_GENERATION_TOLERANCE_MS): descartada.
        val largeRollbackNow = until - FUTURE_GENERATION_TOLERANCE_MS - 1L
        assertFalse(OperationalEventAge.blindWindowActive(from, until, largeRollbackNow))
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = eventTime,
                receivedAt = largeRollbackNow,
                now = largeRollbackNow,
                blindFrom = from,
                blindUntil = until,
            ),
        )

        // Com blindSegments: recuo pequeno aceita no segmento cujo segUntil > now; sem recuo (now >= segUntil) mantém estrito.
        val seg1 = from to (from + 15 * 60_000L)
        val seg2 = (from + 20 * 60_000L) to until
        val segments = listOf(seg1, seg2)
        assertTrue(
            OperationalEventAge.bornInBlindWindow(
                timestamp = seg2.first + 60_000L,
                receivedAt = smallRollbackNow,
                now = smallRollbackNow,
                blindFrom = from,
                blindUntil = until,
                blindSegments = segments,
            ),
        )
        // Segmento 1 já terminou antes de smallRollbackNow (smallRollbackNow >= seg1.second): mantém exigência firstSeen >= seg1.second.
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = seg1.first + 60_000L,
                receivedAt = seg1.second - 60_000L,
                now = smallRollbackNow,
                blindFrom = from,
                blindUntil = until,
                blindSegments = segments,
            ),
        )
        // Sem recuo (now >= blindUntil): segmento 2 mantém exigência estrita firstSeen >= seg2.second (H5).
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = seg2.first + 60_000L,
                receivedAt = seg2.second - 60_000L,
                now = until,
                blindFrom = from,
                blindUntil = until,
                blindSegments = segments,
            ),
        )
    }

    // ---- #8: OperationalAndroidAdapter onTrayUnreadable sem alterar NotFound ----

    @Test
    fun `OperationalAndroidAdapter invokes onTrayUnreadable on transient IPC errors but not on null notification`() = runBlocking {
        val convId = "wa:" + "c".repeat(64)
        val batch = OperationalBatch(
            identityHash = convId,
            identitySource = OperationalIdentitySource.SHORTCUT,
            displayLabel = "João",
            events = listOf(OperationalEvent("ev-1", "oi", 10_000L, own = false, media = false)),
        )
        val notFoundCalls = AtomicInteger(0)
        val notFoundAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = "k-1",
            currentNotification = { null },
            profileSerial = { 0L },
            authorized = { true },
            deliver = { error("não deve entregar") },
            now = { 10_500L },
            eventReceivedAt = mapOf("ev-1" to 10_000L),
            onTrayUnreadable = { notFoundCalls.incrementAndGet() },
        )
        assertTrue(notFoundAdapter.send(convId, "Resposta") is SendResult.Unavailable)
        assertEquals("currentNotification() == null é NotFound, não Unreadable", 0, notFoundCalls.get())

        val securityCalls = AtomicInteger(0)
        val securityAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = "k-1",
            currentNotification = { throw SecurityException("rebind") },
            profileSerial = { 0L },
            authorized = { true },
            deliver = { error("não deve entregar") },
            now = { 10_500L },
            eventReceivedAt = mapOf("ev-1" to 10_000L),
            onTrayUnreadable = { securityCalls.incrementAndGet() },
        )
        assertTrue(securityAdapter.send(convId, "Resposta") is SendResult.Unavailable)
        assertEquals(1, securityCalls.get())

        val serialCalls = AtomicInteger(0)
        val sbn = StatusBarNotification(
            WHATSAPP_BUSINESS_PACKAGE,
            WHATSAPP_BUSINESS_PACKAGE,
            1,
            null,
            0,
            0,
            0,
            Notification(),
            Process.myUserHandle(),
            10_000L,
        )
        val remoteAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { throw DeadObjectException("dead") },
            authorized = { true },
            deliver = { error("não deve entregar") },
            now = { 10_500L },
            eventReceivedAt = mapOf("ev-1" to 10_000L),
            onTrayUnreadable = { serialCalls.incrementAndGet() },
        )
        assertTrue(remoteAdapter.send(convId, "Resposta") is SendResult.Unavailable)
        assertEquals(1, serialCalls.get())
    }
}
