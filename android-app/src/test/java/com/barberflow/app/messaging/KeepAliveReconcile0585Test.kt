package com.barberflow.app.messaging

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeepAliveReconcile0585Test {
    @get:Rule val temporary = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val originalEnabled = KeepAlive.enabled
    private val originalStarter = KeepAlive.starter
    private val originalLicense = robotLicenseProvider
    private val starts = mutableListOf<Intent>()

    private fun alarms() = shadowOf(alarmManager).scheduledAlarms

    @Before
    fun setUp() {
        File(context.noBackupFilesDir, "activation.v1").delete()
        ActivationRuntime.resetForTest()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { true }
        starts.clear()
        KeepAlive.starter = { _, intent -> starts += intent }
        robotLicenseProvider = { true }
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }
    }

    @After
    fun tearDown() {
        KeepAlive.enabled = originalEnabled
        KeepAlive.starter = originalStarter
        robotLicenseProvider = originalLicense
        RobotWatchdog.cancel(context)
        ActivationRuntime.resetForTest()
    }

    @Test
    fun `reconcileRobotExtras keeps alarms empty on confirmed INVALID license without unconfirmed clock`() {
        RobotWatchdog.arm(context)
        assertEquals(1, alarms().size)
        robotLicenseProvider = { false }

        reconcileRobotExtras(context)

        assertTrue("Alarme não pode ser rearmado sob licença INVALID confirmada", alarms().isEmpty())
        assertTrue(RobotWatchState(context).keepAliveStoppedForLicense)
        assertFalse(RobotWatchState(context).keepAliveStartRefused)
        assertNotNull(shadowOf(RuntimeEnvironment.getApplication()).nextStoppedService)
        assertTrue(starts.isEmpty())
    }

    @Test
    fun `reconcileRobotExtras does not arm a new alarm when starting empty with confirmed INVALID license`() {
        assertTrue(alarms().isEmpty())
        robotLicenseProvider = { false }

        reconcileRobotExtras(context)

        assertTrue(alarms().isEmpty())
        assertTrue(RobotWatchState(context).keepAliveStoppedForLicense)
        assertTrue(starts.isEmpty())
    }

    @Test
    fun `reconcileRobotExtras arms watchdog and starts keep-alive when license is VALID`() {
        assertTrue(alarms().isEmpty())
        robotLicenseProvider = { true }

        reconcileRobotExtras(context)

        assertEquals(1, alarms().size)
        assertEquals(1, starts.size)
        assertFalse(RobotWatchState(context).keepAliveStoppedForLicense)
    }

    @Test
    fun `reconcileRobotExtras keeps watchdog armed on INVALID license when expired by unconfirmed clock`() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val device: UUID = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault"))
        val t0 = Instant.parse("2026-12-19T12:00:00Z")
        var now = t0
        val uptimeMs = 1_000L
        val controller = ActivationController(
            store = MemoryActivationStore(),
            verifier = keys.verifier,
            deviceId = { device },
            clockStore = MemoryClockStore(),
            uptime = { uptimeMs },
            clock = { now },
        )
        runBlocking {
            controller.initialize()
            val expires = now.plus(Duration.ofDays(7))
            assertEquals(ActivationResult.ACTIVATED, controller.activate(keys.trialToken(device, now, expires)))
            now = expires.plusSeconds(1)
        }
        ActivationRuntime.setForTest(controller)
        robotLicenseProvider = ::readLicenseFromActivation

        assertTrue(controller.expiredByUnconfirmedClock())
        assertEquals(RobotLicenseRead.INVALID, readRobotLicenseStatus(context))

        reconcileRobotExtras(context)

        assertEquals("Com relógio não confirmado o vigia continua armado", 1, alarms().size)
        assertTrue(RobotWatchState(context).keepAliveStoppedForLicense)
        assertNotNull(shadowOf(RuntimeEnvironment.getApplication()).nextStoppedService)
        assertTrue(starts.isEmpty())
    }

    @Test
    fun `reconcileRobotExtras preserves Play Store behavior when KeepAlive flag is off`() {
        KeepAlive.enabled = { false }
        var licenseReads = 0
        robotLicenseProvider = {
            licenseReads += 1
            false
        }
        assertTrue(alarms().isEmpty())

        reconcileRobotExtras(context)

        assertEquals(0, licenseReads)
        assertEquals(1, alarms().size)
        assertTrue(starts.isEmpty())
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStoppedService)
    }
}
