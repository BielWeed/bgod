package telas

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** A janela do Windows de escolher arquivo. Atrás de uma interface para o teste não abrir nada. Nulo = a pessoa desistiu. */
internal interface EscolhaDeArquivo {
    suspend fun ondeSalvar(nomeSugerido: String): File?

    suspend fun qualAbrir(): File?
}

/** Chamada no fio da tela: o diálogo do Windows roda o próprio laço de eventos enquanto está aberto. */
internal class EscolhaNoWindows(private val janela: Frame) : EscolhaDeArquivo {
    override suspend fun ondeSalvar(nomeSugerido: String): File? = escolher("Fazer cópia", FileDialog.SAVE, nomeSugerido)

    // No Windows o nome com asterisco é o filtro da lista.
    override suspend fun qualAbrir(): File? = escolher("Restaurar cópia", FileDialog.LOAD, "*.json")

    private fun escolher(titulo: String, modo: Int, arquivo: String): File? {
        val dialogo = FileDialog(janela, titulo, modo)
        dialogo.file = arquivo
        dialogo.isVisible = true
        val escolhido = dialogo.file ?: return null
        return File(dialogo.directory, escolhido)
    }
}
