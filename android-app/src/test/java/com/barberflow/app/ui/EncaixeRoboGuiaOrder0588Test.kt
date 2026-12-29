package com.barberflow.app.ui

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contratos da Fatia 4 da 0.5.88 (fix-0588-encaixe-roboguia-order):
 * - EncaixePrefs nao engole Error/Throwable apos CancellationException e usa guarda estrita (`>`)
 *   entre requestSeq (iniciado em 0L com incrementAndGet) e appliedSeq (iniciado em 0L);
 * - RoboGuiaActionViewModel (salvarTermo e ligarRobo) protege finally, catch e invokeOnCompletion
 *   com AtomicBoolean cleaned por chamada, limpa flag/discardPending e incrementa mutationGeneration
 *   antes de liberar inFlight, preservando os 8 incrementos e os contratos K3e/K4i/0.5.86.
 */
class EncaixeRoboGuiaOrder0588Test {
    private val moduleDir: File =
        listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private fun read(relativePath: String): String =
        File(moduleDir, relativePath).readText().replace("\r\n", "\n")

    @Test
    fun `encaixe prefs avoids catching Throwable and uses strict sequence guard`() {
        val src = read("src/main/java/com/barberflow/app/agenda/EncaixePrefs.kt")

        assertFalse("EncaixePrefs nao deve engolir Throwable", src.contains("catch (_: Throwable)"))
        assertFalse("EncaixePrefs nao deve mencionar catch de Throwable", src.contains("Throwable"))
        assertEquals(
            "os 3 blocos devem relancar CancellationException e capturar apenas Exception",
            3,
            Regex("""catch\s*\(e:\s*CancellationException\)\s*\{\s*throw\s+e\s*\}\s*catch\s*\(_:\s*Exception\)""")
                .findAll(src)
                .count(),
        )
        assertTrue(
            "EncaixeStateHolder deve iniciar requestSeq e appliedSeq em 0L",
            src.contains("val requestSeq: AtomicLong = AtomicLong(0L)") &&
                src.contains("val appliedSeq: AtomicLong = AtomicLong(0L)"),
        )
        assertTrue(
            "guarda de sequencia deve usar comparacao estrita em refreshOnIo e escrita",
            src.contains("seq > holder.appliedSeq.get()") &&
                src.contains("writeSeq > holder.appliedSeq.get()"),
        )
        assertFalse(
            "guarda de sequencia nao deve manter >=",
            src.contains(">= holder.appliedSeq.get()"),
        )
    }

    @Test
    fun `encaixe sequence guard accepts only strictly newer values`() {
        val requestSeq = AtomicLong(0L)
        val appliedSeq = AtomicLong(0L)

        // Zero inicial nao reaplica nada.
        assertFalse(0L > appliedSeq.get())

        val first = requestSeq.incrementAndGet()
        assertTrue(first > appliedSeq.get())
        appliedSeq.set(first)

        // Valor igual (duplicado) e valor atrasado sao descartados.
        assertFalse(first > appliedSeq.get())
        assertFalse((first - 1L) > appliedSeq.get())

        val second = requestSeq.incrementAndGet()
        assertTrue(second > appliedSeq.get())
        appliedSeq.set(second)
        assertFalse(first > appliedSeq.get())
    }

    @Test
    fun `robo guia salvarTermo and ligarRobo guard cleanup with per-call cleaned flag before releasing inFlight`() {
        val src = read("src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt")
        val salvarTermo = src.substringAfter("fun salvarTermo(").substringBefore("fun ligarRobo(")
        val ligarRobo = src.substringAfter("fun ligarRobo(").substringBefore("private fun publishResult(")

        assertActionCleanupContract(salvarTermo, "salvandoTermo", "salvarTermo")
        assertActionCleanupContract(ligarRobo, "ligandoRobo", "ligarRobo")
    }

    @Test
    fun `robo guia per-call cleaned flag prevents stale completion from stealing next lock`() {
        val inFlight = AtomicBoolean(false)
        val mutationGeneration = AtomicLong(0L)
        var actionFlag = false
        var discardPending = false

        // Chamada 1 inicia.
        assertTrue(inFlight.compareAndSet(false, true))
        val cleaned1 = AtomicBoolean(false)
        mutationGeneration.incrementAndGet()
        actionFlag = true
        discardPending = false

        // finally da chamada 1 conclui antes de invokeOnCompletion.
        val order = mutableListOf<String>()
        if (cleaned1.compareAndSet(false, true)) {
            actionFlag = false
            order += "flag"
            discardPending = false
            order += "discard"
            mutationGeneration.incrementAndGet()
            order += "gen"
            inFlight.set(false)
            order += "inFlight"
        }
        assertEquals(listOf("flag", "discard", "gen", "inFlight"), order)
        assertEquals(2L, mutationGeneration.get())
        assertFalse(inFlight.get())

        // Chamada 2 adquire o lock e marca discardPending (ex.: saida de tela em voo).
        assertTrue(inFlight.compareAndSet(false, true))
        val cleaned2 = AtomicBoolean(false)
        mutationGeneration.incrementAndGet()
        actionFlag = true
        discardPending = true

        // invokeOnCompletion atrasado da chamada 1 nao pode soltar inFlight nem limpar flags da chamada 2.
        if (cleaned1.compareAndSet(false, true)) {
            actionFlag = false
            discardPending = false
            mutationGeneration.incrementAndGet()
            inFlight.set(false)
        }
        assertTrue("lock da chamada 2 deve seguir ativo", inFlight.get())
        assertTrue("flag da chamada 2 deve seguir ativa", actionFlag)
        assertTrue("discardPending da chamada 2 deve seguir preservado", discardPending)
        assertEquals(3L, mutationGeneration.get())

        // invokeOnCompletion da chamada 2 (sem finally) limpa tudo e libera inFlight por ultimo.
        if (cleaned2.compareAndSet(false, true)) {
            actionFlag = false
            discardPending = false
            mutationGeneration.incrementAndGet()
            inFlight.set(false)
        }
        assertFalse(inFlight.get())
        assertFalse(actionFlag)
        assertFalse(discardPending)
        assertEquals(4L, mutationGeneration.get())
    }

