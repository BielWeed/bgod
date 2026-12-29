package com.barberflow.app.ui

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contratos e testes comportamentais da Fatia 1 da 0.5.89 (fix-0589-ui-inflight-errors):
 * - ActivationPanel.activate, operationalExecute e OperationalApp.export usam AtomicBoolean cleaned
 *   local por chamada, limpando flags/busy antes de liberar inFlight nos blocos finally, catch e
 *   invokeOnCompletion (sem compareAndSet(true, false) atrasado roubando o lock seguinte);
 * - operationalExecute libera inFlight mesmo se onBusyChange(true) ou onBusyChange(false) lancar;
 * - EncaixePrefs.rememberPermitirEncaixeControl troca runCatching em volta de launch por try/catch
 *   explicito que solta inFlight e incrementa encaixeWriteCyclesForTest, repropagando Error sem
 *   engolir falhas graves e mantendo Exception tratada sem derrubar a UI.
 */
class UiInflightErrors0589Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun read(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `operationalExecute calls onBusyChange false before releasing inFlight`() = runBlocking {
        val inFlight = AtomicBoolean(false)
        val events = mutableListOf<String>()
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        val gate = CompletableDeferred<String>()

        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { active ->
                    events += "busy:$active:inFlight=${inFlight.get()}"
                },
                onFeedback = { text, kind ->
                    shown += text to kind
                },
                inFlight = inFlight,
            )
            execute { gate.await() }
            yield()
            assertTrue(inFlight.get())
            gate.complete("ok")
        }

        assertFalse(inFlight.get())
        assertEquals(listOf("busy:true:inFlight=true", "busy:false:inFlight=true"), events)
        assertEquals(listOf("ok" to FeedbackKind.SUCCESS), shown)
    }

    @Test
    fun `operationalExecute runs invokeOnCompletion cleanup once when scope is already cancelled`() = runBlocking {
        val inFlight = AtomicBoolean(false)
        val events = mutableListOf<String>()
        var executed = false
        val cancelledParent = Job().apply { cancel() }
        val cancelledScope = CoroutineScope(cancelledParent + Dispatchers.Unconfined)

        val cancelledExecute = operationalExecute(
            scope = cancelledScope,
            dispatcher = Dispatchers.Unconfined,
            onBusyChange = { active ->
                events += "busy:$active:inFlight=${inFlight.get()}"
            },
            onFeedback = { _, _ -> },
            inFlight = inFlight,
        )
        cancelledExecute {
            executed = true
            "nao deve rodar"
        }

        assertFalse("acao em scope ja cancelado nao pode executar o corpo", executed)
        assertFalse("inFlight deve estar liberado apos invokeOnCompletion", inFlight.get())
        assertEquals(listOf("busy:true:inFlight=true", "busy:false:inFlight=true"), events)

        // O mesmo lock deve aceitar nova chamada depois da limpeza por invokeOnCompletion.
        var secondExecuted = false
        coroutineScope {
            val nextExecute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { _, _ -> },
                inFlight = inFlight,
            )
            nextExecute {
                secondExecuted = true
                "segunda"
            }
        }
        assertTrue(secondExecuted)
        assertFalse(inFlight.get())
    }

    @Test
    fun `operationalExecute cleans up once before releasing inFlight when scope launch throws synchronously`() {
        val inFlight = AtomicBoolean(false)
        val events = mutableListOf<String>()
        var executed = false
        val boom = IllegalStateException("dispatch failed")
        val failingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                throw boom
            }
        }
        val failingScope = CoroutineScope(
            SupervisorJob() + failingDispatcher + CoroutineExceptionHandler { _, _ -> },
        )
        val execute = operationalExecute(
            scope = failingScope,
            dispatcher = Dispatchers.Unconfined,
            onBusyChange = { active ->
                events += "busy:$active:inFlight=${inFlight.get()}"
            },
            onFeedback = { _, _ -> },
            inFlight = inFlight,
        )

        val thrown = runCatching {
            execute {
                executed = true
                "nao deve rodar"
            }
        }.exceptionOrNull()

        assertNotNull(thrown)
        assertTrue(thrown === boom || thrown?.cause === boom)
        assertFalse(executed)
        assertFalse(inFlight.get())
        assertEquals(listOf("busy:true:inFlight=true", "busy:false:inFlight=true"), events)
    }

    @Test
    fun `operationalExecute releases inFlight when onBusyChange true throws without calling false`() {
        val inFlight = AtomicBoolean(false)
        val boom = IllegalStateException("busy true failed")
        var busyFalseCalls = 0
        var executed = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val execute = operationalExecute(
            scope = scope,
            dispatcher = Dispatchers.Unconfined,
            onBusyChange = { active ->
                if (active) throw boom else busyFalseCalls += 1
            },
            onFeedback = { _, _ -> },
            inFlight = inFlight,
        )

        val thrown = runCatching {
            execute {
                executed = true
                "nao deve rodar"
            }
        }.exceptionOrNull()

        assertSame(boom, thrown)
        assertFalse(inFlight.get())
        assertEquals(0, busyFalseCalls)
        assertFalse(executed)
    }

    @Test
    fun `operationalExecute releases inFlight when onBusyChange false throws`() = runBlocking {
        val inFlight = AtomicBoolean(false)
        val boom = IllegalStateException("busy false failed")
        var busyFalseCalls = 0
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> })

        val failingExecute = operationalExecute(
            scope = scope,
            dispatcher = Dispatchers.Unconfined,
            onBusyChange = { active ->
                if (!active) {
                    busyFalseCalls += 1
                    throw boom
                }
            },
            onFeedback = { _, _ -> },
            inFlight = inFlight,
        )
        failingExecute { "ok" }
        parent.children.toList().forEach { it.join() }

        assertEquals(1, busyFalseCalls)
        assertFalse("inFlight precisa ser liberado mesmo se onBusyChange(false) lancar", inFlight.get())

        var recovered = false
        coroutineScope {
            val healthyExecute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { _, _ -> },
                inFlight = inFlight,
            )
            healthyExecute {
                recovered = true
                "recuperado"
            }
        }
        assertTrue(recovered)
        assertFalse(inFlight.get())
    }

    @Test
    fun `operationalExecute prevents stale completion from releasing next call lock`() = runBlocking {
        val inFlight = AtomicBoolean(false)
        val events = mutableListOf<String>()
        val gate1 = CompletableDeferred<String>()
        val gate2 = CompletableDeferred<String>()
        val parent1 = Job()
        val scope1 = CoroutineScope(parent1 + Dispatchers.Unconfined)

        val execute1 = operationalExecute(
            scope = scope1,
            dispatcher = Dispatchers.Unconfined,
            onBusyChange = { active -> events += "c1:$active:inFlight=${inFlight.get()}" },
            onFeedback = { _, _ -> },
            inFlight = inFlight,
        )
        execute1 { gate1.await() }
        parent1.cancel()
        parent1.children.toList().forEach { it.join() }

        assertFalse(inFlight.get())
        assertEquals(listOf("c1:true:inFlight=true", "c1:false:inFlight=true"), events)

        coroutineScope {
            val execute2 = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { active -> events += "c2:$active:inFlight=${inFlight.get()}" },
                onFeedback = { _, _ -> },
                inFlight = inFlight,
            )
            execute2 { gate2.await() }
            yield()
            assertTrue("lock da chamada 2 deve seguir ativo", inFlight.get())
            assertEquals(
                listOf("c1:true:inFlight=true", "c1:false:inFlight=true", "c2:true:inFlight=true"),
                events,
            )
            gate2.complete("ok")
        }

        assertFalse(inFlight.get())
        assertEquals(
            listOf(
                "c1:true:inFlight=true",
                "c1:false:inFlight=true",
                "c2:true:inFlight=true",
                "c2:false:inFlight=true",
            ),
            events,
        )
    }

    @Test
    fun `activation panel guards cleanup with per-call cleaned flag before releasing inFlight`() {
        val src = read("src/main/java/com/barberflow/app/activation/ActivationPanel.kt")
        val activate = src.substringAfter("fun activate(").substringBefore("private fun publishOutcome(")

        val acquireIdx = activate.indexOf("if (!inFlight.compareAndSet(false, true)) return")
        val cleanedIdx = activate.indexOf("val cleaned = AtomicBoolean(false)")
        val launchIdx = activate.indexOf("viewModelScope.launch {")
        assertTrue(
            "activate deve declarar cleaned logo apos adquirir inFlight e antes de launch",
            acquireIdx in 0 until cleanedIdx && cleanedIdx < launchIdx,
        )
        assertFalse(
            "activate nao deve liberar inFlight com compareAndSet(true, false)",
            activate.contains("inFlight.compareAndSet(true, false)"),
        )

        val finallyIdx = activate.indexOf("} finally {")
        val catchIdx = activate.indexOf("} catch (failure: Throwable) {")
        val invokeIdx = activate.indexOf("job.invokeOnCompletion {")
        assertTrue(
            "activate deve ter finally, catch (Throwable) e invokeOnCompletion em ordem",
            finallyIdx in 0 until catchIdx && catchIdx < invokeIdx,
        )

        val segments = listOf(
            "finally" to activate.substring(finallyIdx, catchIdx),
            "catch" to activate.substring(catchIdx, invokeIdx),
            "invokeOnCompletion" to activate.substring(invokeIdx),
        )
        for ((section, segment) in segments) {
            val block = extractSingleCleanedBlock(segment, "activate.$section")
            val busyIdx = block.indexOf("busy = false")
            val discardIdx = block.indexOf("discardPending = false")
            val innerFinallyIdx = block.indexOf("} finally {")
            val inFlightIdx = block.indexOf("inFlight.set(false)")
            assertTrue("activate.$section deve limpar busy antes de discardPending", busyIdx in 0 until discardIdx)
            assertTrue("activate.$section deve liberar inFlight dentro de finally interno", discardIdx < innerFinallyIdx && innerFinallyIdx < inFlightIdx)
        }
    }

    @Test
    fun `feedback operationalExecute and operational app export guard cleanup with per-call cleaned flag`() {
        val feedback = read("src/main/java/com/barberflow/app/ui/Feedback.kt")
            .substringAfter("internal fun operationalExecute(")
            .substringBefore("private const val FEEDBACK_BANNER_MAX_HEIGHT_FRACTION")
        assertBusyCleanupContract(
            body = feedback,
            label = "operationalExecute",
            lockName = "inFlight",
            acquireSnippet = "if (!inFlight.compareAndSet(false, true)) return@execute",
            launchSnippet = "scope.launch {",
            busyTrueCall = "onBusyChange(true)",
            busyFalseCall = "onBusyChange(false)",
        )

        val exportBlock = read("src/main/java/com/barberflow/app/OperationalApp.kt")
            .substringAfter("val export = rememberLauncherForActivityResult(")
            .substringBefore("val execute = operationalExecute(")
        assertBusyCleanupContract(
            body = exportBlock,
            label = "OperationalApp.export",
            lockName = "executeInFlight",
            acquireSnippet = "if (!executeInFlight.compareAndSet(false, true))",
            launchSnippet = "scope.launch(start = CoroutineStart.UNDISPATCHED) {",
            busyTrueCall = "executionState.onBusyChange(true)",
            busyFalseCall = "executionState.onBusyChange(false)",
        )
    }

    @Test
    fun `encaixe prefs replaces runCatching around launch with explicit try catch rethrowing Error`() {
        val src = read("src/main/java/com/barberflow/app/agenda/EncaixePrefs.kt")
        val control = src.substringAfter("internal fun rememberPermitirEncaixeControl()")

        assertFalse("EncaixePrefs nao deve usar runCatching em volta de launch", control.contains("runCatching"))
        assertFalse("EncaixePrefs nao deve checar launched.isFailure", control.contains("launched.isFailure"))
        assertFalse("EncaixePrefs nao deve mencionar Throwable", src.contains("Throwable"))
        assertEquals(
            "os 3 blocos internos devem manter CancellationException e Exception",
            3,
            Regex("""catch\s*\(e:\s*CancellationException\)\s*\{\s*throw\s+e\s*\}\s*catch\s*\(_:\s*Exception\)""")
                .findAll(src)
                .count(),
        )

        val exceptionCatchIdx = control.lastIndexOf("} catch (_: Exception) {")
        val errorCatchIdx = control.lastIndexOf("} catch (error: Error) {")
        assertTrue(
            "rememberPermitirEncaixeControl deve tratar Exception e depois Error",
            exceptionCatchIdx in 0 until errorCatchIdx,
        )

        val exceptionBlock = extractBraceBlock(control, control.indexOf('{', exceptionCatchIdx))
        assertTrue(
            "catch (_: Exception) deve liberar inFlight e incrementar encaixeWriteCyclesForTest",
            exceptionBlock.contains("inFlight.set(false)") &&
                exceptionBlock.contains("encaixeWriteCyclesForTest.incrementAndGet()"),
        )
        assertFalse("catch (_: Exception) nao deve relancar para crashar a UI", exceptionBlock.contains("throw "))

        val errorBlock = extractBraceBlock(control, control.indexOf('{', errorCatchIdx))
        val releaseIdx = errorBlock.indexOf("inFlight.set(false)")
        val cycleIdx = errorBlock.indexOf("encaixeWriteCyclesForTest.incrementAndGet()")
        val rethrowIdx = errorBlock.indexOf("throw error")
        assertTrue(
            "catch (error: Error) deve liberar inFlight, incrementar contador e repropagar error",
            releaseIdx in 0 until cycleIdx && cycleIdx < rethrowIdx,
        )
        assertTrue(
            "guardas estritas de sequencia devem permanecer intactas",
            src.contains("seq > holder.appliedSeq.get()") &&
                src.contains("writeSeq > holder.appliedSeq.get()"),
        )
    }

    private fun assertBusyCleanupContract(
        body: String,
        label: String,
        lockName: String,
        acquireSnippet: String,
        launchSnippet: String,
        busyTrueCall: String,
        busyFalseCall: String,
    ) {
        val acquireIdx = body.indexOf(acquireSnippet)
        val cleanedIdx = body.indexOf("val cleaned = AtomicBoolean(false)")
        val busyTrueIdx = body.indexOf(busyTrueCall)
        val launchIdx = body.indexOf(launchSnippet)
        assertTrue(
            "$label deve declarar cleaned antes de $busyTrueCall e $launchSnippet",
            acquireIdx in 0 until cleanedIdx && cleanedIdx < busyTrueIdx && busyTrueIdx < launchIdx,
        )
        assertFalse(
            "$label nao deve liberar $lockName com compareAndSet(true, false)",
            body.contains("$lockName.compareAndSet(true, false)"),
        )

        val busyCatchIdx = body.indexOf("} catch (failure: Throwable) {", startIndex = busyTrueIdx)
        assertTrue("$label deve proteger $busyTrueCall liberando $lockName em falha", busyCatchIdx in 0 until launchIdx)
        val busyCatchBlock = extractBraceBlock(body, body.indexOf('{', busyCatchIdx))
        assertTrue(
            "$label deve liberar $lockName com cleaned e relancar falha de $busyTrueCall",
            busyCatchBlock.contains("if (cleaned.compareAndSet(false, true))") &&
                busyCatchBlock.contains("$lockName.set(false)") &&
                busyCatchBlock.contains("throw failure"),
        )

        val afterLaunch = body.substring(launchIdx)
        val finallyIdx = afterLaunch.indexOf("} finally {")
        val catchIdx = afterLaunch.indexOf("} catch (failure: Throwable) {")
        val invokeIdx = afterLaunch.indexOf("job.invokeOnCompletion {")
        assertTrue(
            "$label deve ter finally, catch (Throwable) e invokeOnCompletion em ordem",
            finallyIdx in 0 until catchIdx && catchIdx < invokeIdx,
        )

        val segments = listOf(
            "finally" to afterLaunch.substring(finallyIdx, catchIdx),
            "catch" to afterLaunch.substring(catchIdx, invokeIdx),
            "invokeOnCompletion" to afterLaunch.substring(invokeIdx),
        )
        for ((section, segment) in segments) {
            val block = extractSingleCleanedBlock(segment, "$label.$section")
            val busyFalseIdx = block.indexOf(busyFalseCall)
            val innerFinallyIdx = block.indexOf("} finally {")
            val unlockIdx = block.indexOf("$lockName.set(false)")
            assertTrue(
                "$label.$section deve chamar $busyFalseCall antes de liberar $lockName em finally interno",
                busyFalseIdx in 0 until innerFinallyIdx && innerFinallyIdx < unlockIdx,
            )
        }
    }

    private fun extractSingleCleanedBlock(segment: String, label: String): String {
        val guard = "if (cleaned.compareAndSet(false, true)) {"
        val matches = Regex(Regex.escape(guard)).findAll(segment).count()
        assertEquals("$label deve conter exatamente um guard cleaned.compareAndSet", 1, matches)
        val openIdx = segment.indexOf(guard) + guard.length - 1
        return extractBraceBlock(segment, openIdx)
    }

    private fun extractBraceBlock(source: String, openBraceIdx: Int): String {
        require(openBraceIdx in source.indices && source[openBraceIdx] == '{') {
            "indice de abertura invalido: $openBraceIdx"
        }
        var depth = 0
        for (i in openBraceIdx until source.length) {
            when (source[i]) {
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) {
                        return source.substring(openBraceIdx, i + 1)
                    }
                }
            }
        }
        error("bloco nao fechado a partir de $openBraceIdx")
    }
}
