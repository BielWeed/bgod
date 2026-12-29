package com.barberflow.app.instalacao

import com.barberflow.app.contatos.activityEstaGirando
import com.barberflow.app.ui.BooleanStateSaver
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.safeBottomBarPadding
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.barberflow.app.AppStartup
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.messaging.AlertsAction
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotAlerts
import com.barberflow.app.messaging.RobotWatchdog
import com.barberflow.app.messaging.currentAlertsAction
import com.barberflow.app.messaging.rememberAskAlertsPermission
import com.barberflow.app.messaging.setPausedByOwner
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.messaging.hasNotificationListenerAccess
import com.barberflow.app.messaging.isAndroidSupportedForRobot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val POLL_INTERVAL_MS = 1_500L

/** Texto aprovado (spec A): vem logo acima de "Ligar o robô agora" quando o celular vai perguntar sobre notificações. */
internal const val AVISO_PERGUNTA_NOTIFICACAO =
    "O celular vai perguntar se o Barber Flow pode mostrar notificações. " +
        "Toque em Permitir: é assim que o app te avisa se o robô parar."

/** Texto aprovado (spec E): o cuidado que mantém o robô respondendo. */
internal const val GUIA_CUIDADOS_WHATSAPP =
    "Deixe as notificações do WhatsApp Business ligadas. Não silencie nem arquive conversa de cliente. " +
        "Conversa aberta na tela enquanto você digita, o robô não responde: é você atendendo."
private const val REBIND_WAIT_MS = 5_000L
private const val NOTIFICATION_SETTINGS_FALLBACK =
    "Abra as Configurações do celular e procure “Acesso a notificações”."
private const val APP_DETAILS_SETTINGS_FALLBACK =
    "Não foi possível abrir as informações do app. Abra Configurações › Apps › Barber Flow."
internal const val WHATSAPP_BUSINESS_PACKAGE = com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
internal const val WHATSAPP_BUSINESS_MARKET_URI = "market://details?id=$WHATSAPP_BUSINESS_PACKAGE"
internal const val WHATSAPP_BUSINESS_PLAY_WEB_URI =
    "https://play.google.com/store/apps/details?id=$WHATSAPP_BUSINESS_PACKAGE"
private const val WHATSAPP_STORE_FALLBACK =
    "Abra a Play Store e procure “WhatsApp Business”."

/**
 * Lê `paused` fora da thread principal. O getter solta uma pausa por limite vencida: dois `commit()` síncronos (e a trava das pausas,
 * que o vigia e o processador também seguram). Na composição e no polling de 1,5 s isso é jank ou ANR (caça K3e).
 */
internal suspend fun lerPausadoForaDaThreadPrincipal(read: () -> Boolean): Boolean = withContext(Dispatchers.IO) { read() }

/**
 * Como [lerPausadoForaDaThreadPrincipal], para qualquer leitura de `SharedPreferences` que a tela repete (polling de 1,5 s, retomada,
 * recomposição): `operationalEnabled` e o pedido de permissão de avisos (`RobotWatchState.permissionRequests`). Caça K4i.
 */
internal suspend fun <T> lerForaDaThreadPrincipal(read: () -> T): T = withContext(Dispatchers.IO) { read() }

internal sealed interface RoboGuiaPendingResult {
    val seq: Long

    data class TermoSalvo(
        override val seq: Long,
        val termoAceito: Boolean,
        val pausado: Boolean,
    ) : RoboGuiaPendingResult

    data class TermoErro(
        override val seq: Long,
        val erroPasso: String,
        val passoDoErro: Int?,
    ) : RoboGuiaPendingResult

    data class RoboLigado(
        override val seq: Long,
        val resultado: LigarRoboResultado,
    ) : RoboGuiaPendingResult

    data class RoboErro(
        override val seq: Long,
        val erroLigar: String,
    ) : RoboGuiaPendingResult
}

internal fun deveAplicarEstadoMutavel(
    gravandoAntes: Boolean,
    gravandoAgora: Boolean,
    geracaoAntes: Long,
    geracaoAgora: Long,
): Boolean = !gravandoAntes && !gravandoAgora && geracaoAntes == geracaoAgora

internal class RoboGuiaActionViewModel : ViewModel() {
    val inFlight = AtomicBoolean(false)
    val mutationGeneration = AtomicLong(0L)
    var salvandoTermo by mutableStateOf(false)
        private set
    var ligandoRobo by mutableStateOf(false)
        private set
    var pendingResult by mutableStateOf<RoboGuiaPendingResult?>(null)
        private set

    private var nextSeq = 0L

