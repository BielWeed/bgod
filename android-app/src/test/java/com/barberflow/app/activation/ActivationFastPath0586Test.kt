package com.barberflow.app.activation

import com.barberflow.licensing.DeviceCode
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ActivationFastPath0586Test {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var keys: TestKeys
    private val device: UUID = DeviceCode.deviceIdFor("0123456789abcdef", "com.barberflow.app")

    @Before fun setUp() {
        keys = TestKeys(temporary.newFolder("vault-0586"))
    }

    private class CountingStore(var value: String? = null) : ActivationStore {
        val reads = AtomicInteger(0)
        val readFails = AtomicBoolean(false)
        val clearFails = AtomicBoolean(false)

        @Synchronized override fun read(): String? {
            reads.incrementAndGet()
            if (readFails.get()) throw ActivationStorageException()
            return value
        }

        @Synchronized override fun write(value: String) {
            this.value = value
        }

        @Synchronized override fun clear() {
            if (clearFails.get()) throw ActivationStorageException()
            value = null
        }
    }

    @Test
    fun `initialize fast path avoids redundant disk reads and concurrent calls stay idempotent`() = runBlocking {
        val token = keys.issuer().issue(device)
        val store = CountingStore(value = token)
        val controller = ActivationController(store, keys.verifier) { device }

        (1..8).map { async { controller.initialize() } }.awaitAll()
        assertEquals("primeira rodada concorrente deve ler o disco uma unica vez", 1, store.reads.get())
        assertTrue(controller.view().activated)

        repeat(20) { controller.initialize() }
        assertEquals("fast-path apos inicializacao saudavel nao pode reler disco", 1, store.reads.get())
        assertTrue(controller.view().activated)
    }

    @Test
    fun `initialize retries when prior initialize failed with storage problem`() = runBlocking {
        val token = keys.issuer().issue(device)
        val store = CountingStore(value = token)
        store.readFails.set(true)
        val controller = ActivationController(store, keys.verifier) { device }

        controller.initialize()
        assertEquals(ActivationProblem.STORAGE, controller.view().problem)
        assertEquals(1, store.reads.get())

        store.readFails.set(false)
        controller.initialize()
        assertTrue(controller.view().activated)
        assertEquals(2, store.reads.get())

        controller.initialize()
        assertEquals("apos recuperar deve voltar a usar o fast-path", 2, store.reads.get())
    }

    @Test
    fun `deactivate failure invalidates initialize fast path so next initialize rereads disk`() = runBlocking {
        val token = keys.issuer().issue(device)
        val store = CountingStore(value = token)
        val controller = ActivationController(store, keys.verifier) { device }

        controller.initialize()
        assertTrue(controller.view().activated)
        assertEquals(1, store.reads.get())

        store.clearFails.set(true)
        controller.deactivate()
        assertFalse(controller.view().activated)
        assertEquals(ActivationProblem.STORAGE, controller.view().problem)

        // Com fast-path invalidado, initialize deve reler o disco e restaurar o token que continuou la.
        controller.initialize()
        assertEquals(2, store.reads.get())
        assertTrue(controller.view().activated)
    }

    @Test
    fun `activate before initialize marks controller healthy without overwriting with stale disk read`() = runBlocking {
        val token = keys.issuer().issue(device)
        val store = CountingStore(value = null)
        val controller = ActivationController(
            store = store,
            verifier = keys.verifier,
            deviceId = { device },
            clockStore = MemoryActivationClockStore(),
            clock = { Instant.parse("2026-12-29T12:00:00Z") },
        )

        assertEquals(ActivationResult.ACTIVATED, controller.activate(token))
        assertTrue(controller.view().activated)

        controller.initialize()
        assertEquals("apos activate saudavel, initialize nao precisa reler disco", 0, store.reads.get())
        assertTrue(controller.view().activated)
    }
}
