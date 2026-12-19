package com.barberflow.app

import android.app.AlarmManager
import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateConfiguration
import com.barberflow.app.update.UpdateRuntime
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MainActivityTest {
    @Test fun `operational activity starts without external credentials`() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { activity ->
            assertFalse(activity.get().isFinishing)
        }
    }
    @Config(sdk = [34])
    @Test fun activityStartsWithInjectedSharedDatabase() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val activity = controller.get()
            assertSame(AppDatabase.open(activity), activity.database)
        } finally { controller.destroy() }
    }

    @Config(sdk = [34])
    @Test fun `play build drops the inherited update alarm right at app open, even before the Hoje screen`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
        try {
            // Sobra do APK de venda: alarme de ~4 h armado pelo atualizador próprio.
            val key = java.security.KeyPairGenerator.getInstance("EC")
                .apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }
                .generateKeyPair().public.encoded
            val config = UpdateConfiguration(
                "https://updates.example.test/manifest.json",
                java.util.Base64.getEncoder().encodeToString(key),
            )
            UpdateRuntime.configProvider = { config }
            UpdateRuntime.selfUpdateEnabled = { true }
            UpdateBackgroundCheck.armAlarm(app)
            assertTrue("pré-condição: alarme herdado", alarms.scheduledAlarms.isNotEmpty())

            UpdateRuntime.selfUpdateEnabled = { false }
            Robolectric.buildActivity(MainActivity::class.java).setup().use {
                val deadline = System.currentTimeMillis() + 10_000
                while (alarms.scheduledAlarms.isNotEmpty() && System.currentTimeMillis() < deadline) {
                    ShadowLooper.idleMainLooper()
                    Thread.sleep(20)
                }
                assertTrue("alarme herdado cancelado na abertura", alarms.scheduledAlarms.isEmpty())
            }
        } finally {
            UpdateRuntime.resetForTest()
        }
    }
}
