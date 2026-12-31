package com.barberflow.app.screens

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.activation.TRIAL_EXPIRED_MESSAGE
import com.barberflow.app.activation.paidBannerText
import com.barberflow.app.activation.paidExpiredMessage
import com.barberflow.app.BuildConfig
import com.barberflow.app.OnboardingProgress
import com.barberflow.app.activation.shareDeviceCode
import com.barberflow.app.activation.trialBannerText
import com.barberflow.app.data.DEFAULT_STORE_ZONE
import com.barberflow.app.messaging.BarberRequestAlerts
import com.barberflow.app.messaging.RobotAlertsState
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.instalacao.ALERTS_OFF_TEXT
import com.barberflow.app.instalacao.blockedAlertsText
import com.barberflow.app.messaging.rememberEnableAlerts
import com.barberflow.app.messaging.rememberRobotStatus
import com.barberflow.app.today.DayProgress
import com.barberflow.app.today.UpcomingAppointmentCardModel
import com.barberflow.app.today.buildTodayPresentation
import com.barberflow.app.today.formatConversationAttention
import com.barberflow.app.ui.AoLadoOuEmbaixo
import com.barberflow.app.ui.ajustarEstiloParaNaoPartirPalavra
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.LocalDestinoDoLigar
import com.barberflow.app.ui.shell.LocalTextoDoAparelho
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.shell.LocalTelaLarga
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import com.barberflow.app.update.UPDATE_BANNER_TITLE
import com.barberflow.app.update.rememberAvailableUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

/** Trilha da barra de progresso e divisória interna sobre o cartão escuro (#1B1D20). */
private val DarkCardTrack = Color(0xFF34373C)
private const val SHARE_DEVICE_CODE_DEBOUNCE_MS = 1_000L

internal fun delayUntilNextMinuteMs(nowEpochMs: Long): Long {
    val remainder = Math.floorMod(nowEpochMs, 60_000L)
    return (60_000L - remainder).coerceIn(1_000L, 60_000L)
}

internal fun tryAcquireShareDeviceCodeWindow(
    lastClickMs: AtomicLong,
    nowElapsedMs: Long,
    windowMs: Long = SHARE_DEVICE_CODE_DEBOUNCE_MS,
): Boolean {
    while (true) {
        val previous = lastClickMs.get()
        if (previous != Long.MIN_VALUE && nowElapsedMs >= previous && nowElapsedMs - previous < windowMs) {
            return false
        }
        if (lastClickMs.compareAndSet(previous, nowElapsedMs)) {
            return true
        }
    }
}

@Volatile
internal var hojeNowEpochMs: () -> Long = System::currentTimeMillis

/**
 * Tela Hoje no desenho aprovado (01 / 01b) com emenda de aviso de conversas esperando atenção.
 * Assinatura congelada. O status do robô vem de uma única fonte ([rememberRobotStatus]).
 */
