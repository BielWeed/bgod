package com.barberflow.app.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.withTransaction
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.LocalPendingNotificationNavigation
import com.barberflow.app.OperationalExecutionState
import com.barberflow.app.NO_ACTIVE_PROFESSIONAL_ROBOT_WARNING
import com.barberflow.app.NO_ACTIVE_SERVICE_ROBOT_WARNING
import com.barberflow.app.NO_WORKING_HOURS_ROBOT_WARNING
import com.barberflow.app.OnboardingProgress
import com.barberflow.app.TeamSchedulePanel
import com.barberflow.app.agenda.rememberPermitirEncaixeControl
import com.barberflow.app.barbearia.DUPLICATE_PROFESSIONAL_NAME_MESSAGE
import com.barberflow.app.barbearia.DUPLICATE_SERVICE_NAME_MESSAGE
import com.barberflow.app.barbearia.countFutureConfirmedAppointmentsForProfessional
import com.barberflow.app.barbearia.countFutureConfirmedAppointmentsForService
import com.barberflow.app.barbearia.countFutureFrozenPriceAppointmentsForService
import com.barberflow.app.barbearia.deactivateWithFutureAppointmentsMessage
import com.barberflow.app.barbearia.formatDuration
import com.barberflow.app.barbearia.formatPriceInput
import com.barberflow.app.barbearia.formatPriceReais
import com.barberflow.app.barbearia.formatWorkingHoursSummary
import com.barberflow.app.barbearia.hasDuplicateProfessionalName
import com.barberflow.app.barbearia.hasDuplicateServiceName
import com.barberflow.app.barbearia.nameInitials
import com.barberflow.app.barbearia.parseDurationMinutes
import com.barberflow.app.barbearia.parsePriceCents
import com.barberflow.app.barbearia.servicePriceChangedWithFutureAppointmentsMessage
import com.barberflow.app.barbearia.servicePriceErrorMessage
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.messaging.hasVisibleContent
import com.barberflow.app.messaging.stripInvisibleChars
import com.barberflow.app.ui.AoLadoOuEmbaixo
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.FolhaSemVoltarProprio
import com.barberflow.app.ui.VoltarDaFolha
import com.barberflow.app.ui.rememberFechamentoDaFolha
import com.barberflow.app.ui.rememberOverlayMounted
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.askOnScreen
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.updateScreenAfterSave
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.LocalBottomBarBlocked
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.SubHeader
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.UUID

private const val SERVICE_NAME_REQUIRED_MESSAGE = "Informe o nome do serviço."
private const val PROFESSIONAL_NAME_REQUIRED_MESSAGE = "Informe o nome do profissional."
private const val SERVICE_ACTIVE_UPDATED_MESSAGE =
    "Serviço atualizado. Agendamentos existentes foram preservados."
private const val SERVICE_ACTIVATED_PENDING_MESSAGE =
    "Serviço ativado. Falta salvar as outras mudanças."
private const val SERVICE_DEACTIVATED_PENDING_MESSAGE =
    "Serviço desativado. Falta salvar as outras mudanças."
private const val DEFAULT_NEW_SERVICE_DURATION = "30"
private const val DEFAULT_NEW_SERVICE_PRICE = "30,00"
private const val DEFAULT_NEW_SERVICE_DURATION_MINUTES = 30
private const val DEFAULT_NEW_SERVICE_PRICE_CENTS = 3_000L
private const val PROFESSIONAL_ACTIVE_UPDATED_MESSAGE =
    "Profissional atualizado. Agendamentos existentes foram preservados."
private const val SERVICE_DELETED_ERROR_MESSAGE =
    "Este serviço foi apagado. Feche e confira a lista."
private const val PROFESSIONAL_DELETED_ERROR_MESSAGE =
    "Este profissional foi apagado. Volte e confira a lista."
internal const val MAX_CATALOG_NAME_LENGTH = 120
private val CATALOG_NAME_LINE_BREAKS = Regex("[\r\n\t\u0085\u2028\u2029]+")

/** Remove invisíveis (preservando ZWJ interno), troca quebras/tabulação por espaço e limita sem partir par substituto. */
internal fun limitCatalogName(raw: String, maxChars: Int = MAX_CATALOG_NAME_LENGTH): String {
    if (maxChars <= 0) return ""
    val visible = stripInvisibleChars(raw, keepZwj = true, keepVariationSelectors = true)
    val singleLine = if (visible.any { it == '\n' || it == '\r' || it == '\t' || it == '\u0085' || it == '\u2028' || it == '\u2029' }) {
        CATALOG_NAME_LINE_BREAKS.replace(visible, " ")
    } else {
        visible
    }
    if (singleLine.length <= maxChars) return singleLine
    var cut = maxChars
    while (cut > 0 && singleLine[cut - 1].isHighSurrogate()) {
        cut -= 1
    }
    return singleLine.substring(0, cut)
}

/** Remove caracteres invisíveis (preservando ZWJ interno), limita o nome e apara espaços/ZWJ das pontas. */
internal fun sanitizeCatalogName(raw: String): String {
    val visible = stripInvisibleChars(raw, keepZwj = true, keepVariationSelectors = true)
        .trimStart { it.isWhitespace() || it == '\u200D' }
    if (!hasVisibleContent(visible)) return ""
    return limitCatalogName(visible).trim { it.isWhitespace() || it == '\u200D' }
}

private fun hasUnsavedServiceEdits(
    saved: ServiceEntity?,
    name: String,
    duration: String,
    price: String,
): Boolean {
    if (saved == null) {
        val durationChanged = duration.trim() != DEFAULT_NEW_SERVICE_DURATION &&
            parseDurationMinutes(duration) != DEFAULT_NEW_SERVICE_DURATION_MINUTES
        val priceChanged = price.trim() != DEFAULT_NEW_SERVICE_PRICE &&
            parsePriceCents(price) != DEFAULT_NEW_SERVICE_PRICE_CENTS
        return hasVisibleContent(name) || durationChanged || priceChanged
    }
    val nameChanged = name.trim() != saved.name.trim()
    val durationChanged = duration.trim() != saved.durationMinutes.toString() &&
        parseDurationMinutes(duration) != saved.durationMinutes
    val priceChanged = price.trim() != formatPriceInput(saved.priceCents) &&
        parsePriceCents(price) != saved.priceCents
    return nameChanged || durationChanged || priceChanged
}

private sealed interface ActiveUpdateResult {
    data class Saved(
        val service: ServiceEntity? = null,
        val bookingGapWarning: String? = null,
    ) : ActiveUpdateResult
    data class NeedsConfirmation(val futureCount: Int) : ActiveUpdateResult
}

private suspend fun setServiceActiveCheckingConflicts(
    db: AppDatabase,
    serviceId: String,
    active: Boolean,
    nowEpochMs: Long,
    force: Boolean = false,
): ActiveUpdateResult = finishDespiteRotation {
    db.withTransaction {
        val dao = db.dao()
        val latest = dao.service(serviceId) ?: throw FeedbackNotice(SERVICE_DELETED_ERROR_MESSAGE)
        if (!active && !force && latest.active) {
            val futureCount = countFutureConfirmedAppointmentsForService(
                serviceId = serviceId,
                appointments = dao.confirmedAppointmentsOverlapping(nowEpochMs, Long.MAX_VALUE),
                nowEpochMs = nowEpochMs,
            )
            if (futureCount > 0) {
                return@withTransaction ActiveUpdateResult.NeedsConfirmation(futureCount)
            }
        }
        val updated = latest.copy(active = active)
        dao.saveService(updated)
        val bookingGapWarning = if (!active && latest.active) {
            val progress = OnboardingProgress.from(
                services = dao.activeServices(),
                professionals = emptyList(),
                hours = emptyList(),
                clients = emptyList(),
            )
            if (!progress.servicesReady) NO_ACTIVE_SERVICE_ROBOT_WARNING else null
        } else {
            null
        }
        ActiveUpdateResult.Saved(updated, bookingGapWarning = bookingGapWarning)
    }
}

private suspend fun setProfessionalActiveCheckingConflicts(
    db: AppDatabase,
    professionalId: String,
    active: Boolean,
    nowEpochMs: Long,
    force: Boolean = false,
): ActiveUpdateResult = finishDespiteRotation {
    db.withTransaction {
        val dao = db.dao()
        val latest = dao.professional(professionalId) ?: throw FeedbackNotice(PROFESSIONAL_DELETED_ERROR_MESSAGE)
        if (!active && !force && latest.active) {
            val futureCount = countFutureConfirmedAppointmentsForProfessional(
                professionalId = professionalId,
                appointments = dao.futureConfirmedAppointmentsForProfessional(professionalId, nowEpochMs),
                nowEpochMs = nowEpochMs,
            )
            if (futureCount > 0) {
                return@withTransaction ActiveUpdateResult.NeedsConfirmation(futureCount)
            }
        }
        val allHours = if (!active && latest.active) dao.allWorkingHours() else emptyList()
        val hadHoursBefore = if (!active && latest.active) {
            OnboardingProgress.from(
                services = emptyList(),
                professionals = dao.activeProfessionals(),
                hours = allHours,
                clients = emptyList(),
            ).hoursReady
        } else {
            false
        }
        dao.saveProfessional(latest.copy(active = active))
        val bookingGapWarning = if (!active && latest.active) {
            val afterProgress = OnboardingProgress.from(
                services = emptyList(),
                professionals = dao.activeProfessionals(),
                hours = allHours,
                clients = emptyList(),
            )
            when {
                !afterProgress.professionalsReady -> NO_ACTIVE_PROFESSIONAL_ROBOT_WARNING
                // Pausar o único profissional ativo que tinha jornada também deixa o robô sem horários.
                hadHoursBefore && !afterProgress.hoursReady -> NO_WORKING_HOURS_ROBOT_WARNING
                else -> null
            }
        } else {
            null
        }
        ActiveUpdateResult.Saved(bookingGapWarning = bookingGapWarning)
    }
}

@Volatile
internal var barbeariaNowEpochMs: () -> Long = System::currentTimeMillis

internal fun canDismissBarbeariaSheet(busy: Boolean): Boolean = !busy