    private val screenEpoch = AtomicLong(0L)

    @Volatile
    // Mantido em sincronia com screenEpoch para preservar contratos de EncaixeRoboGuiaOrder0588Test.
    private var discardPending = false

    // Snapshot em memória para sobreviver à rotação sem ler SharedPreferences na Main Thread (0.5.91).
    @Volatile
    var ultimoTermoAceito: Boolean? = null
        private set

    @Volatile
    var ultimoPausado: Boolean? = null
        private set

    @Volatile
    var ultimoServicoConectado: Boolean? = null
        private set

    @Volatile
    var ultimaAcaoAvisos: AlertsAction? = null
        private set

    @Volatile
    var ultimasNotificacoesLiberadas: Boolean? = null
        private set

    @Volatile
    var ultimoWhatsappBusinessInstalado: Boolean? = null
        private set

    @Volatile
    var ultimosAvisosLigados: Boolean? = null
        private set

    @Volatile
    var ultimaLicencaAtiva: Boolean? = null
        private set

    fun temSnapshotMutavel(): Boolean =
        ultimoTermoAceito != null && ultimoPausado != null

    fun registrarSnapshotMutavel(termo: Boolean, pausado: Boolean) {
        ultimoTermoAceito = termo
        ultimoPausado = pausado
    }

    fun registrarSnapshotEstavel(
        servicoConectado: Boolean,
        acaoAvisos: AlertsAction,
        notificacoesLiberadas: Boolean,
        whatsappBusinessInstalado: Boolean,
        avisosLigados: Boolean,
    ) {
        ultimoServicoConectado = servicoConectado
        ultimaAcaoAvisos = acaoAvisos
        ultimasNotificacoesLiberadas = notificacoesLiberadas
        ultimoWhatsappBusinessInstalado = whatsappBusinessInstalado
        ultimosAvisosLigados = avisosLigados
    }

    fun registrarLicencaAtiva(licenca: Boolean?) {
        ultimaLicencaAtiva = licenca
    }

    fun onScreenEntered() {
        discardPending = false
    }

    fun onScreenExited() {
        pendingResult = null
        ultimoTermoAceito = null
        ultimoPausado = null
        ultimoServicoConectado = null
        ultimaAcaoAvisos = null
        ultimasNotificacoesLiberadas = null
        ultimoWhatsappBusinessInstalado = null
        ultimosAvisosLigados = null
        ultimaLicencaAtiva = null
        screenEpoch.incrementAndGet()
        if (salvandoTermo || ligandoRobo || inFlight.get()) {
            discardPending = true
        }
    }

    private fun shouldPublish(startedEpoch: Long): Boolean =
        !discardPending && screenEpoch.get() == startedEpoch

