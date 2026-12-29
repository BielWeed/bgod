package com.barberflow.app.mensagens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.data.businessNameOf
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.ShellHarness
import com.barberflow.app.ui.ShellTestActivity
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class BusinessNameScreenTest : ShellHarness() {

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

    @Test
    fun `save business name in screen persists to db preserves other preferences shows on reopen and appears in example`() {
        runBlocking {
            db.dao().saveConversationPreferences(
                ConversationPreferencesEntity(
                    timeoutMinutes = 45,
                    stylePresetId = ConversationStyles.FORMAL,
                    styleEmojis = false,
                    styleFormal = true,
                    paymentMode = "PIX",
                    pixKey = "barbearia@exemplo.com",
                ),
            )
        }

        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows(
            "Sua barbearia",
            "O nome aparece no começo da mensagem de boas-vindas do robô. Deixe vazio para não mostrar.",
            "Nome da barbearia",
            "Exemplo: Barbearia do Zé",
            "Salvar nome",
        )
        assertEquals("", activity.editableText("Nome da barbearia"))

        activity.setText("Nome da barbearia", "Barbearia do Zé")
        activity.shows("Alteração não salva")
        activity.click("Salvar nome")
        activity.shows("Nome da barbearia salvo. Já vale para as próximas mensagens.")
        activity.doesNotShow("Alteração não salva")

        val saved = awaitDb(
            read = { db.dao().conversationPreferences() },
            ok = { businessNameOf(it?.frameTitle ?: "") == "Barbearia do Zé" },
        )
        assertEquals("Barbearia do Zé", businessNameOf(saved?.frameTitle ?: ""))
        assertEquals(45, saved?.timeoutMinutes)
        assertEquals(ConversationStyles.FORMAL, saved?.stylePresetId)
        assertEquals("PIX", saved?.paymentMode)
        assertEquals("barbearia@exemplo.com", saved?.pixKey)

        val reopened = relaunch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        reopened.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")
        assertEquals("Barbearia do Zé", reopened.editableText("Nome da barbearia"))

        reopened.click("Ver exemplo")
        reopened.shows("Exemplo de conversa")
        if (texts(reopened).any { it == "Mostrar tudo" }) {
            reopened.click("Mostrar tudo")
        }
        val dialogTexts = roots(reopened).last().walk()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
            .joinToString("\n")
        assertTrue(
            "Exemplo deve mostrar o nome da barbearia no começo das boas-vindas:\n$dialogTexts",
            dialogTexts.contains("Barbearia do Zé\nOlá! Que bom ter você na nossa barbearia"),
        )
        reopened.click("Fechar")
    }

    @Test
    fun `typing caps at 59 unsaved business name triggers exit dialog and clearing saves empty`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia", "Salvar nome")

        activity.setText("Nome da barbearia", "a".repeat(65))
        assertEquals("a".repeat(59), activity.editableText("Nome da barbearia"))
        activity.shows("Alteração não salva")

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Sair sem salvar?", "Continuar editando", "Sair sem salvar")
        activity.click("Continuar editando")
        activity.doesNotShow("Sair sem salvar?")

        activity.setText("Nome da barbearia", "*Zé*  Barber  ")
        activity.click("Salvar nome")
        activity.shows("Nome da barbearia salvo. Já vale para as próximas mensagens.")
        assertEquals("Zé Barber", activity.editableText("Nome da barbearia"))
        val savedNormalized = awaitDb(
            read = { db.dao().conversationPreferences() },
            ok = { businessNameOf(it?.frameTitle ?: "") == "Zé Barber" },
        )
        assertEquals("Zé Barber", businessNameOf(savedNormalized?.frameTitle ?: ""))

        activity.setText("Nome da barbearia", "")
        activity.shows("Alteração não salva")
        activity.click("Salvar nome")
        activity.shows("Nome da barbearia removido. Não aparece mais nas boas-vindas.")
        activity.doesNotShow("Alteração não salva")
        val cleared = awaitDb(
            read = { db.dao().conversationPreferences() },
            ok = { businessNameOf(it?.frameTitle ?: "") == "" },
        )
        assertEquals("", businessNameOf(cleared?.frameTitle ?: ""))

        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        activity.shows("Para o robô funcionar", "Mensagens do robô")
        activity.doesNotShow("Sair sem salvar?")
        assertFalse(activity.isFinishing)
    }

    @Test
    fun `typing at 59 char limit drops trailing emoji instead of leaving broken surrogate half`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Sua barbearia", "Nome da barbearia")

        val barberPole = "\uD83D\uDC88"
        activity.setText("Nome da barbearia", "a".repeat(58) + barberPole)
        val cut = activity.editableText("Nome da barbearia")
        assertEquals("a".repeat(58), cut)
        assertFalse("não pode sobrar metade de par substituto no campo", cut.any { it.isSurrogate() })

        activity.setText("Nome da barbearia", "a".repeat(57) + barberPole)
        assertEquals("a".repeat(57) + barberPole, activity.editableText("Nome da barbearia"))
    }
}
