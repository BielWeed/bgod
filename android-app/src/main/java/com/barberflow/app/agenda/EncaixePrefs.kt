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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val PREFS_NAME = "barber_flow_agenda"
private const val KEY_PERMITIR_ENCAIXE = "permitir_encaixe"
private const val DEFAULT_PERMITIR_ENCAIXE = true
private val ENCAIXE_LOCK = Any()
private val ENCAIXE_WRITE_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val ENCAIXE_WRITE_MUTEX = Mutex()
internal val encaixeWriteCyclesForTest = AtomicInteger(0)

private fun encaixePrefs(context: Context): SharedPreferences =
    (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

/** Último valor lido ou gravado neste processo, preso ao contexto do app de onde veio (sem segurá-lo na memória). */
private class EncaixeConhecido(contexto: Context, val valor: Boolean) {
    private val dono = WeakReference(contexto)
    fun vale(contexto: Context): Boolean = dono.get() === contexto
}

@Volatile
private var encaixeConhecido: EncaixeConhecido? = null

private fun lembrarEncaixe(context: Context, valor: Boolean) {
    encaixeConhecido = EncaixeConhecido(context.applicationContext ?: context, valor)
}

/** O valor do primeiro quadro, sem abrir arquivo: quem desligou o encaixe não vê a chave ligada enquanto a leitura não chega. */
private fun encaixeDoPrimeiroQuadro(appContext: Context): Boolean =
    encaixeConhecido?.takeIf { it.vale(appContext) }?.valor ?: DEFAULT_PERMITIR_ENCAIXE

/** Lê o valor em segundo plano ao abrir o app, para a primeira tela já nascer com ele. Nunca lança. */
internal fun aquecerPermitirEncaixe(context: Context) {
    ENCAIXE_WRITE_SCOPE.launch {
        try {
            permitirEncaixe(context)
        } catch (cancelado: CancellationException) {
            throw cancelado
        } catch (_: Exception) {
            // Preferências indisponíveis agora; a tela lê de novo ao abrir.
        }
    }
}

fun permitirEncaixe(context: Context): Boolean =
    encaixePrefs(context).getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)
        .also { lembrarEncaixe(context, it) }

fun salvarPermitirEncaixe(context: Context, v: Boolean): Boolean = synchronized(ENCAIXE_LOCK) {
    val prefs = encaixePrefs(context)
    val tinhaChave = prefs.contains(KEY_PERMITIR_ENCAIXE)
    val anterior = prefs.getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)
    if (prefs.edit().putBoolean(KEY_PERMITIR_ENCAIXE, v).commit()) {
        lembrarEncaixe(context, v)
        return@synchronized true
    }
    val rollback = prefs.edit()
    if (tinhaChave) rollback.putBoolean(KEY_PERMITIR_ENCAIXE, anterior) else rollback.remove(KEY_PERMITIR_ENCAIXE)
    rollback.apply()
    false
}