    fun salvarTermo(appContext: Context, passoAtual: Int?) {
        if (!inFlight.compareAndSet(false, true)) return
        val cleaned = AtomicBoolean(false)
        val startedEpoch = screenEpoch.get()
        val job = try {
            mutationGeneration.incrementAndGet()
            salvandoTermo = true
            discardPending = false
            viewModelScope.launch {
                try {
                    val (atualizado, pausadoAgora) = finishDespiteRotation {
                        withContext(Dispatchers.IO) {
                            val appSettings = MessagingSettings(appContext)
                            appSettings.operationalEnabled = true
                            appSettings.operationalEnabled to appSettings.paused
                        }
                    }
                    if (shouldPublish(startedEpoch)) {
                        publishResult(startedEpoch) { seq ->
                            RoboGuiaPendingResult.TermoSalvo(
                                seq = seq,
                                termoAceito = atualizado,
                                pausado = pausadoAgora,
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (shouldPublish(startedEpoch)) {
                        publishResult(startedEpoch) { seq ->
                            RoboGuiaPendingResult.TermoErro(
                                seq = seq,
                                erroPasso = "Não foi possível salvar agora. Tente de novo.",
                                passoDoErro = passoAtual,
                            )
                        }
                    }
                } finally {
                    if (cleaned.compareAndSet(false, true)) {
                        try {
                            salvandoTermo = false
                            discardPending = false
                            mutationGeneration.incrementAndGet()
                        } finally {
                            inFlight.set(false)
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    salvandoTermo = false
                    discardPending = false
                    mutationGeneration.incrementAndGet()
                } finally {
                    inFlight.set(false)
                }
            }
            throw failure
        }
        job.invokeOnCompletion {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    salvandoTermo = false
                    discardPending = false
                    mutationGeneration.incrementAndGet()
                } finally {
                    inFlight.set(false)
                }
            }
        }
    }

    fun ligarRobo(appContext: Context) {
        if (!inFlight.compareAndSet(false, true)) return
        val cleaned = AtomicBoolean(false)
        val startedEpoch = screenEpoch.get()
        val job = try {
            mutationGeneration.incrementAndGet()
            ligandoRobo = true
            discardPending = false
            viewModelScope.launch {
                try {
                    val resultado = finishDespiteRotation {
                        withContext(Dispatchers.IO) {
                            val appSettings = MessagingSettings(appContext)
                            val activation = ActivationRuntime.get(appContext).also { it.initialize() }
                            val licenca = activation.view().automationAllowed
                            val permissao = lerNotificacoesLiberadas(appContext)
                            val termo = appSettings.operationalEnabled
                            val whatsappBusiness = isWhatsAppBusinessInstalled(appContext)
                            val suportado = isAndroidSupportedForRobot()
                            val motivo = motivoNaoPodeLigarRobo(
                                termoAceito = termo,
                                notificacoesLiberadas = permissao,
                                licencaAtiva = licenca,
                                whatsappBusinessInstalado = whatsappBusiness,
                                androidSuportado = suportado,
                            )
                            if (podeLigarRobo(termo, permissao, licenca, whatsappBusiness, suportado)) {
                                appSettings.setPausedByOwner(appContext, false)
                                RobotWatchdog.ensureArmed(appContext)
                                KeepAlive.start(appContext)
                                LigarRoboResultado(
                                    termo = termo,
                                    notificacoes = permissao,
                                    servico = appSettings.listenerConnected,
                                    pausado = appSettings.paused,
                                    licencaAtiva = licenca,
                                    whatsappBusinessInstalado = whatsappBusiness,
                                    erro = null,
                                )
                            } else {
                                val mensagem = when (motivo) {
                                    MotivoNaoPodeLigarRobo.ANDROID_NAO_SUPORTADO ->
                                        UNSUPPORTED_ANDROID_ROBOT_MESSAGE
                                    MotivoNaoPodeLigarRobo.FALTA_ATIVACAO ->
                                        "Ative o aparelho primeiro."
                                    MotivoNaoPodeLigarRobo.FALTA_WHATSAPP_BUSINESS ->
                                        "Instale o WhatsApp Business para o robô responder."
                                    MotivoNaoPodeLigarRobo.FALTA_PASSO_A_PASSO, null ->
                                        "Termine os passos acima antes de ligar o robô."
                                }
                                LigarRoboResultado(
                                    termo = termo,
                                    notificacoes = permissao,
                                    servico = appSettings.listenerConnected,
                                    pausado = appSettings.paused,
                                    licencaAtiva = licenca,
                                    whatsappBusinessInstalado = whatsappBusiness,
                                    erro = mensagem,
                                )
                            }
                        }
                    }
                    if (shouldPublish(startedEpoch)) {
                        publishResult(startedEpoch) { seq ->
                            RoboGuiaPendingResult.RoboLigado(seq = seq, resultado = resultado)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (shouldPublish(startedEpoch)) {
                        publishResult(startedEpoch) { seq ->
                            RoboGuiaPendingResult.RoboErro(
                                seq = seq,
                                erroLigar = "Não foi possível ligar agora. Tente de novo.",
                            )
                        }
                    }
                } finally {
                    if (cleaned.compareAndSet(false, true)) {
                        try {
                            ligandoRobo = false
                            discardPending = false
                            mutationGeneration.incrementAndGet()
                        } finally {
                            inFlight.set(false)
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    ligandoRobo = false
                    discardPending = false
                    mutationGeneration.incrementAndGet()
                } finally {
                    inFlight.set(false)
                }
            }
            throw failure
        }
        job.invokeOnCompletion {
            if (cleaned.compareAndSet(false, true)) {
                try {
                    ligandoRobo = false
                    discardPending = false
                    mutationGeneration.incrementAndGet()
                } finally {
                    inFlight.set(false)
                }
            }
        }
    }

    private fun publishResult(startedEpoch: Long, build: (Long) -> RoboGuiaPendingResult) {
        if (!shouldPublish(startedEpoch)) return
        nextSeq += 1L
        pendingResult = build(nextSeq)
    }

    fun consumeResult(seq: Long): RoboGuiaPendingResult? {
        val current = pendingResult ?: return null
        if (current.seq != seq) return null
        pendingResult = null
        return current
    }
}

internal val roboGuiaActionViewModelFactory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass == RoboGuiaActionViewModel::class.java) {
            return RoboGuiaActionViewModel() as T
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
private fun rememberRoboGuiaActionViewModel(): RoboGuiaActionViewModel {
    val context = LocalContext.current
    val activity = remember(context) { context.findComponentActivity() }
    return remember(activity) {
        if (activity != null) {
            ViewModelProvider(activity, roboGuiaActionViewModelFactory)[RoboGuiaActionViewModel::class.java]
        } else {
            RoboGuiaActionViewModel()
        }
    }
}

/**
 * Tela "Ligar o robô do WhatsApp": passo a passo de 3 etapas no mesmo modelo visual de [BateriaScreen]
 * (aceitar o termo, liberar acesso às notificações e confirmar a conexão do serviço).
 */
@Composable
fun RoboGuiaScreen(
    onBack: () -> Unit,
    etapasPendentes: List<EtapaInstalacao>? = emptyList(),
    onProximo: ((EtapaInstalacao) -> Unit)? = null,
    onOpenActivation: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val vm = rememberRoboGuiaActionViewModel()

    // Sem leitura síncrona de SharedPreferences na composição: reaproveita snapshot do ViewModel (rotação) ou inicia neutro (0.5.91).
    var termoAceito by remember(context) { mutableStateOf(vm.ultimoTermoAceito ?: false) }
    var notificacoesLiberadas by remember(context) { mutableStateOf(vm.ultimasNotificacoesLiberadas ?: false) }
    var servicoConectado by remember(context) { mutableStateOf(vm.ultimoServicoConectado ?: false) }
    var pausado by remember(context) { mutableStateOf(vm.ultimoPausado ?: true) }
    var licencaAtiva by remember(context) { mutableStateOf(vm.ultimaLicencaAtiva) }
    var whatsappBusinessInstalado by remember(context) { mutableStateOf(vm.ultimoWhatsappBusinessInstalado ?: true) }
    var avisosLigados by remember(context) { mutableStateOf(vm.ultimosAvisosLigados ?: true) }
    var acaoAvisos by remember(context) { mutableStateOf(vm.ultimaAcaoAvisos ?: AlertsAction.NONE) }
    var estadosLidos by remember(context) { mutableStateOf(vm.temSnapshotMutavel()) }
    val salvandoTermo = vm.salvandoTermo
    val ligandoRobo = vm.ligandoRobo
    val ocupado = salvandoTermo || ligandoRobo
    val onBackSeguro: () -> Unit = { if (!ocupado) onBack() }
    BackHandler(onBack = onBackSeguro)
    var demorandoConectar by remember { mutableStateOf(false) }
    // A instrução fica na tela ao girar o celular e ao voltar das configurações: só sai quando o passo muda ou o atalho abre.
    var erroPasso by rememberSaveable { mutableStateOf<String?>(null) }
    var passoDoErro by rememberSaveable { mutableStateOf<Int?>(null) }
    var erroLigar by rememberSaveable { mutableStateOf<String?>(null) }
    var erroLoja by rememberSaveable { mutableStateOf<String?>(null) }
    // Janela de avisos aberta por este botão: segura o segundo toque. Não é gravado, para o botão nunca nascer preso.
    var perguntandoAvisos by remember { mutableStateOf(false) }

    DisposableEffect(vm) {
        vm.onScreenEntered()
        onDispose {
            if (!context.activityEstaGirando()) vm.onScreenExited()
        }
    }

    val atualizarMutex = remember { Mutex() }
    val atualizarPendente = remember { AtomicBoolean(false) }
    val atualizarEstados: suspend () -> Unit = {
        atualizarPendente.set(true)
        while (atualizarMutex.tryLock()) {
            try {
                while (atualizarPendente.getAndSet(false)) {
                    val genAntes = vm.mutationGeneration.get()
                    val gravandoAntes = vm.ligandoRobo || vm.salvandoTermo || vm.inFlight.get()
                    val settings = lerForaDaThreadPrincipal { MessagingSettings(context) }
                    val pausadoAgora = lerPausadoForaDaThreadPrincipal { settings.paused }
                    val (notificacoesAgora, whatsappAgora, avisosAgora) = lerForaDaThreadPrincipal {
                        Triple(
                            lerNotificacoesLiberadas(context),
                            isWhatsAppBusinessInstalled(context),
                            RobotAlerts.areAlertsEnabled(context),
                        )
                    }
                    val servicoAgora = lerForaDaThreadPrincipal { settings.listenerConnected }
                    val (termoAgora, acaoAgora) = lerForaDaThreadPrincipal { settings.operationalEnabled to currentAlertsAction(context, avisosAgora) }
                    val semMutacaoConcorrente = deveAplicarEstadoMutavel(
                        gravandoAntes = gravandoAntes,
                        gravandoAgora = vm.ligandoRobo || vm.salvandoTermo || vm.inFlight.get(),
                        geracaoAntes = genAntes,
                        geracaoAgora = vm.mutationGeneration.get(),
                    )
                    if (semMutacaoConcorrente) {
                        termoAceito = termoAgora
                        pausado = pausadoAgora
                        vm.registrarSnapshotMutavel(termoAgora, pausadoAgora)
                    }
                    notificacoesLiberadas = notificacoesAgora
                    servicoConectado = servicoAgora
                    whatsappBusinessInstalado = whatsappAgora
                    avisosLigados = avisosAgora
                    acaoAvisos = acaoAgora
                    vm.registrarSnapshotEstavel(
                        servicoConectado = servicoAgora,
                        acaoAvisos = acaoAgora,
                        notificacoesLiberadas = notificacoesAgora,
                        whatsappBusinessInstalado = whatsappAgora,
                        avisosLigados = avisosAgora,
                    )
                    // Leitura descartada e nada em memória: o termo ainda é desconhecido. Liberar agora mostraria "Passo 1" com o
                    // robô já ligado, e tocar em "Aceito" o pausaria. A próxima leitura (1,5 s) libera a tela.
                    if (semMutacaoConcorrente || vm.temSnapshotMutavel()) {
                        estadosLidos = true
                    }
                }
            } finally {
                atualizarMutex.unlock()
            }
            if (!atualizarPendente.get()) break
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        var jaResumiu = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { atualizarEstados() }
                if (jaResumiu) erroLigar = null
                jaResumiu = true
                perguntandoAvisos = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                atualizarEstados()
                val licencaAgora = lerLicencaAtiva(context)
                licencaAtiva = licencaAgora
                vm.registrarLicencaAtiva(licencaAgora)
                withContext(Dispatchers.Main.immediate) { delay(POLL_INTERVAL_MS) }
            }
        }
    }

    LaunchedEffect(lifecycleOwner, vm.pendingResult) {
        val pending = vm.pendingResult ?: return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val consumed = vm.consumeResult(pending.seq) ?: return@repeatOnLifecycle
            when (consumed) {
                is RoboGuiaPendingResult.TermoSalvo -> {
                    termoAceito = consumed.termoAceito
                    pausado = consumed.pausado
                    vm.registrarSnapshotMutavel(consumed.termoAceito, consumed.pausado)
                    erroPasso = null
                }
                is RoboGuiaPendingResult.TermoErro -> {
                    erroPasso = consumed.erroPasso
                    passoDoErro = consumed.passoDoErro
                }
                is RoboGuiaPendingResult.RoboLigado -> {
                    val resultado = consumed.resultado
                    termoAceito = resultado.termo
                    notificacoesLiberadas = resultado.notificacoes
                    servicoConectado = resultado.servico
                    pausado = resultado.pausado
                    licencaAtiva = resultado.licencaAtiva
                    whatsappBusinessInstalado = resultado.whatsappBusinessInstalado
                    vm.registrarSnapshotMutavel(resultado.termo, resultado.pausado)
                    vm.registrarSnapshotEstavel(
                        servicoConectado = resultado.servico,
                        acaoAvisos = acaoAvisos,
                        notificacoesLiberadas = resultado.notificacoes,
                        whatsappBusinessInstalado = resultado.whatsappBusinessInstalado,
                        avisosLigados = avisosLigados,
                    )
                    vm.registrarLicencaAtiva(resultado.licencaAtiva)
                    erroLigar = resultado.erro
                }
                is RoboGuiaPendingResult.RoboErro -> {
                    erroLigar = consumed.erroLigar
                    scope.launch { atualizarEstados() }
                }
            }
        }
    }

    val sdk = Build.VERSION.SDK_INT
    val androidSuportado = isAndroidSupportedForRobot()

    val progresso = calcularProgressoRoboGuia(
        EstadoRoboGuia(
            termo = termoAceito,
            notificacoes = notificacoesLiberadas,
            servico = servicoConectado,
            pausado = pausado,
            licencaAtiva = licencaAtiva,
            whatsappBusinessInstalado = whatsappBusinessInstalado,
            androidSuportado = androidSuportado,
        ),
    )

    LaunchedEffect(estadosLidos, whatsappBusinessInstalado) {
        if (estadosLidos && whatsappBusinessInstalado) erroLoja = null
    }

    LaunchedEffect(estadosLidos, progresso.passoAtual, androidSuportado) {
        if (!estadosLidos) return@LaunchedEffect
        if (passoDoErro != progresso.passoAtual) erroPasso = null
        if (androidSuportado && progresso.passoAtual == 3) {
            demorandoConectar = false
            withContext(Dispatchers.IO) { AppStartup.rebindListener(context) }
            withContext(Dispatchers.Main.immediate) { delay(REBIND_WAIT_MS) }
            demorandoConectar = true
        } else {
            demorandoConectar = false
        }
    }

    val abrirAcessoNotificacoes = {
        val abriu = abrirConfiguracao(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        erroPasso = if (abriu) null else NOTIFICATION_SETTINGS_FALLBACK
        passoDoErro = progresso.passoAtual
    }
    val abrirInformacoesApp = {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        val abriu = abrirConfiguracao(context, intent)
        erroPasso = if (abriu) null else APP_DETAILS_SETTINGS_FALLBACK
        passoDoErro = progresso.passoAtual
    }
    val abrirLojaBusiness = {
        val abriu = abrirLojaWhatsAppBusiness(context)
        erroLoja = if (abriu) null else WHATSAPP_STORE_FALLBACK
    }

    // Avisos no celular (spec A): na instalação nova a pergunta vem junto de "Ligar o robô agora", com a frase aprovada.
    var aguardandoAvisos by rememberSaveable(saver = BooleanStateSaver) { mutableStateOf(false) }
    // Liga o robô (depois da pergunta de avisos, se houve). Roda a partir do botão ou da resposta da janela de permissão.
    val ligarRobo: () -> Unit = {
        vm.ligarRobo(appContext)
    }

    val perguntarAvisos = rememberAskAlertsPermission {
        // Qualquer resposta (Permitir, Não permitir ou fechar a janela) liga o robô: o aviso é um extra, nunca uma exigência.
        perguntandoAvisos = false
        if (aguardandoAvisos) {
            aguardandoAvisos = false
            ligarRobo()
        }
    }

    val passosPermissao = remember(sdk) {
        notificationAccessSteps(NotificationAccessProblem.PERMISSION_MISSING, sdk)
    }
    val passosDesconectado = remember(sdk) {
        notificationAccessSteps(NotificationAccessProblem.DISCONNECTED, sdk)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            GuiaBackRow(onBack = onBackSeguro, enabled = !ocupado)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
            ) {
                Text(
                    text = "Ligar o robô do WhatsApp",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
                if (!androidSuportado) {
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = GuiaCardShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                        shadowElevation = 0.dp,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Robô indisponível neste Android",
                                fontSize = 17.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = UNSUPPORTED_ANDROID_ROBOT_MESSAGE,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = onBack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        shape = GuiaButtonShape,
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Text(
                            text = "Voltar",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                    Spacer(Modifier.navigationBarsPadding())
                } else {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "3 passos rápidos. Leva 1 minuto.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (!estadosLidos) {
                    Spacer(Modifier.height(24.dp))
                    Spacer(Modifier.navigationBarsPadding())
                } else {
                Spacer(Modifier.height(16.dp))
                GuiaProgressHeader(
                    states = progresso.estados,
                    currentStep = progresso.passoAtual,
                )

                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (progresso.estadoFinal == EstadoFinalRoboGuia.RESPONDENDO) {
                        GuiaAllDoneBannerCard(
                            title = "Pronto! O robô está respondendo seus clientes.",
                        )
                    }

                    NumeroBarbeariaCard(
                        mostrarBotaoInstalar = !whatsappBusinessInstalado &&
                            progresso.estadoFinal != EstadoFinalRoboGuia.PRECISA_WHATSAPP_BUSINESS,
                        erroLoja = erroLoja,
                        onInstalarWhatsAppBusiness = abrirLojaBusiness,
                    )

                    GuiaStepCard(
                        number = 1,
                        title = "Aceitar o termo do robô",
                        explanation = "Ao aceitar, o robô poderá ler as notificações do WhatsApp Business e responder quem escrever para marcar horário. Quem você bloquear em Clientes não recebe resposta. Você pode pausar quando quiser.",
                        state = progresso.passo1,
                        errorMessage = if (progresso.passoAtual == 1) erroPasso else null,
                        actionContent = {
                            GuiaPrimaryStepButton(
                                label = "Aceito",
                                enabled = estadosLidos && !ocupado,
                                onClick = {
                                    vm.salvarTermo(appContext, progresso.passoAtual)
                                },
                            )
                        },
                    )

                    GuiaStepCard(
                        number = 2,
                        title = "Liberar as notificações",
                        explanation = "Na lista que vai abrir, ligue o Barber Flow e toque em Permitir. Assim o robô consegue ver as mensagens do WhatsApp.",
                        state = progresso.passo2,
                        errorMessage = if (progresso.passoAtual == 2) erroPasso else null,
                        actionContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                GuiaPrimaryStepButton(
                                    label = "Abrir acesso a notificações",
                                    onClick = abrirAcessoNotificacoes,
                                )
                                if (sdk >= 33) {
                                    AjudaDiscretaCard(
                                        titulo = "Apareceu “Acesso negado ao app”?",
                                        passos = passosPermissao,
                                    ) {
                                        TextButton(
                                            onClick = abrirInformacoesApp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text(
                                                text = "Abrir informações do app",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    )

                    GuiaStepCard(
                        number = 3,
                        title = "Conectar o serviço",
                        explanation = "Aguarde o celular conectar o robô às notificações do WhatsApp.",
                        state = progresso.passo3,
                        errorMessage = if (progresso.passoAtual == 3) erroPasso else null,
                        actionContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "Conferindo a conexão…",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (demorandoConectar) {
                                    AjudaDiscretaCard(
                                        titulo = notificationAccessTitle(NotificationAccessProblem.DISCONNECTED),
                                        passos = passosDesconectado,
                                    )
                                    GuiaPrimaryStepButton(
                                        label = "Abrir acesso a notificações",
                                        onClick = abrirAcessoNotificacoes,
                                    )
                                }
                            }
                        },
                    )
                    when (progresso.estadoFinal) {
                        EstadoFinalRoboGuia.CONFERINDO_ATIVACAO -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = GuiaCardShape,
                                color = GuiaCardDoneBackground,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                shadowElevation = 0.dp,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "Conferindo a ativação do aparelho…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        EstadoFinalRoboGuia.PRECISA_ATIVACAO -> {
                            AcaoFinalRoboCard(
                                titulo = "Ative o aparelho primeiro",
                                explicacao = "Os 3 passos estão prontos, mas falta ativar este aparelho para o robô poder responder.",
                                erro = null,
                                rotuloBotao = "Ativar o aparelho",
                                botaoHabilitado = true,
                                onClick = {
                                    when {
                                        onOpenActivation != null -> onOpenActivation()
                                        onProximo != null -> onProximo(EtapaInstalacao.ATIVACAO)
                                        else -> onBack()
                                    }
                                },
                            )
                        }

                        EstadoFinalRoboGuia.PRECISA_WHATSAPP_BUSINESS -> {
                            AcaoFinalRoboCard(
                                titulo = "Instale o WhatsApp Business para o robô responder",
                                explicacao = "Os 3 passos estão prontos, mas o robô só funciona com o WhatsApp Business instalado neste celular.",
                                erro = erroLoja,
                                rotuloBotao = "Instalar WhatsApp Business",
                                botaoHabilitado = true,
                                onClick = abrirLojaBusiness,
                            )
                        }

                        EstadoFinalRoboGuia.PRONTO_PARA_LIGAR -> {
                            AcaoFinalRoboCard(
                                titulo = "Falta só ligar o robô.",
                                explicacao = "Os 3 passos estão prontos, mas o robô ainda está pausado. Toque abaixo para começar a responder quem escrever no WhatsApp Business.",
                                erro = erroLigar,
                                rotuloBotao = "Ligar o robô agora",
                                botaoHabilitado = estadosLidos && !ocupado && !perguntandoAvisos,
                                avisoAntesDoBotao = if (acaoAvisos == AlertsAction.ASK) AVISO_PERGUNTA_NOTIFICACAO else null,
                                onClick = {
                                    if (perguntandoAvisos) {
                                        // Segundo toque antes de a janela aparecer: a pergunta já foi feita.
                                    } else if (acaoAvisos == AlertsAction.ASK) {
                                        // O celular vai perguntar. Liga o robô qualquer que seja a resposta (veja `perguntarAvisos`).
                                        aguardandoAvisos = true
                                        perguntandoAvisos = true
                                        if (!perguntarAvisos()) {
                                            perguntandoAvisos = false
                                            aguardandoAvisos = false
                                            ligarRobo()
                                        }
                                    } else {
                                        ligarRobo()
                                    }
                                },
                            )
                        }

                        EstadoFinalRoboGuia.EM_ANDAMENTO,
                        EstadoFinalRoboGuia.RESPONDENDO,
                        EstadoFinalRoboGuia.ANDROID_NAO_SUPORTADO,
                        -> Unit
                    }

                    CuidadosWhatsAppCard()
                }

                val mostrarBotaoFinal = progresso.tudoPronto && etapasPendentes != null
                if (!mostrarBotaoFinal) {
                    Spacer(Modifier.height(24.dp))
                    Spacer(Modifier.navigationBarsPadding())
                } else {
                    Spacer(Modifier.height(16.dp))
                }
                }
                }
            }
        }

        if (estadosLidos && progresso.tudoPronto && etapasPendentes != null) {
            val proxima = if (onProximo != null) proximaEtapa(etapasPendentes, atual = EtapaInstalacao.ROBO) else null
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeBottomBarPadding()
                    .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            ) {
                GuiaPrimaryStepButton(
                    label = rotuloBotaoFinal(proxima),
                    onClick = {
                        if (proxima != null && onProximo != null) {
                            onProximo(proxima)
                        } else {
                            onBack()
                        }
                    },
                )
            }
        }
    }
}

internal data class LigarRoboResultado(
    val termo: Boolean,
    val notificacoes: Boolean,
    val servico: Boolean,
    val pausado: Boolean,
    val licencaAtiva: Boolean,
    val whatsappBusinessInstalado: Boolean,
    val erro: String?,
)

/** O cuidado do dia a dia com o WhatsApp Business (spec E): a frase aprovada, sem acréscimo. */
@Composable
private fun CuidadosWhatsAppCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GuiaCardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 0.dp,
    ) {
        Text(
            text = GUIA_CUIDADOS_WHATSAPP,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        )
    }
}

@Composable
private fun AcaoFinalRoboCard(
    titulo: String,
    explicacao: String,
    erro: String?,
    rotuloBotao: String,
    botaoHabilitado: Boolean,
    onClick: () -> Unit,
    /** Frase logo acima do botão (ex.: a pergunta de avisos). `null` = nada. */
    avisoAntesDoBotao: String? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GuiaCardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = titulo,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = explicacao,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!erro.isNullOrBlank()) {
                Text(
                    text = erro,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
            if (!avisoAntesDoBotao.isNullOrBlank()) {
                Text(
                    text = avisoAntesDoBotao,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            GuiaPrimaryStepButton(
                label = rotuloBotao,
                enabled = botaoHabilitado,
                onClick = onClick,
            )
        }
    }
}

@Composable
private fun AjudaDiscretaCard(
    titulo: String,
    passos: List<String>,
    rodape: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = GuiaCardFutureBackground,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = titulo,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            passos.forEachIndexed { index, passo ->
                Text(
                    text = "${index + 1}. $passo",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (rodape != null) {
                rodape()
            }
        }
    }
}

@Composable
private fun NumeroBarbeariaCard(
    mostrarBotaoInstalar: Boolean,
    erroLoja: String?,
    onInstalarWhatsAppBusiness: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GuiaCardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Use um número só da barbearia",
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = "O robô responde todo mundo que escrever no WhatsApp Business deste celular. Use um chip só da barbearia, não o seu número pessoal, para a família e os amigos não receberem o menu.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Para o WhatsApp confiar no número: use um chip que já tenha algum tempo de uso, preencha o perfil da barbearia no Business e nunca use este número para mandar propaganda em massa.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (mostrarBotaoInstalar) {
                Spacer(Modifier.height(2.dp))
                if (!erroLoja.isNullOrBlank()) {
                    Text(
                        text = erroLoja,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
                OutlinedButton(
                    onClick = onInstalarWhatsAppBusiness,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = GuiaButtonShape,
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Text(
                        text = "Instalar WhatsApp Business",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private fun lerNotificacoesLiberadas(context: Context): Boolean =
    hasNotificationListenerAccess(context) == true

internal fun isWhatsAppBusinessInstalled(context: Context): Boolean =
    com.barberflow.app.messaging.isWhatsAppBusinessInstalled(context)

internal fun whatsAppBusinessStoreIntents(): List<Intent> = listOf(
    Intent(Intent.ACTION_VIEW, Uri.parse(WHATSAPP_BUSINESS_MARKET_URI)),
    Intent(Intent.ACTION_VIEW, Uri.parse(WHATSAPP_BUSINESS_PLAY_WEB_URI)),
)

internal fun abrirLojaWhatsAppBusiness(context: Context): Boolean {
    for (intent in whatsAppBusinessStoreIntents()) {
        if (abrirConfiguracao(context, intent)) return true
    }
    return false
}

private suspend fun lerLicencaAtiva(context: Context): Boolean? = withContext(Dispatchers.IO) {
    try {
        ActivationRuntime.get(context).also { it.initialize() }.view().automationAllowed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

private fun abrirConfiguracao(context: Context, intent: Intent): Boolean =
    startSettingsActivitySafely(context, intent)
