package com.barberflow.app

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.barberflow.app.agenda.limparPermitirEncaixe
import com.barberflow.app.agenda.salvarPermitirEncaixe
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BancoDanificado
import com.barberflow.app.data.DanoNoBanco
import com.barberflow.app.data.initializeStoreTimezoneIfEmpty
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.messaging.clearLocalDataAndStopRobotExtras
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.ladosLivres
import com.barberflow.app.ui.rememberFilePickerGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Vale para o processo, não para a tela: girar o celular no meio não pode liberar "Começar do zero" sobre a cópia que está entrando. */
private object SaidaDoDano {
    private val trava = Any()
    var emCurso by mutableStateOf(false)
    var falha by mutableStateOf<Pair<DanoNoBanco, String>?>(null)
    @Volatile var saidaAtiva = false
    @Volatile var reconciliacaoAtiva = false

    fun tentarIniciarSaida(): Boolean = synchronized(trava) {
        if (saidaAtiva || reconciliacaoAtiva) return@synchronized false
        saidaAtiva = true
        true
    }

    fun finalizarSaida() = synchronized(trava) {
        saidaAtiva = false
    }

    fun tentarIniciarReconciliacao(): Boolean = synchronized(trava) {
        if (saidaAtiva || reconciliacaoAtiva) return@synchronized false
        reconciliacaoAtiva = true
        true
    }

    fun finalizarReconciliacao() = synchronized(trava) {
        reconciliacaoAtiva = false
    }
}

private val reconciliacaoMutex = Mutex()

private fun apagarSentinela(db: AppDatabase, chave: String) {
    db.openHelper.writableDatabase.execSQL(
        "DELETE FROM inbound_events WHERE eventKey = ?",
        arrayOf<Any>(chave),
    )
}

