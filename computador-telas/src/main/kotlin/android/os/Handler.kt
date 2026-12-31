// Mesmo pacote e nome do Android, só com o `post` que as telas usam: roda no fio da tela.
package android.os

import javax.swing.SwingUtilities

class Handler(@Suppress("UNUSED_PARAMETER") looper: Looper) {
    fun post(acao: Runnable): Boolean {
        SwingUtilities.invokeLater(acao)
        return true
    }
}
