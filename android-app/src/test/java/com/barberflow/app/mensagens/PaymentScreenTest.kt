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

        activity.clickLastSalvar()

        activity.shows("Pagamento salvo. Já vale para os próximos agendamentos.")
        activity.doesNotShow("Chave Pix inválida ou com dois jeitos de ler. Digite o CPF com pontos (000.000.000-00), o CNPJ com pontos e barra, ou o celular com DDD entre parênteses ((34) 99999-1234).")
        val saved = runBlocking { db.dao().conversationPreferences() }
        assertEquals("PIX", saved?.paymentMode)
        assertEquals("34999990059", saved?.pixKey)
    }

    @Test
    fun `the key is read back to the owner while typing, before saving`() {
        val activity = launch(AppNavigationState().navigate(Destination.InstalacaoItem(InstallItem.MENSAGENS)))
        activity.click("Pix")

        // CPF 349.999.900-59 só com números e o último trocado: seria salvo como o celular de outra pessoa.
        activity.setText("Sua chave Pix", "34999990058")
        activity.shows("Vai como Celular: +5534999990058")

        activity.setText("Sua chave Pix", "349.999.900-59")
        activity.shows("Vai como CPF: 34999990059")

        activity.setText("Sua chave Pix", "99234-56780")
        activity.shows("CPF, CNPJ, celular, e-mail ou chave aleatória.")
        assertFalse("chave recusada não tem leitura", texts(activity).any { "Vai como" in it })
        assertEquals("nada foi salvo só por digitar", "", runBlocking { db.dao().conversationPreferences() }?.pixKey.orEmpty())
    }
}
