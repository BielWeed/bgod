package com.barberflow.app.activation

import com.barberflow.app.BuildConfig
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.barberflow.app.contatos.activityEstaGirando
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.instalacao.EtapaInstalacao
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.instalacao.proximaEtapa
import com.barberflow.app.instalacao.rotuloBotaoFinal
import com.barberflow.app.messaging.PaidReminder
import com.barberflow.app.messaging.RobotAlerts
import com.barberflow.app.messaging.TrialReminder
import com.barberflow.app.messaging.reconcileRobotExtras
import com.barberflow.app.ui.finishDespiteRotation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Texto mostrado depois de tentar ativar. Função pura: os textos são congelados em teste. */
internal fun activationMessage(result: ActivationResult): String = when (result) {
    ActivationResult.ACTIVATED -> "Pronto! Barber Flow ativado neste aparelho."
    ActivationResult.INVALID_CODE -> "Código inválido. Confira se copiou o código inteiro."
    ActivationResult.WRONG_DEVICE -> "Este código é de outro aparelho. Mande o código deste aparelho para quem te vendeu."
    ActivationResult.NO_DEVICE_ID -> "Não foi possível ler o código deste aparelho."
    ActivationResult.STORAGE -> "Não foi possível salvar. Tente de novo."
    ActivationResult.TRIAL_EXPIRED -> "Este código de teste já venceu. Peça um novo para quem te vendeu."
    ActivationResult.ALREADY_PERMANENT -> "Este aparelho já está ativado para sempre; o código de teste não é necessário."
    ActivationResult.TRIAL_NOT_NEWER -> "Este aparelho já tem um teste grátis que dura o mesmo tempo ou mais. Nada foi mudado."
    ActivationResult.PAID_EXPIRED -> "Este código já venceu. Peça um novo para quem te vendeu."
    ActivationResult.PAID_NOT_NEWER -> "Este aparelho já tem um plano pago que dura o mesmo tempo ou mais. Nada foi mudado."
    ActivationResult.ALREADY_PAID -> "Este aparelho já tem plano pago; o código de teste não é necessário."
    ActivationResult.PAID_ALREADY_PERMANENT -> "Este aparelho já está ativado para sempre; este código não é necessário."
}

/** Aviso quando o que já estava guardado no aparelho não vale (arquivo ilegível, corrompido, de outro aparelho ou vencido). */
internal fun activationProblemMessage(
    problem: ActivationProblem,
    expiresAt: Instant? = null,
    zone: ZoneId = DEFAULT_STORE_ZONE,
): String = when (problem) {
    ActivationProblem.NO_DEVICE_ID -> activationMessage(ActivationResult.NO_DEVICE_ID)
    ActivationProblem.WRONG_DEVICE -> activationMessage(ActivationResult.WRONG_DEVICE)
    ActivationProblem.INVALID_CODE -> "O código guardado neste aparelho não vale. Cole o código de ativação de novo."
    ActivationProblem.STORAGE -> "Não foi possível ler o código guardado neste aparelho. Cole o código de ativação de novo."
    ActivationProblem.TRIAL_EXPIRED -> TRIAL_EXPIRED_MESSAGE
    ActivationProblem.PAID_EXPIRED -> paidExpiredMessage(expiresAt, zone)
}

/** Mensagem enviada pelo WhatsApp: só o código do aparelho (nunca o código de ativação). */
internal fun deviceShareText(deviceCode: String): String = "Código do meu aparelho (Barber Flow): $deviceCode"

/** O que a tela diz depois de ativar: com plano com prazo, até quando vale (o dia no fuso do negócio). */
internal fun activationSuccessMessage(view: ActivationView, zone: ZoneId): String {
    val endsAt = view.expiresAt
    return when {
        view.trialActive && endsAt != null -> "Pronto! Teste grátis ativado até ${formatTrialEndDay(endsAt, zone)}."
        view.paidActive && endsAt != null -> "Pronto! Plano pago ativado até ${formatTrialEndDay(endsAt, zone)}."
        else -> activationMessage(ActivationResult.ACTIVATED)
    }
}

/** A linha de estado do topo da tela de Ativação (teste grátis, plano pago ou permanente). */
internal fun activationStatusLine(view: ActivationView, zone: ZoneId): String {
    val endsAt = view.expiresAt
    return when {
        view.trialActive && endsAt != null -> trialStatusText(endsAt, zone)
        view.paidActive && endsAt != null -> paidStatusText(endsAt, zone)
        view.activated -> "Ativado neste aparelho ✓"
        view.trialExpired -> TRIAL_OVER_STATUS
        view.paidExpired -> PAID_OVER_STATUS
        else -> "Ainda não ativado: o robô do WhatsApp fica desligado até ativar"
    }
}

