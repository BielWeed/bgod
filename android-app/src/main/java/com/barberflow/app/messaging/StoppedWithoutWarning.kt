package com.barberflow.app.messaging

import android.content.Context
import android.provider.Settings
import android.util.Log
import com.barberflow.app.BuildConfig
import com.barberflow.app.update.UpdateNotification

/**
 * Contador "parou sem avisar" (spec D): quantas vezes o processo do robô morreu com o ouvinte conectado e o robô
 * ligado, sem passar por `onListenerDisconnected`/`onDestroy` (matado pelo celular, bateria, limpeza de memória).
 * É o número que diz, depois de uns dias, se o modo "robô ligado" faz diferença, e o que a tela Funcionamento mostra.
 *
 * Não conta: atualização do app (o sistema mata o processo de propósito) e reinício do celular. Este segundo é
 * um acréscimo meu à spec: sem ele, toda vez que a dona reinicia o aparelho viraria uma "parada sem aviso".
 */
internal object StoppedWithoutWarning {
    /** Costura de teste: quantas vezes o celular foi ligado (muda a cada reinício). `-1` = não consegui ler. */
    @Volatile internal var bootCountProvider: (Context) -> Int = { context ->
        try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
    }

    // Só em memória: reinstalar a mesma versão mata o processo e limpa a marca, evitando falso negativo em packageReplaced.
    @Volatile private var handledUpdateVersionCode: Int? = null

    /**
     * Chamado uma vez por processo, em `Application.onCreate`. Nunca lança.
     *
     * @param keepAliveOn se o modo "robô ligado" estava ativo (para comparar os dois cenários depois).
     */
    fun onAppCreate(
        context: Context,
        versionCode: Int,
        now: Long = System.currentTimeMillis(),
        keepAliveOn: Boolean = KeepAlive.enabled(),
    ) {
        try {
            val app = context.applicationContext
            val state = RobotWatchState(app, now = { now })
            val wasConnected = state.lastKnownConnected
            val bootCount = bootCountProvider(app)
            val updated = state.lastVersionCode != versionCode
            val rebooted = bootCount >= 0 && state.lastBootCount != bootCount
            state.lastVersionCode = versionCode
            state.lastBootCount = bootCount
            // Celular reiniciado (mesmo que o aviso de boot nunca tenha chegado, como em alguns MIUI e Samsung) ou app
            // atualizado (idem): a bandeja foi esvaziada pelo Android, então o "já avisei" gravado antes não vale mais.
            if (rebooted || updated) {
                RobotAlerts(app, now = { now }).forgetAfterReboot()
                if (rebooted) state.lastBootAlertCleared = bootCount
                if (updated) handledUpdateVersionCode = versionCode
            }
            // Na troca de versão o Android apaga as notificações do pacote; em simples reinício não repetimos aviso já dispensado.
            if (updated) UpdateNotification.forgetPendingAfterPackageReplaced(app, versionCode)
            if (!wasConnected) return
            // A marca é sempre limpa: este processo começa do zero e só `onListenerConnected` a liga de novo.
            state.lastKnownConnected = false
            if (updated || rebooted) return
            val settings = MessagingSettings(app, now = { now })
            if (settings.operationalEnabled && !settings.pausedAsStored) state.recordStoppedWithoutWarning(now, keepAliveOn)
        } catch (error: Exception) {
            Log.w("StoppedWithoutWarning", "contador falhou: ${error.javaClass.simpleName}")
        }
    }

    // Informa se este boot ou esta troca de versão já esqueceu o alerta anterior da bandeja.
    internal fun hasHandledTrayClear(
        context: Context,
        packageReplaced: Boolean,
        versionCode: Int = BuildConfig.VERSION_CODE,
    ): Boolean {
        val app = context.applicationContext
        val state = RobotWatchState(app)
        return if (packageReplaced) {
            handledUpdateVersionCode == versionCode && state.lastVersionCode == versionCode
        } else {
            val bootCount = bootCountProvider(app)
            bootCount >= 0 && state.lastBootCount == bootCount && state.lastBootAlertCleared == bootCount
        }
    }

    internal fun markTrayCleared(
        context: Context,
        packageReplaced: Boolean,
        versionCode: Int = BuildConfig.VERSION_CODE,
    ) {
        val app = context.applicationContext
        val state = RobotWatchState(app)
        if (packageReplaced) {
            handledUpdateVersionCode = versionCode
        } else {
            val bootCount = bootCountProvider(app)
            if (bootCount >= 0) state.lastBootAlertCleared = bootCount
        }
    }

    fun read(context: Context): StoppedWithoutWarningCounts = RobotWatchState(context).stoppedWithoutWarning
}
