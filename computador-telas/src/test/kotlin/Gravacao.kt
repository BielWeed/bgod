// Ajuda dos testes que gravam: ler o que ficou NO DISCO, estragar a gravação de uma tabela e tocar em coisa fora da vista.
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.execSQL
import androidx.room.useWriterConnection
import com.barberflow.app.data.AppDatabase
import java.io.File
import kotlinx.coroutines.runBlocking

/** O que o computador mostra quando a gravação falha (ui/Feedback.kt). */
const val NAO_GRAVOU = "Não foi possível salvar. Seus dados anteriores foram preservados."

/** Abre o banco de novo, como o programa faria depois de fechado, e lê. */
fun <T> Bancada.doDisco(ler: suspend (AppDatabase) -> T): T {
    val outro = AppDatabase.open(File(pasta, "barber-flow.db"))
    return try {
        runBlocking { ler(outro) }
    } finally {
        outro.close()
    }
}

/** A partir daqui toda escrita na [tabela] é recusada pelo próprio banco, como num disco que parou de aceitar. */
fun Bancada.quebrarGravacaoEm(tabela: String) = runBlocking {
    db.useWriterConnection { conexao ->
        for (quando in listOf("INSERT", "UPDATE", "DELETE")) {
            conexao.execSQL("CREATE TRIGGER quebra_${tabela}_$quando BEFORE $quando ON $tabela BEGIN SELECT RAISE(ABORT, 'disco'); END")
        }
    }
}

/** Toca no [indice]-ésimo nó que casa, rolando até ele quando está dentro de algo que rola. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.tocar(qual: SemanticsMatcher, indice: Int = 0) {
    ate("existir ${qual.description}") { onAllNodes(qual).fetchSemanticsNodes().size > indice }
    waitForIdle()
    val no = onAllNodes(qual)[indice]
    // Fora de uma área que rola o pedido de rolagem falha: aí já está à vista.
    runCatching { no.performScrollTo() }
    no.performClick()
    waitForIdle()
}

@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.tocarTexto(texto: String, indice: Int = 0) = tocar(hasText(texto), indice)

/** Escreve no campo que tem este rótulo, trocando o que estava. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.preencher(rotulo: String, valor: String) {
    val campo = hasSetTextAction().and(hasText(rotulo))
    ate("campo $rotulo") { onAllNodes(campo).fetchSemanticsNodes().isNotEmpty() }
    waitForIdle()
    val no = onAllNodes(campo)[0]
    runCatching { no.performScrollTo() }
    no.performTextReplacement(valor)
    waitForIdle()
}