@Composable
internal fun HojeScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val robot by rememberRobotStatus(db)
    val availableUpdate by rememberAvailableUpdate()
    val lifecycleOwner = LocalLifecycleOwner.current
    var nowEpochMs by remember { mutableLongStateOf(hojeNowEpochMs()) }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = hojeNowEpochMs()
                nowEpochMs = now
                withContext(Dispatchers.Main.immediate) { delay(delayUntilNextMinuteMs(now)) }
            }
        }
    }

    val view = remember(
        data.appointments,
        data.services,
        data.clients,
        data.professionals,
        data.zone,
        nowEpochMs,
    ) {
        buildTodayPresentation(
            appointments = data.appointments,
            services = data.services,
            clients = data.clients,
            professionals = data.professionals,
            nowEpochMs = nowEpochMs,
            zone = data.zone,
        )
    }

    val enableAlerts = rememberEnableAlerts()
    val openAtivacao = { if (!host.busy) host.navigate(Destination.InstalacaoItem(InstallItem.ATIVACAO)) }
    // As conversas moraram na Instalação; agora ficam em Clientes. O cartão "Conversas esperando você" abre o filtro "Com você" (o
    // número que ele anuncia). O banner do robô desligado abre a lista inteira: em "Com você" estaria vazio, com "o robô está
    // cuidando de tudo" logo abaixo do aviso de que ele está desligado.
    val openClientesComVoce = { if (!host.busy) host.openClientesComVoce() }
    val openClientes = { if (!host.busy) host.navigate(Destination.Tab(MainTab.CLIENTES)) }
    val destinoDoLigar = LocalDestinoDoLigar.current
    val openLigarORobo = { if (!host.busy) host.navigate(destinoDoLigar) }
    val openBarbearia = { if (!host.busy) host.navigate(Destination.Tab(MainTab.BARBEARIA)) }
    val openRoboGuia = { if (!host.busy) host.navigate(Destination.RoboGuia) }
    val openAtualizacoes = { if (!host.busy) host.navigate(Destination.InstalacaoItem(InstallItem.ATUALIZACOES)) }
    val attention = buildConversationsAttention(robot)
    // Só avalia falta de cadastro depois de serviços, equipe e jornadas chegarem do banco (evita piscar aviso falso).
    val bookingGapMessage = remember(
        data.servicesLoaded,
        data.professionalsLoaded,
        data.workingHoursLoaded,
        data.services,
        data.professionals,
        data.workingHours,
    ) {
        if (data.servicesLoaded && data.professionalsLoaded && data.workingHoursLoaded) {
            OnboardingProgress.from(
                services = data.services,
                professionals = data.professionals,
                hours = data.workingHours,
                clients = emptyList(),
            ).robotBookingGapMessage
        } else {
            null
        }
    }
    val listState = rememberLazyListState()
    val telaLarga = LocalTelaLarga.current
    val abrirNovoAgendamento = { if (!host.busy) host.navigate(Destination.NovoAgendamento()) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = 24.dp,
                end = 24.dp,
                top = 8.dp,
                bottom = if (LocalDensity.current.fontScale >= 1.5f) 120.dp else 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                TabHeader(
                    overline = view.dateHeader,
                    title = view.greeting,
                    onOpenInstalacao = host::openInstalacao,
                    acaoNaTelaLarga = { NovoAgendamentoFab(onClick = abrirNovoAgendamento, enabled = !host.busy) },
                )
            }

            item(key = "robot-status") {
                RobotStatusBanner(
                    status = robot,
                    zone = data.zone,
                    bookingGapMessage = bookingGapMessage,
                    onOpenAtivacao = openAtivacao,
                    onOpenBarbearia = openBarbearia,
                    onOpenConversas = openLigarORobo,
                    onOpenRoboGuia = openRoboGuia,
                    onEnableAlerts = { if (!host.busy) enableAlerts() },
                    enabled = !host.busy,
                )
            }

            // Teste grátis em andamento: faixa fixa com o dia em que termina (destaque faltando 2 dias ou menos).
            // Plano pago: a mesma faixa, só nos últimos 5 dias e sempre em destaque.
            buildTrialBanner(robot, data.zone)?.let { banner ->
                item(key = "trial-banner") {
                    TrialBanner(
                        model = banner,
                        onClick = openAtivacao,
                        enabled = !host.busy,
                    )
                }
            }

            if (availableUpdate != null) {
                item(key = "update-available") {
                    UpdateAvailableBanner(
                        onClick = openAtualizacoes,
                        enabled = !host.busy,
                    )
                }
            }

            if (attention != null) {
                item(key = "conversations-attention") {
                    ConversationsAttentionCard(
                        model = attention,
                        onClick = when (attention) {
                            is ConversationsAttentionModel.Pending -> openClientesComVoce
                            ConversationsAttentionModel.Unchecked -> openClientes
                        },
                        enabled = !host.busy,
                    )
                }
            }

            if (data.appointmentsLoaded && data.servicesLoaded) {
                item(key = "summary") {
                    Spacer(Modifier.height(8.dp))
                    SummaryDarkCard(
                        totalAppointments = view.totalAppointments,
                        expectedRevenueLabel = view.expectedRevenueLabel,
                        progress = view.progress,
                    )
                }
            }

            item(key = "upcoming-header") {
                Spacer(Modifier.height(8.dp))
                UpcomingSectionHeader(
                    onOpenAgenda = { if (!host.busy) host.navigate(Destination.Tab(MainTab.AGENDA)) },
                    enabled = !host.busy,
                )
            }

            if (view.upcoming.isEmpty()) {
                if (data.appointmentsLoaded) {
                    item(key = "empty") {
                        EmptyUpcomingCard(hasAppointmentsToday = view.totalAppointments > 0)
                    }
                }
            } else {
                items(items = view.upcoming, key = { it.appointmentId }) { appointment ->
                    UpcomingAppointmentCard(
                        item = appointment,
                        onClick = { host.onOpenAppointment(appointment.appointmentId) },
                    )
                }
            }
        }

        if (!telaLarga) {
            NovoAgendamentoFab(
                onClick = abrirNovoAgendamento,
                modifier = Modifier.align(Alignment.BottomEnd),
                enabled = !host.busy,
            )
        }
    }
}

