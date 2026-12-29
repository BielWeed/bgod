package com.barberflow.app.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver

// Guarda apenas o valor imutável no Bundle para que onDispose na destruição da Activity
// não mute a mesma MutableState viva antes da restauração pós-rotação.
internal val BooleanStateSaver: Saver<MutableState<Boolean>, Boolean> = Saver(
    save = { it.value },
    restore = { mutableStateOf(it) },
)
