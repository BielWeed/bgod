package com.barberflow.app.ui

import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.mensagens.ExemploConversaDialog
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class ExemploConversaA11yTest : ClientesHarness() {
    @Test
    fun `read check marks are hidden from TalkBack semantics tree`() {
        mostrar {
            ExemploConversaDialog(
                initialStylePresetId = ConversationStyles.PADRAO,
                busy = false,
                onUseStyle = {},
                onDismiss = {},
            )
        }
        assertFalse(
            "o marcador decorativo ✓✓ não deve aparecer na árvore de acessibilidade",
            texts().any { it.contains("✓✓") },
        )
    }
}
