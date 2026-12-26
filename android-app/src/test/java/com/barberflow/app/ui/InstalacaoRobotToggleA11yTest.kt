package com.barberflow.app.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.barberflow.app.instalacao.RobotSwitchState
import com.barberflow.app.instalacao.RobotToggleRow
import com.barberflow.app.ui.shell.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class InstalacaoRobotToggleA11yTest : ClientesHarness() {
    @Test
    fun `unlocked switch with fix destination separates switch from fix button`() {
        val subtitulo = "Desligado · serviço desconectado · toque para ver o passo a passo"
        var toggled: Boolean? = null
        val fixed = mutableListOf<Destination>()
        mostrar {
            RobotToggleRow(
                state = RobotSwitchState(
                    checked = false,
                    switchEnabled = true,
                    canForcePause = false,
                    subtitle = subtitulo,
                    fixDestination = Destination.RoboGuia,
                ),
                busy = false,
                onToggle = { toggled = it },
                onFix = { fixed += it },
                onForcePause = {},
            )
        }

        val switchNode = allNodes().single { it.config.contains(SemanticsProperties.ToggleableState) }
        assertEquals(Role.Switch, switchNode.role())
        assertEquals(listOf("Robô ligado"), switchNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertFalse(
            "o nó do Switch não pode englobar o subtítulo quando há destino de correção",
            switchNode.walk().any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == subtitulo }
            },
        )

        val fixNode = clickableWithText(subtitulo)
        assertEquals(Role.Button, fixNode.role())
        assertNotNull(fixNode)

        tocar(fixNode, subtitulo)
        assertEquals(listOf<Destination>(Destination.RoboGuia), fixed)
        assertEquals("tocar no subtítulo não pode acionar o Switch", null, toggled)

        tocar(switchNode, "Robô ligado")
        assertTrue("tocar no Switch deve ligar o robô", toggled == true)
        assertEquals(1, fixed.size)
    }
}