/**
 * Barbearia (tela 06): serviços e equipe, com edição em folha e detalhe do profissional abrindo o
 * [TeamSchedulePanel] já selecionado nele. Assinatura congelada; [section] escolhe onde rolar ao abrir.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BarbeariaScreen(
    db: AppDatabase,
    data: AppData,
    host: ScreenHost,
    section: BarbeariaSection = BarbeariaSection.SERVICOS,
    sectionRequest: Int = 0,
) {
    BarbeariaScreenContent(db, data, host, section, sectionRequest)
}

private class BarbeariaScreenContext(
    val db: AppDatabase,
    val data: AppData,
    val host: ScreenHost,
    val executionState: OperationalExecutionState?,
)

@Stable
private class BarbeariaServiceDraftState(
    private val sheetOpenState: MutableState<Boolean>,
    private val editingIdState: MutableState<String?>,
    private val nameState: MutableState<String>,
    private val durationState: MutableState<String>,
    private val priceState: MutableState<String>,
) {
    var sheetOpen: Boolean
        get() = sheetOpenState.value
        set(value) { sheetOpenState.value = value }
    var editingId: String?
        get() = editingIdState.value
        set(value) { editingIdState.value = value }
    var name: String
        get() = nameState.value
        set(value) { nameState.value = value }
    var duration: String
        get() = durationState.value
        set(value) { durationState.value = value }
    var price: String
        get() = priceState.value
        set(value) { priceState.value = value }
}

@Stable
private class BarbeariaServiceFeedbackState(
    private val nameErrorState: MutableState<String?>,
    private val durationErrorState: MutableState<Boolean>,
    private val priceErrorState: MutableState<String?>,
    private val sheetErrorState: MutableState<String?>,
    private val sheetNoticeState: MutableState<String?>,
    private val confirmDeactivateIdState: MutableState<String?>,
    private val confirmDeactivateCountState: MutableIntState,
    private val confirmDiscardState: MutableState<Boolean>,
) {
    var nameError: String?
        get() = nameErrorState.value
        set(value) { nameErrorState.value = value }
    var durationError: Boolean
        get() = durationErrorState.value
        set(value) { durationErrorState.value = value }
    var priceError: String?
        get() = priceErrorState.value
        set(value) { priceErrorState.value = value }
    var sheetError: String?
        get() = sheetErrorState.value
        set(value) { sheetErrorState.value = value }
    var sheetNotice: String?
        get() = sheetNoticeState.value
        set(value) { sheetNoticeState.value = value }
    var confirmDeactivateId: String?
        get() = confirmDeactivateIdState.value
        set(value) { confirmDeactivateIdState.value = value }
    var confirmDeactivateCount: Int
        get() = confirmDeactivateCountState.intValue
        set(value) { confirmDeactivateCountState.intValue = value }
    var confirmDiscard: Boolean
        get() = confirmDiscardState.value
        set(value) { confirmDiscardState.value = value }
}

@Stable
private class BarbeariaServiceSaveState(
    private val savingIdState: MutableState<String?>,
    private val savingIsNewState: MutableState<Boolean>,
    private val savingNameState: MutableState<String>,
    private val savingDurationState: MutableIntState,
    private val savingPriceState: MutableLongState,
    private val savingInFlightState: MutableState<Boolean>,
    private val savingUnchangedCloseState: MutableState<Boolean>,
    private val savingFailureSeqState: MutableIntState,
    private val togglingIdState: MutableState<String?>,
    private val togglingFailureSeqState: MutableIntState,
) {
    var savingId: String?
        get() = savingIdState.value
        set(value) { savingIdState.value = value }
    var savingIsNew: Boolean
        get() = savingIsNewState.value
        set(value) { savingIsNewState.value = value }
    var savingName: String
        get() = savingNameState.value
        set(value) { savingNameState.value = value }
    var savingDuration: Int
        get() = savingDurationState.intValue
        set(value) { savingDurationState.intValue = value }
    var savingPrice: Long
        get() = savingPriceState.longValue
        set(value) { savingPriceState.longValue = value }
    var savingInFlight: Boolean
        get() = savingInFlightState.value
        set(value) { savingInFlightState.value = value }
    var savingUnchangedClose: Boolean
        get() = savingUnchangedCloseState.value
        set(value) { savingUnchangedCloseState.value = value }
    var savingFailureSeq: Int
        get() = savingFailureSeqState.intValue
        set(value) { savingFailureSeqState.intValue = value }
    var togglingId: String?
        get() = togglingIdState.value
        set(value) { togglingIdState.value = value }
    var togglingFailureSeq: Int
        get() = togglingFailureSeqState.intValue
        set(value) { togglingFailureSeqState.intValue = value }
}

@Stable
private class BarbeariaServiceState(
    val draft: BarbeariaServiceDraftState,
    val feedback: BarbeariaServiceFeedbackState,
    val save: BarbeariaServiceSaveState,
) {
    fun clearTrackingAndMessages() {
        save.savingId = null
        save.savingInFlight = false
        save.savingUnchangedClose = false
        save.togglingId = null
        feedback.sheetError = null
        feedback.sheetNotice = null
    }

    fun closeSheet() {
        save.savingId = null
        save.savingInFlight = false
        save.savingUnchangedClose = false
        save.togglingId = null
        draft.sheetOpen = false
        feedback.sheetError = null
        feedback.sheetNotice = null
        feedback.confirmDeactivateId = null
        feedback.confirmDiscard = false
    }

    fun resetAfterSave() {
        save.savingId = null
        save.savingInFlight = false
        save.savingUnchangedClose = false
        save.togglingId = null
        draft.sheetOpen = false
        draft.editingId = null
        draft.name = ""
        draft.duration = DEFAULT_NEW_SERVICE_DURATION
        draft.price = DEFAULT_NEW_SERVICE_PRICE
        feedback.nameError = null
        feedback.durationError = false
        feedback.priceError = null
        feedback.sheetError = null
        feedback.sheetNotice = null
        feedback.confirmDeactivateId = null
        feedback.confirmDiscard = false
    }

    fun openForCreate() {
        draft.editingId = null
        save.savingId = null
        save.savingUnchangedClose = false
        draft.name = ""
        draft.duration = DEFAULT_NEW_SERVICE_DURATION
        draft.price = DEFAULT_NEW_SERVICE_PRICE
        feedback.nameError = null
        feedback.durationError = false
        feedback.priceError = null
        feedback.sheetError = null
        feedback.sheetNotice = null
        feedback.confirmDeactivateId = null
        feedback.confirmDiscard = false
        draft.sheetOpen = true
    }

    fun openForEdit(item: ServiceEntity) {
        draft.editingId = item.id
        save.savingId = null
        save.savingUnchangedClose = false
        draft.name = item.name
        draft.duration = item.durationMinutes.toString()
        draft.price = formatPriceInput(item.priceCents)
        feedback.nameError = null
        feedback.durationError = false
        feedback.priceError = null
        feedback.sheetError = null
        feedback.sheetNotice = null
        feedback.confirmDeactivateId = null
        feedback.confirmDiscard = false
        draft.sheetOpen = true
    }
}

@Stable
private class BarbeariaNewProState(
    private val sheetOpenState: MutableState<Boolean>,
    private val nameState: MutableState<String>,
    private val nameErrorState: MutableState<String?>,
    private val saveErrorState: MutableState<String?>,
    private val confirmDiscardState: MutableState<Boolean>,
    private val savingIdState: MutableState<String?>,
    private val savingFailureSeqState: MutableIntState,
) {
    var sheetOpen: Boolean
        get() = sheetOpenState.value
        set(value) { sheetOpenState.value = value }
    var name: String
        get() = nameState.value
        set(value) { nameState.value = value }
    var nameError: String?
        get() = nameErrorState.value
        set(value) { nameErrorState.value = value }
    var saveError: String?
        get() = saveErrorState.value
        set(value) { saveErrorState.value = value }
    var confirmDiscard: Boolean
        get() = confirmDiscardState.value
        set(value) { confirmDiscardState.value = value }
    var savingId: String?
        get() = savingIdState.value
        set(value) { savingIdState.value = value }
    var savingFailureSeq: Int
        get() = savingFailureSeqState.intValue
        set(value) { savingFailureSeqState.intValue = value }

    fun openForCreate() {
        name = ""
        savingId = null
        nameError = null
        saveError = null
        confirmDiscard = false
        sheetOpen = true
    }

    fun closeSheet() {
        savingId = null
        sheetOpen = false
        saveError = null
        confirmDiscard = false
    }

    fun resetAfterSave() {
        savingId = null
        sheetOpen = false
        name = ""
        nameError = null
        saveError = null
        confirmDiscard = false
    }
}

@Stable
private class BarbeariaProDetailState(
    private val selectedIdState: MutableState<String?>,
    private val editNameState: MutableState<String>,
    private val lastSavedNameState: MutableState<String?>,
    private val nameBeingSavedState: MutableState<String?>,
    private val nameSaveFailureSeqState: MutableIntState,
    private val nameSaveSuccessSeqState: MutableIntState,
    private val editNameErrorState: MutableState<String?>,
    private val confirmDeactivateIdState: MutableState<String?>,
    private val confirmDeactivateCountState: MutableIntState,
    private val hasUnsavedScheduleState: MutableState<Boolean>,
    private val confirmDiscardState: MutableState<Boolean>,
) {
    var selectedId: String?
        get() = selectedIdState.value
        set(value) { selectedIdState.value = value }
    var editName: String
        get() = editNameState.value
        set(value) { editNameState.value = value }
    var lastSavedName: String?
        get() = lastSavedNameState.value
        set(value) { lastSavedNameState.value = value }
    var nameBeingSaved: String?
        get() = nameBeingSavedState.value
        set(value) { nameBeingSavedState.value = value }
    var nameSaveFailureSeq: Int
        get() = nameSaveFailureSeqState.intValue
        set(value) { nameSaveFailureSeqState.intValue = value }
    var nameSaveSuccessSeq: Int
        get() = nameSaveSuccessSeqState.intValue
        set(value) { nameSaveSuccessSeqState.intValue = value }
    var editNameError: String?
        get() = editNameErrorState.value
        set(value) { editNameErrorState.value = value }
    var confirmDeactivateId: String?
        get() = confirmDeactivateIdState.value
        set(value) { confirmDeactivateIdState.value = value }
    var confirmDeactivateCount: Int
        get() = confirmDeactivateCountState.intValue
        set(value) { confirmDeactivateCountState.intValue = value }
    var hasUnsavedSchedule: Boolean
        get() = hasUnsavedScheduleState.value
        set(value) { hasUnsavedScheduleState.value = value }
    var confirmDiscard: Boolean
        get() = confirmDiscardState.value
        set(value) { confirmDiscardState.value = value }

    fun openFor(person: ProfessionalEntity) {
        selectedId = person.id
        editName = person.name
        lastSavedName = person.name
        nameBeingSaved = null
        editNameError = null
        confirmDeactivateId = null
        hasUnsavedSchedule = false
        confirmDiscard = false
    }

    fun close() {
        selectedId = null
        lastSavedName = null
        nameBeingSaved = null
        editNameError = null
        confirmDeactivateId = null
        hasUnsavedSchedule = false
        confirmDiscard = false
    }
}

@Stable
private class BarbeariaNavState(
    private val handledSectionRequestState: MutableIntState,
    private val pendingInitialScrollState: MutableState<Boolean>,
    private val pendingSectionScrollOnDiscardState: MutableState<Boolean>,
) {
    var handledSectionRequest: Int
        get() = handledSectionRequestState.intValue
        set(value) { handledSectionRequestState.intValue = value }
    var pendingInitialScroll: Boolean
        get() = pendingInitialScrollState.value
        set(value) { pendingInitialScrollState.value = value }
    var pendingSectionScrollOnDiscard: Boolean
        get() = pendingSectionScrollOnDiscardState.value
        set(value) { pendingSectionScrollOnDiscardState.value = value }
}

private data class BarbeariaDerivedState(
    val executionFailureSeq: Int,
    val executionSuccessSeq: Int,
    val editingService: ServiceEntity?,
    val hasUnsavedServiceChanges: Boolean,
    val hasUnsavedNewProChanges: Boolean,
    val hasUnsavedProDetail: Boolean,
    val waitingLoadedForSectionRequest: Boolean,
    val clearForSectionRequest: Boolean,
    val activeSelectedProfessionalId: String?,
    val selectedProfessional: ProfessionalEntity?,
    val detailActiveOnScreen: Boolean,
    val detailBackBlocked: Boolean,
    val confirmDeactivateService: ServiceEntity?,
    val confirmDeactivatePro: ProfessionalEntity?,
)

// Guarda apenas o valor imutável no Bundle para que onDispose na destruição da Activity
// não mute a mesma MutableState viva antes da restauração pós-rotação.
private val BooleanStateSaver: Saver<MutableState<Boolean>, Boolean> = Saver(
    save = { it.value },
    restore = { mutableStateOf(it) },
)

@Composable
private fun rememberBarbeariaServiceDraftState(): BarbeariaServiceDraftState {
    val sheetOpen = rememberSaveable { mutableStateOf(false) }
    val editingId = rememberSaveable { mutableStateOf<String?>(null) }
    val name = rememberSaveable { mutableStateOf("") }
    val duration = rememberSaveable { mutableStateOf(DEFAULT_NEW_SERVICE_DURATION) }
    val price = rememberSaveable { mutableStateOf(DEFAULT_NEW_SERVICE_PRICE) }
    return remember(sheetOpen, editingId, name, duration, price) {
        BarbeariaServiceDraftState(
            sheetOpenState = sheetOpen,
            editingIdState = editingId,
            nameState = name,
            durationState = duration,
            priceState = price,
        )
    }
}

@Composable
private fun rememberBarbeariaServiceFeedbackState(): BarbeariaServiceFeedbackState {
    val nameError = rememberSaveable { mutableStateOf<String?>(null) }
    val durationError = rememberSaveable { mutableStateOf(false) }
    val priceError = rememberSaveable { mutableStateOf<String?>(null) }
    val sheetError = rememberSaveable { mutableStateOf<String?>(null) }
    val sheetNotice = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmDeactivateId = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmDeactivateCount = rememberSaveable { mutableIntStateOf(0) }
    val confirmDiscard = rememberSaveable { mutableStateOf(false) }
    return remember(
        nameError,
        durationError,
        priceError,
        sheetError,
        sheetNotice,
        confirmDeactivateId,
        confirmDeactivateCount,
        confirmDiscard,
    ) {
        BarbeariaServiceFeedbackState(
            nameErrorState = nameError,
            durationErrorState = durationError,
            priceErrorState = priceError,
            sheetErrorState = sheetError,
            sheetNoticeState = sheetNotice,
            confirmDeactivateIdState = confirmDeactivateId,
            confirmDeactivateCountState = confirmDeactivateCount,
            confirmDiscardState = confirmDiscard,
        )
    }
}

@Composable
private fun rememberBarbeariaServiceSaveState(): BarbeariaServiceSaveState {
    // Serviço que ESTA tela mandou gravar: se girar no meio, fecha a folha quando o dado gravado chegar do banco.
    val savingId = rememberSaveable { mutableStateOf<String?>(null) }
    val savingIsNew = rememberSaveable { mutableStateOf(false) }
    val savingName = rememberSaveable { mutableStateOf("") }
    val savingDuration = rememberSaveable { mutableIntStateOf(0) }
    val savingPrice = rememberSaveable { mutableLongStateOf(-1L) }
    val savingInFlight = rememberSaveable(saver = BooleanStateSaver) { mutableStateOf(false) }
    val savingUnchangedClose = rememberSaveable(saver = BooleanStateSaver) { mutableStateOf(false) }
    val savingFailureSeq = rememberSaveable { mutableIntStateOf(0) }
    val togglingId = rememberSaveable { mutableStateOf<String?>(null) }
    val togglingFailureSeq = rememberSaveable { mutableIntStateOf(0) }
    return remember(
        savingId,
        savingIsNew,
        savingName,
        savingDuration,
        savingPrice,
        savingInFlight,
        savingUnchangedClose,
        savingFailureSeq,
        togglingId,
        togglingFailureSeq,
    ) {
        BarbeariaServiceSaveState(
            savingIdState = savingId,
            savingIsNewState = savingIsNew,
            savingNameState = savingName,
            savingDurationState = savingDuration,
            savingPriceState = savingPrice,
            savingInFlightState = savingInFlight,
            savingUnchangedCloseState = savingUnchangedClose,
            savingFailureSeqState = savingFailureSeq,
            togglingIdState = togglingId,
            togglingFailureSeqState = togglingFailureSeq,
        )
    }
}

@Composable
private fun rememberBarbeariaNewProState(): BarbeariaNewProState {
    val sheetOpen = rememberSaveable { mutableStateOf(false) }
    val name = rememberSaveable { mutableStateOf("") }
    val nameError = rememberSaveable { mutableStateOf<String?>(null) }
    val saveError = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmDiscard = rememberSaveable { mutableStateOf(false) }
    val savingId = rememberSaveable { mutableStateOf<String?>(null) }
    val savingFailureSeq = rememberSaveable { mutableIntStateOf(0) }
    return remember(
        sheetOpen,
        name,
        nameError,
        saveError,
        confirmDiscard,
        savingId,
        savingFailureSeq,
    ) {
        BarbeariaNewProState(
            sheetOpenState = sheetOpen,
            nameState = name,
            nameErrorState = nameError,
            saveErrorState = saveError,
            confirmDiscardState = confirmDiscard,
            savingIdState = savingId,
            savingFailureSeqState = savingFailureSeq,
        )
    }
}

@Composable
private fun rememberBarbeariaProDetailState(): BarbeariaProDetailState {
    val selectedId = rememberSaveable { mutableStateOf<String?>(null) }
    val editName = rememberSaveable { mutableStateOf("") }
    // Guarda o último nome gravado observado: acompanha troca externa sem apagar digitação nem perder texto na rotação.
    val lastSavedName = rememberSaveable { mutableStateOf<String?>(null) }
    // O nome que ESTA tela mandou gravar: sobrevive ao giro para que, quando chegar do banco, o que a pessoa continuou digitando não se perca.
    val nameBeingSaved = rememberSaveable { mutableStateOf<String?>(null) }
    val nameSaveFailureSeq = rememberSaveable { mutableIntStateOf(0) }
    val nameSaveSuccessSeq = rememberSaveable { mutableIntStateOf(0) }
    val editNameError = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmDeactivateId = rememberSaveable { mutableStateOf<String?>(null) }
    val confirmDeactivateCount = rememberSaveable { mutableIntStateOf(0) }
    val hasUnsavedSchedule = rememberSaveable { mutableStateOf(false) }
    val confirmDiscard = rememberSaveable { mutableStateOf(false) }
    return remember(
        selectedId,
        editName,
        lastSavedName,
        nameBeingSaved,
        nameSaveFailureSeq,
        nameSaveSuccessSeq,
        editNameError,
        confirmDeactivateId,
        confirmDeactivateCount,
        hasUnsavedSchedule,
        confirmDiscard,
    ) {
        BarbeariaProDetailState(
            selectedIdState = selectedId,
            editNameState = editName,
            lastSavedNameState = lastSavedName,
            nameBeingSavedState = nameBeingSaved,
            nameSaveFailureSeqState = nameSaveFailureSeq,
            nameSaveSuccessSeqState = nameSaveSuccessSeq,
            editNameErrorState = editNameError,
            confirmDeactivateIdState = confirmDeactivateId,
            confirmDeactivateCountState = confirmDeactivateCount,
            hasUnsavedScheduleState = hasUnsavedSchedule,
            confirmDiscardState = confirmDiscard,
        )
    }
}

@Composable
private fun rememberBarbeariaNavState(section: BarbeariaSection): BarbeariaNavState {
    // Quando o passo a passo pede para abrir Barbearia mas há alterações por salvar, só rola para a seção se a pessoa confirmar o descarte.
    val handledSectionRequest = rememberSaveable { mutableIntStateOf(0) }
    val pendingInitialScroll = rememberSaveable { mutableStateOf(section == BarbeariaSection.EQUIPE) }
    val pendingSectionScrollOnDiscard = rememberSaveable { mutableStateOf(false) }
    return remember(
        handledSectionRequest,
        pendingInitialScroll,
        pendingSectionScrollOnDiscard,
    ) {
        BarbeariaNavState(
            handledSectionRequestState = handledSectionRequest,
            pendingInitialScrollState = pendingInitialScroll,
            pendingSectionScrollOnDiscardState = pendingSectionScrollOnDiscard,
        )
    }
}

@Composable
private fun BarbeariaScreenContent(
    db: AppDatabase,
    data: AppData,
    host: ScreenHost,
    section: BarbeariaSection,
    sectionRequest: Int,
) {
    val serviceDraft = rememberBarbeariaServiceDraftState()
    val serviceFeedback = rememberBarbeariaServiceFeedbackState()
    val serviceSave = rememberBarbeariaServiceSaveState()
    val newPro = rememberBarbeariaNewProState()
    val proDetail = rememberBarbeariaProDetailState()
    val nav = rememberBarbeariaNavState(section)

    val ctx = BarbeariaScreenContext(db, data, host, LocalOperationalExecutionState.current)
    val service = remember(serviceDraft, serviceFeedback, serviceSave) {
        BarbeariaServiceState(serviceDraft, serviceFeedback, serviceSave)
    }
    val derived = rememberBarbeariaDerivedState(data, host, ctx.executionState, sectionRequest, service, newPro, proDetail, nav)
    val isOverlayActive = rememberOverlayMounted()
    val pendingNotificationNavigationNow = rememberUpdatedState(LocalPendingNotificationNavigation.current)
    val permitirEncaixeControl = rememberPermitirEncaixeControl()
    val scroll = rememberScrollState()
    val equipeTop = remember { mutableIntStateOf(-1) }
    val equipeTopServicesCount = remember { mutableIntStateOf(-1) }

    BarbeariaSectionAndProEffects(ctx, sectionRequest, service, newPro, proDetail, nav, derived)
    BarbeariaSheetEffects(ctx, pendingNotificationNavigationNow, service, newPro, nav, derived)

    if (derived.selectedProfessional != null) {
        BarbeariaProfessionalDetailHost(ctx, isOverlayActive, proDetail, nav, derived)
    } else if (derived.detailActiveOnScreen) {
        Box(Modifier.fillMaxSize())
    } else {
        BarbeariaMainListContent(
            ctx,
            section,
            scroll,
            equipeTop,
            equipeTopServicesCount,
            permitirEncaixeControl,
            service,
            newPro,
            proDetail,
            nav,
        )
    }

    if (service.draft.sheetOpen && !derived.clearForSectionRequest) {
        BarbeariaServiceEditorSheet(ctx, isOverlayActive, pendingNotificationNavigationNow, service, nav, derived)
    }

    if (newPro.sheetOpen && !derived.clearForSectionRequest) {
        BarbeariaNewProfessionalSheet(ctx, isOverlayActive, pendingNotificationNavigationNow, newPro, nav, derived)
    }

    BarbeariaConfirmationDialogs(ctx, isOverlayActive, pendingNotificationNavigationNow, service, newPro, proDetail, nav, derived)
}

@Composable
private fun rememberBarbeariaDerivedState(
    data: AppData,
    host: ScreenHost,
    executionState: OperationalExecutionState?,
    sectionRequest: Int,
    service: BarbeariaServiceState,
    newPro: BarbeariaNewProState,
    proDetail: BarbeariaProDetailState,
    nav: BarbeariaNavState,
): BarbeariaDerivedState {
    val executionFailureSeq = executionState?.failureSeq ?: 0
    val executionSuccessSeq = executionState?.successSeq ?: 0
    val editingService = service.draft.editingId?.let { id -> data.services.find { it.id == id } }
    val hasUnsavedServiceChanges = service.draft.sheetOpen && when {
        service.draft.editingId == null -> hasUnsavedServiceEdits(null, service.draft.name, service.draft.duration, service.draft.price)
        editingService != null -> hasUnsavedServiceEdits(editingService, service.draft.name, service.draft.duration, service.draft.price)
        else -> false
    }
    val hasUnsavedNewProChanges = newPro.sheetOpen && hasVisibleContent(newPro.name)

    val rawSelectedProfessional = proDetail.selectedId?.let { id -> data.professionals.find { it.id == id } }
    // Enquanto grava (ou assim que conclui via successSeq antes do Flow re-emitir), o nome em gravação não conta como alteração não salva; após falha, cancelamento ou morte de processo é limpo.
    val proNameSaveActive = proDetail.nameBeingSaved != null &&
        executionFailureSeq == proDetail.nameSaveFailureSeq &&
        (
            host.busy ||
                (executionState != null && (executionState.inFlight.get() || executionSuccessSeq > proDetail.nameSaveSuccessSeq))
            )
    val effectiveSavedProName =
        proDetail.nameBeingSaved?.takeIf { proNameSaveActive }
            ?: proDetail.lastSavedName
            ?: rawSelectedProfessional?.name.orEmpty()
    val hasUnsavedProName = rawSelectedProfessional != null && proDetail.editName.trim() != effectiveSavedProName.trim()
    val hasUnsavedProDetail = rawSelectedProfessional != null && (hasUnsavedProName || proDetail.hasUnsavedSchedule)

    val waitingLoadedForSectionRequest =
        (proDetail.selectedId != null && !data.professionalsLoaded) ||
            (service.draft.sheetOpen && service.draft.editingId != null && !data.servicesLoaded)
    val hasUnsavedForSectionRequest = hasUnsavedProDetail || hasUnsavedServiceChanges || hasUnsavedNewProChanges
    val clearForSectionRequest = sectionRequest > nav.handledSectionRequest &&
        !waitingLoadedForSectionRequest &&
        !host.busy &&
        !hasUnsavedForSectionRequest
    val activeSelectedProfessionalId = if (clearForSectionRequest) null else proDetail.selectedId
    val selectedProfessional = activeSelectedProfessionalId?.let { id -> data.professionals.find { it.id == id } }
    val detailActiveOnScreen = !clearForSectionRequest &&
        (selectedProfessional != null || (proDetail.selectedId != null && !data.professionalsLoaded))
    val detailBackBlocked = detailActiveOnScreen &&
        host.busy &&
        (proDetail.nameBeingSaved == null || executionFailureSeq != proDetail.nameSaveFailureSeq)
    val confirmDeactivateService = service.feedback.confirmDeactivateId?.let { id ->
        data.services.find { it.id == id && it.active }
    }
    val confirmDeactivatePro = proDetail.confirmDeactivateId?.let { id ->
        data.professionals.find { it.id == id && it.active }
    }
    return BarbeariaDerivedState(
        executionFailureSeq = executionFailureSeq,
        executionSuccessSeq = executionSuccessSeq,
        editingService = editingService,
        hasUnsavedServiceChanges = hasUnsavedServiceChanges,
        hasUnsavedNewProChanges = hasUnsavedNewProChanges,
        hasUnsavedProDetail = hasUnsavedProDetail,
        waitingLoadedForSectionRequest = waitingLoadedForSectionRequest,
        clearForSectionRequest = clearForSectionRequest,
        activeSelectedProfessionalId = activeSelectedProfessionalId,
        selectedProfessional = selectedProfessional,
        detailActiveOnScreen = detailActiveOnScreen,
        detailBackBlocked = detailBackBlocked,
        confirmDeactivateService = confirmDeactivateService,
        confirmDeactivatePro = confirmDeactivatePro,
    )
}

@Composable
private fun BarbeariaSectionAndProEffects(
    ctx: BarbeariaScreenContext,
    sectionRequest: Int,
    service: BarbeariaServiceState,
    newPro: BarbeariaNewProState,
    proDetail: BarbeariaProDetailState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    val data = ctx.data
    val host = ctx.host
    val executionState = ctx.executionState
    val bottomBarBlocked = LocalBottomBarBlocked.current
    SideEffect { bottomBarBlocked?.value = derived.detailBackBlocked }
    DisposableEffect(bottomBarBlocked) { onDispose { bottomBarBlocked?.value = false } }
    // Mantém enabled durante host.busy e no quadro 0 pós-rotação (professionalsLoaded == false)
    // para que o Voltar não vaze para AppShell nem libere a barra inferior.
    BackHandler(enabled = derived.detailActiveOnScreen) {
        requestCloseProfessionalDetail(ctx, proDetail, nav, derived)
    }
    LaunchedEffect(sectionRequest, data.professionalsLoaded, data.servicesLoaded, derived.waitingLoadedForSectionRequest, host.busy) {
        if (sectionRequest > nav.handledSectionRequest && !derived.waitingLoadedForSectionRequest && !host.busy) {
            when {
                derived.hasUnsavedProDetail -> {
                    nav.handledSectionRequest = sectionRequest
                    nav.pendingSectionScrollOnDiscard = true
                    proDetail.confirmDiscard = true
                }
                derived.hasUnsavedServiceChanges -> {
                    nav.handledSectionRequest = sectionRequest
                    nav.pendingSectionScrollOnDiscard = true
                    service.feedback.confirmDiscard = true
                }
                derived.hasUnsavedNewProChanges -> {
                    nav.handledSectionRequest = sectionRequest
                    nav.pendingSectionScrollOnDiscard = true
                    newPro.confirmDiscard = true
                }
                else -> {
                    proDetail.close()
                    service.closeSheet()
                    newPro.closeSheet()
                    nav.pendingSectionScrollOnDiscard = false
                    nav.handledSectionRequest = sectionRequest
                    nav.pendingInitialScroll = true
                }
            }
        }
    }
    LaunchedEffect(data.professionalsLoaded, proDetail.selectedId, data.professionals) {
        if (data.professionalsLoaded && proDetail.selectedId != null && data.professionals.none { it.id == proDetail.selectedId }) {
            proDetail.selectedId = null
            proDetail.lastSavedName = null
            proDetail.nameBeingSaved = null
            proDetail.confirmDeactivateId = null
            proDetail.hasUnsavedSchedule = false
            proDetail.confirmDiscard = false
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    val selectedProfessional = derived.selectedProfessional
    LaunchedEffect(selectedProfessional?.id, selectedProfessional?.name) {
        val current = selectedProfessional ?: return@LaunchedEffect
        if (current.name == proDetail.nameBeingSaved) {
            proDetail.lastSavedName = current.name
            proDetail.nameBeingSaved = null
        } else if (proDetail.lastSavedName != current.name) {
            proDetail.editName = current.name
            proDetail.editNameError = null
            proDetail.lastSavedName = current.name
            proDetail.nameBeingSaved = null
        }
    }
    LaunchedEffect(
        data.professionalsLoaded,
        host.busy,
        executionState,
        proDetail.nameBeingSaved,
        proDetail.nameSaveFailureSeq,
        proDetail.nameSaveSuccessSeq,
        derived.executionFailureSeq,
        derived.executionSuccessSeq,
    ) {
        val pendingName = proDetail.nameBeingSaved ?: return@LaunchedEffect
        if (executionState == null) {
            if (!host.busy && derived.executionFailureSeq != proDetail.nameSaveFailureSeq) {
                proDetail.nameBeingSaved = null
            }
            return@LaunchedEffect
        }
        if (derived.executionFailureSeq < proDetail.nameSaveFailureSeq || derived.executionSuccessSeq < proDetail.nameSaveSuccessSeq) {
            proDetail.nameSaveFailureSeq = derived.executionFailureSeq
            proDetail.nameSaveSuccessSeq = derived.executionSuccessSeq
            if (!host.busy && !executionState.inFlight.get()) {
                proDetail.nameBeingSaved = null
            }
            return@LaunchedEffect
        }
        if (derived.executionSuccessSeq > proDetail.nameSaveSuccessSeq && derived.executionFailureSeq == proDetail.nameSaveFailureSeq) {
            if (!data.professionalsLoaded) return@LaunchedEffect
            proDetail.lastSavedName = pendingName
            proDetail.nameBeingSaved = null
            if (sanitizeCatalogName(proDetail.editName) == pendingName) {
                proDetail.editName = pendingName
            }
            return@LaunchedEffect
        }
        if (host.busy || executionState.inFlight.get()) return@LaunchedEffect
        proDetail.nameBeingSaved = null
    }
    LaunchedEffect(data.professionalsLoaded, proDetail.confirmDeactivateId, derived.confirmDeactivatePro) {
        if (data.professionalsLoaded && proDetail.confirmDeactivateId != null && derived.confirmDeactivatePro == null) {
            proDetail.confirmDeactivateId = null
        }
    }
}

@Composable
private fun BarbeariaSheetEffects(
    ctx: BarbeariaScreenContext,
    pendingNotificationNavigationNow: State<Boolean>,
    service: BarbeariaServiceState,
    newPro: BarbeariaNewProState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    val dao = ctx.db.dao()
    val data = ctx.data
    val host = ctx.host
    val executionStateNow by rememberUpdatedState(ctx.executionState)
    LaunchedEffect(data.servicesLoaded, service.draft.sheetOpen, service.draft.editingId, derived.editingService) {
        if (data.servicesLoaded && service.draft.sheetOpen && service.draft.editingId != null && derived.editingService == null) {
            service.closeSheet()
            service.draft.editingId = null
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    LaunchedEffect(data.servicesLoaded, service.draft.sheetOpen, host.busy, service.save.savingId, data.services) {
        val pendingId = service.save.savingId ?: return@LaunchedEffect
        if (!data.servicesLoaded || !service.draft.sheetOpen || host.busy) return@LaunchedEffect
        val arrived = data.services.find { it.id == pendingId } ?: return@LaunchedEffect
        val matches = service.save.savingIsNew || (
            arrived.name == service.save.savingName &&
                arrived.durationMinutes == service.save.savingDuration &&
                arrived.priceCents == service.save.savingPrice
            )
        if (matches) {
            service.resetAfterSave()
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    LaunchedEffect(data.professionalsLoaded, newPro.sheetOpen, host.busy, newPro.savingId, data.professionals) {
        val pendingId = newPro.savingId ?: return@LaunchedEffect
        if (!data.professionalsLoaded || !newPro.sheetOpen || host.busy) return@LaunchedEffect
        if (data.professionals.any { it.id == pendingId }) {
            newPro.resetAfterSave()
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    LaunchedEffect(
        data.servicesLoaded,
        host.busy,
        service.save.savingInFlight,
        service.save.savingUnchangedClose,
        service.save.savingFailureSeq,
        derived.executionFailureSeq,
    ) {
        if (!service.save.savingInFlight || host.busy) return@LaunchedEffect
        if (service.draft.editingId != null && !data.servicesLoaded) return@LaunchedEffect
        if (derived.executionFailureSeq < service.save.savingFailureSeq) {
            // O Android matou o app e o contador recomeçou: ainda não se sabe se gravou, quem responde é o banco.
            service.save.savingFailureSeq = derived.executionFailureSeq
        } else if (derived.executionFailureSeq != service.save.savingFailureSeq) {
            val pendingId = service.save.savingId
            // Mudar o preço com horários futuros também lança FeedbackNotice mesmo tendo gravado:
            // se o dado já está no banco, a folha vai fechar e o aviso fica no host, não dentro dela.
            val committed = if (pendingId != null) {
                try {
                    withContext(Dispatchers.IO) {
                        val stored = dao.service(pendingId)
                        stored != null && (
                            service.save.savingIsNew || (
                                stored.name == service.save.savingName &&
                                    stored.durationMinutes == service.save.savingDuration &&
                                    stored.priceCents == service.save.savingPrice
                                )
                            )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
            service.save.savingInFlight = false
            if (!committed) {
                service.save.savingId = null
                service.save.savingUnchangedClose = false
                if (service.draft.sheetOpen && (service.draft.editingId == null || derived.editingService != null) &&
                    !derived.clearForSectionRequest && !pendingNotificationNavigationNow.value
                ) {
                    executionStateNow?.claimFailure()?.let {
                        service.feedback.sheetNotice = null
                        service.feedback.sheetError = it
                    }
                }
            }
        } else if (service.save.savingUnchangedClose) {
            service.resetAfterSave()
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    LaunchedEffect(data.servicesLoaded, host.busy, service.save.togglingId, service.save.togglingFailureSeq, derived.executionFailureSeq) {
        val pendingId = service.save.togglingId ?: return@LaunchedEffect
        if (!data.servicesLoaded || host.busy) return@LaunchedEffect
        if (derived.executionFailureSeq < service.save.togglingFailureSeq) {
            service.save.togglingFailureSeq = derived.executionFailureSeq
        } else if (derived.executionFailureSeq != service.save.togglingFailureSeq) {
            service.save.togglingId = null
            if (service.draft.sheetOpen && derived.editingService?.id == pendingId &&
                !derived.clearForSectionRequest && !pendingNotificationNavigationNow.value
            ) {
                executionStateNow?.claimFailure()?.let { message ->
                    val isActiveNotice = message.startsWith(SERVICE_ACTIVE_UPDATED_MESSAGE) ||
                        message.startsWith(SERVICE_ACTIVATED_PENDING_MESSAGE) ||
                        message.startsWith(SERVICE_DEACTIVATED_PENDING_MESSAGE)
                    if (isActiveNotice) {
                        service.feedback.sheetError = null
                        service.feedback.sheetNotice = message
                    } else {
                        service.feedback.sheetNotice = null
                        service.feedback.sheetError = message
                    }
                }
            }
        }
    }
    LaunchedEffect(host.busy, newPro.savingId, newPro.savingFailureSeq, derived.executionFailureSeq) {
        if (newPro.savingId == null || host.busy) return@LaunchedEffect
        if (derived.executionFailureSeq < newPro.savingFailureSeq) {
            // O Android matou o app e o contador recomeçou: ainda não se sabe se gravou, quem responde é o banco.
            newPro.savingFailureSeq = derived.executionFailureSeq
        } else if (derived.executionFailureSeq != newPro.savingFailureSeq) {
            newPro.savingId = null
            if (newPro.sheetOpen && !derived.clearForSectionRequest && !pendingNotificationNavigationNow.value) {
                executionStateNow?.claimFailure()?.let { newPro.saveError = it }
            }
        }
    }
    LaunchedEffect(data.servicesLoaded, service.feedback.confirmDeactivateId, derived.confirmDeactivateService) {
        if (data.servicesLoaded && service.feedback.confirmDeactivateId != null && derived.confirmDeactivateService == null) {
            service.feedback.confirmDeactivateId = null
        }
    }
}

private fun saveServiceActiveAction(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    service: BarbeariaServiceState,
    targetId: String,
    active: Boolean,
    force: Boolean,
) {
    if (ctx.host.busy || ctx.executionState?.inFlight?.get() == true) return
    service.feedback.sheetError = null
    service.feedback.sheetNotice = null
    service.save.savingInFlight = false
    service.save.savingUnchangedClose = false
    val draftEditingId = service.draft.editingId
    val draftName = service.draft.name
    val draftDuration = service.draft.duration
    val draftPrice = service.draft.price
    service.save.togglingFailureSeq = ctx.executionState?.failureSeq ?: 0
    service.save.togglingId = targetId
    ctx.host.execute {
        var rotationNotice: String? = null
        val result = runInsideOverlay(
            isActive = isOverlayActive,
            shouldShowInHost = { pendingNotificationNavigationNow.value || ctx.executionState?.pendingNotificationNavigation == true },
            onError = {
                service.save.togglingId = null
                service.feedback.sheetNotice = null
                service.feedback.sheetError = it
            },
        ) {
            when (
                val update = setServiceActiveCheckingConflicts(
                    db = ctx.db,
                    serviceId = targetId,
                    active = active,
                    nowEpochMs = barbeariaNowEpochMs(),
                    force = force,
                )
            ) {
                is ActiveUpdateResult.NeedsConfirmation -> {
                    askOnScreen(isActive = isOverlayActive) {
                        service.save.togglingId = null
                        service.feedback.confirmDeactivateId = targetId
                        service.feedback.confirmDeactivateCount = update.futureCount
                    }
                    ""
                }
                is ActiveUpdateResult.Saved -> {
                    val saved = update.service
                    val updatedOnScreen = updateScreenAfterSave(isActive = isOverlayActive) {
                        service.save.togglingId = null
                        service.feedback.sheetError = null
                        val hasPendingEdits = saved != null &&
                            service.draft.editingId == targetId &&
                            hasUnsavedServiceEdits(saved, service.draft.name, service.draft.duration, service.draft.price)
                        val baseNotice = when {
                            !hasPendingEdits -> SERVICE_ACTIVE_UPDATED_MESSAGE
                            active -> SERVICE_ACTIVATED_PENDING_MESSAGE
                            else -> SERVICE_DEACTIVATED_PENDING_MESSAGE
                        }
                        service.feedback.sheetNotice = update.bookingGapWarning?.let { "$baseNotice $it" } ?: baseNotice
                    }
                    if (!updatedOnScreen) {
                        val hasPendingEdits = saved != null &&
                            draftEditingId == targetId &&
                            hasUnsavedServiceEdits(saved, draftName, draftDuration, draftPrice)
                        val baseNotice = when {
                            !hasPendingEdits -> SERVICE_ACTIVE_UPDATED_MESSAGE
                            active -> SERVICE_ACTIVATED_PENDING_MESSAGE
                            else -> SERVICE_DEACTIVATED_PENDING_MESSAGE
                        }
                        rotationNotice = update.bookingGapWarning?.let { "$baseNotice $it" } ?: baseNotice
                    }
                    ""
                }
            }
        }
        // Depois do giro a folha reabre; segue como FeedbackNotice para ela recolher via claimFailure.
        rotationNotice?.let { throw FeedbackNotice(it) }
        result
    }
}

private fun saveProfessionalActiveAction(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    proDetail: BarbeariaProDetailState,
    targetId: String,
    active: Boolean,
    force: Boolean,
) {
    ctx.host.execute {
        when (
            val result = setProfessionalActiveCheckingConflicts(
                db = ctx.db,
                professionalId = targetId,
                active = active,
                nowEpochMs = barbeariaNowEpochMs(),
                force = force,
            )
        ) {
            is ActiveUpdateResult.NeedsConfirmation -> {
                askOnScreen(isActive = isOverlayActive) {
                    proDetail.confirmDeactivateId = targetId
                    proDetail.confirmDeactivateCount = result.futureCount
                }
                ""
            }
            is ActiveUpdateResult.Saved ->
                result.bookingGapWarning?.let { "$PROFESSIONAL_ACTIVE_UPDATED_MESSAGE $it" }
                    ?: PROFESSIONAL_ACTIVE_UPDATED_MESSAGE
        }
    }
}

private fun saveProfessionalNameAction(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    proDetail: BarbeariaProDetailState,
    selectedProfessional: ProfessionalEntity,
): Boolean {
    val dao = ctx.db.dao()
    val trimmed = sanitizeCatalogName(proDetail.editName)
    val error = when {
        trimmed.isEmpty() -> PROFESSIONAL_NAME_REQUIRED_MESSAGE
        hasDuplicateProfessionalName(trimmed, ctx.data.professionals, excludingId = selectedProfessional.id) ->
            DUPLICATE_PROFESSIONAL_NAME_MESSAGE
        else -> null
    }
    proDetail.editNameError = error
    if (error == null && !ctx.host.busy && ctx.executionState?.inFlight?.get() != true) {
        val targetId = selectedProfessional.id
        proDetail.nameBeingSaved = trimmed
        proDetail.nameSaveFailureSeq = ctx.executionState?.failureSeq ?: 0
        proDetail.nameSaveSuccessSeq = ctx.executionState?.successSeq ?: 0
        ctx.host.execute {
            try {
                // Sobrevive ao giro enquanto grava; na tela recriada, nameBeingSaved preserva o que foi digitado depois.
                finishDespiteRotation {
                    ctx.db.withTransaction {
                        val latest = dao.professional(targetId)
                            ?: throw FeedbackNotice(PROFESSIONAL_DELETED_ERROR_MESSAGE)
                        if (hasDuplicateProfessionalName(trimmed, dao.professionals().first(), excludingId = targetId)) {
                            throw FeedbackNotice(DUPLICATE_PROFESSIONAL_NAME_MESSAGE)
                        }
                        dao.saveProfessional(latest.copy(name = trimmed))
                    }
                    ctx.executionState?.markCommitted()
                }
            } catch (error: Exception) {
                if (error !is CancellationException) {
                    updateScreenAfterSave(isActive = isOverlayActive) {
                        if (proDetail.selectedId == targetId && proDetail.nameBeingSaved == trimmed) {
                            proDetail.nameBeingSaved = null
                        }
                    }
                }
                throw error
            }
            updateScreenAfterSave(isActive = isOverlayActive) {
                if (proDetail.selectedId == targetId) {
                    proDetail.lastSavedName = trimmed
                    proDetail.nameBeingSaved = null
                    if (sanitizeCatalogName(proDetail.editName) == trimmed) {
                        proDetail.editName = trimmed
                    }
                }
            }
            "Profissional salvo."
        }
        return true
    }
    return false
}

private fun submitServiceFormAction(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    service: BarbeariaServiceState,
): String? {
    if (ctx.host.busy || ctx.executionState?.inFlight?.get() == true) return null
    val dao = ctx.db.dao()
    val trimmedName = sanitizeCatalogName(service.draft.name)
    val parsedDuration = parseDurationMinutes(service.draft.duration)
    val parsedCents = parsePriceCents(service.draft.price)
    val nameError = when {
        trimmedName.isEmpty() -> SERVICE_NAME_REQUIRED_MESSAGE
        hasDuplicateServiceName(trimmedName, ctx.data.services, excludingId = service.draft.editingId) ->
            DUPLICATE_SERVICE_NAME_MESSAGE
        else -> null
    }
    val priceError = servicePriceErrorMessage(service.draft.price)
    service.feedback.nameError = nameError
    service.feedback.durationError = parsedDuration == null
    service.feedback.priceError = priceError
    service.feedback.sheetError = null
    service.feedback.sheetNotice = null
    if (nameError == null && parsedDuration != null && parsedCents != null && priceError == null) {
        val existingId = service.draft.editingId
        val targetId = existingId ?: UUID.randomUUID().toString()
        val currentService = existingId?.let { id -> ctx.data.services.find { it.id == id } }
        val tracksPostRotationClose = existingId == null ||
            currentService == null ||
            currentService.name != trimmedName ||
            currentService.durationMinutes != parsedDuration ||
            currentService.priceCents != parsedCents
        if (tracksPostRotationClose) {
            service.save.savingId = targetId
            service.save.savingIsNew = existingId == null
            service.save.savingName = trimmedName
            service.save.savingDuration = parsedDuration
            service.save.savingPrice = parsedCents
            service.save.savingUnchangedClose = false
        } else {
            service.save.savingId = null
            service.save.savingUnchangedClose = true
        }
        service.save.togglingId = null
        service.save.savingFailureSeq = ctx.executionState?.failureSeq ?: 0
        service.save.savingInFlight = true
        ctx.host.execute {
            var priceChangeNotice: String? = null
            val result = runInsideOverlay(
                isActive = isOverlayActive,
                shouldShowInHost = { pendingNotificationNavigationNow.value || ctx.executionState?.pendingNotificationNavigation == true },
                onError = {
                    service.save.savingInFlight = false
                    service.save.savingUnchangedClose = false
                    service.save.savingId = null
                    service.feedback.sheetNotice = null
                    service.feedback.sheetError = it
                },
            ) {
                // Sobrevive ao giro enquanto grava; na tela recriada, savingId fecha a folha quando o serviço chegar.
                val futureCount = finishDespiteRotation {
                    ctx.db.withTransaction {
                        // Editar não pode reativar um serviço que o dono desativou nem recriar um já apagado.
                        val previous = existingId?.let { dao.service(it) }
                        if (existingId != null && previous == null) {
                            throw FeedbackNotice(SERVICE_DELETED_ERROR_MESSAGE)
                        }
                        if (hasDuplicateServiceName(trimmedName, dao.services().first(), excludingId = existingId)) {
                            throw FeedbackNotice(DUPLICATE_SERVICE_NAME_MESSAGE)
                        }
                        val active = previous?.active ?: true
                        // Sem exigir preço anterior > 0: em 35 → 0 → 40 os horários guardados a 35 continuam a 35 e o aviso vale.
                        val nowEpochMs = barbeariaNowEpochMs()
                        val frozenCount = if (previous != null && previous.priceCents != parsedCents) {
                            countFutureFrozenPriceAppointmentsForService(
                                serviceId = targetId,
                                appointments = dao.confirmedAppointmentsOverlapping(nowEpochMs, Long.MAX_VALUE),
                                nowEpochMs = nowEpochMs,
                                newPriceCents = parsedCents,
                            )
                        } else {
                            0
                        }
                        dao.saveService(ServiceEntity(targetId, trimmedName, parsedDuration, parsedCents, active))
                        frozenCount
                    }
                }
                if (futureCount > 0) {
                    priceChangeNotice = servicePriceChangedWithFutureAppointmentsMessage(futureCount)
                }
                updateScreenAfterSave(isActive = isOverlayActive) {
                    service.resetAfterSave()
                }
                "Serviço salvo."
            }
            priceChangeNotice?.let { throw FeedbackNotice(it) }
            result
        }
        return null
    }
    return when {
        nameError != null -> "nome"
        parsedDuration == null -> "duracao"
        else -> "preco"
    }
}

private fun submitNewProfessionalAction(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    newPro: BarbeariaNewProState,
): Boolean {
    if (ctx.host.busy || ctx.executionState?.inFlight?.get() == true) return true
    val dao = ctx.db.dao()
    val trimmed = sanitizeCatalogName(newPro.name)
    val error = when {
        trimmed.isEmpty() -> PROFESSIONAL_NAME_REQUIRED_MESSAGE
        hasDuplicateProfessionalName(trimmed, ctx.data.professionals) ->
            DUPLICATE_PROFESSIONAL_NAME_MESSAGE
        else -> null
    }
    newPro.nameError = error
    newPro.saveError = null
    if (error == null) {
        val targetId = UUID.randomUUID().toString()
        newPro.savingFailureSeq = ctx.executionState?.failureSeq ?: 0
        newPro.savingId = targetId
        ctx.host.execute {
            runInsideOverlay(
                isActive = isOverlayActive,
                shouldShowInHost = { pendingNotificationNavigationNow.value || ctx.executionState?.pendingNotificationNavigation == true },
                onError = {
                    newPro.savingId = null
                    newPro.saveError = it
                },
            ) {
                // Sobrevive ao giro enquanto grava; na tela recriada, savingId fecha a folha quando o profissional chegar.
                finishDespiteRotation {
                    ctx.db.withTransaction {
                        if (hasDuplicateProfessionalName(trimmed, dao.professionals().first())) {
                            throw FeedbackNotice(DUPLICATE_PROFESSIONAL_NAME_MESSAGE)
                        }
                        dao.saveProfessional(ProfessionalEntity(targetId, trimmed, active = true))
                    }
                }
                updateScreenAfterSave(isActive = isOverlayActive) {
                    newPro.resetAfterSave()
                }
                "Profissional salvo. Toque nele para configurar o expediente."
            }
        }
        return true
    }
    return false
}

private fun requestCloseProfessionalDetail(
    ctx: BarbeariaScreenContext,
    proDetail: BarbeariaProDetailState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    // Permite sair/perguntar descarte durante gravação do nome (nameBeingSaved),
    // mas bloqueia durante outras ações busy para não engolir confirmações NeedsConfirmation.
    if (derived.detailBackBlocked) return
    if (derived.hasUnsavedProDetail) {
        proDetail.confirmDiscard = true
    } else {
        proDetail.close()
        nav.pendingSectionScrollOnDiscard = false
    }
}

@Composable
private fun BarbeariaProfessionalDetailHost(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    proDetail: BarbeariaProDetailState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    val selectedProfessional = derived.selectedProfessional ?: return
    ProfessionalDetailView(
        db = ctx.db,
        data = ctx.data,
        host = ctx.host,
        professional = selectedProfessional,
        editName = proDetail.editName,
        nameError = proDetail.editNameError,
        onNameChange = {
            proDetail.editName = limitCatalogName(it)
            if (proDetail.editNameError != null) proDetail.editNameError = null
        },
        onSaveName = {
            saveProfessionalNameAction(ctx, isOverlayActive, proDetail, selectedProfessional)
        },
        onToggleActive = { active ->
            saveProfessionalActiveAction(ctx, isOverlayActive, proDetail, selectedProfessional.id, active = active, force = active)
        },
        onUnsavedScheduleChange = { dirty ->
            if (proDetail.hasUnsavedSchedule != dirty) proDetail.hasUnsavedSchedule = dirty
        },
        onBack = { requestCloseProfessionalDetail(ctx, proDetail, nav, derived) },
    )
}

@Composable
private fun BarbeariaMainListContent(
    ctx: BarbeariaScreenContext,
    section: BarbeariaSection,
    scroll: ScrollState,
    equipeTop: MutableIntState,
    equipeTopServicesCount: MutableIntState,
    permitirEncaixeControl: Pair<Boolean, (Boolean) -> Unit>,
    service: BarbeariaServiceState,
    newPro: BarbeariaNewProState,
    proDetail: BarbeariaProDetailState,
    nav: BarbeariaNavState,
) {
    val data = ctx.data
    val host = ctx.host
    val (permitirEncaixe, setPermitirEncaixe) = permitirEncaixeControl
    LaunchedEffect(
        nav.pendingInitialScroll,
        section,
        equipeTop.intValue,
        equipeTopServicesCount.intValue,
        data.services.size,
        data.servicesLoaded,
    ) {
        if (!nav.pendingInitialScroll) return@LaunchedEffect
        when (section) {
            BarbeariaSection.SERVICOS -> {
                scroll.scrollTo(0)
                nav.pendingInitialScroll = false
            }
            BarbeariaSection.EQUIPE -> {
                if (data.servicesLoaded && equipeTop.intValue >= 0 && equipeTopServicesCount.intValue == data.services.size) {
                    scroll.scrollTo(equipeTop.intValue)
                    nav.pendingInitialScroll = false
                }
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scroll)
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        TabHeader(
            overline = "Serviços e equipe",
            title = "Barbearia",
            onOpenInstalacao = host::openInstalacao,
        )

        // TabHeader tem bottom = 8.dp e SectionHeader tem top = 16.dp (total 24.dp) e bottom = 8.dp até o cartão.
        SectionHeader(
            title = "Serviços",
            actionLabel = "+ Adicionar",
            enabled = !host.busy,
            onAction = { service.openForCreate() },
        )

        if (data.services.isEmpty()) {
            if (data.servicesLoaded) {
                EmptySectionCard(
                    message = "Nenhum serviço cadastrado ainda. Toque em + Adicionar para começar.",
                )
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    data.services.forEachIndexed { index, item ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            )
                        }
                        ServiceRow(
                            service = item,
                            enabled = !host.busy,
                            onClick = { service.openForEdit(item) },
                        )
                    }
                }
            }
        }

        // 8.dp + 16.dp de top interno do SectionHeader = 24.dp entre seções.
        Spacer(Modifier.height(8.dp))

        SectionHeader(
            title = "Equipe",
            actionLabel = "+ Adicionar",
            enabled = !host.busy,
            onAction = { newPro.openForCreate() },
            modifier = Modifier.onGloballyPositioned {
                equipeTop.intValue = it.positionInParent().y.toInt()
                equipeTopServicesCount.intValue = data.services.size
            },
        )

        if (data.professionals.isEmpty()) {
            if (data.professionalsLoaded) {
                EmptySectionCard(
                    message = "Nenhum profissional cadastrado ainda. Toque em + Adicionar para começar.",
                )
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    data.professionals.forEachIndexed { index, person ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 72.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            )
                        }
                        val scheduleSummary = remember(person.id, data.workingHours) {
                            formatWorkingHoursSummary(person.id, data.workingHours)
                        }
                        ProfessionalRow(
                            professional = person,
                            scheduleSummary = scheduleSummary,
                            enabled = !host.busy,
                            onClick = { proDetail.openFor(person) },
                        )
                    }
                }
            }
        }

        // 24.dp entre o cartão Equipe e a caixa de dica (telas-medidas.md: 584 - 560).
        Spacer(Modifier.height(24.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                text = "Toque em um profissional para mudar os dias, os horários e as folgas dele.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }

        Spacer(Modifier.height(24.dp))

        Text(
            text = "Agenda",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )

        Spacer(Modifier.height(8.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(
                        value = permitirEncaixe,
                        role = Role.Switch,
                        onValueChange = setPermitirEncaixe,
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Permitir encaixe",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Deixa marcar em qualquer horário livre, fora da grade do robô.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = permitirEncaixe,
                    onCheckedChange = null,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BarbeariaServiceEditorSheet(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    service: BarbeariaServiceState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    val executionStateNowState = rememberUpdatedState(ctx.executionState)
    val busyNowState = rememberUpdatedState(ctx.host.busy)
    val hasUnsavedServiceNowState = rememberUpdatedState(derived.hasUnsavedServiceChanges)
    val closeSheet = {
        if (canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true)) {
            service.closeSheet()
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    val requestCloseSheet = {
        if (canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true)) {
            if (hasUnsavedServiceNowState.value) {
                service.feedback.confirmDiscard = true
            } else {
                closeSheet()
            }
        }
    }
    // confirmValueChange vai em rememberSaveable(inputs[1]) na Material3 1.3.1: captura apenas holders @Stable criados em remember(...).
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            when {
                target != SheetValue.Hidden -> true
                !canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true) -> false
                hasUnsavedServiceNowState.value -> {
                    service.feedback.confirmDiscard = true
                    false
                }
                else -> true
            }
        },
    )
    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = canDismissBarbeariaSheet(ctx.host.busy),
        onFechar = closeSheet,
        podeFecharAoVivo = { canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true) },
    )
    ModalBottomSheet(
        onDismissRequest = fechamento.aoDispensar,
        sheetState = sheetState,
        properties = FolhaSemVoltarProprio,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        VoltarDaFolha(
            fechamento = fechamento,
            passoAnterior = if (derived.hasUnsavedServiceChanges) {
                { service.feedback.confirmDiscard = true }
            } else {
                null
            },
        )
        BarbeariaServiceFormBody(
            ctx,
            isOverlayActive,
            pendingNotificationNavigationNow,
            service,
            derived.editingService,
            requestCloseSheet,
        )
    }
}

@Composable
private fun BarbeariaServiceFormBody(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    service: BarbeariaServiceState,
    editingService: ServiceEntity?,
    onRequestClose: () -> Unit,
) {
    val serviceScroll = rememberScrollState()
    val serviceErrorScroll = rememberRolagemDeErro(serviceScroll)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .areaDeErro(serviceErrorScroll)
            .verticalScroll(serviceScroll)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = if (service.draft.editingId == null) "Novo serviço" else "Editar serviço",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )

        // readOnly (e não enabled = false) trava edição durante a gravação sem tirar o foco nem piscar cor.
        OutlinedTextField(
            value = service.draft.name,
            onValueChange = {
                service.clearTrackingAndMessages()
                service.draft.name = limitCatalogName(it)
                if (service.feedback.nameError != null) service.feedback.nameError = null
            },
            readOnly = ctx.host.busy,
            label = { Text("Nome do serviço") },
            singleLine = true,
            isError = service.feedback.nameError != null,
            supportingText = service.feedback.nameError?.let { message ->
                {
                    Text(
                        text = message,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().campoDeErro(serviceErrorScroll, "nome"),
        )

        OutlinedTextField(
            value = service.draft.duration,
            onValueChange = {
                service.clearTrackingAndMessages()
                service.draft.duration = it
                if (service.feedback.durationError && parseDurationMinutes(it) != null) {
                    service.feedback.durationError = false
                }
            },
            readOnly = ctx.host.busy,
            label = { Text("Duração em minutos") },
            singleLine = true,
            isError = service.feedback.durationError,
            supportingText = if (service.feedback.durationError) {
                {
                    Text(
                        text = "Informe um valor entre 1 e 1440 minutos.",
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            } else null,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().campoDeErro(serviceErrorScroll, "duracao"),
        )

        OutlinedTextField(
            value = service.draft.price,
            onValueChange = {
                service.clearTrackingAndMessages()
                service.draft.price = it
                if (service.feedback.priceError != null) {
                    service.feedback.priceError = servicePriceErrorMessage(it)
                }
            },
            readOnly = ctx.host.busy,
            label = { Text("Preço em reais") },
            prefix = { Text("R$ ") },
            singleLine = true,
            isError = service.feedback.priceError != null,
            supportingText = service.feedback.priceError?.let { message ->
                {
                    Text(
                        text = message,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth().campoDeErro(serviceErrorScroll, "preco"),
        )

        if (editingService != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(
                        value = editingService.active,
                        enabled = !ctx.host.busy,
                        role = Role.Switch,
                        onValueChange = { active ->
                            saveServiceActiveAction(
                                ctx,
                                isOverlayActive,
                                pendingNotificationNavigationNow,
                                service,
                                editingService.id,
                                active = active,
                                force = active,
                            )
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Serviço ativo",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (editingService.active) {
                            "Aparece para novos agendamentos."
                        } else {
                            "Desativado para novos agendamentos. Os já marcados continuam valendo."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = editingService.active,
                    enabled = !ctx.host.busy,
                    onCheckedChange = null,
                )
            }
        }

        val sheetError = service.feedback.sheetError?.takeIf { it.isNotBlank() }
        val sheetNotice = service.feedback.sheetNotice?.takeIf { it.isNotBlank() }
        if (sheetError != null) {
            Text(
                text = sheetError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        } else if (sheetNotice != null) {
            Text(
                text = sheetNotice,
                style = MaterialTheme.typography.bodySmall,
                color = BarberColors.OkText,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        Button(
            enabled = !ctx.host.busy,
            onClick = {
                submitServiceFormAction(ctx, isOverlayActive, pendingNotificationNavigationNow, service)
                    ?.let { serviceErrorScroll.mostrar(it) }
            },
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(
                text = if (service.draft.editingId == null) "Adicionar serviço" else "Salvar serviço",
                style = MaterialTheme.typography.titleMedium,
            )
        }

        TextButton(
            enabled = !ctx.host.busy,
            onClick = onRequestClose,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text("Cancelar", style = MaterialTheme.typography.labelLarge)
        }

        Spacer(Modifier.height(8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BarbeariaNewProfessionalSheet(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    newPro: BarbeariaNewProState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    val executionStateNowState = rememberUpdatedState(ctx.executionState)
    val busyNowState = rememberUpdatedState(ctx.host.busy)
    val hasUnsavedNewProNowState = rememberUpdatedState(derived.hasUnsavedNewProChanges)
    val closeSheet = {
        if (canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true)) {
            newPro.closeSheet()
            nav.pendingSectionScrollOnDiscard = false
        }
    }
    val requestCloseSheet = {
        if (canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true)) {
            if (hasUnsavedNewProNowState.value) {
                newPro.confirmDiscard = true
            } else {
                closeSheet()
            }
        }
    }
    // confirmValueChange vai em rememberSaveable(inputs[1]) na Material3 1.3.1: captura apenas holders @Stable criados em remember(...).
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            when {
                target != SheetValue.Hidden -> true
                !canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true) -> false
                hasUnsavedNewProNowState.value -> {
                    newPro.confirmDiscard = true
                    false
                }
                else -> true
            }
        },
    )
    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = canDismissBarbeariaSheet(ctx.host.busy),
        onFechar = closeSheet,
        podeFecharAoVivo = { canDismissBarbeariaSheet(busyNowState.value || executionStateNowState.value?.busy == true) },
    )
    ModalBottomSheet(
        onDismissRequest = fechamento.aoDispensar,
        sheetState = sheetState,
        properties = FolhaSemVoltarProprio,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        VoltarDaFolha(
            fechamento = fechamento,
            passoAnterior = if (derived.hasUnsavedNewProChanges) {
                { newPro.confirmDiscard = true }
            } else {
                null
            },
        )
        BarbeariaNewProFormBody(
            ctx,
            isOverlayActive,
            pendingNotificationNavigationNow,
            newPro,
            requestCloseSheet,
        )
    }
}

@Composable
private fun BarbeariaNewProFormBody(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    newPro: BarbeariaNewProState,
    onRequestClose: () -> Unit,
) {
    val newProScroll = rememberScrollState()
    val newProErrorScroll = rememberRolagemDeErro(newProScroll)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .areaDeErro(newProErrorScroll)
            .verticalScroll(newProScroll)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Novo profissional",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )

        OutlinedTextField(
            value = newPro.name,
            onValueChange = {
                newPro.savingId = null
                newPro.name = limitCatalogName(it)
                if (newPro.nameError != null) newPro.nameError = null
                newPro.saveError = null
            },
            readOnly = ctx.host.busy,
            label = { Text("Nome do profissional") },
            singleLine = true,
            isError = newPro.nameError != null,
            supportingText = newPro.nameError?.let { message ->
                {
                    Text(
                        text = message,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth().campoDeErro(newProErrorScroll, "nome"),
        )

        newPro.saveError?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }

        Button(
            enabled = !ctx.host.busy,
            onClick = {
                if (!submitNewProfessionalAction(ctx, isOverlayActive, pendingNotificationNavigationNow, newPro)) {
                    newProErrorScroll.mostrar("nome")
                }
            },
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text("Adicionar profissional", style = MaterialTheme.typography.titleMedium)
        }

        TextButton(
            enabled = !ctx.host.busy,
            onClick = onRequestClose,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text("Cancelar", style = MaterialTheme.typography.labelLarge)
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BarbeariaConfirmationDialogs(
    ctx: BarbeariaScreenContext,
    isOverlayActive: () -> Boolean,
    pendingNotificationNavigationNow: State<Boolean>,
    service: BarbeariaServiceState,
    newPro: BarbeariaNewProState,
    proDetail: BarbeariaProDetailState,
    nav: BarbeariaNavState,
    derived: BarbeariaDerivedState,
) {
    val confirmDeactivateService = derived.confirmDeactivateService
    if (confirmDeactivateService != null && service.draft.sheetOpen && !derived.clearForSectionRequest) {
        AlertDialog(
            onDismissRequest = { service.feedback.confirmDeactivateId = null },
            title = { BarbeariaDialogTitleText("Desativar serviço?") },
            text = {
                Text(
                    text = deactivateWithFutureAppointmentsMessage(
                        name = confirmDeactivateService.name,
                        futureCount = service.feedback.confirmDeactivateCount,
                    ),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !ctx.host.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        service.feedback.confirmDeactivateId = null
                        saveServiceActiveAction(
                            ctx,
                            isOverlayActive,
                            pendingNotificationNavigationNow,
                            service,
                            confirmDeactivateService.id,
                            active = false,
                            force = true,
                        )
                    },
                ) {
                    BarbeariaDialogButtonText("Desativar")
                }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { service.feedback.confirmDeactivateId = null },
                ) {
                    BarbeariaDialogButtonText("Cancelar")
                }
            },
        )
    }

    val confirmDeactivatePro = derived.confirmDeactivatePro
    if (confirmDeactivatePro != null && derived.selectedProfessional?.id == confirmDeactivatePro.id && !derived.clearForSectionRequest) {
        AlertDialog(
            onDismissRequest = { proDetail.confirmDeactivateId = null },
            title = { BarbeariaDialogTitleText("Desativar profissional?") },
            text = {
                Text(
                    text = deactivateWithFutureAppointmentsMessage(
                        name = confirmDeactivatePro.name,
                        futureCount = proDetail.confirmDeactivateCount,
                    ),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !ctx.host.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        proDetail.confirmDeactivateId = null
                        saveProfessionalActiveAction(
                            ctx,
                            isOverlayActive,
                            proDetail,
                            confirmDeactivatePro.id,
                            active = false,
                            force = true,
                        )
                    },
                ) {
                    BarbeariaDialogButtonText("Desativar")
                }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { proDetail.confirmDeactivateId = null },
                ) {
                    BarbeariaDialogButtonText("Cancelar")
                }
            },
        )
    }

    if (service.feedback.confirmDiscard && service.draft.sheetOpen && !derived.clearForSectionRequest) {
        ConfirmDiscardChangesDialog(
            busy = ctx.host.busy,
            onContinueEditing = {
                service.feedback.confirmDiscard = false
                nav.pendingSectionScrollOnDiscard = false
            },
            onDiscard = {
                if (canDismissBarbeariaSheet(ctx.host.busy)) {
                    val shouldScroll = nav.pendingSectionScrollOnDiscard
                    nav.pendingSectionScrollOnDiscard = false
                    service.closeSheet()
                    if (shouldScroll) {
                        nav.pendingInitialScroll = true
                    }
                }
            },
        )
    }

    if (newPro.confirmDiscard && newPro.sheetOpen && !derived.clearForSectionRequest) {
        ConfirmDiscardChangesDialog(
            busy = ctx.host.busy,
            onContinueEditing = {
                newPro.confirmDiscard = false
                nav.pendingSectionScrollOnDiscard = false
            },
            onDiscard = {
                if (canDismissBarbeariaSheet(ctx.host.busy)) {
                    val shouldScroll = nav.pendingSectionScrollOnDiscard
                    nav.pendingSectionScrollOnDiscard = false
                    newPro.closeSheet()
                    if (shouldScroll) {
                        nav.pendingInitialScroll = true
                    }
                }
            },
        )
    }

    if (proDetail.confirmDiscard && derived.selectedProfessional != null && !derived.clearForSectionRequest) {
        ConfirmDiscardChangesDialog(
            busy = ctx.host.busy,
            onContinueEditing = {
                proDetail.confirmDiscard = false
                nav.pendingSectionScrollOnDiscard = false
            },
            onDiscard = {
                if (!ctx.host.busy) {
                    val shouldScroll = nav.pendingSectionScrollOnDiscard
                    nav.pendingSectionScrollOnDiscard = false
                    proDetail.close()
                    if (shouldScroll) {
                        nav.pendingInitialScroll = true
                    }
                }
            },
        )
    }
}

@Composable
private fun ConfirmDiscardChangesDialog(
    busy: Boolean,
    onContinueEditing: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onContinueEditing,
        title = { BarbeariaDialogTitleText("Sair sem salvar?") },
        text = {
            Text(
                text = "Você fez alterações que ainda não foram salvas. Se sair agora, elas serão perdidas.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = onDiscard,
            ) {
                BarbeariaDialogButtonText("Sair sem salvar")
            }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = onContinueEditing,
            ) {
                BarbeariaDialogButtonText("Continuar editando")
            }
        },
    )
}

@Composable
private fun BarbeariaDialogTitleText(
    text: String,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val baseStyle = LocalTextStyle.current
        val availablePx = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
        val fittedStyle = remember(text, baseStyle, availablePx, density, measurer) {
            estiloSemPartirPalavra(text, baseStyle, availablePx, measurer)
        }
        Text(
            text = text,
            style = fittedStyle,
            modifier = modifier,
        )
    }
}

@Composable
private fun BarbeariaDialogButtonText(text: String) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val baseStyle = LocalTextStyle.current
    val maxTextWidthDp = (LocalConfiguration.current.screenWidthDp.dp - 112.dp).coerceIn(160.dp, 488.dp)
    val availablePx = with(density) { maxTextWidthDp.roundToPx() }
    val fittedStyle = remember(text, baseStyle, availablePx, density, measurer) {
        estiloSemPartirPalavra(text, baseStyle, availablePx, measurer)
    }
    Text(
        text = text,
        style = fittedStyle,
    )
}

@Composable
private fun ProfessionalDetailView(
    db: AppDatabase,
    data: AppData,
    host: ScreenHost,
    professional: ProfessionalEntity,
    editName: String,
    nameError: String?,
    onNameChange: (String) -> Unit,
    onSaveName: () -> Boolean,
    onToggleActive: (Boolean) -> Unit,
    onUnsavedScheduleChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val detailScroll = rememberScrollState()
    val detailErrorScroll = rememberRolagemDeErro(detailScroll)
    Column(Modifier.fillMaxSize()) {
        SubHeader(title = professional.name, onBack = onBack)
        ScreenColumn(Modifier.areaDeErro(detailErrorScroll), detailScroll) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = onNameChange,
                        label = { Text("Nome do profissional") },
                        singleLine = true,
                        isError = nameError != null,
                        supportingText = nameError?.let { message ->
                            {
                                Text(
                                    text = message,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth().campoDeErro(detailErrorScroll, "nome"),
                    )

                    Button(
                        enabled = !host.busy,
                        onClick = {
                            if (!onSaveName()) {
                                detailErrorScroll.mostrar("nome")
                            }
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text("Salvar nome", style = MaterialTheme.typography.labelLarge)
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)

                    AoLadoOuEmbaixo(
                        principal = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Aceita novas reservas",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (professional.active) {
                                        "Disponível para novos agendamentos."
                                    } else {
                                        "Pausado para novos agendamentos. Os já marcados continuam valendo."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        lateral = {
                            Switch(
                                checked = professional.active,
                                enabled = !host.busy,
                                onCheckedChange = null,
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .toggleable(
                                value = professional.active,
                                enabled = !host.busy,
                                role = Role.Switch,
                                onValueChange = onToggleActive,
                            ),
                        vao = 12.dp,
                        vaoEmbaixo = 8.dp,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            key(professional.id) {
                TeamSchedulePanel(
                    db = db,
                    professionals = data.professionals,
                    zone = data.zone,
                    busy = host.busy,
                    execute = host.execute,
                    initialProfessionalId = professional.id,
                    onUnsavedChangesChange = onUnsavedScheduleChange,
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // 16.dp acima + 24.dp do texto + 8.dp abaixo = 48.dp de alvo de toque, deixando exatamente 8.dp até o cartão.
    AoLadoOuEmbaixo(
        principal = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(top = 16.dp, bottom = 8.dp)
                    .semantics { heading() },
            )
        },
        lateral = {
            TextButton(
                onClick = onAction,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(start = 12.dp, top = 16.dp, end = 0.dp, bottom = 8.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        },
        modifier = modifier.fillMaxWidth(),
        recuoEmbaixo = (-12).dp,
        alinhamento = Alignment.Bottom,
    )
}

@Composable
private fun ServiceRow(
    service: ServiceEntity,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val fontScale = LocalDensity.current.fontScale
    val primaryColor = if (service.active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val priceText = formatPriceReais(service.priceCents)
    val priceStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val rowWidth = maxWidth
        val stackPrice = rowWidth.value / fontScale.coerceAtLeast(1f) < 200f
        val priceMaxWidth = (rowWidth * 0.42f).coerceAtLeast(72.dp)

        if (stackPrice) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                NomeComEtiqueta(service.name, primaryColor, if (service.active) null else "Inativo")
                Text(
                    text = formatDuration(service.durationMinutes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = priceText,
                    style = priceStyle,
                    color = primaryColor,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    NomeComEtiqueta(service.name, primaryColor, if (service.active) null else "Inativo")
                    Text(
                        text = formatDuration(service.durationMinutes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = priceText,
                    style = priceStyle,
                    color = primaryColor,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(max = priceMaxWidth),
                )
            }
        }
    }
}

@Composable
private fun ProfessionalRow(
    professional: ProfessionalEntity,
    scheduleSummary: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val nameColor = if (professional.active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = CircleShape,
            color = if (professional.active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = nameInitials(professional.name, maxChars = 1),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (professional.active) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            NomeComEtiqueta(professional.name, nameColor, if (professional.active) null else "Pausado")
            Text(
                text = scheduleSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Nome inteiro, em quantas linhas precisar; a etiqueta fica ao lado e só desce quando não cabe. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NomeComEtiqueta(nome: String, cor: Color, etiqueta: String?) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = nome,
            style = MaterialTheme.typography.titleMedium,
            color = cor,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        if (etiqueta != null) {
            Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                StatusBadge(etiqueta)
            }
        }
    }
}

@Composable
private fun StatusBadge(label: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun EmptySectionCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(20.dp),
        )
    }
}
