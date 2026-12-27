package com.barberflow.app.ui

import androidx.compose.ui.semantics.LiveRegionMode
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.RESTORE_PREFERENCES_CLEANUP_NOTICE
import com.barberflow.app.ScheduleInputException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Regras puras da faixa de aviso: tempo de permanência, liveRegion e classificação do `execute`. */
class FeedbackTest {
    @Test fun `feedbackAutoDismissMs dismisses SUCCESS after 4s and keeps WARNING and ERROR until dismissed`() {
        assertEquals(4_000L, feedbackAutoDismissMs(FeedbackKind.SUCCESS))
        assertNull(feedbackAutoDismissMs(FeedbackKind.WARNING))
        assertNull(feedbackAutoDismissMs(FeedbackKind.ERROR))
    }

    @Test fun `feedbackLiveRegion uses Polite for SUCCESS and WARNING and Assertive for ERROR`() {
        assertEquals(LiveRegionMode.Polite, feedbackLiveRegion(FeedbackKind.SUCCESS))
        assertEquals(LiveRegionMode.Polite, feedbackLiveRegion(FeedbackKind.WARNING))
        assertEquals(LiveRegionMode.Assertive, feedbackLiveRegion(FeedbackKind.ERROR))
    }

    @Test fun `parseFeedbackKind restores known values and falls back to SUCCESS`() {
        for (kind in FeedbackKind.entries) {
            assertEquals(kind, parseFeedbackKind(kind.name))
        }
        assertEquals(FeedbackKind.SUCCESS, parseFeedbackKind("DESCONHECIDO"))
    }

