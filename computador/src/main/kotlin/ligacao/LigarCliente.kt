// Só no computador: ligar a conversa daqui ao cliente que veio do celular, quando o dono confirma.
package ligacao

import android.content.Context
import com.barberflow.app.data.AppDatabase

/** O que acontece se o dono quiser ligar esta conversa a este cliente. */
internal sealed interface Preparo {
    data object CaminhoDeSempre : Preparo
    data class Recusado(val motivo: String) : Preparo
    data class Pronto(val aviso: String, val conversa: String, val cliente: String, val retrato: RetratoDaLigacao) : Preparo
}

internal class RetratoDaLigacao

internal data class TrocaDeConversa(val conversa: String, val cliente: String, val rotulo: String)

internal fun chaveDaTroca(troca: TrocaDeConversa): String = ""

internal fun lerTroca(chave: String): TrocaDeConversa? = null

internal class LigarCliente(
    private val db: AppDatabase,
    private val context: Context,
    private val agora: () -> Long = System::currentTimeMillis,
    /** Só para teste: roda com tudo escrito e ainda não confirmado. */
    private val antesDeGravar: () -> Unit = {},
) {
    suspend fun preparar(conversa: String, cliente: String): Preparo = Preparo.CaminhoDeSempre

    /** Nulo quando ligou; senão o motivo, e nada mudou. */
    suspend fun ligar(pronto: Preparo.Pronto): String? = null
}

internal suspend fun temConversaTrocada(db: AppDatabase): Boolean = false

internal suspend fun devolverConversasDoCelular(db: AppDatabase) {}
