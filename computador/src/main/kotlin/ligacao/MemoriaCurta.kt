package ligacao

import android.content.SharedPreferences

/**
 * Lista curta, na ordem de entrada, que sobrevive a reinício: passou do limite, sai a mais antiga. Só identificadores,
 * nunca nome ou texto de cliente. Um dono só por chave.
 */
internal class MemoriaCurta(private val prefs: SharedPreferences, private val chave: String, private val limite: Int) {
    private val itens = LinkedHashSet(prefs.getString(chave, "").orEmpty().split('\n').filter { it.isNotEmpty() })

    fun contem(item: String): Boolean = item in itens

    fun todos(): List<String> = itens.toList()

    fun tirar(velhos: Collection<String>) {
        if (itens.removeAll(velhos.toSet())) gravar()
    }

    fun guardar(novos: Collection<String>) {
        if (!itens.addAll(novos)) return
        while (itens.size > limite) itens.remove(itens.first())
        gravar()
    }

    private fun gravar() {
        prefs.edit().putString(chave, itens.joinToString("\n")).commit()
    }
}
