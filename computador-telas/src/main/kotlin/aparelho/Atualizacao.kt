package com.barberflow.app.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/** O computador ainda não procura atualização: nunca há faixa "nova versão" na tela. */
@Composable
internal fun rememberAvailableUpdate(): State<Any?> = remember { mutableStateOf<Any?>(null) }

/** O texto da faixa que a tela Hoje nunca mostra aqui (o celular o declara junto da lógica de atualização, que é só do Android). */
internal const val UPDATE_BANNER_TITLE = "Nova versão disponível"
