package com.barberflow.app.agenda

import android.content.SharedPreferences

/**
 * Chama [aoMudar] quando [chave] muda por fora. Devolve como parar de ouvir; quem chama segura essa função, porque o Android
 * guarda o ouvinte só por referência fraca. Fica separado: o computador não tem esse aviso e compila a versão dele.
 */
internal fun ouvirChave(prefs: SharedPreferences, chave: String, aoMudar: () -> Unit): () -> Unit {
    val ouvinte = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == chave) aoMudar()
    }
    prefs.registerOnSharedPreferenceChangeListener(ouvinte)
    return { prefs.unregisterOnSharedPreferenceChangeListener(ouvinte) }
}