/**
 * Abre o "Enviar pelo WhatsApp" com o código do aparelho. `false` se não há aplicativo para receber: quem chamou
 * mostra o caminho de reserva (o botão Copiar da tela de Ativação). Nunca lança.
 */
internal fun shareDeviceCode(context: Context, deviceCode: String): Boolean {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, deviceShareText(deviceCode))
    }
    return try {
        context.startActivity(Intent.createChooser(send, "Enviar pelo WhatsApp"))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}

/** Contato que o dono escolheu mostrar na versão Play (texto, sem link: regra do Google para app só de consumo). */
internal const val PLAY_CONTACT_WHATSAPP = "(34) 99958-8039"

internal const val APK_DEVICE_CODE_HINT =
    "Mande este código para quem te vendeu o Barber Flow. Ele devolve o código de ativação."

internal const val PLAY_DEVICE_CODE_HINT =
    "Para receber o código de ativação, fale com a Barber Flow pelo WhatsApp $PLAY_CONTACT_WHATSAPP e informe o código deste aparelho."

internal fun activationDeviceCodeHint(playDistribution: Boolean): String =
    if (playDistribution) PLAY_DEVICE_CODE_HINT else APK_DEVICE_CODE_HINT

internal const val ACTIVATION_NO_DEVICE_CODE_HINT =
    "Sem o código deste aparelho, não dá para ativar agora. Feche e abra o app de novo ou reinicie o celular."

internal data class ActivationOutcome(
    val seq: Long,
    val feedback: String,
    val isError: Boolean,
    val clearInput: Boolean,
    val view: ActivationView,
    val zoneId: String? = null,
)

internal class ActivationPanelViewModel : ViewModel() {
    val inFlight = AtomicBoolean(false)
    var busy by mutableStateOf(false)
        private set
    var pendingOutcome by mutableStateOf<ActivationOutcome?>(null)
        private set

    private var nextSeq = 0L

    private val screenEpoch = AtomicLong(0L)

    @Volatile
    // Mantido em sincronia com screenEpoch para preservar o contrato textual de UiInflightErrors0589Test (fora do escopo).
    private var discardPending = false

    fun onScreenEntered() {
        discardPending = false
    }

    fun onScreenExited() {
        pendingOutcome = null
        screenEpoch.incrementAndGet()
        if (busy || inFlight.get()) {
            discardPending = true
        }
    }

    fun activate(
        appContext: Context,
        active: ActivationController,
        code: String,
        zone: ZoneId,
    ) {
        if (!inFlight.compareAndSet(false, true)) return
        val cleaned = AtomicBoolean(false)
        val startedEpoch = screenEpoch.get()
        val job = try {
            busy = true
            discardPending = false
            viewModelScope.launch {
                try {
                    val result = finishDespiteRotation {
                        // Normalizar o texto e conferir a assinatura (ECDSA) não pertencem à thread principal.
                        val outcome = withContext(Dispatchers.Default) { active.activate(code) }
                        if (outcome == ActivationResult.ACTIVATED) {
                            withContext(Dispatchers.IO) {
                                try {
                                    RobotAlerts(appContext).clearActivationAlert()
                                    // Código novo (permanente, pago ou teste prorrogado): o lembrete da licença anterior,
                                    // com a data antiga, perdeu o sentido. O da licença nova volta sozinho quando chegar a hora.
                                    TrialReminder(appContext).cancel()
                                    PaidReminder(appContext).cancel()
                                    reconcileRobotExtras(appContext)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    // Melhor esforço: a ativação já foi gravada e a próxima abertura reconcilia.
                                }
                            }
                        }
                        outcome
                    }
                    if (shouldPublish(startedEpoch)) {
                        val updatedView = active.view()
                        publishOutcome(
                            startedEpoch = startedEpoch,
                            feedback = if (result == ActivationResult.ACTIVATED) {
                                activationSuccessMessage(updatedView, zone)
                            } else {
                                activationMessage(result)
                            },
                            isError = result != ActivationResult.ACTIVATED,
                            clearInput = result == ActivationResult.ACTIVATED,
                            view = updatedView,
                            zoneId = zone.id,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (shouldPublish(startedEpoch)) {
                        publishOutcome(
                            startedEpoch = startedEpoch,
                            feedback = activationMessage(ActivationResult.STORAGE),
                            isError = true,
                            clearInput = false,
                            view = active.view(),
                        )
                    }
                } finally {
                    if (cleaned.compareAndSet(false, true)) {
                        try {
                            busy = false
                            discardPending = false
                        } finally {
                            inFlight.set(false)
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    busy = false
                    discardPending = false
                } finally {
                    inFlight.set(false)
                }
            }
            throw failure
        }
        job.invokeOnCompletion {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    busy = false
                    discardPending = false
                } finally {
                    inFlight.set(false)
                }
            }
        }
    }

    private fun shouldPublish(startedEpoch: Long): Boolean =
        !discardPending && screenEpoch.get() == startedEpoch

    private fun publishOutcome(
        startedEpoch: Long,
        feedback: String,
        isError: Boolean,
        clearInput: Boolean,
        view: ActivationView,
        zoneId: String? = null,
    ) {
        if (!shouldPublish(startedEpoch)) return
        nextSeq += 1L
        pendingOutcome = ActivationOutcome(
            seq = nextSeq,
            feedback = feedback,
            isError = isError,
            clearInput = clearInput,
            view = view,
            zoneId = zoneId,
        )
    }

    fun consumeOutcome(seq: Long): ActivationOutcome? {
        val current = pendingOutcome ?: return null
        if (current.seq != seq) return null
        pendingOutcome = null
        return current
    }
}

internal val activationPanelViewModelFactory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass == ActivationPanelViewModel::class.java) {
            return ActivationPanelViewModel() as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}

private fun Context.findComponentActivity(): ComponentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        val base = current.baseContext
        if (base === current) break
        current = base
    }
    return current as? ComponentActivity
}