internal enum class RobotBannerKind { CHECKING, UNSUPPORTED_ANDROID, ACTIVE, MISSING_BOOKING_SETUP, MISSING_ACTIVATION, MISSING_WHATSAPP_BUSINESS, OFF }

internal data class RobotBannerModel(
    val kind: RobotBannerKind,
    val text: String,
    val actionLabel: String? = null,
    /** Nos banners com robô ativo: o robô responde, mas se parar a dona não fica sabendo (avisos desligados). */
    val alertsOffText: String? = null,
    val alertsActionLabel: String? = null,
    /** Teste ou plano vencido: o toque abre o "Enviar pelo WhatsApp" do código do aparelho em vez de só abrir a Ativação. */
    val sharesDeviceCode: Boolean = false,
)

/**
 * Faixa de plano com prazo ATIVO na tela Hoje, com a data de término no fuso do negócio: teste grátis sempre (em
 * destaque com 2 dias ou menos); plano pago só nos últimos 5 dias, sempre em destaque.
 */
internal data class TrialBannerModel(val text: String, val actionLabel: String, val highlighted: Boolean)

internal fun buildTrialBanner(status: RobotStatus?, zone: ZoneId): TrialBannerModel? {
    if (status == null) return null
    val trialEnd = status.trialEndsAt
    if (trialEnd != null && !status.trialExpired) {
        return TrialBannerModel(
            text = trialBannerText(trialEnd, zone),
            actionLabel = "Ver",
            highlighted = status.trialEndingSoon,
        )
    }
    val paidEnd = status.paidEndsAt
    if (paidEnd != null && status.paidEndingSoon && !status.paidExpired) {
        return TrialBannerModel(text = paidBannerText(paidEnd, zone), actionLabel = "Ver", highlighted = true)
    }
    return null
}

