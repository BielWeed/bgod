package com.barberflow.app.messaging

import android.os.Build
import com.barberflow.app.data.AppDatabase

// O que o motor pergunta ao aparelho. O computador tem a versão dele destas funções (módulo :computador).

internal fun deviceSdkInt(): Int = Build.VERSION.SDK_INT

/** Corte de fala própria da última restauração/limpeza, quando os ajustes não o informam. */
internal fun deviceOwnSpeechCutoff(db: AppDatabase, at: Long): Long {
    val context = AppDatabase.appContextFor(db) ?: return 0L
    return try {
        RobotWatchState(context).activeOwnSpeechCutoff(at)
    } catch (_: RuntimeException) {
        0L
    }
}