@Composable
private fun rememberActivationPanelViewModel(): ActivationPanelViewModel {
    val context = LocalContext.current
    val activity = remember(context) { context.findComponentActivity() }
    return remember(activity) {
        if (activity != null) {
            ViewModelProvider(activity, activationPanelViewModelFactory)[ActivationPanelViewModel::class.java]
        } else {
            ActivationPanelViewModel()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivationPanel(
    etapasPendentes: List<EtapaInstalacao>? = emptyList(),
    onProximo: ((EtapaInstalacao) -> Unit)? = null,
    onVoltar: (() -> Unit)? = null,
    /** Fuso do negócio (`bot_settings.timezone`): é o dia que a faixa do teste grátis mostra. */
    zone: ZoneId = DEFAULT_STORE_ZONE,
    /** Versão Google Play (`-Pdistribuicao=play`): sem o botão de enviar, com o texto de contato. */
    playDistribution: Boolean = BuildConfig.PLAY_DISTRIBUTION,
    onBusyChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val vm = rememberActivationPanelViewModel()
    val clipboard = LocalClipboardManager.current
    var controller by remember { mutableStateOf<ActivationController?>(null) }
    var view by remember { mutableStateOf<ActivationView?>(null) }
    var input by rememberSaveable { mutableStateOf("") }
    val busy = vm.busy
    val currentOnBusyChange by rememberUpdatedState(onBusyChange)
    BackHandler(enabled = busy) {}
    LaunchedEffect(busy) { currentOnBusyChange(busy) }
    DisposableEffect(Unit) { onDispose { currentOnBusyChange(false) } }
    val currentZone by rememberUpdatedState(zone)
    var feedback by rememberSaveable { mutableStateOf("") }
    var feedbackIsError by rememberSaveable { mutableStateOf(false) }
    var activationBaselineReady by rememberSaveable { mutableStateOf(false) }
    var lastActiveLicenseKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastFeedbackZoneId by rememberSaveable { mutableStateOf(zone.id) }

    LaunchedEffect(lifecycleOwner, vm.pendingOutcome) {
        val outcome = vm.pendingOutcome ?: return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val consumed = vm.consumeOutcome(outcome.seq) ?: return@repeatOnLifecycle
            feedback = consumed.feedback
            feedbackIsError = consumed.isError
            if (consumed.clearInput) {
                lastActiveLicenseKey = consumed.view.activeLicenseKey()
                lastFeedbackZoneId = currentZone.id
                activationBaselineReady = true
                input = ""
                if (consumed.zoneId != null && consumed.zoneId != currentZone.id) {
                    feedback = ""
                }
            }
            view = consumed.view
        }
    }

    DisposableEffect(vm) {
        vm.onScreenEntered()
        onDispose {
            if (!context.activityEstaGirando()) vm.onScreenExited()
        }
    }

    LaunchedEffect(Unit) {
        val active = withContext(Dispatchers.IO) { ActivationRuntime.get(context).also { it.initialize() } }
        controller = active
        while (true) {
            view = active.view()
            withContext(Dispatchers.Main.immediate) { delay(1000) }
        }
    }

    // O título "Ativação" vem do cabeçalho da Instalação › item; repetir aqui mostrava a palavra duas vezes.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val state = view
        if (state == null || !state.initialized) {
            LinearProgressIndicator(
                Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text("Lendo a ativação deste aparelho…")
            return@Column
        }
        val activeLicenseKey = state.activeLicenseKey()
        LaunchedEffect(activeLicenseKey) {
            if (!activationBaselineReady) {
                lastActiveLicenseKey = activeLicenseKey
                activationBaselineReady = true
            } else if (activeLicenseKey != lastActiveLicenseKey) {
                lastActiveLicenseKey = activeLicenseKey
                if (!feedbackIsError) {
                    feedback = ""
                }
                if (activeLicenseKey != null) {
                    input = ""
                }
            }
        }
        LaunchedEffect(zone.id) {
            if (zone.id != lastFeedbackZoneId) {
                lastFeedbackZoneId = zone.id
                if (!feedbackIsError) {
                    feedback = ""
                }
            }
        }
        Text(activationStatusLine(state, zone))
        val deviceCode = state.deviceCode
        state.problem
            ?.takeUnless { it == ActivationProblem.NO_DEVICE_ID && deviceCode == null }
            ?.let {
                Text(
                    text = activationProblemMessage(it, state.expiresAt, zone),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }

        Text("Código deste aparelho", style = MaterialTheme.typography.titleMedium)
        if (deviceCode == null) {
            Text(
                text = activationMessage(ActivationResult.NO_DEVICE_ID),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
            Text(ACTIVATION_NO_DEVICE_CODE_HINT)
        } else {
            Text(deviceCode, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        clipboard.setText(AnnotatedString(deviceCode))
                        feedback = "Código do aparelho copiado."
                        feedbackIsError = false
                    },
                ) { Text("Copiar") }
                // Versão Play: sem botão que leva à compra fora da loja (regra do Google); fica só o Copiar + o texto.
                if (!playDistribution) {
                    OutlinedButton(
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = {
                            if (!shareDeviceCode(context, deviceCode)) {
                                feedback = "Nenhum aplicativo disponível para enviar. Use o botão Copiar."
                                feedbackIsError = true
                            }
                        },
                    ) { Text("Enviar pelo WhatsApp") }
                }
            }
            Text(activationDeviceCodeHint(playDistribution))
        }

        // O campo de colar fica à vista também durante teste ou plano pago (ativo ou vencido): renovação ou permanente.
        val permanent = state.activated && state.plan == ActivationPlan.LIFETIME
        if (!permanent && deviceCode != null) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("Código de ativação") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None,
                    keyboardType = KeyboardType.Ascii,
                ),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        val pasted = clipboard.getText()?.text.orEmpty()
                        if (pasted.isBlank()) {
                            feedback = "Nada para colar. Copie o código de ativação primeiro."
                            feedbackIsError = true
                        } else {
                            input = pasted
                            feedback = ""
                            feedbackIsError = false
                        }
                    },
                ) { Text("Colar") }
                Button(
                    enabled = !busy && input.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        val active = controller ?: return@Button
                        val appContext = context.applicationContext ?: context
                        vm.activate(appContext = appContext, active = active, code = input, zone = zone)
                    },
                ) { Text("Ativar") }
            }
        }
        if (busy) {
            LinearProgressIndicator(
                Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (feedback.isNotBlank()) {
            Text(
                text = feedback,
                color = if (feedbackIsError) MaterialTheme.colorScheme.error else Color.Unspecified,
                modifier = Modifier.semantics {
                    liveRegion = if (feedbackIsError) LiveRegionMode.Assertive else LiveRegionMode.Polite
                },
            )
        }
        if (state.activated && etapasPendentes != null) {
            val proxima = if (onProximo != null) proximaEtapa(etapasPendentes, atual = EtapaInstalacao.ATIVACAO) else null
            val acaoFinal: (() -> Unit)? = when {
                proxima != null && onProximo != null -> ({ onProximo(proxima) })
                onVoltar != null -> onVoltar
                else -> null
            }
            if (acaoFinal != null) {
                GuiaPrimaryStepButton(
                    label = rotuloBotaoFinal(proxima),
                    onClick = acaoFinal,
                )
            }
        }

        Text("Instale o Barber Flow no perfil principal do celular (fora de Apps Duplos ou Segundo Espaço).")
        Text("Guarde o código de ativação: se reinstalar o app neste celular, ele vale de novo.")
    }
}

private fun ActivationView.activeLicenseKey(): String? =
    if (!activated) null else "${plan?.name}:$licenseId:${expiresAt?.toEpochMilli()}"
