package com.barberflow.app.messaging

import com.barberflow.app.data.AppDatabase

// Contrapartes, no computador, do que o app implementa em `PecasDoAparelho.kt` e `RobotStatus.kt`.

/** A trava de "Android 9 ou mais novo" é sobre responder notificação no celular: não vale aqui. */
internal fun deviceSdkInt(): Int = Int.MAX_VALUE

internal var robotSdkIntProvider: () -> Int = { deviceSdkInt() }

/** O computador ainda não restaura nem apaga dados, então não há corte. */
@Suppress("UNUSED_PARAMETER")
internal fun deviceOwnSpeechCutoff(db: AppDatabase, at: Long): Long = 0L
