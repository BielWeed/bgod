// A tela Clientes passa `appContext.contentResolver` para montar a fonte dos contatos. No computador não há agenda: o valor não
// é usado. Fica no pacote da tela para ela enxergar sem import (e o Context do :computador continua só com o do robô).
package com.barberflow.app.screens

import android.content.Context

internal val Context.contentResolver: Any get() = Unit
