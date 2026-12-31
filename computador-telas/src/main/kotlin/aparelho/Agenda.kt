// As três coisas que a agenda pede ao Android (no app: agenda/EncaixeNoAparelho.kt e agenda/AgendaNoAparelho.kt).
package com.barberflow.app.agenda

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import plataforma.PreferenciasEmArquivo

/**
 * Como no celular, a tela aberta sabe quando o ajuste muda. Aqui o aviso é de qualquer gravação do mesmo arquivo, e não só de
 * [chave]: quem ouve apenas lê de novo. Devolve como parar de ouvir.
 */
@Suppress("UNUSED_PARAMETER")
internal fun ouvirChave(prefs: SharedPreferences, chave: String, aoMudar: () -> Unit): () -> Unit =
    (prefs as PreferenciasEmArquivo).ouvir(aoMudar)

/** No computador não há teclado na tela cobrindo o seletor. */
@Composable
internal fun SubirSeletorAcimaDoTeclado() = Unit

/** O idioma do seletor de data vem do programa (a casca o fixa em português). */
@Composable
internal fun EmPortuguesDoBrasil(content: @Composable () -> Unit) = content()
