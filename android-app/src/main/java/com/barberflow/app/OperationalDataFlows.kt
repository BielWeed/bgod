package com.barberflow.app

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

// De onde as telas leem os dados, sem Android: o computador compila este mesmo arquivo.

/**
 * Envolve a criação e a coleta de um [Flow] do banco com [Flow.catch], preservando sempre
 * [CancellationException] e erros fatais fora de [Exception].
 */
internal fun <T> safeDatabaseFlow(
    create: () -> Flow<T>,
    onFailure: () -> Unit = {},
): Flow<T> = flow {
    emitAll(create())
}.catch { error ->
    if (error is CancellationException) throw error
    if (error !is Exception) throw error
    onFailure()
}

internal fun <T> distinctSafeDatabaseFlow(
    create: () -> Flow<T>,
    onFailure: () -> Unit = {},
): Flow<T> = safeDatabaseFlow(
    create = { create().distinctUntilChanged() },
    onFailure = onFailure,
)

internal const val CONVERSATIONS_RETRY_MIN_MS = 600L

internal class OperationalDataFlows(
    val services: () -> Flow<List<ServiceEntity>>,
    val professionals: () -> Flow<List<ProfessionalEntity>>,
    val clients: () -> Flow<List<ClientEntity>>,
    val appointments: () -> Flow<List<AppointmentEntity>>,
    val workingHours: () -> Flow<List<WorkingHoursEntity>>,
    val timeBlocks: () -> Flow<List<TimeBlockEntity>>,
    val messagingBindings: () -> Flow<List<MessagingBindingEntity>>,
    val settings: () -> Flow<BotSettingsEntity?>,
    /** Conversas do robô (para o cartão "Esperando o barbeiro" da tela Clientes). */
    val conversations: () -> Flow<List<ConversationSessionEntity>> = { flowOf(emptyList()) },
) {
    companion object {
        fun from(db: AppDatabase): OperationalDataFlows = OperationalDataFlows(
            services = { db.dao().services() },
            professionals = { db.dao().professionals() },
            clients = { db.dao().clients() },
            appointments = { db.dao().appointments() },
            workingHours = { db.dao().workingHours() },
            timeBlocks = { db.dao().timeBlocks() },
            messagingBindings = { db.dao().messagingBindings() },
            settings = { db.dao().settings() },
            conversations = { db.dao().humanConversationsFlow() },
        )
    }
}
