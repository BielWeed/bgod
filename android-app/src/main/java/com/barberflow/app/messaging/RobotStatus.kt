package com.barberflow.app.messaging

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteDatabase
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.isPaidEndingSoon
import com.barberflow.app.activation.isTrialEndingSoon
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.RobotStatusAttentionRow
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

@Volatile
internal var robotSdkIntProvider: () -> Int = { Build.VERSION.SDK_INT }

internal fun isWhatsAppBusinessInstalled(context: Context): Boolean = try {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(WHATSAPP_BUSINESS_PACKAGE, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(WHATSAPP_BUSINESS_PACKAGE, 0)
    }
    // App desativado nas configurações do Android continua listado no PackageManager, mas com enabled = false.
    info.applicationInfo?.enabled ?: true
} catch (_: PackageManager.NameNotFoundException) {
    false
} catch (_: RuntimeException) {
    false
}

/**
 * Consulta se o acesso às notificações está liberado para este app.
 * `true`/`false` = o sistema respondeu; `null` = falha do sistema/OEM (ex.: `SecurityException` ou `RuntimeException`),
 * nunca tratar `null` como permissão concedida.
 */
internal fun hasNotificationListenerAccess(context: Context): Boolean? = try {
    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
} catch (_: RuntimeException) {
    null
}

private data class CachedStatusEntry(
    val generation: Long,
    val schemaVersion: Long,
    val window: StatusCountsWindow,
    val cachedAtMonotonicMs: Long,
) {
    fun isFresh(monotonicNowMs: Long): Boolean =
        monotonicNowMs >= cachedAtMonotonicMs &&
            monotonicNowMs - cachedAtMonotonicMs < STATUS_COUNTS_CACHE_MAX_TTL_MS
}

private class StatusCountsCache {
    val generation = AtomicLong(0L)
    val observerRegistered = AtomicBoolean(false)
    val observerLock = Any()
    @Volatile var entry: CachedStatusEntry? = null
}

/**
 * Cache single-process para o singleton [AppDatabase] (sem `enableMultiInstanceInvalidation`).
 *
 * Usa `InvalidationTracker.Observer` + `PRAGMA schema_version` (global no cabeçalho do SQLite) + janela de
 * vencimento das pausas + TTL monotônico curto para autocura caso algo escreva fora dos DAOs do Room.
 * Não usa `pragma_data_version` nem `total_changes()` porque ambos são contadores por conexão e podem divergir
 * entre leitores/escritor do pool WAL do Android.
 */
internal const val STATUS_COUNTS_CACHE_MAX_TTL_MS = 5_000L
private const val STATUS_COUNTS_SCHEMA_VERSION_SQL = "PRAGMA schema_version"

private val statusCountsCaches = WeakHashMap<AppDatabase, StatusCountsCache>()
private val statusCountsMaintenanceHookRegistered = AtomicBoolean(false)

/**
 * Invalida todos os caches em memória incrementando `generation` e limpando `entry`,
 * sem reter referência forte a nenhuma instância de [AppDatabase].
 */
internal fun invalidateStatusCountsCache() {
    synchronized(statusCountsCaches) {
        for (cache in statusCountsCaches.values) {
            cache.generation.incrementAndGet()
            cache.entry = null
        }
    }
}

private fun ensureStatusCountsMaintenanceHookRegistered() {
    if (statusCountsMaintenanceHookRegistered.compareAndSet(false, true)) {
        DataMaintenanceLock.addMaintenanceHook(::invalidateStatusCountsCache)
    }
}

private fun statusCountsCacheFor(db: AppDatabase): StatusCountsCache {
    ensureStatusCountsMaintenanceHookRegistered()
    return synchronized(statusCountsCaches) {
        statusCountsCaches.getOrPut(db) { StatusCountsCache() }
    }
}

