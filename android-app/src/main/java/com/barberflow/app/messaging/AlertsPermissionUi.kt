package com.barberflow.app.messaging

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A Activity por trás do contexto do Compose (que pode vir embrulhado), ou `null`. */
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * O que um toque da dona deve fazer agora para religar os avisos: abrir a janela de permissão, abrir a configuração
 * de notificações do app, ou nada. Lê o estado de verdade no momento do toque (a dona pode ter mexido nas configurações).
 */
internal fun currentAlertsAction(context: Context, alertsEnabled: Boolean): AlertsAction {
    val sdk = Build.VERSION.SDK_INT
    val granted = sdk < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val rationale = sdk >= Build.VERSION_CODES.TIRAMISU && !granted &&
        (context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.POST_NOTIFICATIONS) } ?: false)
    return alertsActionFor(sdk, alertsEnabled, granted, RobotWatchState(context).permissionRequests, rationale)
}

/** Abre a tela "Notificações" deste app nas configurações do celular. `false` se o aparelho não tem essa tela. */
internal fun openAppNotificationSettings(context: Context): Boolean {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * Pede a permissão de notificação pela janela do Android, contando o pedido (o Android só pergunta duas vezes).
 * O resultado ([onAnswered]) chega depois, seja qual for a resposta da dona.
 * Devolve `false` se o celular recusar abrir a janela, sem contar o pedido.
 */
@Composable
internal fun rememberAskAlertsPermission(onAnswered: () -> Unit = {}): () -> Boolean {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val preloadedWatchState = remember(appContext) { AtomicReference<RobotWatchState?>(null) }
    LaunchedEffect(appContext) {
        if (preloadedWatchState.get() == null) {
            try {
                withContext(Dispatchers.IO) {
                    val loaded = RobotWatchState(appContext).also { it.permissionRequests }
                    preloadedWatchState.compareAndSet(null, loaded)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Fallback síncrono no toque preserva o contrato dos chamadores.
            }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onAnswered() }
    return remember(context, launcher, preloadedWatchState) {
        {
            try {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                val watchState = preloadedWatchState.get() ?: RobotWatchState(context)
                watchState.permissionRequests = watchState.permissionRequests + 1
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }
}

/** O botão "Ligar avisos": pergunta se o Android ainda deixa, senão abre a configuração do app. Nunca insiste sozinho. */
@Composable
internal fun rememberEnableAlerts(onAnswered: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val ask = rememberAskAlertsPermission(onAnswered = onAnswered)
    return remember(context, ask) {
        {
            when (currentAlertsAction(context, alertsEnabled = false)) {
                AlertsAction.ASK -> { ask(); Unit }
                AlertsAction.OPEN_SETTINGS -> { openAppNotificationSettings(context); Unit }
                AlertsAction.NONE -> Unit
            }
        }
    }
}