/** Toma o lugar do app enquanto a marca de dano existir: só sai restaurando uma cópia ou começando do zero. */
@Composable
internal fun DadosDanificadosTela(
    db: AppDatabase,
    dano: DanoNoBanco,
    restaurar: (suspend (Context, Uri) -> RestoreCompletion)? = null,
    zerar: (suspend (Context) -> RestoreCompletion)? = null,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var reconciliando by remember(dano) {
        mutableStateOf(
            !SaidaDoDano.emCurso &&
                !SaidaDoDano.saidaAtiva &&
                BancoDanificado.temRecuperacaoEmCurso(context, dano),
        )
    }
    val ocupado = SaidaDoDano.emCurso || reconciliando
    val aviso = SaidaDoDano.falha?.takeIf { it.first == dano }?.second.orEmpty()
    var confirmar by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = ocupado) {}
    LaunchedEffect(dano) {
        if (!reconciliando || SaidaDoDano.emCurso || SaidaDoDano.saidaAtiva) {
            reconciliando = false
            return@LaunchedEffect
        }
        try {
            val erroAoTirar = withContext(NonCancellable + Dispatchers.IO) {
                reconciliarRecuperacaoConcluida(context, db, dano)
            }
            if (erroAoTirar != null && BancoDanificado.observar(context).value == dano) {
                SaidaDoDano.falha = dano to erroAoTirar
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Mantém a marca de dano e libera os botões para nova tentativa.
        } finally {
            reconciliando = false
        }
    }
    // A marca sai para ambos COMPLETE e PREFERENCES_CLEANUP_PENDING, mas só se ainda for a vista na escolha
    // (atualizada se prepararRecuperacao concluiu uma guarda pendente).
    fun sair(
        trabalho: suspend (DanoNoBanco) -> RestoreCompletion,
        avisoPendente: String,
        falha: (Throwable?) -> String,
    ) {
        if (SaidaDoDano.emCurso || reconciliando || !SaidaDoDano.tentarIniciarSaida()) return
        SaidaDoDano.emCurso = true
        SaidaDoDano.falha = null
        val vista = dano
        var entrou = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            entrou = true
            var novaFalha: Pair<DanoNoBanco, String>? = null
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    val vistaAtual = BancoDanificado.prepararRecuperacao(context, db, vista)
                    if (!BancoDanificado.marcarRecuperacaoEmCurso(context, vistaAtual)) {
                        if (BancoDanificado.observar(context).value == vistaAtual) {
                            novaFalha = vistaAtual to falha(null)
                        }
                        return@withContext
                    }
                    try {
                        val resultado = trabalho(vistaAtual)
                        // Grava antes de tirar(): se trocadoEmUso == true, tirar() reabre e encerra o processo.
                        // Não grava aviso se um dano novo substituiu vistaAtual no meio da execução.
                        val avisoPersistido = if (BancoDanificado.recuperacaoEmCurso(context) == vistaAtual) {
                            if (resultado == RestoreCompletion.PREFERENCES_CLEANUP_PENDING) {
                                persistirAvisoLimpezaPosDano(context, avisoPendente)
                            } else {
                                limparQualquerAvisoLimpezaPosDano(context)
                            }
                        } else {
                            false
                        }
                        if (avisoPersistido) {
                            BancoDanificado.marcarPosTrabalhoConcluido(context, vistaAtual)
                        }
                        val chave = BancoDanificado.chaveSentinelaRecuperacao(vistaAtual)
                        val retirada = BancoDanificado.tirar(context, vistaAtual) {
                            apagarSentinela(db, chave)
                        }
                        if (retirada == BancoDanificado.ResultadoAoTirar.FALHOU_AO_GRAVAR) {
                            novaFalha = vistaAtual to falha(null)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (erro: Throwable) {
                        BancoDanificado.limparRecuperacaoEmCurso(context, vistaAtual)
                        novaFalha = vistaAtual to falha(erro)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (erro: Throwable) {
                val atual = BancoDanificado.observar(context).value ?: vista
                novaFalha = atual to falha(erro)
            } finally {
                try {
                    Snapshot.withMutableSnapshot {
                        SaidaDoDano.falha = novaFalha
                        SaidaDoDano.emCurso = false
                    }
                } finally {
                    SaidaDoDano.finalizarSaida()
                }
            }
        }
        if (!entrou) {
            SaidaDoDano.emCurso = false
            SaidaDoDano.finalizarSaida()
        }
    }
    val filePickerGuard = rememberFilePickerGuard()
    val escolherCopia = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        try {
            if (uri != null) {
                sair(
                    trabalho = { vistaAtual ->
                        if (restaurar != null) restaurar(context, uri) else restaurarCopia(context, db, uri, vistaAtual)
                    },
                    avisoPendente = RESTORE_PREFERENCES_CLEANUP_NOTICE,
                    falha = ::falhaAoRestaurar,
                )
            }
        } finally {
            filePickerGuard.release()
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().statusBarsPadding().ladosLivres().navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Os dados deste celular se danificaram",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "O arquivo danificado foi guardado neste celular e o robô do WhatsApp foi desligado, " +
                    "para não oferecer horário que já está marcado.\n\n" +
                    "Se você tem uma cópia salva, toque em Restaurar uma cópia. Se não tem, toque em Começar do zero. " +
                    "Depois ligue o robô de novo em Instalação.",
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            if (ocupado) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = if (reconciliando) "Conferindo recuperação…" else "Processando…"
                        },
                )
            }
            if (aviso.isNotEmpty()) {
                Text(
                    aviso,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
            GuiaPrimaryStepButton(
                label = "Restaurar uma cópia",
                onClick = {
                    if (!ocupado) {
                        filePickerGuard.launch(
                            onFailure = {
                                SaidaDoDano.falha = dano to falhaAoRestaurar(null)
                            },
                        ) {
                            escolherCopia.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        }
                    }
                },
                enabled = !ocupado,
            )
            OutlinedButton(
                onClick = { if (!ocupado && !filePickerGuard.isInFlight) confirmar = true },
                enabled = !ocupado,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text("Começar do zero") }
        }
    }
    if (confirmar) {
        AlertDialog(
            onDismissRequest = { if (!ocupado) confirmar = false },
            title = { DadosDanificadosDialogTitle("Começar do zero?") },
            text = {
                Text(
                    text = "A agenda, os clientes e os serviços começam vazios. O arquivo danificado continua guardado.",
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !ocupado,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        if (ocupado || !confirmar) return@TextButton
                        confirmar = false
                        sair(
                            trabalho = { vistaAtual ->
                                if (zerar != null) zerar(context) else comecarDoZero(context, db, vistaAtual)
                            },
                            avisoPendente = ERASE_PREFERENCES_CLEANUP_NOTICE,
                            falha = { "Não deu para começar do zero. Tente de novo." },
                        )
                    },
                ) { DadosDanificadosDialogButtonText("Sim, começar do zero") }
            },
            dismissButton = {
                TextButton(
                    enabled = !ocupado,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { if (!ocupado) confirmar = false },
                ) { DadosDanificadosDialogButtonText("Voltar") }
            },
        )
    }
}

