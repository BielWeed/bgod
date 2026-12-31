// Mesmo pacote e nome do Android, só para o [Handler] deste diretório: o "fio da tela" no computador é o do Swing.
package android.os

class Looper private constructor() {
    companion object {
        private val daTela = Looper()

        fun getMainLooper(): Looper = daTela
    }
}
