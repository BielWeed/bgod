// O que o `LocalDataTransfer` pede ao pacote de dados e o computador não tem.
package com.barberflow.app.data

import android.content.Context
import java.io.File

/** No celular guarda bancos que vieram estragados. Só o "apagar tudo" pergunta por eles, e o computador não tem esse botão. */
internal object BancoDanificado {
    @Suppress("UNUSED_PARAMETER")
    fun guardados(context: Context, nome: String): List<File> = emptyList()
}

/** O computador sempre entrega o `Context` na mão ao `LocalDataTransfer`. */
@Suppress("UNUSED_PARAMETER")
internal fun AberturaDoBanco.appContextFor(db: AppDatabase): Context? = null
