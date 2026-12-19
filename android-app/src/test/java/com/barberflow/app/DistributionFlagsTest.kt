package com.barberflow.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Flags de distribuição compiladas no caminho padrão (`apk`, sem `-Pdistribuicao=play`):
 * garante que o APK distribuído diretamente aos clientes não perde nenhum recurso.
 */
class DistributionFlagsTest {
    @Test
    fun `default apk build keeps play flag off and apk capabilities on`() {
        assertFalse("caminho padrão (apk) deve sair com PLAY_DISTRIBUTION = false", BuildConfig.PLAY_DISTRIBUTION)
        assertTrue("caminho padrão (apk) deve sair com SELF_UPDATE_ENABLED = true", BuildConfig.SELF_UPDATE_ENABLED)
        assertTrue("caminho padrão (apk) deve sair com DIRECT_BATTERY_EXEMPTION = true", BuildConfig.DIRECT_BATTERY_EXEMPTION)
        assertTrue("caminho padrão (apk) deve sair com KEEP_ALIVE_FGS = true", BuildConfig.KEEP_ALIVE_FGS)
    }
}
