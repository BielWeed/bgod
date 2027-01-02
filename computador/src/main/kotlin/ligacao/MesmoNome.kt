package ligacao

import android.content.Context
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Esqueleto: os testes vêm antes do conserto. */
internal fun contatosComNomeDeCliente(clientes: List<ClientEntity>, conversas: List<MessagingBindingEntity>): List<String> = emptyList()

/** Esqueleto: os testes vêm antes do conserto. */
internal class AvisoDeMesmoNome(private val db: AppDatabase, private val context: Context) {
    val pendentes: Flow<List<String>> = flowOf(emptyList())

    fun dispensar(conversas: Collection<String>): Boolean = false
}