    @Test fun `execute shows FeedbackNotice message as WARNING`() = runBlocking {
        val busyLog = mutableListOf<Boolean>()
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { busyLog += it },
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { throw FeedbackNotice("x") }
        }
        assertEquals(listOf("x" to FeedbackKind.WARNING), shown)
        assertEquals(listOf(true, false), busyLog)
    }

    @Test fun `execute shows returned string as SUCCESS and propagates empty string to clear`() = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { "Salvo." }
        }
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { "" }
        }
        assertEquals(listOf("Salvo." to FeedbackKind.SUCCESS, "" to FeedbackKind.SUCCESS), shown)
    }

    @Test fun `execute keeps ScheduleInputException, IllegalArgumentException and generic errors as ERROR`() = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        for (failure in listOf(
            ScheduleInputException("Horário inválido."),
            IllegalArgumentException("bad"),
            IllegalStateException("boom"),
        )) {
            val busyLog = mutableListOf<Boolean>()
            coroutineScope {
                val execute = operationalExecute(
                    scope = this,
                    dispatcher = Dispatchers.Unconfined,
                    onBusyChange = { busyLog += it },
                    onFeedback = { text, kind -> shown += text to kind },
                )
                execute { throw failure }
            }
            assertEquals("busy precisa voltar a falso após ${failure::class.simpleName}", listOf(true, false), busyLog)
        }
        assertEquals(
            listOf(
                "Horário inválido." to FeedbackKind.ERROR,
                "Confira os campos: valores ou intervalo inválidos." to FeedbackKind.ERROR,
                "Não foi possível salvar. Seus dados anteriores foram preservados." to FeedbackKind.ERROR,
            ),
            shown,
        )
    }

    @Test fun `execute does not turn CancellationException into feedback and resets busy`() = runBlocking {
        val busyLog = mutableListOf<Boolean>()
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { busyLog += it },
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { throw CancellationException("cancelled") }
        }
        assertTrue(shown.isEmpty())
        assertEquals(listOf(true, false), busyLog)
    }

    /** Cancela quem pediu (o giro) com o bloco já rodando; ele termina depois, sem nenhuma suspensão que perceba o cancelamento. */
    private fun giraAntesDeTerminar(resultado: String): Pair<List<Pair<String, FeedbackKind>>, List<Boolean>> = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        val busyLog = mutableListOf<Boolean>()
        val comecou = CompletableDeferred<Unit>()
        val podeTerminar = CountDownLatch(1)
        val tela = Job()
        val execute = operationalExecute(
            scope = CoroutineScope(coroutineContext + tela),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyLog += it },
            onFeedback = { text, kind -> shown += text to kind },
        )
        execute {
            comecou.complete(Unit)
            check(podeTerminar.await(10, TimeUnit.SECONDS)) { "a tela não foi cancelada" }
            resultado
        }
        comecou.await()
        tela.cancel()
        podeTerminar.countDown()
        tela.join()
        shown to busyLog
    }

    @Test fun `execute still shows the result when rotation cancels the screen before the finished action returns`() {
        val (shown, busyLog) = giraAntesDeTerminar("Salvo.")
        assertEquals(listOf("Salvo." to FeedbackKind.SUCCESS), shown)
        assertEquals(listOf(true, false), busyLog)
    }

    @Test fun `execute stays silent on rotation when the action finished without a message`() {
        val (shown, busyLog) = giraAntesDeTerminar("")
        assertTrue(shown.isEmpty())
        assertEquals(listOf(true, false), busyLog)
    }

    @Test fun `execute discards reentrant call while another action is in flight and accepts next after completion`() = runBlocking {
        val gate = CompletableDeferred<String>()
        val busyLog = mutableListOf<Boolean>()
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        var runs = 0

        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { busyLog += it },
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute {
                runs++
                gate.await()
            }
            // Segunda chamada imediata (toque duplo): deve ser descartada sem rodar o bloco nem apagar o aviso.
            execute {
                runs++
                ""
            }
            // launch only starts the first block on the next turn of the event loop.
            kotlinx.coroutines.yield()
            assertEquals("segunda chamada não pode reentrar enquanto a primeira está em andamento", 1, runs)
            assertEquals(listOf(true), busyLog)

            gate.complete("Agendamento salvo.")
        }

        assertEquals(1, runs)
        assertEquals(listOf("Agendamento salvo." to FeedbackKind.SUCCESS), shown)
        assertEquals(listOf(true, false), busyLog)

        // Depois de terminar, uma nova chamada volta a ser aceita.
        coroutineScope {
            val sharedLock = AtomicBoolean(false)
            val first = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { text, kind -> shown += text to kind },
                inFlight = sharedLock,
            )
            val second = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { text, kind -> shown += text to kind },
                inFlight = sharedLock,
            )
            val secondGate = CompletableDeferred<String>()
            var sharedRuns = 0
            first {
                sharedRuns++
                secondGate.await()
            }
            // Simula recomposição gerando outro lambda com a mesma trava compartilhada.
            second {
                sharedRuns++
                "Duplicado."
            }
            // The launched action only starts when this coroutine yields: give it the turn first.
            repeat(10) { if (sharedRuns == 0) kotlinx.coroutines.yield() }
            assertEquals(1, sharedRuns)
            secondGate.complete("Cliente salvo.")
        }
        assertEquals(
            listOf(
                "Agendamento salvo." to FeedbackKind.SUCCESS,
                "Cliente salvo." to FeedbackKind.SUCCESS,
            ),
            shown,
        )
    }

    @Test fun `runInsideOverlay routes failures to overlay callback and leaves host feedback empty`() = runBlocking {
        val overlayErrors = mutableListOf<String>()

        val success = runInsideOverlay(
            onError = { overlayErrors += it },
            mainDispatcher = Dispatchers.Unconfined,
        ) {
            "Serviço salvo."
        }
        assertEquals("Serviço salvo.", success)
        assertTrue(overlayErrors.isEmpty())

        val onScheduleError = runInsideOverlay(
            onError = { overlayErrors += it },
            mainDispatcher = Dispatchers.Unconfined,
        ) {
            throw ScheduleInputException("Horário inválido.")
        }
        assertEquals("", onScheduleError)

        val onNotice = runInsideOverlay(
            onError = { overlayErrors += it },
            mainDispatcher = Dispatchers.Unconfined,
        ) {
            throw FeedbackNotice("Aviso interno.")
        }
        assertEquals("", onNotice)

        val onGenericError = runInsideOverlay(
            onError = { overlayErrors += it },
            mainDispatcher = Dispatchers.Unconfined,
        ) {
            throw IllegalStateException("disk full")
        }
        assertEquals("", onGenericError)

        assertEquals(
            listOf(
                "Horário inválido.",
                "Aviso interno.",
                "Não foi possível salvar. Seus dados anteriores foram preservados.",
            ),
            overlayErrors,
        )

        var cancelled = false
        try {
            runInsideOverlay(
                onError = { overlayErrors += it },
                mainDispatcher = Dispatchers.Unconfined,
            ) {
                throw CancellationException("cancel")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("CancellationException deve ser relançada", cancelled)
        assertEquals(3, overlayErrors.size)
    }

    /** Gira (cancela quem chamou) durante a gravação, com um filho ainda encerrando, como o `withTransaction` do Room deixa. */
    private fun resultadoAposGirar(gravar: suspend (suspend () -> String) -> String): String? = runBlocking {
        val gravando = CompletableDeferred<Unit>()
        val podeTerminar = CompletableDeferred<Unit>()
        val filhoTermina = CompletableDeferred<Unit>()
        var recebido: String? = null
        val tela = launch(Dispatchers.Default) {
            recebido = try {
                gravar {
                    CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) { filhoTermina.await() }
                    gravando.complete(Unit)
                    podeTerminar.await()
                    "salvo com aviso"
                }
            } catch (notice: FeedbackNotice) {
                "recusa: ${notice.message}"
            }
        }
        gravando.await()
        tela.cancel()
        podeTerminar.complete(Unit)
        delay(1_000)
        filhoTermina.complete(Unit)
        tela.join()
        recebido
    }

    @Test fun `finishDespiteRotation still returns the result when the screen rotates while saving`() {
        assertNull(
            "controle: sem a ajuda o resultado se perde; se isto mudar, finishDespiteRotation pode sair",
            resultadoAposGirar { gravacao -> withContext(NonCancellable) { gravacao() } },
        )
        assertEquals("salvo com aviso", resultadoAposGirar { gravacao -> finishDespiteRotation { gravacao() } })
        assertEquals(
            "recusa: não deu",
            resultadoAposGirar { gravacao ->
                finishDespiteRotation {
                    gravacao()
                    throw FeedbackNotice("não deu")
                }
            },
        )
    }

    @Test fun `restore preferences cleanup notice points to Conversas and Ligar o robo without obsolete copy`() {
        assertTrue(RESTORE_PREFERENCES_CLEANUP_NOTICE.contains("Instalação › Ligar o robô"))
        assertFalse(RESTORE_PREFERENCES_CLEANUP_NOTICE.contains("teste de mensagens", ignoreCase = true))
        assertFalse(RESTORE_PREFERENCES_CLEANUP_NOTICE.contains("Instalação › Funcionamento", ignoreCase = true))
    }

    @Test fun `updateScreenAfterSave runs update while active and skips without throwing when cancelled`() = runBlocking {
        var ranActive = false
        val activeResult = withContext(Dispatchers.IO) {
            updateScreenAfterSave(mainDispatcher = Dispatchers.Default) {
                ranActive = true
            }
        }
        assertTrue(activeResult)
        assertTrue(ranActive)

        val tela = Job()
        var ranCancelled = false
        var cancelledResult: Boolean? = null
        val job = CoroutineScope(coroutineContext + tela).launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                tela.cancel()
            }
            cancelledResult = updateScreenAfterSave(mainDispatcher = Dispatchers.Default) {
                ranCancelled = true
            }
        }
        job.join()
        assertEquals(false, cancelledResult)
        assertFalse(ranCancelled)
    }

    @Test fun `execute with updateScreenAfterSave delivers success and FeedbackNotice after rotation`() = runBlocking {
        // 1) Texto de sucesso sobrevive ao giro quando a limpeza da tela usa updateScreenAfterSave.
        val shownSuccess = mutableListOf<Pair<String, FeedbackKind>>()
        val busySuccess = mutableListOf<Boolean>()
        val gravandoSuccess = CompletableDeferred<Unit>()
        val soltarSuccess = CountDownLatch(1)
        var limpouTelaSuccess = false
        val telaSuccess = Job()
        val executeSuccess = operationalExecute(
            scope = CoroutineScope(coroutineContext + telaSuccess),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busySuccess += it },
            onFeedback = { text, kind -> shownSuccess += text to kind },
        )
        executeSuccess {
            withContext(NonCancellable) {
                gravandoSuccess.complete(Unit)
                check(soltarSuccess.await(10, TimeUnit.SECONDS)) { "a tela não foi cancelada" }
            }
            updateScreenAfterSave(mainDispatcher = Dispatchers.Default) {
                limpouTelaSuccess = true
            }
            "Agendamento salvo."
        }
        gravandoSuccess.await()
        telaSuccess.cancel()
        soltarSuccess.countDown()
        telaSuccess.join()
        assertFalse(limpouTelaSuccess)
        assertEquals(listOf("Agendamento salvo." to FeedbackKind.SUCCESS), shownSuccess)
        assertEquals(listOf(true, false), busySuccess)

        // 2) Ressalva (FeedbackNotice) lançada depois da limpeza também sobrevive ao giro.
        val shownNotice = mutableListOf<Pair<String, FeedbackKind>>()
        val busyNotice = mutableListOf<Boolean>()
        val gravandoNotice = CompletableDeferred<Unit>()
        val soltarNotice = CountDownLatch(1)
        var limpouTelaNotice = false
        val telaNotice = Job()
        val executeNotice = operationalExecute(
            scope = CoroutineScope(coroutineContext + telaNotice),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyNotice += it },
            onFeedback = { text, kind -> shownNotice += text to kind },
        )
        executeNotice {
            withContext(NonCancellable) {
                gravandoNotice.complete(Unit)
                check(soltarNotice.await(10, TimeUnit.SECONDS)) { "a tela não foi cancelada" }
            }
            updateScreenAfterSave(mainDispatcher = Dispatchers.Default) {
                limpouTelaNotice = true
            }
            throw FeedbackNotice("Bloqueio salvo. Confira os agendamentos já marcados.")
        }
        gravandoNotice.await()
        telaNotice.cancel()
        soltarNotice.countDown()
        telaNotice.join()
        assertFalse(limpouTelaNotice)
        assertEquals(
            listOf("Bloqueio salvo. Confira os agendamentos já marcados." to FeedbackKind.WARNING),
            shownNotice,
        )
        assertEquals(listOf(true, false), busyNotice)
    }

    @Test fun `cancelling before saving stays silent without running save or screen update`() = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        val busyLog = mutableListOf<Boolean>()
        val entrou = CompletableDeferred<Unit>()
        val esperaAntesDeGravar = CompletableDeferred<Unit>()
        var gravou = false
        var limpouTela = false
        val tela = Job()
        val execute = operationalExecute(
            scope = CoroutineScope(coroutineContext + tela),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyLog += it },
            onFeedback = { text, kind -> shown += text to kind },
        )
        execute {
            entrou.complete(Unit)
            esperaAntesDeGravar.await()
            withContext(NonCancellable) {
                gravou = true
            }
            updateScreenAfterSave(mainDispatcher = Dispatchers.Default) {
                limpouTela = true
            }
            "Agendamento salvo."
        }
        entrou.await()
        tela.cancel()
        tela.join()
        assertFalse("cancelamento antes de gravar não pode gravar", gravou)
        assertFalse("cancelamento antes de gravar não pode limpar a tela", limpouTela)
        assertTrue("cancelamento antes de gravar não pode mostrar aviso; mostrou: $shown", shown.isEmpty())
        assertEquals(listOf(true, false), busyLog)
    }

    @Test fun `runInsideOverlay rethrows FeedbackNotice and Exception to host when rotation cancels before overlay receives error`() = runBlocking {
        // 1) Recusa (FeedbackNotice) após giro chega ao host como WARNING, sem acionar a folha descartada.
        val shownNotice = mutableListOf<Pair<String, FeedbackKind>>()
        val busyNotice = mutableListOf<Boolean>()
        val overlayNoticeErrors = mutableListOf<String>()
        val gravandoNotice = CompletableDeferred<Unit>()
        val soltarNotice = CountDownLatch(1)
        val telaNotice = Job()
        val executeNotice = operationalExecute(
            scope = CoroutineScope(coroutineContext + telaNotice),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyNotice += it },
            onFeedback = { text, kind -> shownNotice += text to kind },
        )
        executeNotice {
            runInsideOverlay(
                onError = { overlayNoticeErrors += it },
                mainDispatcher = Dispatchers.Default,
            ) {
                finishDespiteRotation {
                    gravandoNotice.complete(Unit)
                    check(soltarNotice.await(10, TimeUnit.SECONDS)) { "a tela não foi cancelada" }
                    throw FeedbackNotice("Já existe um serviço com esse nome.")
                }
            }
        }
        gravandoNotice.await()
        telaNotice.cancel()
        soltarNotice.countDown()
        telaNotice.join()
        assertTrue("folha descartada não deve receber o erro", overlayNoticeErrors.isEmpty())
        assertEquals(listOf("Já existe um serviço com esse nome." to FeedbackKind.WARNING), shownNotice)
        assertEquals(listOf(true, false), busyNotice)

        // 2) Erro genérico após giro chega ao host como ERROR, sem acionar a folha descartada.
        val shownError = mutableListOf<Pair<String, FeedbackKind>>()
        val busyError = mutableListOf<Boolean>()
        val overlayGenericErrors = mutableListOf<String>()
        val gravandoError = CompletableDeferred<Unit>()
        val soltarError = CountDownLatch(1)
        val telaError = Job()
        val executeError = operationalExecute(
            scope = CoroutineScope(coroutineContext + telaError),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyError += it },
            onFeedback = { text, kind -> shownError += text to kind },
        )
        executeError {
            runInsideOverlay(
                onError = { overlayGenericErrors += it },
                mainDispatcher = Dispatchers.Default,
            ) {
                finishDespiteRotation {
                    gravandoError.complete(Unit)
                    check(soltarError.await(10, TimeUnit.SECONDS)) { "a tela não foi cancelada" }
                    throw IllegalStateException("falha de disco")
                }
            }
        }
        gravandoError.await()
        telaError.cancel()
        soltarError.countDown()
        telaError.join()
        assertTrue("folha descartada não deve receber o erro", overlayGenericErrors.isEmpty())
        assertEquals(
            listOf("Não foi possível salvar. Seus dados anteriores foram preservados." to FeedbackKind.ERROR),
            shownError,
        )
        assertEquals(listOf(true, false), busyError)

        // 3) Cancelamento antes de qualquer resposta continua calado.
        val shownCancelled = mutableListOf<Pair<String, FeedbackKind>>()
        val busyCancelled = mutableListOf<Boolean>()
        val overlayCancelledErrors = mutableListOf<String>()
        val entrou = CompletableDeferred<Unit>()
        val aguarda = CompletableDeferred<Unit>()
        val telaCancelled = Job()
        val executeCancelled = operationalExecute(
            scope = CoroutineScope(coroutineContext + telaCancelled),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyCancelled += it },
            onFeedback = { text, kind -> shownCancelled += text to kind },
        )
        executeCancelled {
            runInsideOverlay(
                onError = { overlayCancelledErrors += it },
                mainDispatcher = Dispatchers.Default,
            ) {
                entrou.complete(Unit)
                aguarda.await()
                "Serviço salvo."
            }
        }
        entrou.await()
        telaCancelled.cancel()
        telaCancelled.join()
        assertTrue(overlayCancelledErrors.isEmpty())
        assertTrue("cancelamento antes de resposta não pode mostrar aviso", shownCancelled.isEmpty())
        assertEquals(listOf(true, false), busyCancelled)
    }

    @Test fun `runInsideOverlay does not duplicate to host when overlay already received error before cancellation`() = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        val busyLog = mutableListOf<Boolean>()
        val overlayErrors = mutableListOf<String>()
        val tela = Job()
        val execute = operationalExecute(
            scope = CoroutineScope(coroutineContext + tela),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyLog += it },
            onFeedback = { text, kind -> shown += text to kind },
        )
        execute {
            runInsideOverlay(
                onError = { message ->
                    overlayErrors += message
                    // Simula cancelamento na fronteira logo após a folha já ter recebido o erro.
                    tela.cancel()
                },
                mainDispatcher = Dispatchers.Default,
            ) {
                throw FeedbackNotice("Já existe um serviço com esse nome.")
            }
        }
        tela.join()
        assertEquals(listOf("Já existe um serviço com esse nome."), overlayErrors)
        assertTrue("erro já entregue à folha não pode duplicar no host; mostrou: $shown", shown.isEmpty())
        assertEquals(listOf(true, false), busyLog)
    }

    @Test fun `execute delivers FeedbackNotice and Exception when scope is cancelled while block runs`() = runBlocking {
        val noticeShown = mutableListOf<Pair<String, FeedbackKind>>()
        val noticeBusy = mutableListOf<Boolean>()
        val noticeStarted = CompletableDeferred<Unit>()
        val noticeRelease = CountDownLatch(1)
        val noticeThrown = CountDownLatch(1)
        val noticeChildDone = CompletableDeferred<Unit>()
        val noticeScopeJob = Job()
        val executeNotice = operationalExecute(
            scope = CoroutineScope(coroutineContext + noticeScopeJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { noticeBusy += it },
            onFeedback = { text, kind -> noticeShown += text to kind },
        )
        executeNotice {
            CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    noticeChildDone.await()
                }
            }
            noticeStarted.complete(Unit)
            check(noticeRelease.await(10, TimeUnit.SECONDS))
            try {
                throw FeedbackNotice("Aviso na rotação.")
            } finally {
                noticeThrown.countDown()
            }
        }
        noticeStarted.await()
        noticeScopeJob.cancel()
        noticeRelease.countDown()
        check(noticeThrown.await(10, TimeUnit.SECONDS))
        noticeChildDone.complete(Unit)
        noticeScopeJob.join()
        assertEquals(listOf("Aviso na rotação." to FeedbackKind.WARNING), noticeShown)
        assertEquals(listOf(true, false), noticeBusy)

        val errorShown = mutableListOf<Pair<String, FeedbackKind>>()
        val errorBusy = mutableListOf<Boolean>()
        val errorStarted = CompletableDeferred<Unit>()
        val errorRelease = CountDownLatch(1)
        val errorThrown = CountDownLatch(1)
        val errorChildDone = CompletableDeferred<Unit>()
        val errorScopeJob = Job()
        val executeError = operationalExecute(
            scope = CoroutineScope(coroutineContext + errorScopeJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { errorBusy += it },
            onFeedback = { text, kind -> errorShown += text to kind },
        )
        executeError {
            CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    errorChildDone.await()
                }
            }
            errorStarted.complete(Unit)
            check(errorRelease.await(10, TimeUnit.SECONDS))
            try {
                throw IllegalStateException("falha na rotação")
            } finally {
                errorThrown.countDown()
            }
        }
        errorStarted.await()
        errorScopeJob.cancel()
        errorRelease.countDown()
        check(errorThrown.await(10, TimeUnit.SECONDS))
        errorChildDone.complete(Unit)
        errorScopeJob.join()
        assertEquals(
            listOf("Não foi possível salvar. Seus dados anteriores foram preservados." to FeedbackKind.ERROR),
            errorShown,
        )
        assertEquals(listOf(true, false), errorBusy)

        val cancelShown = mutableListOf<Pair<String, FeedbackKind>>()
        val cancelBusy = mutableListOf<Boolean>()
        val cancelStarted = CompletableDeferred<Unit>()
        val cancelRelease = CountDownLatch(1)
        val cancelScopeJob = Job()
        val executeCancel = operationalExecute(
            scope = CoroutineScope(coroutineContext + cancelScopeJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { cancelBusy += it },
            onFeedback = { text, kind -> cancelShown += text to kind },
        )
        executeCancel {
            cancelStarted.complete(Unit)
            check(cancelRelease.await(10, TimeUnit.SECONDS))
            throw CancellationException("cancelado")
        }
        cancelStarted.await()
        cancelScopeJob.cancel()
        cancelRelease.countDown()
        cancelScopeJob.join()
        assertTrue(cancelShown.isEmpty())
        assertEquals(listOf(true, false), cancelBusy)
    }

    @Test fun `OverlayMountState starts active toggles on dispose and reactivates on remount`() {
        val state = OverlayMountState()
        assertTrue(state.isActive())
        state.markDisposed()
        assertFalse(state.isActive())
        state.markActive()
        assertTrue(state.isActive())
    }

    @Test fun `unmounted panel returns success to host propagates errors and throws QUESTION_LOST_NOTICE`() = runBlocking {
        // 1) Sucesso após desmontar não executa atualização no painel morto e devolve a mensagem ao host.
        val mountSuccess = OverlayMountState()
        val shownSuccess = mutableListOf<Pair<String, FeedbackKind>>()
        val busySuccess = mutableListOf<Boolean>()
        var updatedDeadPanel = false
        val startedSuccess = CompletableDeferred<Unit>()
        val releaseSuccess = CountDownLatch(1)
        val hostSuccessJob = Job()
        val executeSuccess = operationalExecute(
            scope = CoroutineScope(coroutineContext + hostSuccessJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busySuccess += it },
            onFeedback = { text, kind -> shownSuccess += text to kind },
        )
        executeSuccess {
            runInsideOverlay(
                onError = { error("painel desmontado não pode receber erro") },
                mainDispatcher = Dispatchers.Default,
                isActive = mountSuccess::isActive,
            ) {
                startedSuccess.complete(Unit)
                check(releaseSuccess.await(10, TimeUnit.SECONDS))
                if (
                    updateScreenAfterSave(
                        mainDispatcher = Dispatchers.Default,
                        isActive = mountSuccess::isActive,
                    ) {
                        updatedDeadPanel = true
                    }
                ) {
                    ""
                } else {
                    "Configuração salva."
                }
            }
        }
        startedSuccess.await()
        mountSuccess.markDisposed()
        releaseSuccess.countDown()
        hostSuccessJob.complete()
        hostSuccessJob.join()
        assertFalse("painel desmontado não pode executar updateScreenAfterSave", updatedDeadPanel)
        assertEquals(listOf("Configuração salva." to FeedbackKind.SUCCESS), shownSuccess)
        assertEquals(listOf(true, false), busySuccess)

        // 2) FeedbackNotice após desmontar não chama onError morto e chega ao host como WARNING.
        val mountNotice = OverlayMountState()
        val shownNotice = mutableListOf<Pair<String, FeedbackKind>>()
        val busyNotice = mutableListOf<Boolean>()
        val overlayNoticeErrors = mutableListOf<String>()
        val startedNotice = CompletableDeferred<Unit>()
        val releaseNotice = CountDownLatch(1)
        val hostNoticeJob = Job()
        val executeNotice = operationalExecute(
            scope = CoroutineScope(coroutineContext + hostNoticeJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyNotice += it },
            onFeedback = { text, kind -> shownNotice += text to kind },
        )
        executeNotice {
            runInsideOverlay(
                onError = { overlayNoticeErrors += it },
                mainDispatcher = Dispatchers.Default,
                isActive = mountNotice::isActive,
            ) {
                startedNotice.complete(Unit)
                check(releaseNotice.await(10, TimeUnit.SECONDS))
                throw FeedbackNotice("Não foi possível salvar agora. Tente novamente.")
            }
        }
        startedNotice.await()
        mountNotice.markDisposed()
        releaseNotice.countDown()
        hostNoticeJob.complete()
        hostNoticeJob.join()
        assertTrue("painel desmontado não pode receber FeedbackNotice", overlayNoticeErrors.isEmpty())
        assertEquals(
            listOf("Não foi possível salvar agora. Tente novamente." to FeedbackKind.WARNING),
            shownNotice,
        )
        assertEquals(listOf(true, false), busyNotice)

        // 3) Exceção genérica após desmontar não chama onError morto e chega ao host como ERROR.
        val mountError = OverlayMountState()
        val shownError = mutableListOf<Pair<String, FeedbackKind>>()
        val busyError = mutableListOf<Boolean>()
        val overlayGenericErrors = mutableListOf<String>()
        val startedError = CompletableDeferred<Unit>()
        val releaseError = CountDownLatch(1)
        val hostErrorJob = Job()
        val executeError = operationalExecute(
            scope = CoroutineScope(coroutineContext + hostErrorJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyError += it },
            onFeedback = { text, kind -> shownError += text to kind },
        )
        executeError {
            runInsideOverlay(
                onError = { overlayGenericErrors += it },
                mainDispatcher = Dispatchers.Default,
                isActive = mountError::isActive,
            ) {
                startedError.complete(Unit)
                check(releaseError.await(10, TimeUnit.SECONDS))
                throw IllegalStateException("falha simulada")
            }
        }
        startedError.await()
        mountError.markDisposed()
        releaseError.countDown()
        hostErrorJob.complete()
        hostErrorJob.join()
        assertTrue("painel desmontado não pode receber exceção", overlayGenericErrors.isEmpty())
        assertEquals(
            listOf("Não foi possível salvar. Seus dados anteriores foram preservados." to FeedbackKind.ERROR),
            shownError,
        )
        assertEquals(listOf(true, false), busyError)

        // 4) askOnScreen após desmontar não abre diálogo no painel morto e lança QUESTION_LOST_NOTICE ao host.
        val mountAsk = OverlayMountState()
        val shownAsk = mutableListOf<Pair<String, FeedbackKind>>()
        val busyAsk = mutableListOf<Boolean>()
        var askedDeadPanel = false
        val startedAsk = CompletableDeferred<Unit>()
        val releaseAsk = CountDownLatch(1)
        val hostAskJob = Job()
        val executeAsk = operationalExecute(
            scope = CoroutineScope(coroutineContext + hostAskJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = { busyAsk += it },
            onFeedback = { text, kind -> shownAsk += text to kind },
        )
        executeAsk {
            startedAsk.complete(Unit)
            check(releaseAsk.await(10, TimeUnit.SECONDS))
            askOnScreen(
                mainDispatcher = Dispatchers.Default,
                isActive = mountAsk::isActive,
            ) {
                askedDeadPanel = true
            }
            ""
        }
        startedAsk.await()
        mountAsk.markDisposed()
        releaseAsk.countDown()
        hostAskJob.complete()
        hostAskJob.join()
        assertFalse("painel desmontado não pode abrir confirmação", askedDeadPanel)
        assertEquals(listOf(QUESTION_LOST_NOTICE to FeedbackKind.WARNING), shownAsk)
        assertEquals(listOf(true, false), busyAsk)

        // 5) Controle: enquanto montado, erro fica no painel (não duplica no host) e askOnScreen executa normalmente.
        val mountAlive = OverlayMountState()
        val shownAlive = mutableListOf<Pair<String, FeedbackKind>>()
        val overlayAliveErrors = mutableListOf<String>()
        var askedAlivePanel = false
        val hostAliveJob = Job()
        val executeAlive = operationalExecute(
            scope = CoroutineScope(coroutineContext + hostAliveJob),
            dispatcher = Dispatchers.IO,
            onBusyChange = {},
            onFeedback = { text, kind -> shownAlive += text to kind },
        )
        executeAlive {
            val result = runInsideOverlay(
                onError = { overlayAliveErrors += it },
                mainDispatcher = Dispatchers.Default,
                isActive = mountAlive::isActive,
            ) {
                throw FeedbackNotice("Erro local.")
            }
            askOnScreen(
                mainDispatcher = Dispatchers.Default,
                isActive = mountAlive::isActive,
            ) {
                askedAlivePanel = true
            }
            result
        }
        hostAliveJob.complete()
        hostAliveJob.join()
        assertEquals(listOf("Erro local."), overlayAliveErrors)
        assertEquals(listOf("" to FeedbackKind.SUCCESS), shownAlive)
        assertTrue(askedAlivePanel)
    }

    @Test fun `runInsideOverlay rethrows to host without calling onError when shouldShowInHost becomes true`() = runBlocking {
        // 1) FeedbackNotice com isActive=true e shouldShowInHost passando para true durante o IO chega ao host como WARNING.
        val startedNotice = CompletableDeferred<Unit>()
        val releaseNotice = CountDownLatch(1)
        val showInHostNotice = AtomicBoolean(false)
        val overlayNoticeErrors = mutableListOf<String>()
        val shownNotice = mutableListOf<Pair<String, FeedbackKind>>()
        val jobNotice = Job()
        val executeNotice = operationalExecute(
            scope = CoroutineScope(coroutineContext + jobNotice),
            dispatcher = Dispatchers.IO,
            onBusyChange = {},
            onFeedback = { text, kind -> shownNotice += text to kind },
        )
        executeNotice {
            runInsideOverlay(
                onError = { overlayNoticeErrors += it },
                mainDispatcher = Dispatchers.Default,
                isActive = { true },
                shouldShowInHost = { showInHostNotice.get() },
            ) {
                startedNotice.complete(Unit)
                check(releaseNotice.await(10, TimeUnit.SECONDS))
                throw FeedbackNotice("Aviso de notificação.")
            }
        }
        startedNotice.await()
        showInHostNotice.set(true)
        releaseNotice.countDown()
        jobNotice.complete()
        jobNotice.join()
        assertTrue("com shouldShowInHost=true, onError local não deve ser chamado", overlayNoticeErrors.isEmpty())
        assertEquals(listOf("Aviso de notificação." to FeedbackKind.WARNING), shownNotice)

        // 2) Exceção genérica com isActive=true e shouldShowInHost passando para true durante o IO chega ao host como ERROR.
        val startedError = CompletableDeferred<Unit>()
        val releaseError = CountDownLatch(1)
        val showInHostError = AtomicBoolean(false)
        val overlayGenericErrors = mutableListOf<String>()
        val shownError = mutableListOf<Pair<String, FeedbackKind>>()
        val jobError = Job()
        val executeError = operationalExecute(
            scope = CoroutineScope(coroutineContext + jobError),
            dispatcher = Dispatchers.IO,
            onBusyChange = {},
            onFeedback = { text, kind -> shownError += text to kind },
        )
        executeError {
            runInsideOverlay(
                onError = { overlayGenericErrors += it },
                mainDispatcher = Dispatchers.Default,
                isActive = { true },
                shouldShowInHost = { showInHostError.get() },
            ) {
                startedError.complete(Unit)
                check(releaseError.await(10, TimeUnit.SECONDS))
                throw IllegalStateException("falha durante notificação")
            }
        }
        startedError.await()
        showInHostError.set(true)
        releaseError.countDown()
        jobError.complete()
        jobError.join()
        assertTrue("com shouldShowInHost=true, onError local não deve ser chamado", overlayGenericErrors.isEmpty())
        assertEquals(
            listOf("Não foi possível salvar. Seus dados anteriores foram preservados." to FeedbackKind.ERROR),
            shownError,
        )

        // 3) Controle: enquanto isActive=true e shouldShowInHost=false, o erro fica na folha e retorna vazio.
        val controlErrors = mutableListOf<String>()
        val controlResult = runInsideOverlay(
            onError = { controlErrors += it },
            mainDispatcher = Dispatchers.Unconfined,
            isActive = { true },
            shouldShowInHost = { false },
        ) {
            throw FeedbackNotice("Erro local.")
        }
        assertEquals("", controlResult)
        assertEquals(listOf("Erro local."), controlErrors)
    }

    @Test fun `claimFailure defers and preserves failure while pendingNotificationNavigation is true`() {
        val state = OperationalExecutionState()
        val origin = Any()
        state.deliverFeedback(origin, "Falha de teste.", FeedbackKind.WARNING)
        state.updatePendingNotificationNavigation(true)

        assertNull("com notificação pendente, claimFailure não deve assumir o erro", state.claimFailure())
        assertEquals("Falha de teste." to FeedbackKind.WARNING, state.pendingFeedback)
        assertNull(state.claimedFailure)

        state.updatePendingNotificationNavigation(false)
        assertEquals("Falha de teste.", state.claimFailure())
        assertNull(state.pendingFeedback)
        assertEquals("Falha de teste.", state.claimedFailure)
        assertNull("após assumida uma vez, não deve repetir", state.claimFailure())
    }
}
