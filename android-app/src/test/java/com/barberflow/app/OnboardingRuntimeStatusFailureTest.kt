package com.barberflow.app

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnboardingRuntimeStatusFailureTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault"))
        val token = keys.issuer().issue(deviceId)
        ActivationRuntime.setForTest(
            ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
        )
        val info = PackageInfo().apply {
            packageName = WHATSAPP_BUSINESS_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = WHATSAPP_BUSINESS_PACKAGE }
        }
        shadowOf(context.packageManager).installPackage(info)
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
    }

    @After
    fun tearDown() {
        ActivationRuntime.resetForTest()
        MessagingSettings(context).setListenerConnected(false)
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `readOnboardingRuntimeStatus survives listener permission SecurityException without claiming robot ready`() = runBlocking {
        val throwingResolver = object : ContextWrapper(context) {
            override fun getContentResolver(): ContentResolver =
                throw SecurityException("OEM bloqueou enabled_notification_listeners")
        }

        val status = readOnboardingRuntimeStatus(throwingResolver)

        assertTrue(status.activation.automationAllowed)
        assertTrue(status.connected)
        assertTrue(status.operationalConsent)
        assertFalse(status.paused)
        assertTrue(status.whatsappBusinessInstalled)
        assertTrue(status.androidSupported)
        assertFalse("erro ao ler permissão não pode afirmar permissão concedida", status.permission)
        assertFalse("sem confirmar permissão, robô não pode constar como pronto", status.robotReady)
    }
}
