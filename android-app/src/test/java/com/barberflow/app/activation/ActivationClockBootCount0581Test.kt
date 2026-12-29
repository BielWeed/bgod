package com.barberflow.app.activation

import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ActivationClockBootCount0581Test {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val t0: Instant = Instant.parse("2026-12-20T12:00:00Z")
    private val device: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val jumpMs: Long = 2L * 24 * 60 * 60 * 1000L
    private val sixHoursMs: Long = 6L * 60 * 60 * 1000L

    private fun keys(): TestKeys = TestKeys(tempFolder.newFolder("keys-${UUID.randomUUID()}"))

    private fun trial(keys: TestKeys, expiresAt: Instant = t0.plus(Duration.ofDays(10))): String =
        keys.trialToken(device, t0, expiresAt)

    private fun controller(
        keys: TestKeys,
        store: ActivationStore,
        clockStore: ActivationClockStore,
        uptime: () -> Long,
        bootCount: () -> Int,
        now: () -> Instant,
    ): ActivationController = ActivationController(
        store = store,
        verifier = keys.verifier,
        deviceId = { device },
        clockStore = clockStore,
        acceptReviewCode = false,
        uptime = uptime,
        bootCount = bootCount,
        clock = now,
    )

    @Test(timeout = 30_000)
    fun bootCountChangeReanchorsJumpEvenWhenUptimeIsHigherAndPreservesAccumulated() = runBlocking {
        val k = keys()
        val nowMs = AtomicLong(t0.toEpochMilli())
        val upMs = AtomicLong(10_000L)
        val boot = AtomicInteger(10)
        val clockStore = MemoryActivationClockStore()
        val c = controller(k, MemoryActivationStore(trial(k)), clockStore, upMs::get, boot::get) {
            Instant.ofEpochMilli(nowMs.get())
        }
        c.initialize()
        assertTrue(c.view().trialActive)

        // Salto futuro de 2 dias: inicia espera de confirmação no boot 10.
        nowMs.set(t0.toEpochMilli() + jumpMs)
        c.view()
        val afterJump = t0.toEpochMilli() + jumpMs + 4 * 60 * 60 * 1000L
        nowMs.set(afterJump)
        upMs.set(10_000L + 4 * 60 * 60 * 1000L)
        c.checkpointClock()
        assertEquals(4 * 60 * 60 * 1000L, clockStore.readPendingJump()?.accumulatedUptimeMs)
        assertEquals(10, clockStore.readPendingJump()?.bootCount)

        // Reboot para boot 11, mas com uptime MAIOR que o trecho anterior: deve reancorar preservando 4 h.
        boot.set(11)
        val rebootWall = afterJump + 60_000L
        nowMs.set(rebootWall)
        upMs.set(500_000_000L)
        c.view()
        c.checkpointClock()
        val reanchored = clockStore.readPendingJump()
        assertNotNull(reanchored)
        assertEquals(11, reanchored!!.bootCount)
        assertEquals(500_000_000L, reanchored.uptimeMs)
        assertEquals(4 * 60 * 60 * 1000L, reanchored.accumulatedUptimeMs)

        // Mais 2 h no boot 11 completam as 6 h e confirmam o salto.
        nowMs.set(rebootWall + 2 * 60 * 60 * 1000L)
        upMs.set(500_000_000L + 2 * 60 * 60 * 1000L)
        c.checkpointClock()
        assertEquals(rebootWall + 2 * 60 * 60 * 1000L, c.effectiveNow().toEpochMilli())
        assertNull(clockStore.readPendingJump())
    }

    @Test(timeout = 30_000)
    fun bootCountChangeWithBackwardWallResetsAccumulatedUptime() = runBlocking {
        val k = keys()
        val nowMs = AtomicLong(t0.toEpochMilli())
        val upMs = AtomicLong(10_000L)
        val boot = AtomicInteger(1)
        val clockStore = MemoryActivationClockStore()
        val c = controller(k, MemoryActivationStore(trial(k)), clockStore, upMs::get, boot::get) {
            Instant.ofEpochMilli(nowMs.get())
        }
        c.initialize()

        val jumpStart = t0.toEpochMilli() + jumpMs
        nowMs.set(jumpStart)
        c.view()
        nowMs.set(jumpStart + 3 * 60 * 60 * 1000L)
        upMs.set(10_000L + 3 * 60 * 60 * 1000L)
        c.checkpointClock()
        assertEquals(3 * 60 * 60 * 1000L, clockStore.readPendingJump()?.accumulatedUptimeMs)

        // Reboot com relógio voltando além da folga de 2 min: zera o acumulado.
        boot.set(2)
        nowMs.set(jumpStart + 2 * 60 * 60 * 1000L)
        upMs.set(50_000_000L)
        c.view()
        c.checkpointClock()
        val reset = clockStore.readPendingJump()
        assertNotNull(reset)
        assertEquals(2, reset!!.bootCount)
        assertEquals(0L, reset.accumulatedUptimeMs)
    }

    @Test(timeout = 30_000)
    fun unavailableBootCountDoesNotOverwriteValidBootCount() = runBlocking {
        val k = keys()
        val nowMs = AtomicLong(t0.toEpochMilli())
        val upMs = AtomicLong(1_000L)
        val boot = AtomicInteger(7)
        val clockStore = MemoryActivationClockStore()
        val c = controller(k, MemoryActivationStore(trial(k)), clockStore, upMs::get, {
            val v = boot.get()
            if (v == -2) throw IllegalStateException("indisponível") else v
        }) { Instant.ofEpochMilli(nowMs.get()) }
        c.initialize()

        val jumpStart = t0.toEpochMilli() + jumpMs
        nowMs.set(jumpStart)
        c.view()
        c.checkpointClock()
        assertEquals(7, clockStore.readPendingJump()?.bootCount)

        // -1 e exceção não apagam bootCount = 7.
        boot.set(-1)
        nowMs.set(jumpStart + 10_000L)
        upMs.set(11_000L)
        c.checkpointClock()
        assertEquals(7, clockStore.readPendingJump()?.bootCount)

        boot.set(-2)
        nowMs.set(jumpStart + 20_000L)
        upMs.set(21_000L)
        c.checkpointClock()
        assertEquals(7, clockStore.readPendingJump()?.bootCount)
    }

    @Test(timeout = 30_000)
    fun legacyThreeFieldPendingJumpFileIsAcceptedAndUpgradedWithBootCount() = runBlocking {
        val clockFile = File(tempFolder.newFolder("legacy-clock"), "activation-clock.v1")
        val jumpFile = File(clockFile.parentFile, "activation-clock-jump.v1")
        val jumpStart = t0.toEpochMilli() + jumpMs
        jumpFile.writeText("$jumpStart:1000:3600000", Charsets.US_ASCII)

        val store = FileActivationClockStore(clockFile)
        val loaded = store.readPendingJump()
        assertEquals(PendingClockJump(jumpStart, 1000L, 3_600_000L, bootCount = null), loaded)

        val k = keys()
        val nowMs = AtomicLong(jumpStart + 60_000L)
        val upMs = AtomicLong(61_000L)
        val c = controller(k, MemoryActivationStore(trial(k)), store, upMs::get, { 42 }) {
            Instant.ofEpochMilli(nowMs.get())
        }
        c.initialize()
        c.view()
        c.checkpointClock()

        val upgraded = store.readPendingJump()
        assertNotNull(upgraded)
        assertEquals(42, upgraded!!.bootCount)
        assertTrue(jumpFile.readText(Charsets.US_ASCII).split(':').size == 4)
    }

    @Test(timeout = 30_000)
    fun persistClockIfChangedDoesNotAccumulateDeltaAcrossDifferentBoots() = runBlocking {
        val k = keys()
        val jumpStart = t0.toEpochMilli() + jumpMs
        val clockStore = MemoryActivationClockStore()
        clockStore.write(t0)
        clockStore.writePendingJump(PendingClockJump(jumpStart, 1_000L, 1_000L, bootCount = 5))

        val nowMs = AtomicLong(jumpStart + 60_000L)
        val upMs = AtomicLong(1_000L + 5 * 60 * 60 * 1000L)
        val c = controller(k, MemoryActivationStore(trial(k)), clockStore, upMs::get, { 6 }) {
            Instant.ofEpochMilli(nowMs.get())
        }
        // initialize() carrega o salto do boot 5, vê boot 6 via view(), e NÃO acumula 5 h entre boots.
        c.initialize()
        val saved = clockStore.readPendingJump()
        assertNotNull(saved)
        assertEquals(6, saved!!.bootCount)
        assertEquals(1_000L, saved.accumulatedUptimeMs)
        assertEquals(t0.toEpochMilli(), clockStore.read()!!.toEpochMilli())
    }

    @Test(timeout = 30_000)
    fun observeClearsJumpAndReenablesCacheWhenSeenReachesCap() = runBlocking {
        val k = keys()
        val cap = t0.plus(Duration.ofDays(3))
        val clockStore = MemoryActivationClockStore()
        clockStore.write(cap)
        clockStore.writePendingJump(PendingClockJump(cap.plusSeconds(86_400).toEpochMilli(), 1000L, 500L, bootCount = 3))

        val nowMs = AtomicLong(cap.plus(Duration.ofDays(5)).toEpochMilli())
        val c = controller(k, MemoryActivationStore(trial(k, cap)), clockStore, { 2000L }, { 3 }) {
            Instant.ofEpochMilli(nowMs.get())
        }
        c.initialize()
        assertTrue(c.view().trialExpired)
        assertNull("salto residual deve ser limpo quando seen >= cap", clockStore.readPendingJump())
    }

    @Test(timeout = 30_000)
    fun initializeLoadsClockBeforePublishingInitializedTrue() = runBlocking {
        val k = keys()
        val observedInitializedDuringRead = mutableListOf<Boolean>()
        lateinit var c: ActivationController
        val clockStore = object : ActivationClockStore {
            override fun read(): Instant {
                observedInitializedDuringRead += c.view().initialized
                return t0.plus(Duration.ofDays(5))
            }

            override fun write(value: Instant) {}
        }
        c = controller(k, MemoryActivationStore(trial(k)), clockStore, { 0L }, { 1 }) { t0 }
        c.initialize()
        assertEquals(listOf(false), observedInitializedDuringRead)
        assertTrue(c.view().initialized)
        assertEquals(t0.plus(Duration.ofDays(5)), c.effectiveNow())
    }

    @Test(timeout = 30_000)
    fun initializeRethrowsCancellationExceptionFromLoadClockWithoutPublishingState() = runBlocking {
        val k = keys()
        val clockStore = object : ActivationClockStore {
            override fun read(): Instant = throw CancellationException("interrompido")
            override fun write(value: Instant) {}
        }
        val c = controller(k, MemoryActivationStore(trial(k)), clockStore, { 0L }, { 1 }) { t0 }
        try {
            c.initialize()
            fail("esperava CancellationException")
        } catch (_: CancellationException) {
        }
        assertFalse("não pode publicar initialized=true após cancelamento em loadClock()", c.view().initialized)
    }

    @Test(timeout = 30_000)
    fun isWithinClockJumpLimitHandlesLongMaxValueWithoutOverflow() {
        assertTrue(isWithinClockJumpLimit(wallMs = -10L, knownMs = 100L))
        assertTrue(isWithinClockJumpLimit(wallMs = Long.MAX_VALUE, knownMs = Long.MAX_VALUE - 1L))
        assertFalse(isWithinClockJumpLimit(wallMs = Long.MAX_VALUE, knownMs = 0L))
        assertTrue(isWithinClockJumpLimit(wallMs = 1_000L + 24L * 60 * 60 * 1000L, knownMs = 1_000L))
        assertFalse(isWithinClockJumpLimit(wallMs = 1_001L + 24L * 60 * 60 * 1000L, knownMs = 1_000L))
    }

    @Test(timeout = 30_000)
    fun fileClockStoreRoundTripsFourFieldJumpRejectsNegativeBootCountAndDeletesOnNull() {
        val dir = tempFolder.newFolder("clock-store")
        val clockFile = File(dir, "activation-clock.v1")
        val jumpFile = File(dir, "activation-clock-jump.v1")
        val store = FileActivationClockStore(clockFile)

        val jump = PendingClockJump(wallMs = t0.toEpochMilli(), uptimeMs = 55L, accumulatedUptimeMs = sixHoursMs - 1L, bootCount = 9)
        store.writePendingJump(jump)
        assertEquals(jump, store.readPendingJump())

        try {
            store.writePendingJump(jump.copy(bootCount = -1))
            fail("esperava ActivationStorageException para bootCount negativo")
        } catch (_: ActivationStorageException) {
        }

        jumpFile.writeText("${t0.toEpochMilli()}:55:100:-3", Charsets.US_ASCII)
        assertNull(store.readPendingJump())

        store.writePendingJump(null)
        assertFalse(jumpFile.exists())
        assertFalse(File(dir, "activation-clock-jump.v1.bak").exists())
        assertFalse(File(dir, "activation-clock-jump.v1.new").exists())
    }

    @Test(timeout = 30_000)
    fun viewNeverInvokesBootCountIpcAndUsesCachedValueFromInitializeAndCheckpoint() = runBlocking {
        val k = keys()
        val nowMs = AtomicLong(t0.toEpochMilli())
        val upMs = AtomicLong(1_000L)
        val boot = AtomicInteger(10)
        val bootCalls = AtomicInteger(0)
        val clockStore = MemoryActivationClockStore()
        val c = controller(k, MemoryActivationStore(trial(k)), clockStore, upMs::get, {
            bootCalls.incrementAndGet()
            boot.get()
        }) { Instant.ofEpochMilli(nowMs.get()) }

        c.initialize()
        val callsAfterInit = bootCalls.get()
        assertEquals(1, callsAfterInit)

        // Múltiplas chamadas de view() (inclusive após salto futuro além da validade de 10 dias) não podem chamar bootCount (Binder IPC).
        repeat(5) { assertTrue(c.view().trialActive) }
        nowMs.set(t0.toEpochMilli() + 11L * 24 * 60 * 60 * 1000L)
        repeat(5) { assertFalse(c.view().trialActive) }
        assertEquals("view() não pode invocar bootCount", callsAfterInit, bootCalls.get())

        // checkpointClock() atualiza o cache fora de clockStateLock e preserva o valor lido.
        boot.set(11)
        c.checkpointClock()
        assertTrue("checkpointClock() deve atualizar bootCount", bootCalls.get() > callsAfterInit)
        assertEquals(11, clockStore.readPendingJump()?.bootCount)
    }
}
