package com.barberflow.app

import android.content.Context

/** No celular religa o ouvinte de notificações do Android. O computador não tem esse ouvinte: nada a religar. */
internal object AppStartup {
    @Suppress("UNUSED_PARAMETER")
    fun rebindListenerIfDisconnected(context: Context) = Unit
}
