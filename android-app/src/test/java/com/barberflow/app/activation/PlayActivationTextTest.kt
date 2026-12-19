package com.barberflow.app.activation

import com.barberflow.app.update.UPDATE_FROM_PLAY_MESSAGE
import com.barberflow.app.update.UPDATE_NOT_CONFIGURED_MESSAGE
import com.barberflow.app.update.UpdateCheckState
import com.barberflow.app.update.presentUpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayActivationTextTest {
    @Test
    fun `apk keeps the seller hint and play shows contact text without link`() {
        assertEquals(APK_DEVICE_CODE_HINT, activationDeviceCodeHint(playDistribution = false))
        val play = activationDeviceCodeHint(playDistribution = true)
        assertTrue(play.contains(PLAY_CONTACT_WHATSAPP))
        assertFalse("sem link na versão Play", play.contains("http") || play.contains("wa.me"))
    }

    @Test
    fun `update panel says play store only on play`() {
        assertEquals(UPDATE_NOT_CONFIGURED_MESSAGE, presentUpdateState(UpdateCheckState.NotConfigured, "0.5.27", playDistribution = false).statusMessage)
        assertEquals(UPDATE_FROM_PLAY_MESSAGE, presentUpdateState(UpdateCheckState.NotConfigured, "0.5.27", playDistribution = true).statusMessage)
    }
}
