package com.barberflow.app.agenda

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val PREFS_NAME = "barber_flow_agenda"
private const val KEY_PERMITIR_ENCAIXE = "permitir_encaixe"
private const val DEFAULT_PERMITIR_ENCAIXE = true
private val ENCAIXE_LOCK = Any()
private val ENCAIXE_WRITE_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val ENCAIXE_WRITE_MUTEX = Mutex()
internal val encaixeWriteCyclesForTest = AtomicInteger(0)

private fun encaixePrefs(context: Context): SharedPreferences =
    (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

fun permitirEncaixe(context: Context): Boolean =
    encaixePrefs(context).getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)

fun salvarPermitirEncaixe(context: Context, v: Boolean): Boolean = synchronized(ENCAIXE_LOCK) {
    val prefs = encaixePrefs(context)
    val tinhaChave = prefs.contains(KEY_PERMITIR_ENCAIXE)
    val anterior = prefs.getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)
    if (prefs.edit().putBoolean(KEY_PERMITIR_ENCAIXE, v).commit()) return@synchronized true
    val rollback = prefs.edit()
    if (tinhaChave) rollback.putBoolean(KEY_PERMITIR_ENCAIXE, anterior) else rollback.remove(KEY_PERMITIR_ENCAIXE)
    rollback.apply()
    false
}

fun limparPermitirEncaixe(context: Context): Boolean = synchronized(ENCAIXE_LOCK) {
    val prefs = encaixePrefs(context)
    val tinhaChave = prefs.contains(KEY_PERMITIR_ENCAIXE)
    val anterior = prefs.getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)
    if (prefs.edit().clear().commit()) return@synchronized true
    val rollback = prefs.edit()
    if (tinhaChave) rollback.putBoolean(KEY_PERMITIR_ENCAIXE, anterior) else rollback.remove(KEY_PERMITIR_ENCAIXE)
    rollback.apply()
    false
}

internal fun aplicarToggleEncaixe(
    context: Context,
    valorAtual: Boolean,
    novoValor: Boolean,
): Boolean = if (salvarPermitirEncaixe(context, novoValor)) {
    permitirEncaixe(context)
} else {
    valorAtual
}

@Composable
private fun rememberPermitirEncaixeMutableState(context: Context): MutableState<Boolean> {
    val appContext = context.applicationContext ?: context
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember(appContext) { mutableStateOf(permitirEncaixe(appContext)) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(appContext, lifecycleOwner) {
        val disposed = AtomicBoolean(false)
        val prefs = encaixePrefs(appContext)
        fun syncOnMain() {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!disposed.get()) {
                    state.value = permitirEncaixe(appContext)
                }
            } else {
                mainHandler.post {
                    if (!disposed.get()) {
                        state.value = permitirEncaixe(appContext)
                    }
                }
            }
        }
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_PERMITIR_ENCAIXE) {
                syncOnMain()
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                syncOnMain()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        state.value = permitirEncaixe(appContext)
        onDispose {
            disposed.set(true)
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }
    return state
}

@Composable
internal fun rememberPermitirEncaixe(): State<Boolean> {
    val context = LocalContext.current
    return rememberPermitirEncaixeMutableState(context)
}

@Composable
internal fun rememberPermitirEncaixeControl(): Pair<Boolean, (Boolean) -> Unit> {
    val context = LocalContext.current
    val appContext = context.applicationContext ?: context
    val state = rememberPermitirEncaixeMutableState(appContext)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val inFlight = remember(appContext) { AtomicBoolean(false) }
    val disposed = remember(appContext) { AtomicBoolean(false) }
    DisposableEffect(appContext) {
        disposed.set(false)
        onDispose {
            disposed.set(true)
        }
    }
    return state.value to { novoValor ->
        if (inFlight.compareAndSet(false, true)) {
            val valorAnterior = state.value
            val launched = runCatching {
                ENCAIXE_WRITE_SCOPE.launch {
                    var handedOffToMain = false
                    try {
                        val salvo = try {
                            ENCAIXE_WRITE_MUTEX.withLock {
                                aplicarToggleEncaixe(appContext, permitirEncaixe(appContext), novoValor)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            valorAnterior
                        }
                        handedOffToMain = mainHandler.post {
                            try {
                                if (!disposed.get()) {
                                    state.value = runCatching { permitirEncaixe(appContext) }.getOrDefault(salvo)
                                }
                            } finally {
                                inFlight.set(false)
                                encaixeWriteCyclesForTest.incrementAndGet()
                            }
                        }
                    } finally {
                        if (!handedOffToMain) {
                            inFlight.set(false)
                            encaixeWriteCyclesForTest.incrementAndGet()
                        }
                    }
                }
            }
            if (launched.isFailure) {
                inFlight.set(false)
                encaixeWriteCyclesForTest.incrementAndGet()
            }
        }
    }
}
