package com.barberflow.app.messaging

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import com.barberflow.app.RestoreCompletion
import com.barberflow.app.restoreThenClearPreferences
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Apagar os dados ou restaurar uma cópia desliga o robô. O modo "robô ligado" pedido um instante antes (ao voltar do
 * seletor de arquivos) ainda não tinha subido: quem decide se ele se desliga é o próprio serviço, lendo se o robô
 * "deve rodar". Por isso as preferências têm de estar limpas ANTES de parar os extras, nunca depois.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RobotExtrasOrderTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val originalEnabled = KeepAlive.enabled
    private val originalStarter = KeepAlive.starter
    private val originalLicense = robotLicenseProvider
    private val originalBackground = RoboLigadoService.background
    private val originalForeground = RoboLigadoService.foregroundStarter
    private val originalStopper = RoboLigadoService.stopper

    @Before fun configured() {
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        MessagingSettings(context).apply { operationalEnabled = true; paused = false }
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        robotLicenseProvider = { true }
        RoboLigadoService.background = { it.run() }
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun restore() {
        KeepAlive.enabled = originalEnabled
        KeepAlive.starter = originalStarter
        robotLicenseProvider = originalLicense
        RoboLigadoService.background = originalBackground
        RoboLigadoService.foregroundStarter = originalForeground
        RoboLigadoService.stopper = originalStopper
        KeepAlive.resetPendingForTest()
    }

    private fun service(): Service = Robolectric.buildService(RoboLigadoService::class.java).create().get()

    @Test fun `when the keep-alive is stopped the robot is already off, so a service that starts right then quits by itself`() {
        KeepAlive.start(context) // a abertura do app pediu o serviço; ele ainda não chamou startForeground
        assertTrue(KeepAlive.isStartPending())
        // `KeepAlive.stop` não para um serviço pendente: confia que ele confere `robotShouldRun` ao subir. O que importa é o
        // que ele enxergaria NESTE instante, que é o instante em que `stop` roda (a primeira coisa dela é ler `enabled`).
        var shouldRunWhenStopped: Boolean? = null
        KeepAlive.enabled = {
            if (shouldRunWhenStopped == null) shouldRunWhenStopped = robotShouldRun(context)
            true
        }

        clearLocalDataAndStopRobotExtras(context) { MessagingSettings(context).clearLocalData() }

        assertEquals("o robô já tinha de estar desligado quando o modo ligado foi parado", false, shouldRunWhenStopped)
    }

    @Test fun `erasing with a keep-alive start still pending leaves no robot-on service running`() {
        KeepAlive.start(context)
        clearLocalDataAndStopRobotExtras(context) { MessagingSettings(context).clearLocalData() }

        val service = service()
        service.onStartCommand(Intent(), 0, 1)
        assertTrue("o aviso fixo \"Robô ligado\" não pode ficar preso na barra de status", shadowOf(service).isStoppedBySelf)
        assertFalse(MessagingSettings(context).operationalEnabled)
    }

    @Test fun `the robot extras are stopped even when clearing the preferences throws`() {
        KeepAlive.start(context)
        RobotWatchdog.arm(context)

        val failure = runCatching {
            clearLocalDataAndStopRobotExtras(context) { throw IllegalStateException("disco cheio") }
        }.exceptionOrNull()

        assertTrue("o erro continua subindo para quem avisa a dona", failure is IllegalStateException)
        assertEquals("o vigia foi cancelado mesmo assim", 0L, RobotWatchState(context).nextTickAt)
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test fun `extra preference commit failure reports false and becomes PREFERENCES_CLEANUP_PENDING`() = runBlocking {
        val cases = listOf(
            BlindWindowNotice.PREFS_FILE to "entries",
            "barber_request_throttle" to "last_chat",
            "robot_watch" to "blind_window_from",
            BatteryReminder.PREFS_FILE to "last_reminded_at",
        )
        for ((prefFile, key) in cases) {
            val prefs = context.getSharedPreferences(prefFile, Context.MODE_PRIVATE)
            prefs.edit().putLong(key, 1L).commit()
            val broken = BrokenDisk(prefs)
            try {
                broken.breakIt()
                val completion = restoreThenClearPreferences(
                    restore = {},
                    clearPreferences = {
                        check(clearLocalDataAndStopRobotExtras(context) { MessagingSettings(context).clearLocalData() })
                    },
                )
                assertEquals(
                    "falha em $prefFile deve virar PREFERENCES_CLEANUP_PENDING",
                    RestoreCompletion.PREFERENCES_CLEANUP_PENDING,
                    completion,
                )
            } finally {
                broken.heal()
                prefs.edit().clear().commit()
            }
        }
    }

    @Test fun `stopRobotExtras composes FileDispatcherCacheStore clear and RobotAlerts clearCommit`() {
        val cacheFile = java.io.File(context.noBackupFilesDir, FileDispatcherCacheStore.FILE_NAME)
        val nested = java.io.File(cacheFile, "locked-child")
        try {
            // 1) Sem arquivo: clear() devolve true e RobotAlerts.clearCommit() limpa chaves persistidas.
            RobotWatchState(context).apply {
                activeAlertKind = RobotAlertKind.DESCONECTADO.name
                activeAlertResumeAt = 1234L
            }
            cacheFile.deleteRecursively()
            assertTrue(stopRobotExtras(context))
            assertNull(RobotWatchState(context).activeAlertKind)
            assertEquals(0L, RobotWatchState(context).activeAlertResumeAt)

            // 2) Arquivo substituído por diretório não vazio: FileDispatcherCacheStore.clear() falha e stopRobotExtras devolve false.
            nested.mkdirs()
            java.io.File(nested, "keep").writeText("x")
            assertFalse(FileDispatcherCacheStore.clear(context))
            assertFalse(stopRobotExtras(context))
        } finally {
            cacheFile.deleteRecursively()
        }
    }

    @Test fun `RobotAlerts clearCommit reports false when robot_watch commit fails`() {
        val prefs = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
        prefs.edit().putString("alert_active_kind", RobotAlertKind.FALHAS.name).commit()
        val broken = BrokenDisk(prefs)
        try {
            broken.breakIt()
            assertFalse(RobotAlerts(context).clearCommit())
        } finally {
            broken.heal()
            prefs.edit().clear().commit()
        }
    }
}
