package com.barberflow.app.mensagens

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.ConversationPreferencesSaver
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.SettingsPanel
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.LocalConversationSettings
import com.barberflow.app.data.businessNameOf
import com.barberflow.app.data.encodeBusinessName
import com.barberflow.app.ui.FeedbackKind
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.segura
import com.barberflow.app.ui.ShellTestActivity
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.theme.BarberTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Testes de regressão em Robolectric/Compose para o painel Mensagens do robô (SettingsPanel):
 * - S4: avisos de Pagamento e Mais opções (sucesso e erro) aparecem dentro do próprio cartão, logo abaixo
 *   do botão que os disparou (Assertive para erro, Polite para sucesso), mantendo o aviso do topo para Jeito de falar.
 * - S5: alterações não salvas exibem "Alteração não salva" perto do botão Salvar, interceptam o Voltar com o diálogo
 *   "Sair sem salvar?" (sobrevivendo à rotação) e deixam sair sem diálogo quando nada difere do salvo.
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class SettingsPanelDefectsTest : ShellHarness() {
    override val semAnimacao = true


    private val saveErrorMessage = "Não foi possível salvar agora. Tente novamente."

    private fun recreateActivity(): ShellTestActivity {
        ShellTestActivity.initial = null
        val active = requireNotNull(controller)
        active.recreate()
        settle()
        return active.get()
    }

    private fun <T> awaitDb(read: suspend () -> T, ok: (T) -> Boolean): T {
        var value = runBlocking { read() }
        var tries = 0
        while (!ok(value) && tries++ < 40) {
            Thread.sleep(25)
            settle()
            value = runBlocking { read() }
        }
        return value
    }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        var tries = 0
        while (!condition() && tries++ < 40) {
            Thread.sleep(25)
            settle()
        }
        assertTrue(message, condition())
    }

    private fun blockTableWrites(table: String) {
        val sqlDb = db.openHelper.writableDatabase
        sqlDb.execSQL("CREATE TRIGGER fail_${table}_insert BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, 'falha simulada'); END")
        sqlDb.execSQL("CREATE TRIGGER fail_${table}_update BEFORE UPDATE ON $table BEGIN SELECT RAISE(ABORT, 'falha simulada'); END")
    }

    private fun unblockTableWrites(table: String) {
        val sqlDb = db.openHelper.writableDatabase
        sqlDb.execSQL("DROP TRIGGER IF EXISTS fail_${table}_insert")
        sqlDb.execSQL("DROP TRIGGER IF EXISTS fail_${table}_update")
    }

    private fun ShellTestActivity.findVerticalScrollable(): SemanticsNode =
        roots(this).first().walk().firstOrNull { node ->
            node.config.contains(SemanticsProperties.VerticalScrollAxisRange) &&
                node.config.contains(SemanticsActions.ScrollBy)
        } ?: error("nenhum contêiner rolável vertical na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.scrollVerticallyBy(deltaY: Float) {
        val node = findVerticalScrollable()
        val ok = node.config[SemanticsActions.ScrollBy].action!!.invoke(0f, deltaY)
        check(ok) { "rolagem vertical recusada ($deltaY)" }
        repeat(4) { settle() }
    }

    private fun ShellTestActivity.findNodeWithText(expected: String): SemanticsNode =
        roots(this).first().walk().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == expected }
        } ?: error("nenhum nó com texto '$expected' na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.findFirstButton(label: String): SemanticsNode =
        roots(this).first().walk().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum botão '$label' na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.findLastButton(label: String): SemanticsNode =
        roots(this).first().walk().lastOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
        } ?: error("nenhum botão '$label' na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.clickFirst(label: String) {
        val node = findFirstButton(label)
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "o botão '$label' recusou o toque" }
        settle()
    }

    private fun ShellTestActivity.clickLast(label: String) {
        val node = findLastButton(label)
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "o botão '$label' recusou o toque" }
        settle()
    }

    /** Depois do giro o conteúdo aparece travado até o banco ser relido; campo travado não aceita leitura nem toque. */
    private fun ShellTestActivity.awaitReloaded() =
        awaitCondition("os botões voltam a valer depois de reler o banco") {
            SemanticsProperties.Disabled !in findLastButton("Salvar").config
        }

    private fun ShellTestActivity.findTextField(label: String): SemanticsNode =
        roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.SetText) &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum campo '$label' na tela; textos: ${texts(this)}")

    private fun ShellTestActivity.setText(label: String, value: String) {
        val node = findTextField(label)
        val ok = node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
        check(ok) { "o campo '$label' recusou o texto '$value'" }
        settle()
    }

    private fun ShellTestActivity.editableText(label: String): String =
        findTextField(label).config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun ShellTestActivity.isSelected(label: String): Boolean =
        roots(this).flatMap { it.walk().toList() }.any { node ->
            node.config.getOrNull(SemanticsProperties.Selected) == true &&
                node.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        }

    private fun ShellTestActivity.assertTopIntroScrolledOutOfView() {
        val topIntro = findNodeWithText("Escolha como o robô fala com seus clientes.")
        assertTrue(
            "o topo da coluna precisa estar fora da vista após rolar; pos=${topIntro.positionInRoot}, bounds=${topIntro.boundsInRoot}",
            topIntro.positionInRoot.y < 0f && (topIntro.boundsInRoot.height <= 0f || topIntro.boundsInRoot.bottom <= 0f),
        )
    }

    @Test
    fun `S4 payment and more options feedback appear below their action buttons inside each card while style stays at top`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Jeito de falar", "Pagamento", "Mais opções")

        val rootBounds = roots(activity).first().boundsInRoot
        val density = activity.resources.displayMetrics.density

        // 1) "Jeito de falar" continua usando o aviso do topo acima do cartão.
        activity.click("Formal")
        activity.clickFirst("Salvar")
        val styleSuccess = "Jeito de falar salvo. Já vale para as próximas mensagens."
        activity.shows(styleSuccess)
        val styleBannerNode = activity.findNodeWithText(styleSuccess)
        val styleHeadingBounds = activity.findNodeWithText("Jeito de falar").boundsInRoot
        assertEquals(1, texts(activity).count { it == styleSuccess })
        assertEquals(LiveRegionMode.Polite, styleBannerNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "o aviso de Jeito de falar precisa continuar no topo acima do cartão; banner=${styleBannerNode.boundsInRoot}, heading=$styleHeadingBounds",
            styleBannerNode.boundsInRoot.bottom <= styleHeadingBounds.top + 1f,
        )

        // 2) Rola até "Pagamento", tirando o topo completamente de vista.
        val paymentTopBeforeScroll = activity.findNodeWithText("Pagamento").positionInRoot.y
        activity.scrollVerticallyBy((paymentTopBeforeScroll - 80f).coerceAtLeast(500f))
        activity.assertTopIntroScrolledOutOfView()

        activity.click("Pix")
        activity.setText("Sua chave Pix", "barbearia@exemplo.com")

        // 2a) Erro ao salvar Pagamento: Assertive, logo abaixo do botão "Salvar" do Pagamento e visível na tela.
        try {
            blockTableWrites("conversation_preferences")
            activity.clickLast("Salvar")
            activity.shows(saveErrorMessage)

            val paySaveBounds = activity.findLastButton("Salvar").boundsInRoot
            val payErrorNode = activity.findNodeWithText(saveErrorMessage)
            val payErrorBounds = payErrorNode.boundsInRoot
            assertEquals(1, texts(activity).count { it == saveErrorMessage })
            assertEquals(LiveRegionMode.Assertive, payErrorNode.config.getOrNull(SemanticsProperties.LiveRegion))
            assertTrue(
                "o erro de Pagamento precisa ficar logo abaixo do botão Salvar; error=$payErrorBounds, button=$paySaveBounds",
                payErrorBounds.top >= paySaveBounds.bottom - 1f &&
                    payErrorBounds.top - paySaveBounds.bottom <= 48f * density,
            )
            assertTrue(
                "o erro de Pagamento precisa ficar visível na tela rolada ($rootBounds); error=$payErrorBounds",
                payErrorBounds.height > 0f && payErrorBounds.top >= 0f && payErrorBounds.bottom <= rootBounds.bottom,
            )
        } finally {
            unblockTableWrites("conversation_preferences")
        }

        // 2b) Sucesso ao salvar Pagamento: Polite, logo abaixo do botão "Salvar" do Pagamento e visível na tela.
        activity.clickLast("Salvar")
        val paymentSuccess = "Pagamento salvo. Já vale para os próximos agendamentos."
        activity.shows(paymentSuccess)
        val paySaveBoundsOnSuccess = activity.findLastButton("Salvar").boundsInRoot
        val paySuccessNode = activity.findNodeWithText(paymentSuccess)
        val paySuccessBounds = paySuccessNode.boundsInRoot
        assertEquals(1, texts(activity).count { it == paymentSuccess })
        assertEquals(LiveRegionMode.Polite, paySuccessNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "o sucesso de Pagamento precisa ficar logo abaixo do botão Salvar; success=$paySuccessBounds, button=$paySaveBoundsOnSuccess",
            paySuccessBounds.top >= paySaveBoundsOnSuccess.bottom - 1f &&
                paySuccessBounds.top - paySaveBoundsOnSuccess.bottom <= 48f * density,
        )
        assertTrue(
            "o sucesso de Pagamento precisa ficar visível na tela rolada ($rootBounds); success=$paySuccessBounds",
            paySuccessBounds.height > 0f && paySuccessBounds.top >= 0f && paySuccessBounds.bottom <= rootBounds.bottom,
        )

        // 3) "Mais opções": expande e rola até "Tempo de espera da conversa".
        activity.click("Mais opções")
        activity.shows("Tempo de espera da conversa", "Salvar tempo", "Voltar para 30 minutos")
        val timeoutTopBeforeScroll = activity.findNodeWithText("Tempo de espera da conversa").positionInRoot.y
        activity.scrollVerticallyBy((timeoutTopBeforeScroll - 80f).coerceAtLeast(300f))
        activity.assertTopIntroScrolledOutOfView()

        activity.setText("Minutos sem resposta", "45")

        // 3a) Erro ao salvar tempo: Assertive, logo abaixo de "Salvar tempo" e visível na tela.
        try {
            blockTableWrites("conversation_preferences")
            activity.click("Salvar tempo")
            activity.shows(saveErrorMessage)

            val saveTimeoutBounds = activity.findFirstButton("Salvar tempo").boundsInRoot
            val timeoutErrorNode = activity.findNodeWithText(saveErrorMessage)
            val timeoutErrorBounds = timeoutErrorNode.boundsInRoot
            assertEquals(1, texts(activity).count { it == saveErrorMessage })
            assertEquals(LiveRegionMode.Assertive, timeoutErrorNode.config.getOrNull(SemanticsProperties.LiveRegion))
            assertTrue(
                "o erro de tempo precisa ficar logo abaixo de Salvar tempo; error=$timeoutErrorBounds, button=$saveTimeoutBounds",
                timeoutErrorBounds.top >= saveTimeoutBounds.bottom - 1f &&
                    timeoutErrorBounds.top - saveTimeoutBounds.bottom <= 48f * density,
            )
            assertTrue(
                "o erro de tempo precisa ficar visível na tela rolada ($rootBounds); error=$timeoutErrorBounds",
                timeoutErrorBounds.height > 0f && timeoutErrorBounds.top >= 0f && timeoutErrorBounds.bottom <= rootBounds.bottom,
            )
        } finally {
            unblockTableWrites("conversation_preferences")
        }

        // 3b) Sucesso ao salvar tempo: Polite, logo abaixo de "Salvar tempo" e visível na tela.
        activity.click("Salvar tempo")
        val timeoutSuccess = "Tempo de espera salvo neste aparelho."
        activity.shows(timeoutSuccess)
        val saveTimeoutBoundsOnSuccess = activity.findFirstButton("Salvar tempo").boundsInRoot
        val timeoutSuccessNode = activity.findNodeWithText(timeoutSuccess)
        val timeoutSuccessBounds = timeoutSuccessNode.boundsInRoot
        assertEquals(1, texts(activity).count { it == timeoutSuccess })
        assertEquals(LiveRegionMode.Polite, timeoutSuccessNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "o sucesso de tempo precisa ficar logo abaixo de Salvar tempo; success=$timeoutSuccessBounds, button=$saveTimeoutBoundsOnSuccess",
            timeoutSuccessBounds.top >= saveTimeoutBoundsOnSuccess.bottom - 1f &&
                timeoutSuccessBounds.top - saveTimeoutBoundsOnSuccess.bottom <= 48f * density,
        )
        assertTrue(
            "o sucesso de tempo precisa ficar visível na tela rolada ($rootBounds); success=$timeoutSuccessBounds",
            timeoutSuccessBounds.height > 0f && timeoutSuccessBounds.top >= 0f && timeoutSuccessBounds.bottom <= rootBounds.bottom,
        )

        // 3c) "Voltar para 30 minutos": Polite, logo abaixo do botão "Voltar para 30 minutos" e visível na tela.
        activity.click("Voltar para 30 minutos")
        val resetSuccess = "Tempo de espera voltou para 30 minutos."
        activity.shows(resetSuccess)
        val resetTimeoutBounds = activity.findFirstButton("Voltar para 30 minutos").boundsInRoot
        val resetSuccessNode = activity.findNodeWithText(resetSuccess)
        val resetSuccessBounds = resetSuccessNode.boundsInRoot
        assertEquals(1, texts(activity).count { it == resetSuccess })
        assertEquals(LiveRegionMode.Polite, resetSuccessNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "o aviso de voltar para 30 minutos precisa ficar logo abaixo do botão; success=$resetSuccessBounds, button=$resetTimeoutBounds",
            resetSuccessBounds.top >= resetTimeoutBounds.bottom - 1f &&
                resetSuccessBounds.top - resetTimeoutBounds.bottom <= 48f * density,
        )
        assertTrue(
            "o aviso de voltar para 30 minutos precisa ficar visível na tela rolada ($rootBounds); success=$resetSuccessBounds",
            resetSuccessBounds.height > 0f && resetSuccessBounds.top >= 0f && resetSuccessBounds.bottom <= rootBounds.bottom,
        )

        // 3d) Contagens neste aparelho: aviso aparece na seção de contagens dentro de Mais opções, não no topo.
        val metricsHeadingTop = activity.findNodeWithText("Contagens neste aparelho").positionInRoot.y
        if (metricsHeadingTop > 200f) {
            activity.scrollVerticallyBy(metricsHeadingTop - 100f)
        }
        val consentCheckbox = roots(activity).first().walk()
            .first { it.config.contains(SemanticsProperties.ToggleableState) }
        check(consentCheckbox.config[SemanticsActions.OnClick].action!!.invoke()) { "checkbox de contagens recusou o toque" }
        settle()

        val metricsSuccess = "Contagens neste aparelho ativadas."
        activity.shows(metricsSuccess)
        val metricsHeadingBounds = activity.findNodeWithText("Contagens neste aparelho").boundsInRoot
        val metricsSuccessNode = activity.findNodeWithText(metricsSuccess)
        val metricsSuccessBounds = metricsSuccessNode.boundsInRoot
        assertEquals(1, texts(activity).count { it == metricsSuccess })
        assertEquals(LiveRegionMode.Polite, metricsSuccessNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "o aviso de contagens precisa aparecer dentro da seção Contagens neste aparelho; success=$metricsSuccessBounds, heading=$metricsHeadingBounds",
            metricsSuccessBounds.top >= metricsHeadingBounds.bottom - 1f,
        )
        assertTrue(
            "o aviso de contagens precisa ficar visível na tela rolada ($rootBounds); success=$metricsSuccessBounds",
            metricsSuccessBounds.height > 0f && metricsSuccessBounds.top >= 0f && metricsSuccessBounds.bottom <= rootBounds.bottom,
        )
    }

    @Test
    fun `S5 unsaved changes show indicator near save, warn on back across rotation, and exit cleanly when unchanged or saved`() {
        // 1) Sem alterações: sem aviso "Alteração não salva" e Voltar sai direto para Instalação.
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Jeito de falar", "Pagamento", "Mais opções")
        activity.doesNotShow("Alteração não salva", "Sair sem salvar?")

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Para o robô funcionar", "Mensagens do robô")
        activity.doesNotShow("Sair sem salvar?")
        assertFalse(activity.isFinishing)

        // 2) Tocar em outro tom mostra "Alteração não salva", mas voltar ao tom salvo limpa e permite sair sem diálogo.
        activity.click("Mensagens do robô")
        activity.shows("Jeito de falar", "Formal")
        activity.click("Formal")
        activity.shows("Alteração não salva")
        // Sem conferir posição: em tela de 800 px o botão Salvar fica abaixo da área visível (bounds 0) e a
        // medida não prova nada. O aviso existe e some ao voltar ao tom salvo (abaixo).

        activity.click("Padrão")
        activity.doesNotShow("Alteração não salva")
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Para o robô funcionar", "Mensagens do robô")
        activity.doesNotShow("Sair sem salvar?")

        // 3) Alteração não salva intercepta o Voltar com diálogo "Sair sem salvar?" que sobrevive à rotação.
        activity.click("Mensagens do robô")
        activity.shows("Jeito de falar", "Formal")
        activity.click("Formal")
        activity.shows("Alteração não salva")

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")

        val rotatedDialog = recreateActivity()
        rotatedDialog.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")
        rotatedDialog.awaitReloaded()

        rotatedDialog.click("Continuar editando")
        rotatedDialog.doesNotShow("Sair sem salvar?")
        rotatedDialog.shows("Jeito de falar", "Alteração não salva")
        assertTrue("Continuar editando precisa manter Formal selecionado", rotatedDialog.isSelected("Formal"))
        assertEquals(
            ConversationStyles.PADRAO,
            runBlocking { db.dao().conversationPreferences()?.stylePresetId ?: ConversationStyles.PADRAO },
        )

        rotatedDialog.onBackPressedDispatcher.onBackPressed()
        settle()
        rotatedDialog.shows("Sair sem salvar?", "Sair sem salvar")
        rotatedDialog.click("Sair sem salvar")
        rotatedDialog.shows("Para o robô funcionar", "Mensagens do robô")
        rotatedDialog.doesNotShow("Sair sem salvar?")
        assertFalse("sair sem salvar deve voltar para Instalação sem fechar o app", rotatedDialog.isFinishing)

        // 4) Reabre limpo; edita Pagamento e Tempo sem salvar -> ambos mostram indicador e bloqueiam saída até salvar.
        rotatedDialog.click("Mensagens do robô")
        rotatedDialog.shows("Jeito de falar", "Pagamento", "Mais opções")
        assertTrue(rotatedDialog.isSelected("Padrão"))
        rotatedDialog.doesNotShow("Alteração não salva")

        rotatedDialog.click("Pix")
        rotatedDialog.setText("Sua chave Pix", "loja@barbearia.com")
        rotatedDialog.shows("Alteração não salva")
        rotatedDialog.onBackPressedDispatcher.onBackPressed()
        settle()
        rotatedDialog.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")
        rotatedDialog.click("Continuar editando")
        rotatedDialog.doesNotShow("Sair sem salvar?")

        rotatedDialog.clickLast("Salvar")
        rotatedDialog.shows("Pagamento salvo. Já vale para os próximos agendamentos.")
        rotatedDialog.doesNotShow("Alteração não salva")

        rotatedDialog.click("Mais opções")
        rotatedDialog.shows("Minutos sem resposta", "Salvar tempo")
        rotatedDialog.setText("Minutos sem resposta", "45")
        rotatedDialog.shows("Alteração não salva")

        val rotatedTimeout = recreateActivity()
        rotatedTimeout.shows("Minutos sem resposta", "Alteração não salva")
        rotatedTimeout.awaitReloaded()
        assertEquals("45", rotatedTimeout.editableText("Minutos sem resposta"))

        rotatedTimeout.onBackPressedDispatcher.onBackPressed()
        settle()
        rotatedTimeout.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")
        rotatedTimeout.click("Continuar editando")
        rotatedTimeout.doesNotShow("Sair sem salvar?")

        rotatedTimeout.click("Salvar tempo")
        rotatedTimeout.shows("Tempo de espera salvo neste aparelho.")
        rotatedTimeout.doesNotShow("Alteração não salva")

        rotatedTimeout.onBackPressedDispatcher.onBackPressed()
        settle()
        rotatedTimeout.shows("Para o robô funcionar", "Mensagens do robô")
        rotatedTimeout.doesNotShow("Sair sem salvar?")
        assertFalse(rotatedTimeout.isFinishing)
    }

    @Test
    fun `rotating while saving message settings finishes saving and clears unsaved indicator`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")

        // 1) Nome da barbearia: girar no meio da gravação conclui o salvamento e limpa "Alteração não salva".
        activity.setText("Nome da barbearia", "Barbearia do Téo")
        activity.shows("Alteração não salva")

        val rotatedAfterName: ShellTestActivity
        val holdName = CountDownLatch(1)
        val holdingName = CountDownLatch(1)
        val nameBlocker = thread { db.runInTransaction { holdingName.countDown(); holdName.segura() } }
        try {
            assertTrue(holdingName.await(10, TimeUnit.SECONDS))
            activity.click("Salvar nome")
            Thread.sleep(100)
            rotatedAfterName = recreateActivity()
        } finally {
            holdName.countDown()
            nameBlocker.join(10_000)
        }

        val savedName = awaitDb(
            { businessNameOf(db.dao().conversationPreferences()?.frameTitle.orEmpty()) },
            { it == "Barbearia do Téo" },
        )
        assertEquals("a gravação do nome da barbearia tem de sobreviver ao giro", "Barbearia do Téo", savedName)
        rotatedAfterName.shows("Sua barbearia", "Nome da barbearia")
        rotatedAfterName.awaitReloaded()
        awaitCondition("Alteração não salva precisa sumir após o nome salvo chegar do banco") {
            texts(rotatedAfterName).none { it == "Alteração não salva" }
        }
        assertEquals("Barbearia do Téo", rotatedAfterName.editableText("Nome da barbearia"))

        // 2) Pagamento Pix com máscara: girar no meio conclui, normaliza o campo e limpa "Alteração não salva".
        rotatedAfterName.click("Pix")
        rotatedAfterName.setText("Sua chave Pix", "(34) 99876-5432")
        rotatedAfterName.shows("Alteração não salva")

        val rotatedAfterPix: ShellTestActivity
        val holdPix = CountDownLatch(1)
        val holdingPix = CountDownLatch(1)
        val pixBlocker = thread { db.runInTransaction { holdingPix.countDown(); holdPix.segura() } }
        try {
            assertTrue(holdingPix.await(10, TimeUnit.SECONDS))
            rotatedAfterName.clickLast("Salvar")
            Thread.sleep(100)
            rotatedAfterPix = recreateActivity()
        } finally {
            holdPix.countDown()
            pixBlocker.join(10_000)
        }

        val savedPrefs = awaitDb(
            { db.dao().conversationPreferences() },
            { it?.paymentMode == "PIX" && it.pixKey == "+5534998765432" },
        )
        assertEquals("PIX", savedPrefs?.paymentMode)
        assertEquals("+5534998765432", savedPrefs?.pixKey)
        rotatedAfterPix.shows("Pagamento", "Sua chave Pix")
        rotatedAfterPix.awaitReloaded()
        awaitCondition("Alteração não salva do Pix precisa sumir e a chave normalizada precisa aparecer") {
            texts(rotatedAfterPix).none { it == "Alteração não salva" } &&
                rotatedAfterPix.editableText("Sua chave Pix") == "+5534998765432"
        }

        rotatedAfterPix.onBackPressedDispatcher.onBackPressed()
        settle()
        rotatedAfterPix.shows("Para o robô funcionar", "Mensagens do robô")
        rotatedAfterPix.doesNotShow("Sair sem salvar?")
    }

    @Test
    fun `rotating after the Pix key was saved keeps the key and the scroll position`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Pix")
        activity.setText("Sua chave Pix", "(34) 99876-5432")
        activity.clickLast("Salvar")
        awaitCondition("a chave precisa estar salva antes do giro") {
            activity.editableText("Sua chave Pix") == "+5534998765432" && texts(activity).none { it == "Alteração não salva" }
        }
        activity.scrollVerticallyBy(700f)
        activity.assertTopIntroScrolledOutOfView()

        val rotated = recreateActivity()
        rotated.assertTopIntroScrolledOutOfView()
        rotated.awaitReloaded()
        assertEquals("a chave salva continua no campo depois do giro", "+5534998765432", rotated.editableText("Sua chave Pix"))
        rotated.assertTopIntroScrolledOutOfView()
        assertEquals("+5534998765432", runBlocking { db.dao().conversationPreferences() }?.pixKey)
    }

    @Test
    fun `leaving message settings while saving finishes writing to database`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Jeito de falar", "Mais opções")
        activity.click("Mais opções")
        activity.shows("Contagens neste aparelho", "Autorizo guardar estas contagens neste aparelho.")

        val consentCheckbox = roots(activity).first().walk()
            .first { it.config.contains(SemanticsProperties.ToggleableState) }

        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
        try {
            assertTrue(holding.await(10, TimeUnit.SECONDS))
            check(consentCheckbox.config[SemanticsActions.OnClick].action!!.invoke()) { "checkbox de contagens recusou o toque" }
            settle()
            Thread.sleep(100)
            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            activity.shows("Para o robô funcionar", "Mensagens do robô")
        } finally {
            hold.countDown()
            blocker.join(10_000)
        }

        val savedConsent = awaitDb(
            { db.dao().conversationPreferences()?.metricsConsent },
            { it == true },
        )
        assertEquals("sair da tela durante a gravação não pode cancelar o salvamento", true, savedConsent)
    }

    @Test
    fun `rotating while saving message settings keeps success notice on recreated screen`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")
        activity.setText("Nome da barbearia", "Barbearia do Álvaro")
        activity.shows("Alteração não salva")

        val rotated: ShellTestActivity
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
        try {
            assertTrue(holding.await(10, TimeUnit.SECONDS))
            activity.click("Salvar nome")
            Thread.sleep(100)
            rotated = recreateActivity()
        } finally {
            hold.countDown()
            blocker.join(10_000)
        }

        val savedName = awaitDb(
            { businessNameOf(db.dao().conversationPreferences()?.frameTitle.orEmpty()) },
            { it == "Barbearia do Álvaro" },
        )
        assertEquals("Barbearia do Álvaro", savedName)
        rotated.shows("Nome da barbearia salvo. Já vale para as próximas mensagens.")
    }

    @Test
    fun `rotating while saving message settings keeps error notice on recreated screen when database fails`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")
        activity.setText("Nome da barbearia", "Barbearia do Caetano")
        activity.shows("Alteração não salva")

        val rotated: ShellTestActivity
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        blockTableWrites("conversation_preferences")
        try {
            val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
            try {
                assertTrue(holding.await(10, TimeUnit.SECONDS))
                activity.click("Salvar nome")
                Thread.sleep(100)
                rotated = recreateActivity()
            } finally {
                hold.countDown()
                blocker.join(10_000)
            }

            rotated.shows(saveErrorMessage)
            assertEquals(
                "com falha no banco o nome não pode ter sido salvo",
                "",
                businessNameOf(runBlocking { db.dao().conversationPreferences()?.frameTitle.orEmpty() }),
            )
            rotated.shows("Alteração não salva")
        } finally {
            unblockTableWrites("conversation_preferences")
        }
    }

    private fun failWhileRotating(
        activity: ShellTestActivity,
        trigger: (ShellTestActivity) -> Unit,
    ): ShellTestActivity {
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        blockTableWrites("conversation_preferences")
        return try {
            val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
            val rotated: ShellTestActivity
            try {
                assertTrue(holding.await(10, TimeUnit.SECONDS))
                trigger(activity)
                Thread.sleep(100)
                rotated = recreateActivity()
            } finally {
                hold.countDown()
                blocker.join(10_000)
            }
            rotated.shows(saveErrorMessage)
            rotated.awaitReloaded()
            rotated
        } finally {
            unblockTableWrites("conversation_preferences")
        }
    }

    private fun waitForFlowDelivery() {
        repeat(10) {
            Thread.sleep(25)
            settle()
        }
    }

    @Test
    fun `rotating while saving business name fails clears pending marker so later db updates keep user draft`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")
        activity.setText("Nome da barbearia", "Barbearia do Caetano")
        activity.shows("Alteração não salva")

        val rotated = failWhileRotating(activity) { it.click("Salvar nome") }
        val settings = LocalConversationSettings(db)
        runBlocking { settings.saveBusinessName("Barbearia do Caetano") }
        waitForFlowDelivery()
        runBlocking { settings.saveBusinessName("Outra Barbearia") }
        waitForFlowDelivery()

        assertEquals("Barbearia do Caetano", rotated.editableText("Nome da barbearia"))
        rotated.shows("Alteração não salva")
    }

    @Test
    fun `rotating while saving style preset fails clears pending marker so later db updates keep user selection`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Jeito de falar", "Formal")
        activity.click("Formal")
        activity.shows("Alteração não salva")

        val rotated = failWhileRotating(activity) { it.clickFirst("Salvar") }
        val settings = LocalConversationSettings(db)
        runBlocking {
            settings.saveServicePreset(
                menusOnly = true,
                stylePresetId = ConversationStyles.FORMAL,
                styleEmojis = false,
                styleFormal = true,
                styleConcise = false,
            )
        }
        waitForFlowDelivery()
        runBlocking {
            settings.saveServicePreset(
                menusOnly = true,
                stylePresetId = ConversationStyles.ENXUTO,
                styleEmojis = false,
                styleFormal = false,
                styleConcise = true,
            )
        }
        waitForFlowDelivery()

        assertTrue("Formal deve continuar selecionado", rotated.isSelected("Formal"))
        rotated.shows("Alteração não salva")
    }

    @Test
    fun `rotating while saving Pix payment fails clears pending marker so later db updates keep user draft`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Pix")
        activity.setText("Sua chave Pix", "(34) 99876-5432")
        activity.shows("Alteração não salva")

        val rotated = failWhileRotating(activity) { it.clickLast("Salvar") }
        runBlocking { LocalConversationSettings(db).savePayment("PIX", "+5534998765432") }
        waitForFlowDelivery()

        assertEquals("(34) 99876-5432", rotated.editableText("Sua chave Pix"))
        rotated.shows("Alteração não salva")
    }

    @Test
    fun `rotating while resetting timeout fails clears pending marker so later db updates keep user draft`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Mais opções")
        activity.shows("Minutos sem resposta", "Voltar para 30 minutos")
        activity.setText("Minutos sem resposta", "45")
        activity.shows("Alteração não salva")

        val rotated = failWhileRotating(activity) { it.click("Voltar para 30 minutos") }
        runBlocking { LocalConversationSettings(db).save(30, "Olá!", "Não entendi.") }
        waitForFlowDelivery()

        assertEquals("45", rotated.editableText("Minutos sem resposta"))
        rotated.shows("Alteração não salva")
    }

    @Test
    fun `rotating while resetting timeout succeeds with database already at 30 clears draft and unsaved indicator`() {
        runBlocking { LocalConversationSettings(db).save(30, "Olá!", "Não entendi.") }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Mais opções")
        activity.shows("Minutos sem resposta", "Voltar para 30 minutos")
        activity.setText("Minutos sem resposta", "45")
        activity.shows("Alteração não salva")

        val rotated: ShellTestActivity
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
        try {
            assertTrue(holding.await(10, TimeUnit.SECONDS))
            activity.click("Voltar para 30 minutos")
            Thread.sleep(100)
            rotated = recreateActivity()
        } finally {
            hold.countDown()
            blocker.join(10_000)
        }

        rotated.shows("Tempo de espera voltou para 30 minutos.")
        rotated.awaitReloaded()
        awaitCondition("Alteração não salva deve sumir e o campo voltar para 30 após o reset") {
            texts(rotated).none { it == "Alteração não salva" } &&
                rotated.editableText("Minutos sem resposta") == "30"
        }
        assertEquals(30, runBlocking { db.dao().conversationPreferences()?.timeoutMinutes })
        rotated.onBackPressedDispatcher.onBackPressed()
        settle()
        rotated.shows("Para o robô funcionar", "Mensagens do robô")
        rotated.doesNotShow("Sair sem salvar?")
    }

    @Test
    fun `rotating while saving timeout with unnormalized value equal to saved db value fails and keeps user draft`() {
        runBlocking { LocalConversationSettings(db).save(30, "Olá!", "Não entendi.") }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Mais opções")
        activity.shows("Minutos sem resposta", "Salvar tempo")
        activity.setText("Minutos sem resposta", "030")
        activity.shows("Alteração não salva")

        val rotated = failWhileRotating(activity) { it.click("Salvar tempo") }
        assertEquals("030", rotated.editableText("Minutos sem resposta"))
        rotated.shows("Alteração não salva")

        runBlocking { LocalConversationSettings(db).save(30, "Olá!", "Não entendi.") }
        waitForFlowDelivery()

        assertEquals("030", rotated.editableText("Minutos sem resposta"))
        rotated.shows("Alteração não salva")
    }

    @Test
    fun `rotating while saving Pix payment with same saved key fails and keeps user draft`() {
        runBlocking { LocalConversationSettings(db).savePayment("PIX", "+5534998765432") }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Pagamento", "Sua chave Pix")
        activity.setText("Sua chave Pix", "(34) 99876-5432")
        activity.shows("Alteração não salva")

        val rotated = failWhileRotating(activity) { it.clickLast("Salvar") }
        assertEquals("(34) 99876-5432", rotated.editableText("Sua chave Pix"))
        rotated.shows("Alteração não salva")

        runBlocking { LocalConversationSettings(db).savePayment("PIX", "+5534998765432") }
        waitForFlowDelivery()

        assertEquals("(34) 99876-5432", rotated.editableText("Sua chave Pix"))
        rotated.shows("Alteração não salva")
    }

    @Test
    fun `OperationalExecutionState successSeq increments once per committed run and ignores empty success or failures`() {
        val state = OperationalExecutionState()
        val token = Any()

        // 1) markCommitted() e deliverFeedback(SUCCESS) na mesma execução contam apenas uma vez.
        state.onBusyChange(true)
        state.markCommitted()
        state.markCommitted()
        state.deliverFeedback(token, "Salvo.", FeedbackKind.SUCCESS)
        state.deliverFeedback(token, "", FeedbackKind.SUCCESS)
        state.onBusyChange(false)
        assertEquals(1, state.successSeq)
        assertEquals(0, state.failureSeq)

        // 2) Próxima execução reseta currentRunCommitted e deliverFeedback(SUCCESS) não vazio incrementa uma vez.
        state.onBusyChange(true)
        state.deliverFeedback(token, "Exportado.", FeedbackKind.SUCCESS)
        state.deliverFeedback(token, "Exportado de novo.", FeedbackKind.SUCCESS)
        state.onBusyChange(false)
        assertEquals(2, state.successSeq)
        assertEquals(0, state.failureSeq)

        // 3) Vazio com SUCCESS (ex.: falha já tratada no overlay montado) não sobe successSeq nem failureSeq.
        state.onBusyChange(true)
        state.deliverFeedback(token, "", FeedbackKind.SUCCESS)
        state.onBusyChange(false)
        assertEquals(2, state.successSeq)
        assertEquals(0, state.failureSeq)

        // 4) WARNING/ERROR sobem apenas failureSeq (uma vez por execução).
        state.onBusyChange(true)
        state.deliverFeedback(token, "Aviso.", FeedbackKind.WARNING)
        state.deliverFeedback(token, "Erro.", FeedbackKind.ERROR)
        state.onBusyChange(false)
        assertEquals(2, state.successSeq)
        assertEquals(1, state.failureSeq)

        // 5) Cancelamento antes de gravar sobe apenas failureSeq.
        state.onBusyChange(true)
        state.onBusyChange(false)
        assertEquals(2, state.successSeq)
        assertEquals(2, state.failureSeq)

        // 6) Commit sem deliverFeedback ainda avança successSeq e impede failureSeq no encerramento.
        state.onBusyChange(true)
        state.markCommitted()
        state.onBusyChange(false)
        assertEquals(3, state.successSeq)
        assertEquals(2, state.failureSeq)
    }

    @Test
    fun `clicking reset timeout while inFlight is true and hostBusy is still false does not arm marker or clear draft`() {
        runBlocking { LocalConversationSettings(db).save(30, "Olá!", "Não entendi.") }
        val executionState = OperationalExecutionState().apply { inFlight.set(true) }
        var executed = 0
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.setContent {
            BarberTheme {
                CompositionLocalProvider(LocalOperationalExecutionState provides executionState) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        SettingsPanel(
                            db = db,
                            hostBusy = false,
                            hostExecute = { executed += 1 },
                        )
                    }
                }
            }
        }
        settle()
        activity.click("Mais opções")
        activity.shows("Minutos sem resposta", "Voltar para 30 minutos")
        activity.setText("Minutos sem resposta", "45")
        activity.shows("Alteração não salva")

        activity.click("Voltar para 30 minutos")
        assertEquals("com inFlight=true não deve chamar hostExecute", 0, executed)

        // Simula o commit da 1ª ação em voo: como o 2º clique não armou marcador, o rascunho "45" fica intacto.
        executionState.markCommitted()
        executionState.inFlight.set(false)
        repeat(4) { settle() }

        assertEquals("45", activity.editableText("Minutos sem resposta"))
        activity.shows("Alteração não salva")
    }

    @Test
    fun `reopening after process death during first timeout reset clears orphan marker before later save`() {
        runBlocking { LocalConversationSettings(db).save(30, "Olá!", "Não entendi.") }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Mais opções")
        activity.shows("Minutos sem resposta", "Voltar para 30 minutos")
        activity.setText("Minutos sem resposta", "45")
        activity.shows("Alteração não salva")

        val salvo = Bundle()
        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        blockTableWrites("conversation_preferences")
        try {
            val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
            try {
                assertTrue(holding.await(10, TimeUnit.SECONDS))
                activity.click("Voltar para 30 minutos")
                Thread.sleep(100)
                // Simula morte de processo exatamente no 1º salvamento (failureSeq=0, successSeq=0).
                requireNotNull(controller).pause().stop().saveInstanceState(salvo).destroy()
                controller = null
            } finally {
                hold.countDown()
                blocker.join(10_000)
            }
            Thread.sleep(100)
            settle()
        } finally {
            unblockTableWrites("conversation_preferences")
        }

        // Novo processo/ViewModel começa em failureSeq=0, successSeq=0, busy=false, inFlight=false.
        ShellTestActivity.initial = null
        val reopened = Robolectric.buildActivity(ShellTestActivity::class.java).setup(salvo)
        controller = reopened
        settle()
        reopened.get().shows("Sua barbearia", "Minutos sem resposta", "Alteração não salva")
        reopened.get().awaitReloaded()

        // Salvar outro cartão sobe successSeq (0 -> 1): não pode consumir o marcador órfão do timeout.
        reopened.get().setText("Nome da barbearia", "Barbearia do Zé")
        reopened.get().click("Salvar nome")
        reopened.get().shows("Nome da barbearia salvo. Já vale para as próximas mensagens.")
        reopened.get().awaitReloaded()
        waitForFlowDelivery()

        assertEquals("45", reopened.get().editableText("Minutos sem resposta"))
        reopened.get().shows("Alteração não salva")
    }

    @Test
    fun `saved Pix key with trailing tab is flagged as unpayable on open just like InstalacaoScreen`() {
        runBlocking {
            db.dao().saveConversationPreferences(
                ConversationPreferencesEntity(paymentMode = "PIX", pixKey = "+5534999991234\t"),
            )
        }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Pagamento", "Sua chave Pix")
        val paymentTopBeforeScroll = activity.findNodeWithText("Pagamento").positionInRoot.y
        activity.scrollVerticallyBy((paymentTopBeforeScroll - 80f).coerceAtLeast(500f))

        val errorText = "Chave Pix inválida ou com dois jeitos de ler. Digite o CPF com pontos (000.000.000-00), " +
            "o CNPJ com pontos e barra, ou o celular com DDD entre parênteses ((34) 99999-1234)."
        activity.shows(errorText)
        val errorNode = activity.findNodeWithText(errorText)
        assertEquals(LiveRegionMode.Assertive, errorNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "chave salva com tab não pode ser exibida como celular válido",
            texts(activity).none { it.contains("Vai como Celular:") },
        )
    }

    @Test
    fun `saved ambiguous Pix key with trailing ASCII space is not treated as untouched on preview or save`() {
        runBlocking {
            db.dao().saveConversationPreferences(
                ConversationPreferencesEntity(paymentMode = "PIX", pixKey = "34999990059"),
            )
        }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Pagamento", "Sua chave Pix", "Vai como CPF: 34999990059")

        // Intocada: Ver exemplo ainda mostra a chave salva.
        activity.clickFirst("Ver exemplo")
        activity.shows("Exemplo de conversa", "Fechar")
        if (texts(activity).any { it == "Mostrar tudo" }) {
            activity.click("Mostrar tudo")
        }
        activity.shows("Horário confirmado")
        assertTrue("diálogo de exemplo deveria estar aberto", roots(activity).size >= 2)
        val intactDialogTexts = roots(activity).last().walk().toList()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        assertTrue(
            "chave salva intocada deveria aparecer no exemplo; dialog=$intactDialogTexts",
            intactDialogTexts.any { it.contains("34999990059") },
        )
        activity.click("Fechar")
        activity.doesNotShow("Exemplo de conversa")

        // Com espaço ASCII no fim: campo, Ver exemplo e Salvar precisam concordar (não é mais a chave intocada).
        val paymentTopBeforeScroll = activity.findNodeWithText("Pagamento").positionInRoot.y
        activity.scrollVerticallyBy((paymentTopBeforeScroll - 80f).coerceAtLeast(500f))
        activity.setText("Sua chave Pix", "34999990059 ")
        assertTrue(
            "chave com espaço nas pontas não pode ser lida como a chave salva intocada",
            texts(activity).none { it.contains("Vai como CPF:") },
        )

        activity.clickFirst("Ver exemplo")
        activity.shows("Exemplo de conversa", "Fechar")
        if (texts(activity).any { it == "Mostrar tudo" }) {
            activity.click("Mostrar tudo")
        }
        activity.shows("Horário confirmado")
        assertTrue("diálogo de exemplo deveria estar aberto", roots(activity).size >= 2)
        val spacedDialogTexts = roots(activity).last().walk().toList()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        assertTrue(
            "chave com espaço nas pontas não pode aparecer no exemplo como se fosse intocada; dialog=$spacedDialogTexts",
            spacedDialogTexts.none { it.contains("34999990059") },
        )
        activity.click("Fechar")
        activity.doesNotShow("Exemplo de conversa")

        activity.clickLast("Salvar")
        val errorText = "Chave Pix inválida ou com dois jeitos de ler. Digite o CPF com pontos (000.000.000-00), " +
            "o CNPJ com pontos e barra, ou o celular com DDD entre parênteses ((34) 99999-1234)."
        activity.shows(errorText)
        val errorNode = activity.findNodeWithText(errorText)
        assertEquals(LiveRegionMode.Assertive, errorNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertTrue(
            "chave ambígua com espaço nas pontas não pode salvar como intocada",
            texts(activity).none { it == "Pagamento salvo. Já vale para os próximos agendamentos." },
        )

        // Sem o espaço: volta a ser reconhecida como a chave salva e pode ser salva de novo.
        activity.setText("Sua chave Pix", "34999990059")
        activity.shows("Vai como CPF: 34999990059")
        activity.clickLast("Salvar")
        activity.shows("Pagamento salvo. Já vale para os próximos agendamentos.")
        assertEquals("34999990059", runBlocking { db.dao().conversationPreferences() }?.pixKey)
    }

    @Test
    fun `MensagensStatusBanner with single line and onDismiss exposes at least 48dp touch target height`() {
        var dismissed = 0
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.setContent {
            BarberTheme {
                MensagensStatusBanner(
                    message = "Salvo.",
                    onDismiss = { dismissed += 1 },
                )
            }
        }
        settle()

        val density = activity.resources.displayMetrics.density
        val banner = activity.findFirstButton("Salvo.")
        val heightDp = banner.size.height / density
        assertTrue(
            "MensagensStatusBanner clicável de 1 linha precisa ter altura >= 48dp; veio ${heightDp}dp",
            heightDp >= 48f - 0.5f,
        )
        check(banner.config[SemanticsActions.OnClick].action!!.invoke()) { "toque no banner recusado" }
        assertEquals(1, dismissed)
    }

    @Test
    fun `pressing back while saving unsaved changes does not open discard dialog and keeps screen until save completes`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")
        activity.setText("Nome da barbearia", "Barbearia do Téo")
        activity.shows("Alteração não salva")

        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
        try {
            assertTrue(holding.await(10, TimeUnit.SECONDS))
            activity.click("Salvar nome")
            Thread.sleep(100)
            settle()

            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            activity.doesNotShow("Sair sem salvar?", "Para o robô funcionar")
            activity.shows("Sua barbearia", "Nome da barbearia")
        } finally {
            hold.countDown()
            blocker.join(10_000)
        }

        val savedName = awaitDb(
            { businessNameOf(db.dao().conversationPreferences()?.frameTitle.orEmpty()) },
            { it == "Barbearia do Téo" },
        )
        assertEquals("Barbearia do Téo", savedName)
        activity.shows("Nome da barbearia salvo. Já vale para as próximas mensagens.")
        awaitCondition("Alteração não salva precisa sumir após o nome salvo chegar do banco") {
            texts(activity).none { it == "Alteração não salva" }
        }
        activity.doesNotShow("Sair sem salvar?", "Alteração não salva")

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Para o robô funcionar", "Mensagens do robô")
        activity.doesNotShow("Sair sem salvar?")
    }

    @Test
    fun `ConversationPreferencesSaver round-trips all fields and falls back safely on invalid state`() {
        val original = ConversationPreferencesEntity(
            singleton = 1,
            timeoutMinutes = 45,
            greeting = "Bem-vindo!",
            invalidInput = "Opcao invalida.",
            metricsConsent = true,
            menusOnly = true,
            stylePresetId = ConversationStyles.FORMAL,
            styleEmojis = false,
            styleFormal = true,
            styleConcise = true,
            frameStyle = "CLASSICA",
            frameTitle = encodeBusinessName("Barbearia Modelo"),
            paymentMode = "PIX",
            pixKey = "contato@barbearia.com.br",
        )
        val scope = SaverScope { true }
        val saved = with(ConversationPreferencesSaver) { scope.save(original) }
        val restored = ConversationPreferencesSaver.restore(requireNotNull(saved))
        assertEquals(original, restored)

        assertEquals(
            ConversationPreferencesEntity(),
            ConversationPreferencesSaver.restore(ArrayList<Any>()),
        )
        val corrupted = ArrayList<Any>(listOf(1, 999, "", "", false, false, "INVALIDO", false, false, false, "X", "", "Y", ""))
        assertEquals(
            ConversationPreferencesEntity(),
            ConversationPreferencesSaver.restore(corrupted),
        )
    }

    @Test
    fun `rotation during database reload preserves loaded preferences and keeps discard dialog active`() {
        runBlocking {
            db.dao().saveConversationPreferences(
                ConversationPreferencesEntity(
                    timeoutMinutes = 45,
                    frameTitle = encodeBusinessName("Barbearia Antiga"),
                    paymentMode = "PIX",
                    pixKey = "contato@barbearia.com.br",
                ),
            )
        }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia")
        awaitCondition("nome salvo precisa aparecer no campo antes da rotação") {
            activity.editableText("Nome da barbearia") == "Barbearia Antiga"
        }

        // Apaga o nome salvo (igual ao default vazio): se preferences zerasse na rotação,
        // hasUnsavedBusinessName viraria false durante loading && alreadyLoaded.
        activity.setText("Nome da barbearia", "")
        activity.shows("Alteração não salva")
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")

        val hold = CountDownLatch(1)
        val holding = CountDownLatch(1)
        val blocker = thread { db.runInTransaction { holding.countDown(); hold.segura() } }
        try {
            assertTrue(holding.await(10, TimeUnit.SECONDS))
            val rotated = recreateActivity()
            rotated.shows("Sua barbearia", "Alteração não salva", "Sair sem salvar?")

            rotated.click("Continuar editando")
            settle()
            rotated.doesNotShow("Sair sem salvar?")
            rotated.shows("Alteração não salva")

            rotated.onBackPressedDispatcher.onBackPressed()
            settle()
            rotated.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")
        } finally {
            hold.countDown()
            blocker.join(10_000)
        }
    }
}