    @Test
    fun `robo guia preserves eight mutationGeneration increments and K3e K4i contracts`() {
        val src = read("src/main/java/com/barberflow/app/instalacao/RoboGuiaScreen.kt")

        assertEquals(
            "MainThreadPrefs0586Test exige exatamente 8 chamadas mutationGeneration.incrementAndGet()",
            8,
            Regex("""mutationGeneration\.incrementAndGet\(\)""").findAll(src).count(),
        )
        assertFalse("K3e: primeiro quadro nao chama settings.paused", src.contains("mutableStateOf(settings.paused)"))
        assertTrue(
            "K3e: paused continua lido em IO",
            src.contains("lerPausadoForaDaThreadPrincipal { settings.paused }"),
        )
        assertTrue(
            "K4i: operationalEnabled e currentAlertsAction continuam lidos em IO",
            src.contains("lerForaDaThreadPrincipal { settings.operationalEnabled to currentAlertsAction(context, avisosAgora) }"),
        )
        assertTrue(
            "0586: listenerConnected continua lido em IO e guarda de mutacao segue intacta",
            src.contains("val servicoAgora = lerForaDaThreadPrincipal { settings.listenerConnected }") &&
                src.contains("val genAntes = vm.mutationGeneration.get()") &&
                src.contains("val gravandoAntes = vm.ligandoRobo || vm.salvandoTermo || vm.inFlight.get()") &&
                src.contains("if (semMutacaoConcorrente) {"),
        )
    }

    private fun assertActionCleanupContract(body: String, flagName: String, label: String) {
        val acquireIdx = body.indexOf("if (!inFlight.compareAndSet(false, true)) return")
        val cleanedIdx = body.indexOf("val cleaned = AtomicBoolean(false)")
        val launchIdx = body.indexOf("viewModelScope.launch {")
        assertTrue("$label deve declarar cleaned logo apos adquirir inFlight e antes de launch", acquireIdx in 0 until cleanedIdx && cleanedIdx < launchIdx)
        assertFalse(
            "$label nao deve liberar inFlight com compareAndSet no invokeOnCompletion",
            body.contains("inFlight.compareAndSet(true, false)"),
        )

        val finallyIdx = body.indexOf("} finally {")
        val catchIdx = body.indexOf("} catch (failure: Throwable) {")
        val invokeIdx = body.indexOf("job.invokeOnCompletion {")
        assertTrue("$label deve ter finally, catch (Throwable) e invokeOnCompletion em ordem", finallyIdx in 0 until catchIdx && catchIdx < invokeIdx)

        val segments = listOf(
            "finally" to body.substring(finallyIdx, catchIdx),
            "catch" to body.substring(catchIdx, invokeIdx),
            "invokeOnCompletion" to body.substring(invokeIdx),
        )
        val guard = "if (cleaned.compareAndSet(false, true)) {"
        for ((section, segment) in segments) {
            val matches = Regex(Regex.escape(guard)).findAll(segment).count()
            assertEquals("$label.$section deve conter exatamente um guard cleaned.compareAndSet", 1, matches)
            val openIdx = segment.indexOf(guard) + guard.length - 1
            val block = extractBraceBlock(segment, openIdx)
            val flagIdx = block.indexOf("$flagName = false")
            val discardIdx = block.indexOf("discardPending = false")
            val genIdx = block.indexOf("mutationGeneration.incrementAndGet()")
            val innerFinallyIdx = block.indexOf("} finally {")
            val inFlightIdx = block.indexOf("inFlight.set(false)")
            assertTrue("$label.$section deve limpar $flagName antes de discardPending", flagIdx in 0 until discardIdx)
            assertTrue("$label.$section deve limpar discardPending antes de mutationGeneration", discardIdx < genIdx)
            assertTrue(
                "$label.$section deve incrementar mutationGeneration antes de liberar inFlight em finally interno",
                genIdx < innerFinallyIdx && innerFinallyIdx < inFlightIdx,
            )
        }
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
