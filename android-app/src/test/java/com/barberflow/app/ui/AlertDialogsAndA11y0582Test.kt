package com.barberflow.app.ui

import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.TeamSchedulePanel
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationPanelViewModel
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.activation.activationPanelViewModelFactory
import com.barberflow.app.agenda.AgendaDatePickerDialog
import com.barberflow.app.agenda.AgendaTimePickerDialog
import com.barberflow.app.agenda.TrocarClienteConfirmDialog
import com.barberflow.app.agenda.agendaNowEpochMs
import com.barberflow.app.clientesconversas.ClientesTextos
import com.barberflow.app.clientesconversas.ConfirmacaoPilula
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.instalacao.CopiaPanel
import com.barberflow.app.instalacao.EstadoPasso
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.instalacao.GuiaStepCard
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.CopiaActions
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.screens.hojeNowEpochMs
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regressões de `AlertDialog` em `320dp @ 2,0x` e `360dp @ 1,0x`, alvos táteis `>= 48.dp`,
 * semântica TalkBack (`mergeDescendants` / `clearAndSetSemantics`) e `onBusyChange`/`BackHandler`
 * em [ActivationPanel] (porte `0.5.82` da referência `0.5.102`).
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class AlertDialogsAndA11y0582Test : ClientesHarness() {
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val day: LocalDate = LocalDate.of(2031, 2, 12)
    private val fixedNow: Long = LocalDateTime.of(day, LocalTime.of(10, 0)).atZone(zone).toInstant().toEpochMilli()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private var db: AppDatabase? = null
    private var scope: CoroutineScope? = null
    private var previousAnimatorScale: Float = 1f
    private val keysDirs = mutableListOf<File>()

    @Before
    fun setUpEnv() {
        previousAnimatorScale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        preparaTrava(context, semAnimacao = true)
        agendaNowEpochMs = { fixedNow }
        hojeNowEpochMs = { fixedNow }
        ActivationRuntime.resetForTest()
    }

    @After
    fun tearDownEnv() {
        fechaHarness()
        Settings.Global.putFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            previousAnimatorScale,
        )
        agendaNowEpochMs = System::currentTimeMillis
        hojeNowEpochMs = System::currentTimeMillis
        ActivationRuntime.resetForTest()
        keysDirs.forEach { it.deleteRecursively() }
        keysDirs.clear()
        scope?.cancel()
        scope = null
        db?.close()
        db = null
        confereTrava()
    }

    private fun openDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also {
            it.openHelper.writableDatabase
            db = it
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }

    private fun awaitCondition(what: String, condition: () -> Boolean) {
        var attempts = 0
        while (!condition() && attempts++ < 200) {
            Thread.sleep(25)
            settle()
        }
        assertTrue("tempo esgotado esperando: $what; textos: ${texts()}", condition())
    }

    private fun dialogRoot(expectedTitle: String): SemanticsNode =
        roots().asReversed().firstOrNull { root ->
            root.walk().any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == expectedTitle }
            }
        } ?: error("nenhum diálogo com '$expectedTitle'; textos: ${texts()}")

    private fun buttonIn(root: SemanticsNode, label: String): SemanticsNode =
        root.walk().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum botão '$label' no diálogo")

    private fun assertMinTouchHeight(node: SemanticsNode, label: String) {
        val h = node.heightDp()
        assertTrue("botão '$label' deve ter altura >= 48dp, veio ${h}dp", h >= 47.5f)
    }

    private fun assertNoOverlap(a: SemanticsNode, b: SemanticsNode, label: String) {
        val ra = a.boundsInRoot
        val rb = b.boundsInRoot
        val horizontalOverlap = ra.left < rb.right - 0.5f && ra.right > rb.left + 0.5f
        val verticalOverlap = ra.top < rb.bottom - 0.5f && ra.bottom > rb.top + 0.5f
        assertFalse("$label: botões sobrepostos ($ra vs $rb)", horizontalOverlap && verticalOverlap)
    }

    private fun scrollAndFindUnmerged(expected: String): SemanticsNode {
        for (step in 0 until 20) {
            val found = allUnmergedNodes().firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().singleOrNull()?.text == expected
            }
            if (found != null && found.size.width > 0 && found.size.height > 0 &&
                found.boundsInRoot.width > 0f && found.boundsInRoot.height > 0f
            ) {
                return found
            }
            val scrollable = roots().last().walk().filter {
                it.config.contains(SemanticsActions.ScrollBy) &&
                    it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }.maxByOrNull { it.size.height } ?: break
            val axis = scrollable.config[SemanticsProperties.VerticalScrollAxisRange]
            if (axis.maxValue() - axis.value() <= 0.5f) break
            scrollable.config[SemanticsActions.ScrollBy].action?.invoke(0f, maxOf(120f, scrollable.size.height * 0.5f))
            settle()
        }
        error("texto '$expected' não encontrado; textos: ${texts()}")
    }

    @Test(timeout = 30_000)
    fun agendaTimePickerDialog_320dp_2x_keepsTitleAndButtonsWholeWith48dp() {
        mostrar(fontScale = 2.0f) {
            AgendaTimePickerDialog(
                initialTime = LocalTime.of(18, 0),
                title = "Fechamento",
                onDismiss = {},
                onSelect = {},
            )
        }
        val dialog = dialogRoot("Fechamento")
        confereInteiro(unmergedTextInside("Fechamento", dialog.boundsInRoot), "AgendaTimePickerDialog título 320dp 2,0x")
        val cancelar = buttonIn(dialog, "Cancelar")
        val selecionar = buttonIn(dialog, "Selecionar")
        assertMinTouchHeight(cancelar, "Cancelar")
        assertMinTouchHeight(selecionar, "Selecionar")
        assertNoOverlap(cancelar, selecionar, "AgendaTimePickerDialog 320dp 2,0x")
        confereInteiro(unmergedTextInside("Cancelar", dialog.boundsInRoot), "AgendaTimePickerDialog Cancelar 320dp 2,0x")
        confereInteiro(unmergedTextInside("Selecionar", dialog.boundsInRoot), "AgendaTimePickerDialog Selecionar 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
    fun agendaTimePickerDialog_360dp_1x_keepsTitleAndButtonsWholeWith48dp() {
        mostrar(fontScale = 1.0f) {
            AgendaTimePickerDialog(
                initialTime = LocalTime.of(18, 0),
                title = "Fechamento",
                onDismiss = {},
                onSelect = {},
            )
        }
        val dialog = dialogRoot("Fechamento")
        val cancelar = buttonIn(dialog, "Cancelar")
        val selecionar = buttonIn(dialog, "Selecionar")
        assertMinTouchHeight(cancelar, "Cancelar")
        assertMinTouchHeight(selecionar, "Selecionar")
        assertNoOverlap(cancelar, selecionar, "AgendaTimePickerDialog 360dp 1,0x")
        confereInteiro(unmergedTextInside("Fechamento", dialog.boundsInRoot), "AgendaTimePickerDialog título 360dp 1,0x")
        confereInteiro(unmergedTextInside("Cancelar", dialog.boundsInRoot), "AgendaTimePickerDialog Cancelar 360dp 1,0x")
        confereInteiro(unmergedTextInside("Selecionar", dialog.boundsInRoot), "AgendaTimePickerDialog Selecionar 360dp 1,0x")
    }

    @Test(timeout = 30_000)
    fun agendaDatePickerDialog_320dp_2x_buttonsHave48dpAndDoNotOverlap() {
        mostrar(fontScale = 2.0f) {
            AgendaDatePickerDialog(
                initialDate = day,
                minDate = day,
                onDismiss = {},
                onSelect = {},
            )
        }
        val dialog = dialogRoot("Selecione a data")
        val cancelar = buttonIn(dialog, "Cancelar")
        val selecionar = buttonIn(dialog, "Selecionar")
        assertMinTouchHeight(cancelar, "Cancelar")
        assertMinTouchHeight(selecionar, "Selecionar")
        assertNoOverlap(cancelar, selecionar, "AgendaDatePickerDialog 320dp 2,0x")
        confereInteiro(unmergedTextInside("Selecione a data", dialog.boundsInRoot), "AgendaDatePickerDialog título 320dp 2,0x")
        confereInteiro(unmergedTextInside("Cancelar", dialog.boundsInRoot), "AgendaDatePickerDialog Cancelar 320dp 2,0x")
        confereInteiro(unmergedTextInside("Selecionar", dialog.boundsInRoot), "AgendaDatePickerDialog Selecionar 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    fun trocarClienteConfirmDialog_320dp_2x_preservesCancelEnabledWhenBusy() {
        var dismissed = 0
        var confirmed = 0
        mostrar(fontScale = 2.0f) {
            TrocarClienteConfirmDialog(
                startsAtEpochMs = fixedNow,
                zone = zone,
                currentClientName = "Carlos Eduardo Almeida",
                newClientName = "Rafael Oliveira Santos",
                enabled = false,
                onConfirm = { confirmed++ },
                onDismiss = { dismissed++ },
                nowEpochMs = fixedNow,
            )
        }
        val dialog = dialogRoot("Trocar cliente?")
        val passar = buttonIn(dialog, "Passar horário")
        val cancelar = buttonIn(dialog, "Cancelar")
        assertFalse("confirmar deve permanecer desabilitado quando enabled = false", passar.isEnabled())
        assertTrue("cancelar deve continuar habilitado", cancelar.isEnabled())
        assertMinTouchHeight(passar, "Passar horário")
        assertMinTouchHeight(cancelar, "Cancelar")
        assertNoOverlap(passar, cancelar, "TrocarClienteConfirmDialog 320dp 2,0x")
        confereInteiro(unmergedTextInside("Trocar cliente?", dialog.boundsInRoot), "TrocarCliente título 320dp 2,0x")
        confereInteiro(unmergedTextInside("Passar horário", dialog.boundsInRoot), "TrocarCliente Passar horário 320dp 2,0x")
        confereInteiro(unmergedTextInside("Cancelar", dialog.boundsInRoot), "TrocarCliente Cancelar 320dp 2,0x")
        tocar(cancelar, "Cancelar")
        assertEquals(0, confirmed)
        assertEquals(1, dismissed)
    }

    @Test(timeout = 30_000)
    fun confirmacaoPilula_320dp_2x_stacksWithoutSplitWordOrOverlap() {
        val titulo = "Desbloquear contato?"
        mostrar(fontScale = 2.0f) {
            ConfirmacaoPilula(
                titulo = titulo,
                mensagem = ClientesTextos.DESBLOQUEAR_AVISO,
                confirmar = ClientesTextos.BOTAO_DESBLOQUEAR,
                destrutiva = false,
                ocupado = false,
                onConfirmar = {},
                onCancelar = {},
            )
        }
        val dialog = dialogRoot(titulo)
        val cancelar = buttonIn(dialog, ClientesTextos.CANCELAR)
        val desbloquear = buttonIn(dialog, ClientesTextos.BOTAO_DESBLOQUEAR)
        assertMinTouchHeight(cancelar, ClientesTextos.CANCELAR)
        assertMinTouchHeight(desbloquear, ClientesTextos.BOTAO_DESBLOQUEAR)
        assertNoOverlap(cancelar, desbloquear, "ConfirmacaoPilula 320dp 2,0x")
        assertTrue(
            "em 2,0x os botões devem ficar empilhados",
            desbloquear.boundsInRoot.top >= cancelar.boundsInRoot.bottom - 1f,
        )
        confereInteiro(unmergedTextInside(titulo, dialog.boundsInRoot), "ConfirmacaoPilula título 320dp 2,0x")
        confereInteiro(unmergedTextInside(ClientesTextos.CANCELAR, dialog.boundsInRoot), "ConfirmacaoPilula Cancelar 320dp 2,0x")
        confereInteiro(unmergedTextInside(ClientesTextos.BOTAO_DESBLOQUEAR, dialog.boundsInRoot), "ConfirmacaoPilula Desbloquear 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
    fun confirmacaoPilula_360dp_1x_keepsButtonsWholeWith48dpAndNoOverlap() {
        val titulo = "Desbloquear contato?"
        mostrar(fontScale = 1.0f) {
            ConfirmacaoPilula(
                titulo = titulo,
                mensagem = ClientesTextos.DESBLOQUEAR_AVISO,
                confirmar = ClientesTextos.BOTAO_DESBLOQUEAR,
                destrutiva = false,
                ocupado = false,
                onConfirmar = {},
                onCancelar = {},
            )
        }
        val dialog = dialogRoot(titulo)
        val cancelar = buttonIn(dialog, ClientesTextos.CANCELAR)
        val desbloquear = buttonIn(dialog, ClientesTextos.BOTAO_DESBLOQUEAR)
        assertMinTouchHeight(cancelar, ClientesTextos.CANCELAR)
        assertMinTouchHeight(desbloquear, ClientesTextos.BOTAO_DESBLOQUEAR)
        assertNoOverlap(cancelar, desbloquear, "ConfirmacaoPilula 360dp 1,0x")
        confereInteiro(unmergedTextInside(titulo, dialog.boundsInRoot), "ConfirmacaoPilula título 360dp 1,0x")
        confereInteiro(unmergedTextInside(ClientesTextos.CANCELAR, dialog.boundsInRoot), "ConfirmacaoPilula Cancelar 360dp 1,0x")
        confereInteiro(unmergedTextInside(ClientesTextos.BOTAO_DESBLOQUEAR, dialog.boundsInRoot), "ConfirmacaoPilula Desbloquear 360dp 1,0x")
    }

    @Test(timeout = 30_000)
    fun copiaPanel_restoreDialog_320dp_2x_keepsBarberFlowBrandAnd48dp() {
        val restoreActions = CopiaActions(
            restoreUri = Uri.parse("content://barberflow/backup.json"),
            onExport = {},
            onPickBackup = {},
            onRestoreDismiss = {},
            onRestoreConfirm = {},
            onEraseConfirmed = {},
        )
        mostrar(fontScale = 2.0f) {
            ScreenColumn { CopiaPanel(busy = false, actions = restoreActions) }
        }
        val restoreTitle = "Restaurar substitui a agenda atual. Continuar?"
        val restoreDialog = dialogRoot(restoreTitle)
        val dialogText = restoreDialog.walk()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
            .joinToString(" ")
        assertTrue("texto deve preservar marca Barber Flow", dialogText.contains("Barber Flow"))
        assertFalse("texto não pode conter marca de outro app", dialogText.contains("Sal\u00e3o em Dia"))
        val restaurar = buttonIn(restoreDialog, "Restaurar")
        val cancelarRestore = buttonIn(restoreDialog, "Cancelar")
        assertMinTouchHeight(restaurar, "Restaurar")
        assertMinTouchHeight(cancelarRestore, "Cancelar")
        assertNoOverlap(restaurar, cancelarRestore, "CopiaPanel restore 320dp 2,0x")
        confereInteiro(unmergedTextInside(restoreTitle, restoreDialog.boundsInRoot), "CopiaPanel restore título 320dp 2,0x")
        confereInteiro(unmergedTextInside("Restaurar", restoreDialog.boundsInRoot), "CopiaPanel Restaurar 320dp 2,0x")
        confereInteiro(unmergedTextInside("Cancelar", restoreDialog.boundsInRoot), "CopiaPanel restore Cancelar 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    fun copiaPanel_eraseDialog_320dp_2x_has48dpAndIntactTitle() {
        val eraseActions = CopiaActions(
            restoreUri = null,
            onExport = {},
            onPickBackup = {},
            onRestoreDismiss = {},
            onRestoreConfirm = {},
            onEraseConfirmed = {},
        )
        mostrar(fontScale = 2.0f) {
            ScreenColumn { CopiaPanel(busy = false, actions = eraseActions) }
        }
        val eraseTrigger = scrollAndFindUnmerged("Apagar todos os dados")
        val eraseTriggerBtn = allNodes().first {
            it.config.contains(SemanticsActions.OnClick) &&
                it.walk().any { c -> c.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == "Apagar todos os dados" } }
        }
        assertTrue(eraseTrigger.boundsInRoot.height > 0f)
        tocar(eraseTriggerBtn, "Apagar todos os dados")
        val eraseDialog = dialogRoot("Apagar todos os dados?")
        val apagarTudo = buttonIn(eraseDialog, "Apagar tudo")
        val cancelarErase = buttonIn(eraseDialog, "Cancelar")
        assertMinTouchHeight(apagarTudo, "Apagar tudo")
        assertMinTouchHeight(cancelarErase, "Cancelar")
        assertNoOverlap(apagarTudo, cancelarErase, "CopiaPanel erase 320dp 2,0x")
        confereInteiro(unmergedTextInside("Apagar todos os dados?", eraseDialog.boundsInRoot), "CopiaPanel erase título 320dp 2,0x")
        confereInteiro(unmergedTextInside("Apagar tudo", eraseDialog.boundsInRoot), "CopiaPanel Apagar tudo 320dp 2,0x")
        confereInteiro(unmergedTextInside("Cancelar", eraseDialog.boundsInRoot), "CopiaPanel erase Cancelar 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    fun teamSchedulePanel_removeBlockDialog_320dp_2x_has48dpAndIntactTexts() {
        val database = openDb()
        val prof = ProfessionalEntity("p1", "Rafael Oliveira", true)
        val blockStart = LocalDateTime.of(day, LocalTime.of(0, 0)).atZone(zone).toInstant().toEpochMilli()
        val blockEnd = LocalDateTime.of(day.plusDays(1), LocalTime.of(0, 0)).atZone(zone).toInstant().toEpochMilli()
        runBlocking {
            database.dao().saveProfessional(prof)
            database.dao().saveTimeBlock(TimeBlockEntity("b1", "p1", blockStart, blockEnd, "Folga"))
        }
        mostrar(fontScale = 2.0f) {
            ScreenColumn {
                TeamSchedulePanel(
                    db = database,
                    professionals = listOf(prof),
                    zone = zone,
                    busy = false,
                    execute = { block -> checkNotNull(scope).launch { block() } },
                )
            }
        }
        awaitCondition("seção Folgas e bloqueios") { texts().any { it == "Folgas e bloqueios" } }
        clicar("Folgas e bloqueios")
        awaitCondition("botão Remover bloqueio") { texts().any { it == "Remover bloqueio" } }
        scrollAndFindUnmerged("Remover bloqueio")
        val trigger = clickableWithText("Remover bloqueio")
        assertMinTouchHeight(trigger, "Remover bloqueio")
        tocar(trigger, "Remover bloqueio")
        val dialog = dialogRoot("Confirmar remoção")
        val remover = buttonIn(dialog, "Remover")
        val cancelar = buttonIn(dialog, "Cancelar")
        assertMinTouchHeight(remover, "Remover")
        assertMinTouchHeight(cancelar, "Cancelar")
        assertNoOverlap(remover, cancelar, "TeamSchedulePanel remove 320dp 2,0x")
        confereInteiro(unmergedTextInside("Confirmar remoção", dialog.boundsInRoot), "TeamSchedulePanel título 320dp 2,0x")
        confereInteiro(unmergedTextInside("Remover", dialog.boundsInRoot), "TeamSchedulePanel Remover 320dp 2,0x")
        confereInteiro(unmergedTextInside("Cancelar", dialog.boundsInRoot), "TeamSchedulePanel Cancelar 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    fun hojeScreen_conversationsBadge_clearsMergedSemanticsAndKeepsUnmergedNode() {
        val database = openDb()
        val nowReal = System.currentTimeMillis()
        val s1 = ServiceEntity("s1", "Corte e barba", 40, 7_500L, true)
        val p1 = ProfessionalEntity("p1", "Rafael Oliveira", true)
        val clients = (1..3).map { i -> ClientEntity("c$i", "Cliente $i", "3499911000$i") }
        val a1 = AppointmentEntity("a1", "c1", "p1", "s1", fixedNow + 3_600_000L, fixedNow + 6_000_000L, "CONFIRMED", 7_500L)
        val a2 = AppointmentEntity("a2", "c1", "p1", "s1", fixedNow + 7_200_000L, fixedNow + 9_600_000L, "CONFIRMED", 7_500L)
        val bindings = (1..3).map { i ->
            val conversationId = "wa:" + i.toString().repeat(64)
            MessagingBindingEntity(conversationId, "Cliente $i", "c$i", paused = true, lastSeenAt = nowReal, pausedAt = nowReal)
        }
        val sessions = bindings.mapIndexed { idx, binding ->
            ConversationSessionEntity(
                conversationId = binding.conversationId,
                clientId = binding.clientId ?: "c${idx + 1}",
                step = "HUMAN",
                service = null,
                professional = null,
                date = null,
                time = null,
                paused = true,
                updatedAt = nowReal,
                bookingKey = "k-$idx",
            )
        }
        runBlocking {
            database.dao().saveSettings(BotSettingsEntity(paused = true, timezone = zone.id))
            clients.forEach { database.dao().saveClient(it) }
            bindings.forEach { database.dao().saveMessagingBinding(it) }
            sessions.forEach { database.dao().saveConversation(it) }
        }
        val data = AppData(
            services = listOf(s1),
            professionals = listOf(p1),
            clients = clients,
            appointments = listOf(a1, a2),
            workingHours = emptyList(),
            timeBlocks = emptyList(),
            messagingBindings = bindings,
            botSettings = BotSettingsEntity(paused = true, timezone = zone.id),
            zone = zone,
            conversations = sessions,
        )
        mostrar(fontScale = 2.0f) {
            HojeScreen(
                db = database,
                data = data,
                host = ScreenHost(
                    busy = false,
                    execute = { block -> checkNotNull(scope).launch { block() } },
                    navigate = {},
                    onOpenAppointment = {},
                ),
            )
        }
        awaitCondition("cartão Conversas esperando você") { texts().any { it == "Conversas esperando você" } }
        scrollAndFindUnmerged("Conversas esperando você")
        val card = clickableWithText("Conversas esperando você")
        val mergedTexts = card.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertTrue("cartão deve anunciar título", "Conversas esperando você" in mergedTexts)
        assertFalse("badge decorativo '3' não deve duplicar leitura na árvore mesclada", "3" in mergedTexts)
        assertTrue(
            "nenhum nó mesclado deve expor badge '3' isolado",
            allNodes().none { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "3" } },
        )
        val unmergedBadge = unmergedTextInside("3", card.boundsInRoot)
        confereInteiro(unmergedBadge, "HojeScreen badge '3' 320dp 2,0x")
    }

    @Test(timeout = 30_000)
    fun guiaStepCard_mergesInformativeCardsAndKeepsActionButtonSeparate() {
        var actionClicks = 0
        var compactClicks = 0
        mostrar(fontScale = 2.0f) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GuiaStepCard(
                    number = 1,
                    title = "Notificações liberadas",
                    explanation = "Tudo certo.",
                    state = EstadoPasso.FEITO,
                    errorMessage = null,
                    actionContent = {},
                )
                GuiaStepCard(
                    number = 2,
                    title = "Ativar atendimento",
                    explanation = "Toque no botão abaixo.",
                    state = EstadoPasso.ATUAL,
                    errorMessage = null,
                    actionContent = {
                        GuiaPrimaryStepButton(label = "Configurar agora", onClick = { actionClicks++ })
                    },
                )
                GuiaStepCard(
                    number = 3,
                    title = "Conferir agenda",
                    explanation = "Próximo passo após ativar.",
                    state = EstadoPasso.FUTURO,
                    errorMessage = null,
                    showFutureExplanation = true,
                    actionContent = {},
                )
                GuiaStepCard(
                    number = 4,
                    title = "Resumo compacto",
                    explanation = "Oculto.",
                    state = EstadoPasso.FEITO,
                    errorMessage = null,
                    onCompactClick = { compactClicks++ },
                    compactContentDescription = "Abrir resumo compacto concluído",
                    actionContent = {},
                )
            }
        }
        val feitoNode = allNodes().first { it.config.getOrNull(SemanticsProperties.StateDescription) == "Feito" }
        val feitoTexts = feitoNode.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertTrue("cartão FEITO mesclado deve conter título; textos=$feitoTexts", "Notificações liberadas" in feitoTexts)

        val futuroNode = allNodes().first { it.config.getOrNull(SemanticsProperties.StateDescription) == "Próximo passo" }
        val futuroTexts = futuroNode.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertTrue("cartão FUTURO mesclado deve conter título; textos=$futuroTexts", "Conferir agenda" in futuroTexts)

        val atualHeader = allNodes().first { node ->
            val nodeTexts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            "Ativar atendimento" in nodeTexts && "Toque no botão abaixo." in nodeTexts
        }
        assertFalse(
            "cabeçalho mesclado do ATUAL não pode engolir o botão de ação",
            atualHeader.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Configurar agora" },
        )
        val actionButton = clickableWithText("Configurar agora")
        assertEquals(Role.Button, actionButton.role())
        tocar(actionButton, "Configurar agora")
        assertEquals(1, actionClicks)

        val compactNode = nodeWithDescription("Abrir resumo compacto concluído")
        val compactTexts = compactNode.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        assertTrue(
            "título do compacto deve permanecer visível na árvore mesclada (contrato BF); textos=$compactTexts",
            "Resumo compacto" in compactTexts,
        )
        assertTrue(
            "rótulo 'Feito' do compacto deve permanecer visível na árvore mesclada (contrato BF); textos=$compactTexts",
            "Feito" in compactTexts,
        )
        tocar(compactNode, "Abrir resumo compacto concluído")
        assertEquals(1, compactClicks)
    }

    @Test(timeout = 30_000)
    fun activationPanel_reportsOnBusyChangeBlocksBackAndKeeps48dpButtons() {
        val writeStarted = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val busyEvents = CopyOnWriteArrayList<Boolean>()
        val fallbackBackCount = AtomicInteger(0)
        var showPanel by mutableStateOf(true)
        var keysDir: File? = null
        try {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
            keysDir = File(context.cacheDir, "test-keys-0582-${System.nanoTime()}").apply { mkdirs() }
            keysDirs += keysDir
            val keys = TestKeys(keysDir)
            val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
            val validToken = keys.issuer().issue(deviceId)
            val store = object : ActivationStore {
                override fun read(): String? = null
                override fun write(value: String) {
                    writeStarted.countDown()
                    allowWrite.segura()
                    throw IOException("disco cheio")
                }
                override fun clear() = Unit
            }
            ActivationRuntime.setForTest(
                ActivationController(store, keys.verifier, { deviceId }, MemoryClockStore()),
            )
            mostrar(fontScale = 2.0f) {
                // BackHandler externo registrado antes do ActivationPanel (prioridade menor na pilha LIFO).
                BackHandler(enabled = true) { fallbackBackCount.incrementAndGet() }
                Box {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (showPanel) {
                            ActivationPanel(
                                zone = DEFAULT_STORE_ZONE,
                                playDistribution = false,
                                onBusyChange = { busyEvents += it },
                            )
                        } else {
                            Button(onClick = {}) { Text("Fora da ativação") }
                        }
                    }
                }
            }
            awaitCondition("botões da ativação") { texts().any { it == "Ativar" } }
            for (label in listOf("Copiar", "Enviar pelo WhatsApp", "Colar", "Ativar")) {
                assertMinTouchHeight(clickableWithText(label), label)
            }
            val field = allNodes().first { it.config.contains(SemanticsActions.SetText) }
            field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(validToken))
            settle()
            clicar("Ativar")
            assertTrue("ativação precisa entrar na escrita", writeStarted.await(10, TimeUnit.SECONDS))
            settle()
            assertTrue("onBusyChange(true) deve ser reportado durante busy", busyEvents.lastOrNull() == true)

            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("BackHandler deve bloquear voltar enquanto busy == true", 0, fallbackBackCount.get())

            val vm = ViewModelProvider(activity, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
            allowWrite.countDown()
            awaitCondition("busy deve encerrar") { !vm.busy && !vm.inFlight.get() }
            settle()
            assertEquals("onBusyChange(false) deve ser reportado ao concluir", false, busyEvents.lastOrNull())

            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("voltar deve destravar quando busy == false", 1, fallbackBackCount.get())

            showPanel = false
            settle()
            assertEquals("onDispose deve manter onBusyChange(false)", false, busyEvents.lastOrNull())
        } finally {
            allowWrite.countDown()
        }
    }
}