internal fun buildRobotBannerModel(
    status: RobotStatus?,
    zone: ZoneId = DEFAULT_STORE_ZONE,
    // Versão Play (app só de consumo): o banner não abre o "Enviar pelo WhatsApp"; leva à tela de Ativação.
    playDistribution: Boolean = BuildConfig.PLAY_DISTRIBUTION,
    bookingGapMessage: String? = null,
): RobotBannerModel {
    if (status == null) {
        return RobotBannerModel(
            kind = RobotBannerKind.CHECKING,
            text = "Verificando o robô no WhatsApp…",
        )
    }
    if (!status.androidSupported) {
        return RobotBannerModel(
            kind = RobotBannerKind.UNSUPPORTED_ANDROID,
            text = status.unsupportedAndroidMessage ?: UNSUPPORTED_ANDROID_ROBOT_MESSAGE,
        )
    }
    if (status.isActive) {
        // Os dois canais novos ficam só em Funcionamento, para quem os desligou de propósito não ganhar alerta em Hoje.
        val alertsOffText = when (val alerts = status.effectiveAlertsState) {
            RobotAlertsState.Enabled -> null
            RobotAlertsState.StopAlertsOff -> ALERTS_OFF_TEXT
            is RobotAlertsState.ChannelsOff ->
                if (alerts.includesBarberRequest) blockedAlertsText(listOf(BarberRequestAlerts.CHANNEL_NAME)) else null
        }
        val alertsActionLabel = if (alertsOffText != null) "Ligar avisos" else null
        if (!bookingGapMessage.isNullOrBlank()) {
            return RobotBannerModel(
                kind = RobotBannerKind.MISSING_BOOKING_SETUP,
                text = bookingGapMessage,
                actionLabel = "Arrumar",
                alertsOffText = alertsOffText,
                alertsActionLabel = alertsActionLabel,
            )
        }
        return RobotBannerModel(
            kind = RobotBannerKind.ACTIVE,
            text = "Robô respondendo no WhatsApp",
            alertsOffText = alertsOffText,
            alertsActionLabel = alertsActionLabel,
        )
    }
    if (!status.licensed) {
        if (status.trialExpired) {
            // Teste vencido: nada foi apagado, só o robô parou. O botão é o que já existe, de enviar o código do aparelho.
            val canShare = status.deviceCode != null && !playDistribution
            return RobotBannerModel(
                kind = RobotBannerKind.MISSING_ACTIVATION,
                text = TRIAL_EXPIRED_MESSAGE,
                actionLabel = if (canShare) "Enviar meu código" else "Ativar",
                sharesDeviceCode = canShare,
            )
        }
        if (status.paidExpired) {
            // Plano pago vencido: mesma estrutura do fim do teste, com o dia em que terminou no fuso do negócio.
            val canShare = status.deviceCode != null && !playDistribution
            return RobotBannerModel(
                kind = RobotBannerKind.MISSING_ACTIVATION,
                text = paidExpiredMessage(status.paidEndsAt, zone),
                actionLabel = if (canShare) "Enviar meu código" else "Ativar",
                sharesDeviceCode = canShare,
            )
        }
        return RobotBannerModel(
            kind = RobotBannerKind.MISSING_ACTIVATION,
            text = "Ative o aparelho para o robô responder",
            actionLabel = "Ativar",
        )
    }
    val missingOnlyWhatsAppBusiness = !status.whatsappBusinessInstalled &&
        !status.paused &&
        status.operationalConsent &&
        status.notificationPermission &&
        status.listenerConnected &&
        status.licensed
    if (missingOnlyWhatsAppBusiness) {
        return RobotBannerModel(
            kind = RobotBannerKind.MISSING_WHATSAPP_BUSINESS,
            text = "Instale o WhatsApp Business para o robô responder",
            actionLabel = "Instalar",
        )
    }
    return RobotBannerModel(
        kind = RobotBannerKind.OFF,
        text = "Robô desligado no WhatsApp",
        actionLabel = "Ligar",
    )
}

