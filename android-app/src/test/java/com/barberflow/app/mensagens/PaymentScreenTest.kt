package com.barberflow.app.mensagens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
class PaymentScreenTest : ShellHarness() {

    /** O cartão Pagamento tem o último botão "Salvar" da tela (o primeiro é o de "Jeito de falar"). */
    private fun ShellTestActivity.clickLastSalvar() {
        val node = roots(this).flatMap { it.walk().toList() }.lastOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Salvar" } }
        } ?: error("nenhum botão Salvar; tem: ${texts(this)}")
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "Salvar recusou o toque" }
        settle()
    }

    @Test
    fun `saving again a key already saved without mask is accepted`() {
        // 349.999.900-59 salvo com máscara vira "34999990059" no banco; sem máscara a leitura é ambígua (CPF x celular),
        // mas é a MESMA chave que já está valendo, então salvar de novo não pode ser recusado.
        runBlocking {
            db.dao().saveConversationPreferences(ConversationPreferencesEntity(paymentMode = "PIX", pixKey = "34999990059"))
        }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows("Vai como CPF: 34999990059")
        // Ir para a outra forma e voltar não troca a chave: a leitura continua à vista.
        activity.click("Pagar na barbearia")
        activity.click("Pix")
        activity.shows("Vai como CPF: 34999990059")

        activity.clickLastSalvar()

        activity.shows("Pagamento salvo. Já vale para os próximos agendamentos.")
        activity.doesNotShow("Chave Pix inválida ou com dois jeitos de ler. Digite o CPF com pontos (000.000.000-00), o CNPJ com pontos e barra, ou o celular com DDD entre parênteses ((34) 99999-1234).")
        val saved = runBlocking { db.dao().conversationPreferences() }
        assertEquals("PIX", saved?.paymentMode)
        assertEquals("34999990059", saved?.pixKey)
    }

    @Test
    fun `landline saved by an older version is flagged on opening and cannot be saved again`() {
        val landlineMessage = "Telefone fixo não é chave Pix: o banco só aceita celular. Digite o celular com DDD, assim: (34) 99999-1234, ou use outra chave."
        runBlocking {
            db.dao().saveConversationPreferences(ConversationPreferencesEntity(paymentMode = "PIX", pixKey = "+553432101234"))
        }
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.shows(landlineMessage)
        assertFalse("fixo não pode aparecer como celular", texts(activity).any { "Vai como" in it })

        activity.clickLastSalvar()
        activity.shows(landlineMessage)
        activity.doesNotShow("Pagamento salvo. Já vale para os próximos agendamentos.")

        activity.click("Pagar na barbearia")
        activity.click("Pix")
        activity.shows(landlineMessage)
        assertEquals("+553432101234", runBlocking { db.dao().conversationPreferences() }?.pixKey)
    }

    @Test
    fun `installation warns about a saved landline key until it is replaced`() {
        val warning = "A chave Pix salva não recebe pagamento. Toque aqui para trocar."
        fun save(mode: String, key: String) = runBlocking {
            db.dao().saveConversationPreferences(ConversationPreferencesEntity(paymentMode = mode, pixKey = key))
        }
        save("PIX", "+553432101234")
        val activity = launch(AppNavigationState().navigate(Destination.Instalacao))
        activity.shows("Mensagens do robô", warning)

        save("BARBEARIA", "+553432101234")
        activity.shows("Estilo, tempo de resposta e métricas")
        activity.doesNotShow(warning)

        save("PIX", "+553478121234")
        activity.shows("Mensagens do robô", warning)

        save("PIX", "+34999991234")
        activity.shows("Confira a chave Pix: pode estar faltando o 55. Toque aqui.")
        activity.doesNotShow(warning)
        activity.click("Mensagens do robô")
        activity.shows(
            "Confira a chave Pix: pode estar faltando o 55. Hoje ela é +34999991234, um telefone de outro país. Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234.",
        )
        activity.onBackPressedDispatcher.onBackPressed()
        settle()

        // "+54" no lugar de "+55" não dá para adivinhar: a leitura diz que é telefone de outro país.
        save("PIX", "+5434999991234")
        activity.click("Mensagens do robô")
        activity.shows(
            "Vai como telefone de outro país: +5434999991234. Se o seu celular é do Brasil, digite de novo assim: (34) 99999-1234.",
        )
        activity.onBackPressedDispatcher.onBackPressed()
        settle()

        save("PIX", "+5534999991234")
        activity.shows("Estilo, tempo de resposta e métricas")
        activity.doesNotShow(warning)
    }

    private fun ShellTestActivity.rowTexts(title: String): List<String> {
        val row = roots(this).asReversed().flatMap { it.walk().toList() }.firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.walk().any { child -> child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == title } }
        } ?: error("nenhuma linha '$title' na tela; tem: ${texts(this)}")
        return row.walk().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }.toList()
    }

    @Test
    fun `installation shows foreign phone check notice without Atencao badge and ignores valid local keys`() {
        val foreignNotice = "Confira a chave Pix: está como telefone de outro país. Toque aqui."
        val landlineWarning = "A chave Pix salva não recebe pagamento. Toque aqui para trocar."
        val defaultSubtitle = "Estilo, tempo de resposta e métricas"
        fun save(mode: String, key: String) = runBlocking {
            db.dao().saveConversationPreferences(ConversationPreferencesEntity(paymentMode = mode, pixKey = key))
        }

        // "+3499991234": não cai em isUnpayableSavedPhone nem em mayBeMissing55, mas é telefone de outro país.
        save("PIX", "+3499991234")
        val activity = launch(AppNavigationState().navigate(Destination.Instalacao))
        activity.shows("Mensagens do robô", foreignNotice)
        activity.doesNotShow(landlineWarning, defaultSubtitle)
        assertFalse(
            "chave de outro país pode ser de propósito e não deve acender Atenção; tinha: ${activity.rowTexts("Mensagens do robô")}",
            "Atenção" in activity.rowTexts("Mensagens do robô"),
        )

        // Celular brasileiro (+55), e-mail e CPF não mostram o aviso (volta para a chave de fora entre um e outro para esperar o Flow).
        for (validKey in listOf("+5534999991234", "contato@barbearia-exemplo.com", "52998224725")) {
            save("PIX", validKey)
            activity.shows(defaultSubtitle)
            activity.doesNotShow(foreignNotice, landlineWarning)
            assertFalse("Atenção" in activity.rowTexts("Mensagens do robô"))

            save("PIX", "+3499991234")
            activity.shows(foreignNotice)
        }

        // Pagamento na barbearia não mostra o aviso mesmo com a chave de fora guardada.
        save("BARBEARIA", "+3499991234")
        activity.shows(defaultSubtitle)
        activity.doesNotShow(foreignNotice, landlineWarning)

        // Telefone fixo continua com o aviso atual e com o rótulo Atenção.
        save("PIX", "+553432101234")
        activity.shows("Mensagens do robô", landlineWarning)
        activity.doesNotShow(foreignNotice, defaultSubtitle)
        assertTrue(
            "fixo precisa continuar marcando Atenção; tinha: ${activity.rowTexts("Mensagens do robô")}",
            "Atenção" in activity.rowTexts("Mensagens do robô"),
        )
    }
}
