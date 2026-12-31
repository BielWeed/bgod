package com.barberflow.app.agenda

import android.content.res.Configuration
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

// O que os seletores da agenda pedem ao Android. O computador compila a versão dele destas duas funções.

/** A janela do seletor tem o tamanho do conteúdo: com isto o Android a põe inteira acima do teclado. */
@Composable
internal fun SubirSeletorAcimaDoTeclado() {
    val janela = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        @Suppress("DEPRECATION")
        janela?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}

/** O seletor de data em português, mesmo com o aparelho em outro idioma. */
@Composable
internal fun EmPortuguesDoBrasil(content: @Composable () -> Unit) {
    val configuration = Configuration(LocalConfiguration.current).apply { setLocale(AGENDA_LOCALE) }
    CompositionLocalProvider(LocalConfiguration provides configuration, content = content)
}