fun limparPermitirEncaixe(context: Context): Boolean = synchronized(ENCAIXE_LOCK) {
    val prefs = encaixePrefs(context)
    val tinhaChave = prefs.contains(KEY_PERMITIR_ENCAIXE)
    val anterior = prefs.getBoolean(KEY_PERMITIR_ENCAIXE, DEFAULT_PERMITIR_ENCAIXE)
    if (prefs.edit().clear().commit()) {
        lembrarEncaixe(context, DEFAULT_PERMITIR_ENCAIXE)
        return@synchronized true
    }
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

private class EncaixeStateHolder(
    val state: MutableState<Boolean>,
    val requestSeq: AtomicLong = AtomicLong(0L),
    val appliedSeq: AtomicLong = AtomicLong(0L),
)

internal suspend fun <T> lerEncaixeForaDaThreadPrincipal(leitura: () -> T): T =
    withContext(Dispatchers.IO) { leitura() }

@Composable
private fun rememberPermitirEncaixeHolder(context: Context): EncaixeStateHolder {
    val appContext = context.applicationContext ?: context
    val lifecycleOwner = LocalLifecycleOwner.current
    // Inicia com o último valor conhecido em memória (ou o padrão), sem abrir SharedPreferences na thread principal; a leitura
    // real chega em Dispatchers.IO.
    val holder = remember(appContext) {
        EncaixeStateHolder(mutableStateOf(encaixeDoPrimeiroQuadro(appContext)))
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(appContext, lifecycleOwner, holder) {
        val lock = Any()
        var disposed = false
        var registeredPrefs: SharedPreferences? = null

        fun isDisposed(): Boolean = synchronized(lock) { disposed }

        fun refreshOnIo() {
            if (isDisposed()) return
            val seq = holder.requestSeq.incrementAndGet()
            ENCAIXE_WRITE_SCOPE.launch {
                if (isDisposed()) return@launch
                val valor = try {
                    lerEncaixeForaDaThreadPrincipal { permitirEncaixe(appContext) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@launch
                }
                if (isDisposed() || seq < holder.requestSeq.get()) return@launch
                mainHandler.post {
                    if (!isDisposed() && seq > holder.appliedSeq.get()) {
                        holder.appliedSeq.set(seq)
                        holder.state.value = valor
                    }
                }
            }
        }
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_PERMITIR_ENCAIXE) {
                refreshOnIo()
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshOnIo()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        val registerJob = try {
            ENCAIXE_WRITE_SCOPE.launch {
                try {
                    val registered = withContext(Dispatchers.IO) {
                        if (isDisposed() || !isActive) return@withContext false
                        val prefs = encaixePrefs(appContext)
                        if (isDisposed() || !isActive) return@withContext false
                        prefs.registerOnSharedPreferenceChangeListener(prefListener)
                        val keep = synchronized(lock) {
                            if (disposed || !isActive) {
                                false
                            } else {
                                registeredPrefs = prefs
                                true
                            }
                        }
                        if (!keep) {
                            try {
                                prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
                            } catch (_: Exception) {
                                // Contexto já encerrado; nada a desregistrar.
                            }
                        }
                        keep
                    }
                    if (registered && !isDisposed()) {
                        refreshOnIo()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Preferências indisponíveis; mantém leitura na retomada sem derrubar a tela.
                }
            }
        } catch (_: Exception) {
            null
        }
        onDispose {
            val toUnregister = synchronized(lock) {
                disposed = true
                registeredPrefs.also { registeredPrefs = null }
            }
            registerJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            toUnregister?.let { prefs ->
                try {
                    prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
                } catch (_: Exception) {
                    // Contexto já encerrado; nada a desregistrar.
                }
            }
        }
    }
    return holder
}

@Composable
internal fun rememberPermitirEncaixe(): State<Boolean> {
    val context = LocalContext.current
    return rememberPermitirEncaixeHolder(context).state
}

@Composable
internal fun rememberPermitirEncaixeControl(): Pair<Boolean, (Boolean) -> Unit> {
    val context = LocalContext.current
    val appContext = context.applicationContext ?: context
    val holder = rememberPermitirEncaixeHolder(appContext)
    val state = holder.state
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
            try {
                ENCAIXE_WRITE_SCOPE.launch {
                    var handedOffToMain = false
                    try {
                        val salvo = try {
                            ENCAIXE_WRITE_MUTEX.withLock {
                                aplicarToggleEncaixe(appContext, permitirEncaixe(appContext), novoValor)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            valorAnterior
                        }
                        val writeSeq = holder.requestSeq.incrementAndGet()
                        val valorFinal = try {
                            lerEncaixeForaDaThreadPrincipal { permitirEncaixe(appContext) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            salvo
                        }
                        handedOffToMain = mainHandler.post {
                            try {
                                if (!disposed.get() && writeSeq > holder.appliedSeq.get()) {
                                    holder.appliedSeq.set(writeSeq)
                                    state.value = valorFinal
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
            } catch (_: Exception) {
                inFlight.set(false)
                encaixeWriteCyclesForTest.incrementAndGet()
            } catch (error: Error) {
                inFlight.set(false)
                encaixeWriteCyclesForTest.incrementAndGet()
                throw error
            }
        }
    }
}