private fun ensureObserverRegistered(db: AppDatabase, cache: StatusCountsCache) {
    if (cache.observerRegistered.get()) return
    synchronized(cache.observerLock) {
        if (cache.observerRegistered.get()) return
        val generation = cache.generation
        try {
            db.invalidationTracker.addObserver(
                object : InvalidationTracker.Observer(arrayOf("messaging_bindings", "conversation_sessions")) {
                    override fun onInvalidated(tables: Set<String>) {
                        generation.incrementAndGet()
                    }
                },
            )
            cache.observerRegistered.set(true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Sem observer ativo, readConversationStatusCounts evita gravar no cache e consulta o banco direto.
        }
    }
}

private fun readSchemaVersion(db: AppDatabase): Long? = try {
    val sqlite: SupportSQLiteDatabase = db.openHelper.readableDatabase
    sqlite.query(STATUS_COUNTS_SCHEMA_VERSION_SQL).use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal suspend fun readConversationStatusCounts(
    db: AppDatabase,
    now: Long,
    monotonicNowMs: Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()),
    fetchRows: suspend () -> List<RobotStatusAttentionRow> = {
        db.clientesDao().robotStatusAttentionRows(OperationalMessageProcessor.LOOP_BREAKER_LIMIT)
    },
): ConversationStatusCounts {
    val cache = statusCountsCacheFor(db)
    val wasRegistered = cache.observerRegistered.get()
    val firstSchemaVersion = readSchemaVersion(db)
    val schemaVersionBefore = if (firstSchemaVersion == null) {
        null
    } else if (wasRegistered) {
        firstSchemaVersion
    } else {
        ensureObserverRegistered(db, cache)
        readSchemaVersion(db)
    }
    val generationBefore = cache.generation.get()
    if (schemaVersionBefore != null) {
        val cached = cache.entry
        if (cached != null &&
            cached.generation == generationBefore &&
            cached.schemaVersion == schemaVersionBefore &&
            cached.isFresh(monotonicNowMs) &&
            cached.window.isValidFor(now)
        ) {
            return cached.window.counts
        }
    }
    val rows = fetchRows()
    val window = evaluateStatusAttentionRows(rows, now)
    if (schemaVersionBefore != null && cache.observerRegistered.get()) {
        val schemaVersionAfter = readSchemaVersion(db)
        val generationAfter = cache.generation.get()
        if (generationAfter == generationBefore && schemaVersionAfter == schemaVersionBefore) {
            cache.entry = CachedStatusEntry(generationBefore, schemaVersionBefore, window, monotonicNowMs)
        }
    }
    return window.counts
}

/** Lê o estado de fora da thread principal (arquivo de ativação, preferências, permissão e banco). */
suspend fun readRobotStatus(
    context: Context,
    db: AppDatabase,
    sdkInt: Int = robotSdkIntProvider(),
    now: Long = System.currentTimeMillis(),
): RobotStatus = withContext(Dispatchers.IO) {
    val settings = MessagingSettings(context, now = { now })
    val activation = ActivationRuntime.get(context).also { it.initialize() }
    val view = activation.view()
    val licensed = view.automationAllowed
    val effectiveNow = activation.effectiveNow()
    // Só um teste ATIVO tem data de término para a faixa; vencido mostra a frase de "teste acabou" (trialExpired).
    val trialEndsAt = if (view.trialActive) view.expiresAt else null
    // Plano pago guarda o vencimento tanto ativo (faixa dos últimos 5 dias) quanto vencido ("terminou em dd/MM").
    val paidEndsAt = if (view.paidActive || view.paidExpired) view.expiresAt else null
    // Esta leitura roda a cada 1,5 s com a tela aberta: entrega aqui o aviso que a trava deixou gravado (fora dela) e,
    // se o robô voltou, apaga o aviso. Nunca derruba a leitura.
    try {
        RobotAlerts(context, now = { now }).also {
            it.drain(settings)
            if (licensed) it.clearActivationAlert()
            it.clearIfRunning(settings, licensed = licensed)
        }
    } catch (_: RuntimeException) {
        // O aviso é um extra: nunca derruba a leitura do estado.
    }
    val (counts, contagemConferida) = try {
        readConversationStatusCounts(db, now) to true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A contagem das conversas é acessória: falha só nela não pode travar o estado nem a chave do robô.
        synchronized(statusCountsCaches) {
            statusCountsCaches[db]?.let {
                it.generation.incrementAndGet()
                it.entry = null
            }
        }
        ConversationStatusCounts() to false
    }
    val alertsState = RobotAlerts.alertsState(context)
    RobotStatus(
        licensed = licensed,
        notificationPermission = hasNotificationListenerAccess(context) == true,
        listenerConnected = settings.listenerConnected,
        operationalConsent = settings.operationalEnabled,
        paused = settings.paused,
        awaitingLink = 0,
        pausedConversations = counts.needsYou,
        blockedConversations = counts.blocked,
        whatsappBusinessInstalled = isWhatsAppBusinessInstalled(context),
        androidSupported = isAndroidSupportedForRobot(sdkInt),
        alertsEnabled = alertsState == RobotAlertsState.Enabled,
        trialEndsAt = trialEndsAt,
        trialEndingSoon = trialEndsAt != null && isTrialEndingSoon(trialEndsAt, effectiveNow),
        trialExpired = view.trialExpired,
        deviceCode = view.deviceCode,
        paidEndsAt = paidEndsAt,
        paidEndingSoon = view.paidActive && paidEndsAt != null && isPaidEndingSoon(paidEndsAt, effectiveNow),
        paidExpired = view.paidExpired,
        contagemConferida = contagemConferida,
        alertsState = alertsState,
    )
}

/**
 * Estado do robô para a tela: relido assim que a tela volta ao primeiro plano (o dono pode ter mexido nas
 * permissões do Android) e a cada 1,5 s enquanto ela está aberta. `null` = ainda não sei ou não consegui ler;
 * nunca tratar `null` como "ligado".
 */
@Composable
fun rememberRobotStatus(db: AppDatabase): State<RobotStatus?> {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val status = remember(db) { mutableStateOf<RobotStatus?>(null) }
    LaunchedEffect(db, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                status.value = try { readRobotStatus(context, db) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                withContext(Dispatchers.Main.immediate) { delay(1500) }
            }
        }
    }
    return status
}