@Composable
private fun RobotStatusBanner(
    status: RobotStatus?,
    zone: ZoneId,
    bookingGapMessage: String?,
    onOpenAtivacao: () -> Unit,
    onOpenBarbearia: () -> Unit,
    onOpenConversas: () -> Unit,
    onOpenRoboGuia: () -> Unit,
    onEnableAlerts: () -> Unit,
    enabled: Boolean,
) {
    val model = buildRobotBannerModel(status, zone, bookingGapMessage = bookingGapMessage)
    val context = LocalContext.current
    val lastShareClickMs = remember { AtomicLong(Long.MIN_VALUE) }
    when (model.kind) {
        RobotBannerKind.CHECKING -> {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = model.text,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        RobotBannerKind.UNSUPPORTED_ANDROID -> {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = model.text,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        RobotBannerKind.ACTIVE -> {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(BarberColors.Ok),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = model.text,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    // Linha secundária: o robô está bem, mas se parar a dona não fica sabendo. Um toque religa os avisos.
                    val alertsOffText = model.alertsOffText
                    val alertsActionLabel = model.alertsActionLabel
                    if (alertsOffText != null && alertsActionLabel != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = alertsOffText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { if (enabled) onEnableAlerts() },
                            enabled = enabled,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(text = alertsActionLabel, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        RobotBannerKind.MISSING_BOOKING_SETUP -> {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Ação separada do "Ligar avisos" abaixo para não aninhar botões clicáveis.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(enabled = enabled, role = Role.Button, onClick = { if (enabled) onOpenBarbearia() })
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        AoLadoOuEmbaixo(
                            principal = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = model.text,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            },
                            lateral = {
                                Text(
                                    text = model.actionLabel.orEmpty(),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            vao = 12.dp,
                            vaoEmbaixo = 8.dp,
                            recuoEmbaixo = 18.dp,
                        )
                    }
                    val alertsOffText = model.alertsOffText
                    val alertsActionLabel = model.alertsActionLabel
                    if (alertsOffText != null && alertsActionLabel != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        ) {
                            Text(
                                text = alertsOffText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            TextButton(
                                onClick = { if (enabled) onEnableAlerts() },
                                enabled = enabled,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(text = alertsActionLabel, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }

        RobotBannerKind.MISSING_ACTIVATION -> {
            Surface(
                onClick = {
                    if (!enabled) return@Surface
                    val code = status?.deviceCode
                    if (model.sharesDeviceCode && code != null) {
                        if (!tryAcquireShareDeviceCodeWindow(lastShareClickMs, SystemClock.elapsedRealtime())) {
                            return@Surface
                        }
                        // Sem aplicativo para enviar, cai na tela de Ativação, que tem o botão Copiar.
                        if (!shareDeviceCode(context, code)) onOpenAtivacao()
                    } else {
                        onOpenAtivacao()
                    }
                },
                enabled = enabled,
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    AoLadoOuEmbaixo(
                        principal = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = model.text,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        },
                        lateral = {
                            Text(
                                text = model.actionLabel.orEmpty(),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        vao = 12.dp,
                        vaoEmbaixo = 8.dp,
                        recuoEmbaixo = 18.dp,
                    )
                }
            }
        }

        RobotBannerKind.MISSING_WHATSAPP_BUSINESS -> {
            Surface(
                onClick = { if (enabled) onOpenRoboGuia() },
                enabled = enabled,
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    AoLadoOuEmbaixo(
                        principal = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = model.text,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        },
                        lateral = {
                            Text(
                                text = model.actionLabel.orEmpty(),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        vao = 12.dp,
                        vaoEmbaixo = 8.dp,
                        recuoEmbaixo = 18.dp,
                    )
                }
            }
        }

        RobotBannerKind.OFF -> {
            Surface(
                onClick = { if (enabled) onOpenConversas() },
                enabled = enabled,
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    AoLadoOuEmbaixo(
                        principal = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = model.text,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        },
                        lateral = {
                            Text(
                                text = model.actionLabel.orEmpty(),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        vao = 12.dp,
                        vaoEmbaixo = 8.dp,
                        recuoEmbaixo = 18.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateAvailableBanner(
    onClick: () -> Unit,
    enabled: Boolean,
) {
    Surface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = UPDATE_BANNER_TITLE,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

internal const val CONVERSATIONS_UNCHECKED_TEXT = "Não deu para conferir as conversas agora"

internal sealed interface ConversationsAttentionModel {
    data class Pending(val count: Int, val summary: String) : ConversationsAttentionModel
    data object Unchecked : ConversationsAttentionModel
}

internal fun buildConversationsAttention(status: RobotStatus?): ConversationsAttentionModel? {
    if (status == null) return null
    if (!status.contagemConferida) return ConversationsAttentionModel.Unchecked
    val count = status.pausedConversations.coerceAtLeast(0)
    val summary = formatConversationAttention(0, count) ?: return null
    return ConversationsAttentionModel.Pending(count = count, summary = summary)
}

@Composable
private fun ConversationsAttentionCard(
    model: ConversationsAttentionModel,
    onClick: () -> Unit,
    enabled: Boolean,
) {
    Surface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (model is ConversationsAttentionModel.Pending) 56.dp else 48.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 16.dp,
                    vertical = if (model is ConversationsAttentionModel.Pending) 14.dp else 12.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (model) {
                is ConversationsAttentionModel.Pending -> {
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .clearAndSetSemantics {},
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = model.count.toString(),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, lineHeight = 18.sp),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Conversas esperando você",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = model.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                ConversationsAttentionModel.Unchecked -> {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outline),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = CONVERSATIONS_UNCHECKED_TEXT,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryDarkCard(
    totalAppointments: Int,
    expectedRevenueLabel: String,
    progress: DayProgress,
) {
    val revenueStyle = if (expectedRevenueLabel.length >= 10) {
        MaterialTheme.typography.headlineSmall
    } else {
        MaterialTheme.typography.displayMedium
    }
    val appointmentsLabel = "ATENDIMENTOS"
    val revenueLabel = "PREVISTO NO DIA"
    val labelStyle = MaterialTheme.typography.labelSmall
    val appointmentsStyle = MaterialTheme.typography.displayLarge
    val appointmentsText = totalAppointments.toString()
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = BarberColors.DarkCard,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(24.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fullWidthPx = constraints.maxWidth
                val dividerWidthPx = with(density) { 16.dp.roundToPx() * 2 + 1.dp.roundToPx() }
                val columnsWidthPx = (fullWidthPx - dividerWidthPx).coerceAtLeast(0)
                val leftColumnWidthPx = (columnsWidthPx * 0.95f / 2.10f).toInt().coerceAtLeast(0)
                val rightColumnWidthPx = (columnsWidthPx * 1.15f / 2.10f).toInt().coerceAtLeast(0)
                val revenueNumberToken = expectedRevenueLabel.substringAfterLast(' ')

                val fitsSideBySide = remember(
                    textMeasurer,
                    appointmentsLabel,
                    revenueLabel,
                    appointmentsText,
                    expectedRevenueLabel,
                    labelStyle,
                    appointmentsStyle,
                    revenueStyle,
                    leftColumnWidthPx,
                    rightColumnWidthPx,
                    density,
                ) {
                    if (fullWidthPx == Constraints.Infinity || leftColumnWidthPx <= 0 || rightColumnWidthPx <= 0) {
                        true
                    } else {
                        // Mede as palavras dos rótulos na coluna real: evita partir "ATENDIMENTOS" no meio quando a letra cresce.
                        val appointmentsLabelFits = !textMeasurer.measure(
                            text = appointmentsLabel,
                            style = labelStyle,
                            softWrap = false,
                            maxLines = 1,
                            constraints = Constraints(maxWidth = leftColumnWidthPx),
                            density = density,
                        ).hasVisualOverflow
                        val revenueLabelFits = revenueLabel.split(' ').all { word ->
                            !textMeasurer.measure(
                                text = word,
                                style = labelStyle,
                                softWrap = false,
                                maxLines = 1,
                                constraints = Constraints(maxWidth = rightColumnWidthPx),
                                density = density,
                            ).hasVisualOverflow
                        }
                        val appointmentsFits = !textMeasurer.measure(
                            text = appointmentsText,
                            style = appointmentsStyle,
                            softWrap = false,
                            maxLines = 1,
                            constraints = Constraints(maxWidth = leftColumnWidthPx),
                            density = density,
                        ).hasVisualOverflow
                        val revenueFits = !textMeasurer.measure(
                            text = expectedRevenueLabel,
                            style = revenueStyle,
                            maxLines = 2,
                            constraints = Constraints(maxWidth = rightColumnWidthPx),
                            density = density,
                        ).hasVisualOverflow
                        val numberTokenFits = !textMeasurer.measure(
                            text = revenueNumberToken,
                            style = revenueStyle,
                            softWrap = false,
                            maxLines = 1,
                            constraints = Constraints(maxWidth = rightColumnWidthPx),
                            density = density,
                        ).hasVisualOverflow
                        appointmentsLabelFits && revenueLabelFits && appointmentsFits && revenueFits && numberTokenFits
                    }
                }

                if (fitsSideBySide) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                    ) {
                        Column(
                            Modifier
                                .weight(0.95f)
                                .semantics(mergeDescendants = true) {},
                        ) {
                            Text(
                                text = appointmentsLabel,
                                style = labelStyle,
                                color = BarberColors.DarkCardLabel,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = appointmentsText,
                                style = appointmentsStyle,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Box(
                            Modifier
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(DarkCardTrack),
                        )
                        Column(
                            modifier = Modifier
                                .weight(1.15f)
                                .fillMaxHeight()
                                .semantics(mergeDescendants = true) {},
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = revenueLabel,
                                style = labelStyle,
                                color = BarberColors.DarkCardLabel,
                            )
                            Text(
                                text = expectedRevenueLabel,
                                style = revenueStyle,
                                color = Color.White,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                    }
                } else {
                    val fittedAppointmentsStyle = remember(
                        textMeasurer,
                        appointmentsText,
                        appointmentsStyle,
                        fullWidthPx,
                        density,
                    ) {
                        fitTextStyleToWidth(
                            text = appointmentsText,
                            baseStyle = appointmentsStyle,
                            maxWidthPx = fullWidthPx,
                            textMeasurer = textMeasurer,
                            density = density,
                            minFontSizeSp = 24f,
                        )
                    }
                    val fittedRevenueStyle = remember(
                        textMeasurer,
                        expectedRevenueLabel,
                        revenueStyle,
                        fullWidthPx,
                        density,
                    ) {
                        fitTextStyleToWidth(
                            text = expectedRevenueLabel,
                            baseStyle = revenueStyle,
                            maxWidthPx = fullWidthPx,
                            textMeasurer = textMeasurer,
                            density = density,
                            minFontSizeSp = 14f,
                        )
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {},
                        ) {
                            Text(
                                text = appointmentsLabel,
                                style = labelStyle,
                                color = BarberColors.DarkCardLabel,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = appointmentsText,
                                style = fittedAppointmentsStyle,
                                color = Color.White,
                            )
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                                .height(1.dp)
                                .background(DarkCardTrack),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {},
                        ) {
                            Text(
                                text = revenueLabel,
                                style = labelStyle,
                                color = BarberColors.DarkCardLabel,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = expectedRevenueLabel,
                                style = fittedRevenueStyle,
                                color = Color.White,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(DarkCardTrack),
            ) {
                if (progress.fraction > 0f) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress.fraction)
                            .clip(CircleShape)
                            .background(BarberColors.DarkCardBar),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = progress.label,
                style = MaterialTheme.typography.bodySmall,
                color = BarberColors.DarkCardLabel,
            )
        }
    }
}

@Composable
private fun UpcomingSectionHeader(
    onOpenAgenda: () -> Unit,
    enabled: Boolean = true,
) {
    AoLadoOuEmbaixo(
        principal = {
            Text(
                text = "Próximos",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
        },
        lateral = {
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(enabled = enabled, role = Role.Button, onClick = { if (enabled) onOpenAgenda() })
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Ver agenda",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
        vao = 8.dp,
        recuoEmbaixo = (-8).dp,
    )
}

@Composable
private fun UpcomingAppointmentCard(item: UpcomingAppointmentCardModel, onClick: () -> Unit) {
    val borderColor = if (item.isNext) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val fontScale = LocalDensity.current.fontScale
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val cardWidth = maxWidth
            val effectiveWidth = cardWidth.value / fontScale.coerceAtLeast(1f)
            val stackTime = effectiveWidth < 165f
            val stackTrailing = effectiveWidth < 245f
            val timeMaxWidth = (cardWidth * if (stackTrailing) 0.45f else 0.35f).coerceAtLeast(52.dp)
            val trailingMaxWidth = (cardWidth * 0.35f).coerceAtLeast(64.dp)

            if (stackTime) {
                val estiloNome = ajustarEstiloParaNaoPartirPalavra(
                    texto = item.clientName,
                    estiloBase = MaterialTheme.typography.titleMedium,
                    larguraMaxPx = constraints.maxWidth,
                    minSp = 12f,
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    AoLadoOuEmbaixo(
                        principal = {
                            Text(
                                text = item.timeLabel,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        lateral = {
                            if (item.durationLabel.isNotEmpty()) {
                                Text(
                                    text = item.durationLabel,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Normal,
                                        letterSpacing = 0.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        vao = 10.dp,
                        vaoEmbaixo = 2.dp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = item.clientName,
                        style = estiloNome,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (item.isNext && item.countdownLabel != null) {
                        Spacer(Modifier.height(6.dp))
                        UpcomingCountdownBadge(label = item.countdownLabel)
                    } else if (!item.isNext && item.priceLabel != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = item.priceLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.widthIn(min = 52.dp, max = timeMaxWidth)) {
                        Text(
                            text = item.timeLabel,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (item.durationLabel.isNotEmpty()) {
                            Text(
                                text = item.durationLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Normal,
                                    letterSpacing = 0.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (stackTrailing) 2 else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier
                            .width(1.dp)
                            .height(36.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = item.clientName,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (stackTrailing) {
                            if (item.isNext && item.countdownLabel != null) {
                                Spacer(Modifier.height(6.dp))
                                UpcomingCountdownBadge(label = item.countdownLabel)
                            } else if (!item.isNext && item.priceLabel != null) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = item.priceLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                    if (!stackTrailing) {
                        if (item.isNext && item.countdownLabel != null) {
                            Spacer(Modifier.width(8.dp))
                            UpcomingCountdownBadge(
                                label = item.countdownLabel,
                                modifier = Modifier.widthIn(max = trailingMaxWidth),
                            )
                        } else if (!item.isNext && item.priceLabel != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = item.priceLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                textAlign = TextAlign.End,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = trailingMaxWidth),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpcomingCountdownBadge(
    label: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun fitTextStyleToWidth(
    text: String,
    baseStyle: TextStyle,
    maxWidthPx: Int,
    textMeasurer: TextMeasurer,
    density: Density,
    minFontSizeSp: Float,
): TextStyle {
    if (maxWidthPx <= 0 || maxWidthPx == Constraints.Infinity || !baseStyle.fontSize.isSp) {
        return baseStyle
    }
    val baseSp = baseStyle.fontSize.value
    if (baseSp <= minFontSizeSp) return baseStyle
    val measureConstraints = Constraints(maxWidth = maxWidthPx)
    if (!textMeasurer.measure(
            text = text,
            style = baseStyle,
            softWrap = false,
            maxLines = 1,
            constraints = measureConstraints,
            density = density,
        ).hasVisualOverflow
    ) {
        return baseStyle
    }
    var candidateSp = baseSp - 2f
    while (candidateSp > minFontSizeSp) {
        val candidateStyle = scaleTextStyle(baseStyle, candidateSp)
        if (!textMeasurer.measure(
                text = text,
                style = candidateStyle,
                softWrap = false,
                maxLines = 1,
                constraints = measureConstraints,
                density = density,
            ).hasVisualOverflow
        ) {
            return candidateStyle
        }
        candidateSp -= 2f
    }
    return scaleTextStyle(baseStyle, minFontSizeSp)
}

private fun scaleTextStyle(baseStyle: TextStyle, targetSp: Float): TextStyle {
    val scaledLineHeight = if (baseStyle.lineHeight.isSp && baseStyle.fontSize.isSp && baseStyle.fontSize.value > 0f) {
        (baseStyle.lineHeight.value * (targetSp / baseStyle.fontSize.value)).sp
    } else {
        baseStyle.lineHeight
    }
    return baseStyle.copy(fontSize = targetSp.sp, lineHeight = scaledLineHeight)
}

@Composable
private fun EmptyUpcomingCard(hasAppointmentsToday: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                text = if (hasAppointmentsToday) {
                    "Sem mais atendimentos hoje"
                } else {
                    "Dia livre por enquanto"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (hasAppointmentsToday) {
                    "Todos os atendimentos de hoje já passaram. Veja os próximos dias na agenda."
                } else {
                    LocalTextoDoAparelho.current("Toque em Novo agendamento para marcar o primeiro cliente de hoje.")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TrialBanner(
    model: TrialBannerModel,
    onClick: () -> Unit,
    enabled: Boolean,
) {
    val highlighted = model.highlighted
    Surface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        color = if (highlighted) BarberColors.WaitingCard else MaterialTheme.colorScheme.primaryContainer,
        border = if (highlighted) BorderStroke(1.5.dp, BarberColors.WaitingBorder) else null,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            // Cor sozinha não basta para quem não a enxerga: o leitor de tela também diz que está em destaque.
            .semantics { if (highlighted) stateDescription = "Em destaque" },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (highlighted) BarberColors.WaitingDot else MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = model.text,
                style = MaterialTheme.typography.labelLarge,
                color = if (highlighted) BarberColors.WaitingTitle else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = model.actionLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = if (highlighted) BarberColors.WaitingTitle else MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