@Composable
private fun DadosDanificadosDialogTitle(text: String) {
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
            maxLines = Int.MAX_VALUE,
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
private fun DadosDanificadosDialogButtonText(text: String) {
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

/** Sem falar em dados preservados (não há o que preservar aqui) nem em termo técnico. */
private fun falhaAoRestaurar(erro: Throwable?): String =
    (erro as? BackupValidationException)?.takeIf { it.error != BackupValidationError.CORRUPTED_DATA }?.userMessage
        ?: "Não deu para restaurar essa cópia. Tente de novo ou escolha outra."

/**
 * Reconcilia no boot uma recuperação interrompida por SIGKILL entre o commit SQLite e `tirar()`.
 * Só atua quando `ler(context) == dano` e `recuperacao_em_curso == true`; nunca limpa um dano mais novo.
 */
internal suspend fun reconciliarRecuperacaoConcluida(
    context: Context,
    db: AppDatabase,
    dano: DanoNoBanco,
): String? = reconciliacaoMutex.withLock {
    if (!SaidaDoDano.tentarIniciarReconciliacao()) return@withLock null
    try {
        if (!BancoDanificado.temRecuperacaoEmCurso(context, dano)) return@withLock null
        val chave = BancoDanificado.chaveSentinelaRecuperacao(dano)
        val codigo = db.dao().inboundEventAt(chave)
        if (!BancoDanificado.temRecuperacaoEmCurso(context, dano)) return@withLock null
        if (codigo == null) {
            BancoDanificado.limparRecuperacaoEmCurso(context, dano)
            return@withLock null
        }
        val ehErase = codigo == BancoDanificado.SENTINELA_ERASE
        val ehRestore = codigo == BancoDanificado.SENTINELA_RESTORE_ENCAIXE_TRUE ||
            codigo == BancoDanificado.SENTINELA_RESTORE_ENCAIXE_FALSE ||
            codigo == BancoDanificado.SENTINELA_RESTORE_ENCAIXE_NULL
        if (!ehErase && !ehRestore) {
            BancoDanificado.limparRecuperacaoEmCurso(context, dano)
            return@withLock null
        }
        if (!BancoDanificado.posTrabalhoConcluido(context, dano)) {
            val encaixeOk = try {
                when (codigo) {
                    BancoDanificado.SENTINELA_RESTORE_ENCAIXE_TRUE -> salvarPermitirEncaixe(context, true)
                    BancoDanificado.SENTINELA_RESTORE_ENCAIXE_FALSE -> salvarPermitirEncaixe(context, false)
                    else -> limparPermitirEncaixe(context)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
            val cutoffOk = try {
                RobotWatchState(context).recordOwnSpeechCutoff(System.currentTimeMillis().coerceAtLeast(0L))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
            val robotPrefsOk = try {
                clearLocalDataAndStopRobotExtras(context) { MessagingSettings(context).clearLocalData() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
            if (ehErase) {
                try {
                    initializeStoreTimezoneIfEmpty(db)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("DadosDanificados", "initializeStoreTimezoneIfEmpty falhou na reconciliação: ${error.javaClass.simpleName}")
                }
            }
            if (!BancoDanificado.temRecuperacaoEmCurso(context, dano)) return@withLock null
            val avisoPendente = if (ehErase) ERASE_PREFERENCES_CLEANUP_NOTICE else RESTORE_PREFERENCES_CLEANUP_NOTICE
            val avisoPersistido = if (encaixeOk && cutoffOk && robotPrefsOk) {
                limparQualquerAvisoLimpezaPosDano(context)
            } else {
                persistirAvisoLimpezaPosDano(context, avisoPendente)
            }
            if (avisoPersistido) {
                BancoDanificado.marcarPosTrabalhoConcluido(context, dano)
            }
        }
        if (!BancoDanificado.temRecuperacaoEmCurso(context, dano)) return@withLock null
        val retirada = BancoDanificado.tirar(context, dano) {
            apagarSentinela(db, chave)
        }
        when (retirada) {
            BancoDanificado.ResultadoAoTirar.TIROU -> null
            BancoDanificado.ResultadoAoTirar.NAO_ERA_VISTA -> null
            BancoDanificado.ResultadoAoTirar.FALHOU_AO_GRAVAR ->
                if (BancoDanificado.observar(context).value == dano) {
                    if (ehErase) "Não deu para começar do zero. Tente de novo." else falhaAoRestaurar(null)
                } else {
                    null
                }
        }
    } finally {
        SaidaDoDano.finalizarReconciliacao()
    }
}

private suspend fun restaurarCopia(
    context: Context,
    db: AppDatabase,
    uri: Uri,
    vistaAtual: DanoNoBanco,
): RestoreCompletion =
    restoreBackupFromUri(
        context = context,
        db = db,
        uri = uri,
        restoreValidated = { validated ->
            LocalDataTransfer(db, context = context.applicationContext ?: context).restoreValidated(
                validated = validated,
                beforeTransactionCommit = {
                    BancoDanificado.gravarSentinelaSeRecuperando(
                        context = context,
                        db = db,
                        vista = vistaAtual,
                        codigo = BancoDanificado.codigoSentinelaRestore(validated.permitirEncaixe),
                    )
                },
            )
        },
        clearPreferences = {
            check(clearLocalDataAndStopRobotExtras(context) { MessagingSettings(context).clearLocalData() })
        },
    )

private suspend fun comecarDoZero(
    context: Context,
    db: AppDatabase,
    vistaAtual: DanoNoBanco,
): RestoreCompletion {
    val robo = MessagingSettings(context)
    val pausa = MaintenancePause(robo)
    return eraseAllLocalData(
        pauseBeforeWrite = pausa::pause,
        undoPauseOnFailure = pausa::undo,
        erase = {
            LocalDataTransfer(db).erase(
                context = context,
                manterGuardados = true,
                beforeTransactionCommit = {
                    BancoDanificado.gravarSentinelaSeRecuperando(
                        context = context,
                        db = db,
                        vista = vistaAtual,
                        codigo = BancoDanificado.SENTINELA_ERASE,
                    )
                },
            )
        },
        clearPreferences = { check(clearLocalDataAndStopRobotExtras(context) { robo.clearLocalData() }) },
        afterErase = { initializeStoreTimezoneIfEmpty(db) },
    )
}

private const val PENDING_CLEANUP_NOTICE_PREFS = "dados_danificados_aviso"
private const val KEY_PENDING_CLEANUP_NOTICE = "aviso"

private fun persistirAvisoLimpezaPosDano(context: Context, message: String): Boolean {
    val committed = runCatching {
        val prefs = (context.applicationContext ?: context)
            .getSharedPreferences(PENDING_CLEANUP_NOTICE_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_PENDING_CLEANUP_NOTICE, message).commit()
    }.getOrDefault(false)
    if (!committed) {
        Log.w("DadosDanificados", "pending_cleanup_notice_commit_failed")
    }
    return committed
}

private fun limparQualquerAvisoLimpezaPosDano(context: Context): Boolean = runCatching {
    val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(PENDING_CLEANUP_NOTICE_PREFS, Context.MODE_PRIVATE)
    prefs.edit().remove(KEY_PENDING_CLEANUP_NOTICE).commit()
}.getOrDefault(false)

internal fun savePendingCleanupNotice(context: Context, message: String) {
    persistirAvisoLimpezaPosDano(context, message)
}

internal fun readPendingCleanupNotice(context: Context): String? {
    val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(PENDING_CLEANUP_NOTICE_PREFS, Context.MODE_PRIVATE)
    return prefs.getString(KEY_PENDING_CLEANUP_NOTICE, null)
}

internal fun clearPendingCleanupNotice(context: Context, expected: String) {
    val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(PENDING_CLEANUP_NOTICE_PREFS, Context.MODE_PRIVATE)
    if (prefs.getString(KEY_PENDING_CLEANUP_NOTICE, null) == expected) {
        runCatching { prefs.edit().remove(KEY_PENDING_CLEANUP_NOTICE).commit() }
    }
}
