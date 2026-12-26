package com.barberflow.app

import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.BadParcelableException
import android.view.WindowManager
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateConfiguration
import com.barberflow.app.update.UpdateRuntime
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun `MainActivity requests adjustResize on Android 9 so imePadding receives keyboard insets`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val ajuste = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(
            "ActivityInfo precisa declarar adjustResize para Android 8-10",
            ajuste,
            info.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST,
        )
        Robolectric.buildActivity(MainActivity::class.java).create().use { controller ->
            val mode = controller.get().window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
            assertEquals("a janela da MainActivity precisa iniciar em adjustResize", ajuste, mode)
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

    @Test fun `openRoboGuiaIntent targets MainActivity with EXTRA_OPEN_ROBO_GUIA and standard flags`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val intent = MainActivity.openRoboGuiaIntent(app)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(MainActivity.EXTRA_OPEN_ROBO_GUIA, false))
        assertTrue(MainActivity.wantsOpenRoboGuia(intent))
        assertFalse(MainActivity.wantsOpenActivation(intent))
        assertFalse(MainActivity.wantsOpenUpdates(intent))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertFalse(MainActivity.wantsOpenRoboGuia(null))
        assertFalse(MainActivity.wantsOpenRoboGuia(Intent()))
    }

    @Test fun `malformed extras never crash MainActivity extra helpers onCreate or onNewIntent`() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val throwingRead = object : Intent(app, MainActivity::class.java) {
            override fun getBooleanExtra(name: String?, defaultValue: Boolean): Boolean =
                throw BadParcelableException("extra invalido")

            override fun getStringExtra(name: String?): String? =
                throw BadParcelableException("extra invalido")

            override fun removeExtra(name: String?) {
                throw BadParcelableException("extra invalido")
            }
        }
        assertFalse(MainActivity.wantsOpenUpdates(throwingRead))
        assertFalse(MainActivity.wantsOpenActivation(throwingRead))
        assertFalse(MainActivity.wantsOpenRoboGuia(throwingRead))
        assertFalse(MainActivity.wantsOpenBateria(throwingRead))
        assertNull(MainActivity.requestedTab(throwingRead))

        val throwingRemove = object : Intent(app, MainActivity::class.java) {
            override fun removeExtra(name: String?) {
                throw BadParcelableException("extra invalido")
            }
        }.putExtra(MainActivity.EXTRA_OPEN_UPDATES, true)
            .putExtra(MainActivity.EXTRA_OPEN_ACTIVATION, true)
            .putExtra(MainActivity.EXTRA_OPEN_ROBO_GUIA, true)
            .putExtra(MainActivity.EXTRA_OPEN_BATERIA, true)
            .putExtra(MainActivity.EXTRA_OPEN_TAB, MainTab.CLIENTES.name)

        Robolectric.buildActivity(MainActivity::class.java, throwingRead).create().use { controller ->
            assertFalse(controller.get().isFinishing)
            controller.newIntent(throwingRead)
            assertFalse(controller.get().isFinishing)
            controller.newIntent(throwingRemove)
            assertFalse(controller.get().isFinishing)
        }
        Robolectric.buildActivity(MainActivity::class.java, throwingRemove).create().use { controller ->
            assertFalse(controller.get().isFinishing)
        }
    }
}
