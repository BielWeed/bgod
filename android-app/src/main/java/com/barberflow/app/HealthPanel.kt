package com.barberflow.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.diagnostics.*
import com.barberflow.app.instalacao.formatRobotDiagnosticTime
import com.barberflow.app.instalacao.settingsActivityLauncher
import com.barberflow.app.instalacao.startSettingsActivitySafely
import com.barberflow.app.messaging.DismissedConfirmationWarning
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotDiary
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.messaging.hasNotificationListenerAccess
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.operationalExecute
import com.barberflow.app.ui.rememberFilePickerGuard
import com.barberflow.app.ui.rememberOverlayMounted
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.updateScreenAfterSave
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun HealthPanel(
    db: AppDatabase,
    zone: ZoneId = ZoneId.of("America/Sao_Paulo"),
    externalRefreshKey: Int = 0,
    onAcknowledged: () -> Unit = {},
    hostBusy: Boolean = false,
    hostExecute: ((suspend () -> String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val scope = rememberCoroutineScope()
    val isOverlayActive = rememberOverlayMounted()
    val pendingNotificationNavigationNow by rememberUpdatedState(LocalPendingNotificationNavigation.current)
    val executionState = LocalOperationalExecutionState.current.takeIf { hostExecute != null }
    var snapshot by remember { mutableStateOf<DiagnosticSnapshot?>(null) }
    var dismissedWarnings by remember { mutableStateOf<List<DismissedConfirmationWarning>>(emptyList()) }
    var diagnosticNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var loading by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var feedbackIsError by remember { mutableStateOf(false) }
    fun clearFeedback() {
        feedback = ""
        feedbackIsError = false
    }
    var refresh by remember { mutableIntStateOf(0) }
    var unrestrictedBattery by remember { mutableStateOf<Boolean?>(null) }
    var diaryLines by remember { mutableStateOf<List<String>>(emptyList()) }
    val acknowledgeInFlight = remember { AtomicBoolean(false) }
    val acknowledgeRunner = hostExecute ?: remember(scope) {
        operationalExecute(
            scope = scope,
            onBusyChange = { loading = it },
            onFeedback = { _, _ -> },
            inFlight = acknowledgeInFlight,
        )
    }
    suspend fun capture(): DiagnosticSnapshot = withContext(Dispatchers.IO) {
        val settings = MessagingSettings(appContext)
        val activation = ActivationRuntime.get(appContext).also { it.initialize() }
        DiagnosticReport.capture(db, DiagnosticSafetySnapshot(settings.paused, settings.operationalEnabled,
            settings.testRepliesEnabled, settings.listenerConnected,
            hasNotificationListenerAccess(appContext) == true,
            activation.view().automationAllowed, Build.VERSION.SDK_INT, BuildConfig.VERSION_CODE))
    }
    LaunchedEffect(db, appContext, refresh, externalRefreshKey, zone) {
        loading = true
        try {
            snapshot = capture()
            dismissedWarnings = withContext(Dispatchers.IO) {
                MessagingSettings(context).dismissedConfirmationWarnings
            }
            diagnosticNowMs = System.currentTimeMillis()
            unrestrictedBattery = withContext(Dispatchers.IO) {
                try {
                    context.getSystemService(PowerManager::class.java)
                        ?.isIgnoringBatteryOptimizations(context.packageName)
                } catch (_: Exception) {
                    null
                }
            }
            diaryLines = withContext(Dispatchers.IO) { RobotDiary(context).report(RobotWatchState(context)) }
            feedback = "Estado atualizado localmente."
            feedbackIsError = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            snapshot = null
            feedback = "Não foi possível consultar o diagnóstico. Tente atualizar."
            feedbackIsError = true
        }
        finally { loading = false }
    }
    val filePickerGuard = rememberFilePickerGuard()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        try {
            if (uri != null && !hostBusy && !acknowledgeInFlight.get()) {
                clearFeedback()
                acknowledgeRunner {
                    runInsideOverlay(
                        onError = { message ->
                            feedback = message
                            feedbackIsError = true
                        },
                        isActive = isOverlayActive,
                        shouldShowInHost = {
                            hostExecute != null &&
                                (pendingNotificationNavigationNow || executionState?.pendingNotificationNavigation == true)
                        },
                    ) {
                        val report = try {
                            finishDespiteRotation {
                                val report = capture()
                                withContext(Dispatchers.IO + NonCancellable) {
                                    val payload = report.toJson()
                                    val stream = appContext.contentResolver.openOutputStream(uri, "wt")
                                        ?: error("Destination unavailable")
                                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(payload) }
                                }
                                report
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            throw FeedbackNotice(HEALTH_EXPORT_ERROR_MESSAGE)
                        }
                        val successMessage = "Diagnóstico salvo no destino escolhido. Nenhum arquivo foi enviado ao suporte."
                        if (
                            updateScreenAfterSave(isActive = isOverlayActive) {
                                snapshot = report
                                feedback = successMessage
                                feedbackIsError = false
                            }
                        ) {
                            ""
                        } else {
                            successMessage
                        }
                    }
                }
            }
        } finally {
            filePickerGuard.release()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Saúde do sistema",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Text("Consulta local, sem enviar informações ao servidor. Atualize após alterar permissões ou voltar do WhatsApp.")
        if (loading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "Carregando diagnóstico…"
                    },
            )
        }
        Text(
            text = feedback,
            modifier = if (feedback.isNotBlank()) {
                Modifier.semantics {
                    liveRegion = if (feedbackIsError) LiveRegionMode.Assertive else LiveRegionMode.Polite
                }
            } else {
                Modifier
            },
        )
        snapshot?.let { report ->
            val state = report.safety
            Text("Automação: ${if (state.paused) "pausada" else "ativada"}")
            Text("Consentimento operacional: ${if (state.operationalConsent) "registrado" else "não concedido"}; teste técnico: ${if (state.testConsent) "autorizado" else "desativado"}")
            Text("Notificações: ${if (state.notificationPermission) "permissão concedida" else "permissão pendente"}; serviço ${if (state.listenerConnected) "conectado" else "desconectado"}")
            Text("Licença: ${if (state.licenseAllowed) "válida para automação" else "automação não autorizada pelo cache local"}")
            Text("Bateria: ${when (unrestrictedBattery) { true -> "sem otimização para o aplicativo"; false -> "otimização ativa; teste a operação em segundo plano"; null -> "estado não consultado" }}")
            Text("Respostas: ${report.outbox.pending} pendentes, ${report.outbox.failed} falhas, ${report.outbox.uncertain} incertas, ${report.outbox.sent} marcadas como enviadas (inclui simulador), ${report.outbox.cancelled} canceladas.")
            if (diaryLines.isNotEmpty()) {
                Text("Diário do robô", style = MaterialTheme.typography.titleMedium)
                diaryLines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (report.outbox.uncertain > 0 || dismissedWarnings.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (report.outbox.uncertain > 0) {
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val text = "Confira as conversas com resultado incerto. Elas não serão repetidas automaticamente."
                                val density = LocalDensity.current
                                val measurer = rememberTextMeasurer()
                                val baseStyle = MaterialTheme.typography.bodyMedium
                                val availablePx = constraints.maxWidth
                                val textStyle = remember(text, baseStyle, availablePx, density, measurer) {
                                    estiloSemPartirPalavra(text, baseStyle, availablePx, measurer)
                                }
                                Text(
                                    text = text,
                                    style = textStyle,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                        dismissedWarnings.forEach { warning ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = warning.message,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                val warningTime = formatRobotDiagnosticTime(
                                    nowEpochMs = diagnosticNowMs,
                                    atEpochMs = warning.recordedAt,
                                    zone = zone,
                                )
                                if (warningTime != null) {
                                    Text(
                                        text = warningTime,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            enabled = !loading && !hostBusy,
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = {
                                if (loading || hostBusy) return@OutlinedButton
                                acknowledgeRunner {
                                    runInsideOverlay(
                                        onError = { message ->
                                            feedback = message
                                            feedbackIsError = true
                                        },
                                        isActive = isOverlayActive,
                                        shouldShowInHost = {
                                            hostExecute != null &&
                                                (pendingNotificationNavigationNow || executionState?.pendingNotificationNavigation == true)
                                        },
                                    ) {
                                        val (updated, clearedDismissed) = try {
                                            finishDespiteRotation {
                                                // Sob a mesma trava do envio: não marca como falha uma mensagem no meio
                                                // do adapter.send nem limpa avisos durante restauração ou exclusão.
                                                val ackUncertain = DataMaintenanceLock.withProcessingIfIdle {
                                                    db.dao().acknowledgeUncertainOutbox()
                                                } ?: throw FeedbackNotice(
                                                    "Não foi possível marcar como conferido agora. Tente novamente.",
                                                )
                                                val cleared = MessagingSettings(context).clearDismissedConfirmationWarnings()
                                                ackUncertain to cleared
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (notice: FeedbackNotice) {
                                            throw notice
                                        } catch (_: Exception) {
                                            throw FeedbackNotice("Não foi possível atualizar o aviso agora. Tente novamente.")
                                        }
                                        val successMessage = when {
                                            updated > 0 && clearedDismissed > 0 ->
                                                "Respostas incertas e avisos de confirmação marcados como conferidos. Nada foi reenviado."
                                            updated > 0 ->
                                                "Respostas incertas marcadas como conferidas. Nada foi reenviado."
                                            clearedDismissed > 0 ->
                                                "Avisos de confirmação marcados como conferidos. Nada foi reenviado."
                                            else ->
                                                "Nenhuma resposta incerta pendente."
                                        }
                                        if (
                                            updateScreenAfterSave(isActive = isOverlayActive) {
                                                dismissedWarnings = emptyList()
                                                onAcknowledged()
                                                feedback = successMessage
                                                feedbackIsError = false
                                            }
                                        ) {
                                            val nextSnapshot = try {
                                                capture()
                                            } catch (_: CancellationException) {
                                                null
                                            } catch (_: Exception) {
                                                null
                                            }
                                            if (nextSnapshot != null) {
                                                updateScreenAfterSave(isActive = isOverlayActive) { snapshot = nextSnapshot }
                                            }
                                            ""
                                        } else {
                                            successMessage
                                        }
                                    }
                                }
                            },
                        ) {
                            Text("Já conferi")
                        }
                    }
                }
            }
            if (report.outbox.unknown > 0) Text("Há ${report.outbox.unknown} registros com estado não reconhecido; procure suporte com o diagnóstico.")
            Text("Banco v${report.schemaVersion} • Android API ${state.androidApi} • versão ${state.appVersionCode}")
            if (state.androidApi < Build.VERSION_CODES.P) Text(UNSUPPORTED_ANDROID_ROBOT_MESSAGE)
            Text("Aceite pelo Android não confirma entrega. Reinício precisa de nova notificação compatível; validação física permanece pendente.")
        }
        OutlinedButton(
            enabled = !loading,
            modifier = Modifier.heightIn(min = 48.dp),
            onClick = { refresh++ },
        ) { Text("Atualizar diagnóstico") }
        OutlinedButton(
            modifier = Modifier.heightIn(min = 48.dp),
            onClick = {
                if (openBatterySettingsFromHealth(context)) {
                    clearFeedback()
                } else {
                    feedback = "Não foi possível abrir as configurações de bateria. Abra Configurações › Apps › Barber Flow."
                    feedbackIsError = true
                }
            },
        ) { Text("Conferir configurações de bateria") }
        Text("O arquivo de suporte contém versões, permissões e contagens. Não contém nomes, telefones, mensagens, identificadores ou tokens. Ele é diferente da exportação completa de dados, em Instalação › Cópia de segurança.")
        Button(
            enabled = !loading && !hostBusy,
            modifier = Modifier.heightIn(min = 48.dp),
            onClick = {
                if (loading || hostBusy) return@Button
                filePickerGuard.launch(
                    onFailure = {
                        feedback = HEALTH_EXPORT_ERROR_MESSAGE
                        feedbackIsError = true
                    },
                ) {
                    export.launch("barber-flow-diagnostico.json")
                }
            },
        ) { Text("Salvar diagnóstico sem dados pessoais") }
    }
}

private const val HEALTH_EXPORT_ERROR_MESSAGE = "Arquivo não concluído. Escolha outro destino e tente novamente."

internal fun openBatterySettingsFromHealth(
    context: Context,
    launcher: (Context, Intent) -> Unit = settingsActivityLauncher,
): Boolean {
    val intents = listOf(
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ),
    )
    return intents.any { startSettingsActivitySafely(context, it, launcher) }
}
