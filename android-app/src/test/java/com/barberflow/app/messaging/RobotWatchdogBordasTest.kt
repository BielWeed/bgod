package com.barberflow.app.messaging

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.barberflow.app.AppStartup
import com.barberflow.app.BuildConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Bordas do vigia que a suíte principal ([RobotWatchdogTest]) não cobria: aviso que sobrou gravado depois de reiniciar o
 * celular, aviso falso que ficou preso quando o ouvinte já tinha voltado, e relógio que andou para trás.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RobotWatchdogBordasTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val notifications: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val originalRebinder = AppStartup.listenerRebinder
    private val originalLicense = robotLicenseProvider
    private val originalEnabled = KeepAlive.enabled
    private val originalStarter = KeepAlive.starter
    private val originalBackground = RobotWatchdog.background
    private val originalBootCount = StoppedWithoutWarning.bootCountProvider
    private val listener = "${RuntimeEnvironment.getApplication().packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"

    private fun alert(): Notification? = shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID)
    private fun alarms() = shadowOf(alarmManager).scheduledAlarms
    private fun grantListener(granted: Boolean) =
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", if (granted) listener else "")

    @Before fun configuredAndDisconnected() {
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        MessagingSettings(context).apply { setListenerConnected(false); operationalEnabled = true; paused = false }
        robotLicenseProvider = { true }
        RobotWatchdog.background = { it.run() }
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        AppStartup.listenerRebinder = { }
        grantListener(true)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun restore() {
        AppStartup.listenerRebinder = originalRebinder
        robotLicenseProvider = originalLicense
        KeepAlive.enabled = originalEnabled
        KeepAlive.starter = originalStarter
        RobotWatchdog.background = originalBackground
        StoppedWithoutWarning.bootCountProvider = originalBootCount
        MessagingSettings(context).setListenerConnected(false)
        grantListener(false)
    }

    // ---------- celular reiniciado: a bandeja nasce vazia, o "já avisei" não pode sobreviver ----------

    @Test fun `after a reboot the stop alert that was on the tray before it is raised again when the listener never came back`() {
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        assertNotNull(alert())
        notifications.cancelAll() // o Android esvazia a bandeja ao reiniciar; o que o app gravou continua no disco

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        RobotWatchdog.run(context) // ~10 min depois, o ouvinte continua desconectado

        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_DESCONECTADO, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun `a package update forgets the recorded stop alert, because Android clears the app tray on update`() {
        // NotificationManagerService cancela as notificações do pacote em PACKAGE_ADDED/REMOVED mesmo com EXTRA_REPLACING
        // (REASON_PACKAGE_CHANGED): a atualização esvazia a bandeja, e o que o app gravou continua no disco.
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        notifications.cancelAll()

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertNull(RobotWatchState(context).activeAlertKind)
        RobotWatchdog.run(context) // o ouvinte continua desconectado depois da atualização
        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_DESCONECTADO, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun `a new version at app start forgets the recorded stop alert even without the replaced broadcast`() {
        StoppedWithoutWarning.bootCountProvider = { 7 }
        StoppedWithoutWarning.onAppCreate(context, 12)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PERMISSAO))
        notifications.cancelAll() // a atualização esvaziou a bandeja

        StoppedWithoutWarning.onAppCreate(context, 12) // mesma versão, mesmo boot: nada muda
        assertEquals("PERMISSAO", RobotWatchState(context).activeAlertKind)

        StoppedWithoutWarning.onAppCreate(context, 13) // versão nova (o aviso de atualização pode nunca chegar)
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test fun `a plan expired alert wiped by an update can be raised again, instead of looking already shown`() {
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PLANO_VENCIDO))
        notifications.cancelAll() // a atualização esvaziou a bandeja

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertTrue("sem isto o vigia recebia false e se desligava sem a dona saber", RobotAlerts(context).raise(RobotAlertKind.PLANO_VENCIDO))
        assertNotNull(alert())
    }

    // ---------- parada por falhas: o aviso não pode se perder para sempre ----------

    private fun pauseByThreeFailuresAndDeliver(): MessagingSettings {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)
        repeat(3) { settings.recordOperationalResult(SendResult.Failed("x")) }
        RobotAlerts(context).drain(settings)
        return settings
    }

    @Test fun `after a reboot the failure alert that was on the tray is raised again while the robot is still paused by failures`() {
        pauseByThreeFailuresAndDeliver()
        assertNotNull(alert())
        notifications.cancelAll() // o Android esvazia a bandeja ao reiniciar

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        RobotWatchdog.run(context) // o ouvinte voltou conectado, o robô segue pausado pelas 3 falhas

        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_FALHAS, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun `a failure alert that could not be delivered at the third failure is raised by the watchdog once the phone allows it`() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val settings = pauseByThreeFailuresAndDeliver()
        assertNull("sem permissão não saiu aviso", alert())
        assertNull("o sinal já foi consumido", settings.takeAlertSignal())

        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        RobotWatchdog.run(context)

        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_FALHAS, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun `the watchdog never raises the failure alert again while it is already active, and never for a pause the owner made`() {
        val settings = pauseByThreeFailuresAndDeliver()
        val first = requireNotNull(alert())

        RobotWatchdog.run(context)
        RobotWatchdog.run(context)
        assertEquals("o mesmo aviso ativo não é repostado", 1, shadowOf(notifications).size())
        assertEquals(first.`when`, requireNotNull(alert()).`when`)

        notifications.cancelAll()
        settings.setPausedByOwner(context, false) // a dona religou (zera as falhas) e depois pausou: não há parada por falhas
        settings.setPausedByOwner(context, true)
        RobotWatchdog.run(context)
        assertNull("pausa da dona não é queda por falhas", alert())
    }

    @Test fun `after a reboot the alert of a fatal safety stop is raised again while the robot is still stopped`() {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)
        assertTrue(settings.pauseForSafety())
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        notifications.cancelAll() // o Android esvazia a bandeja ao reiniciar

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        RobotWatchdog.run(context)

        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_FALHAS, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun `a fatal safety stop whose alert never went out is raised by the watchdog`() {
        // O processo morreu entre gravar a pausa e postar o aviso, ou as notificações estavam bloqueadas na hora.
        MessagingSettings(context).apply { setListenerConnected(true); pauseForSafety() }
        assertNull(alert())

        RobotWatchdog.run(context)

        assertNotNull(alert())
    }

    @Test fun `a fatal error on a robot the owner had paused stays silent, and so does a pause the owner made after a safety stop`() {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)
        settings.setPausedByOwner(context, true)
        assertFalse(settings.pauseForSafety())
        RobotWatchdog.run(context)
        assertNull("a dona já tinha pausado", alert())

        settings.setPausedByOwner(context, false)
        assertTrue(settings.pauseForSafety())
        settings.setPausedByOwner(context, false)
        settings.setPausedByOwner(context, true)
        RobotWatchdog.run(context)
        assertNull("religou e pausou: a parada de segurança acabou", alert())
    }

    @Test fun `a second fatal error keeps the safety stop marked, and turning the robot off erases it`() {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)
        settings.pauseForSafety()
        assertFalse("já estava parado", settings.pauseForSafety())
        RobotWatchdog.run(context)
        assertNotNull(alert())

        notifications.cancelAll()
        RobotAlerts(context).forgetAfterReboot()
        settings.operationalEnabled = false
        settings.operationalEnabled = true // religado do zero: pausado porque a dona ainda não ligou
        RobotWatchdog.run(context)
        assertNull(alert())
    }

    @Test fun `a failed restore gives the safety stop back`() {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)
        settings.pauseForSafety()
        val undo = settings.pauseForMaintenance()
        undo()

        RobotWatchdog.run(context)

        assertNotNull("a restauração falhou: o robô segue parado por segurança", alert())
    }

    @Test fun `a boot count that changed since the last start forgets the recorded stop alert even without a boot broadcast`() {
        StoppedWithoutWarning.bootCountProvider = { 7 }
        StoppedWithoutWarning.onAppCreate(context, 12)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PERMISSAO))
        assertEquals("PERMISSAO", RobotWatchState(context).activeAlertKind)

        StoppedWithoutWarning.onAppCreate(context, 12) // mesmo boot: nada muda
        assertEquals("PERMISSAO", RobotWatchState(context).activeAlertKind)

        StoppedWithoutWarning.bootCountProvider = { 8 } // celular reiniciado e o aviso de boot nunca chegou (MIUI, Samsung)
        StoppedWithoutWarning.onAppCreate(context, 12)
        assertNull(RobotWatchState(context).activeAlertKind)
        assertEquals(0L, RobotWatchState(context).activeAlertResumeAt)
    }

    // ---------- ouvinte que voltou: aviso de queda velho não fica preso ----------

    @Test fun `a run that finds the listener connected takes away a stop alert nobody cleared`() {
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        MessagingSettings(context).setListenerConnected(true) // voltou sem passar por onListenerConnected (corrida)

        RobotWatchdog.run(context)

        assertNull("o robô responde: o aviso de queda não pode ficar na bandeja", alert())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test fun `a run that finds the listener connected leaves an alert alone while the robot is paused`() {
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        MessagingSettings(context).apply { setListenerConnected(true); paused = true }

        RobotWatchdog.run(context)

        assertNotNull("pausado pela dona ou por segurança: o aviso continua valendo", alert())
    }

    // ---------- o ouvinte já voltou: o aviso de queda ou de permissão perdeu o sentido ----------

    @Test fun `disconnected and permission alerts are dropped once the listener is already connected`() {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)

        assertFalse(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO) { settings.alertStillApplies(RobotAlertKind.DESCONECTADO) })
        assertFalse(RobotAlerts(context).raise(RobotAlertKind.PERMISSAO) { settings.alertStillApplies(RobotAlertKind.PERMISSAO) })
        assertNull(alert())

        settings.setListenerConnected(false)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO) { settings.alertStillApplies(RobotAlertKind.DESCONECTADO) })
        assertNotNull(alert())
    }

    @Test fun `a safety stop alert still applies with the listener connected, because the robot is paused`() {
        val settings = MessagingSettings(context)
        repeat(3) { settings.recordOperationalResult(SendResult.Failed("x")) }
        settings.setListenerConnected(true)
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))
    }

    // ---------- relógio que anda para trás ----------

    @Test fun `ensureArmed re-arms when the clock moved backwards and the recorded tick time is far in the future`() {
        RobotWatchdog.arm(context)
        RobotWatchState(context).nextTickAt = System.currentTimeMillis() + 3 * 3_600_000L
        RobotWatchdog.ensureArmed(context)
        assertEquals("continua um alarme só", 1, alarms().size)
        assertTrue(
            "o horário gravado volta a ser o de agora + 10 min",
            RobotWatchState(context).nextTickAt - System.currentTimeMillis() <= RobotWatchdog.INTERVAL_MS,
        )
    }

    @Test fun `ensureArmed does not push a healthy alarm that is simply due in ten minutes`() {
        RobotWatchdog.arm(context)
        val first = alarms().single().triggerAtTime
        RobotWatchdog.ensureArmed(context)
        assertEquals(first, alarms().single().triggerAtTime)
    }

    @Test fun `watchdog reconciles stale before_commit maintenance pause to safety stop and raises alert`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.setListenerConnected(true)
        settings.pauseForMaintenance()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertTrue("nunca religa sozinho", settings.paused)
        assertTrue(settings.stoppedForSafety())
        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_FALHAS, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test fun `watchdog reconciles stale after_commit maintenance pause by clearing data and canceling alarms`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.pauseForMaintenance()
        prefs.edit().putString("op_maintenance_phase", "after_commit").commit()
        RobotWatchdog.arm(context)

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertFalse(settings.operationalEnabled)
        assertTrue(alarms().isEmpty())
        assertNull(alert())
    }

    @Test fun `boot or update with stale after_commit maintenance pause clears data and never starts keep-alive`() {
        var started = 0
        KeepAlive.starter = { _, _ -> started++ }
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.pauseForMaintenance()
        prefs.edit().putString("op_maintenance_phase", "after_commit").commit()

        RobotWatchdog.onBootOrUpdate(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertFalse(settings.operationalEnabled)
        assertEquals(0, started)
    }

    @Test fun `watchdog reconciles stale before_commit maintenance pause after manual pause without safety stop or alert`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.setListenerConnected(true)
        settings.paused = true
        settings.pauseForMaintenance()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.paused)
        assertFalse("pausa manual antes da manutenção não deve virar parada de segurança", settings.stoppedForSafety())
        assertNull("pausa manual antes da manutenção não deve gerar sinal de falha", prefs.getString("op_alert_signal", null))
        assertNull("pausa manual antes da manutenção não deve levantar alerta", alert())

        // Confirma também o retorno direto do enum para pausa manual.
        settings.pauseForMaintenance()
        assertEquals(
            MessagingSettings.StaleMaintenanceOutcome.RECONCILED_KEEP_PAUSED,
            settings.reconcileStaleMaintenancePauseIfIdle(),
        )
    }

    @Test fun `watchdog reconciles stale before_commit maintenance pause after manual pause with two failures without alert`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.setListenerConnected(true)
        settings.paused = true
        prefs.edit().putInt("op_failures", 2).commit()
        settings.pauseForMaintenance()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.paused)
        assertFalse(settings.stoppedForSafety())
        assertNull(prefs.getString("op_alert_signal", null))
        assertNull(alert())
    }

    @Test fun `watchdog reconciles stale before_commit maintenance pause after hourly limit pause to safety stop and raises alert`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.setListenerConnected(true)
        settings.pauseForGlobalHourlyLimit()
        settings.pauseForMaintenance()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.paused)
        assertTrue(settings.stoppedForSafety())
        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_FALHAS, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())

        // Confirma também o retorno direto do enum para pausa do limite da hora.
        settings.paused = false
        settings.pauseForGlobalHourlyLimit()
        settings.pauseForMaintenance()
        assertEquals(
            MessagingSettings.StaleMaintenanceOutcome.RECONCILED_TO_SAFETY_STOP,
            settings.reconcileStaleMaintenancePauseIfIdle(),
        )
    }

    @Test fun `watchdog reconciles stale before_commit maintenance pause after prior safety stop preserving safety stop and alert`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.setListenerConnected(true)
        settings.paused = true
        prefs.edit().putBoolean("op_safety_stopped", true).commit()
        settings.pauseForMaintenance()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.paused)
        assertTrue(settings.stoppedForSafety())
        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.TEXT_FALHAS, raised.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())

        // Confirma também o retorno direto do enum para parada de segurança anterior.
        settings.paused = true
        prefs.edit().putBoolean("op_safety_stopped", true).commit()
        settings.pauseForMaintenance()
        assertEquals(
            MessagingSettings.StaleMaintenanceOutcome.RECONCILED_TO_SAFETY_STOP,
            settings.reconcileStaleMaintenancePauseIfIdle(),
        )
    }

    @Test fun `watchdog reconciles stale before_commit maintenance pause with missing snapshot according to operational flag`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        settings.setListenerConnected(true)
        prefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_maintenance_pause", true)
            .remove("op_maintenance_snapshot")
            .putString("op_maintenance_phase", "before_commit")
            .commit()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertTrue(settings.stoppedForSafety())
        assertEquals(RobotAlerts.TEXT_FALHAS, requireNotNull(alert()).extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())

        notifications.cancelAll()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        settings.operationalEnabled = false
        prefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_maintenance_pause", true)
            .remove("op_maintenance_snapshot")
            .putString("op_maintenance_phase", "before_commit")
            .commit()

        RobotWatchdog.run(context)

        assertFalse(prefs.getBoolean("op_maintenance_pause", false))
        assertFalse(settings.stoppedForSafety())
        assertNull(prefs.getString("op_alert_signal", null))
        assertNull(alert())
    }

    // ---------- PAUSA_HORA em mudança de relógio e rodada do vigia ----------

    @Test fun `clock change past hourly pause end releases pause and clears PAUSA_HORA alert even while listener is down`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val futureResume = System.currentTimeMillis() + 30 * 60_000L
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PAUSA_HORA, resumeAt = futureResume))
        prefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", System.currentTimeMillis() - 1_000L)
            .commit()
        assertNotNull(alert())

        RobotWatchdog.onClockChanged(context)

        assertFalse(settings.paused)
        assertFalse(settings.pausedOnlyForHourlyLimit())
        assertNull(alert())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test fun `clock change far backwards releases hourly pause and clears PAUSA_HORA alert`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val farFutureResume = System.currentTimeMillis() + 3 * 3_600_000L
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PAUSA_HORA, resumeAt = farFutureResume))
        prefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", farFutureResume)
            .commit()

        RobotWatchdog.onClockChanged(context)

        assertFalse(settings.paused)
        assertFalse(settings.pausedOnlyForHourlyLimit())
        assertNull(alert())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test fun `clock change while hourly pause is still active reposts missing PAUSA_HORA silently`() {
        val settings = MessagingSettings(context)
        settings.pauseForGlobalHourlyLimit()
        RobotAlerts(context).drain(settings)
        notifications.cancelAll()
        RobotAlerts(context).forgetAfterReboot()
        assertNull(alert())
        assertNull(RobotWatchState(context).activeAlertKind)

        RobotWatchdog.onClockChanged(context)

        assertTrue(settings.paused)
        assertTrue(settings.pausedOnlyForHourlyLimit())
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, raised.channelId)
        assertEquals(0L, RobotWatchState(context).lastSoundAt)
    }

    @Test fun `clock change clears stale PAUSA_HORA when manually paused and leaves FALHAS untouched`() {
        val settings = MessagingSettings(context)
        val futureResume = System.currentTimeMillis() + 30 * 60_000L
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PAUSA_HORA, resumeAt = futureResume))
        settings.paused = true

        RobotWatchdog.onClockChanged(context)

        assertNull(alert())
        assertNull(RobotWatchState(context).activeAlertKind)

        settings.pauseForSafety()
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.FALHAS))
        RobotWatchdog.onClockChanged(context)
        assertEquals("FALHAS", RobotWatchState(context).activeAlertKind)
        assertNotNull(alert())
    }

    @Test fun `clock change checks hourly pause even when keepAliveStartRefused is true`() {
        var starts = 0
        KeepAlive.starter = { _, _ -> starts++ }
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val state = RobotWatchState(context)
        state.keepAliveStartRefused = true
        val futureResume = System.currentTimeMillis() + 30 * 60_000L
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PAUSA_HORA, resumeAt = futureResume))
        prefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", System.currentTimeMillis() - 1_000L)
            .commit()

        RobotWatchdog.onClockChanged(context)

        assertFalse(settings.paused)
        assertNull(alert())
        assertNull(state.activeAlertKind)
        assertEquals(1, starts)
    }

    @Test fun `watchdog run silently reposts PAUSA_HORA when hourly limit pause is active and alert is missing`() {
        val settings = MessagingSettings(context)
        settings.setListenerConnected(true)
        settings.pauseForGlobalHourlyLimit()
        RobotAlerts(context).drain(settings)
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        notifications.cancelAll()
        RobotAlerts(context).forgetAfterReboot()
        assertNull(RobotWatchState(context).activeAlertKind)

        RobotWatchdog.run(context)

        assertTrue(settings.paused)
        assertEquals("PAUSA_HORA", RobotWatchState(context).activeAlertKind)
        val raised = requireNotNull(alert())
        assertEquals(RobotAlerts.CHANNEL_PAUSA, raised.channelId)
        assertEquals(0L, RobotWatchState(context).lastSoundAt)
    }

    @Test fun `watchdog run does not replace an active grave alert with PAUSA_HORA during hourly pause`() {
        val settings = MessagingSettings(context)
        settings.pauseForGlobalHourlyLimit()
        RobotAlerts(context).drain(settings)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))

        RobotWatchdog.run(context)

        assertEquals("DESCONECTADO", RobotWatchState(context).activeAlertKind)
    }

    @Test fun `watchdog run releases expired hourly pause without reposting PAUSA_HORA`() {
        val settings = MessagingSettings(context)
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("paused", true)
            .putBoolean("op_hourly_limit_paused", true)
            .putLong("op_hourly_limit_resume_at", System.currentTimeMillis() - 1_000L)
            .commit()

        RobotWatchdog.run(context)

        assertFalse(settings.paused)
        assertNull(alert())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    // ---------- boot/update já tratado por StoppedWithoutWarning ----------

    @Test fun `boot broadcast preserves a fresh alert raised after StoppedWithoutWarning already handled this boot`() {
        StoppedWithoutWarning.bootCountProvider = { 42 }
        StoppedWithoutWarning.onAppCreate(context, BuildConfig.VERSION_CODE)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PERMISSAO))
        assertNotNull(alert())

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("PERMISSAO", RobotWatchState(context).activeAlertKind)
        assertNotNull(alert())

        // Controle 1: novo reboot (bootCount 43) sem onAppCreate ainda esquece o alerta anterior.
        StoppedWithoutWarning.bootCountProvider = { 43 }
        notifications.cancelAll()
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(RobotWatchState(context).activeAlertKind)

        // Controle 2: BOOT_COUNT indisponível (-1) falha seguro e esquece o alerta no boot.
        StoppedWithoutWarning.bootCountProvider = { -1 }
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PERMISSAO))
        notifications.cancelAll()
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test fun `package replaced broadcast preserves a fresh alert after StoppedWithoutWarning already handled the update`() {
        StoppedWithoutWarning.bootCountProvider = { 42 }
        StoppedWithoutWarning.onAppCreate(context, BuildConfig.VERSION_CODE)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.PERMISSAO))
        assertNotNull(alert())

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertEquals("PERMISSAO", RobotWatchState(context).activeAlertKind)
        assertNotNull(alert())
    }
}
