// Liga a ação do computador (`ligacao.LigarCliente`) à ficha de cliente, que é a mesma tela do celular.
package telas

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.barberflow.app.clientesconversas.LigacaoComConfirmacao
import com.barberflow.app.clientesconversas.PedidoDeLigacao
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.screens.clientesNowEpochMs
import com.barberflow.app.ui.FeedbackNotice
import ligacao.LigarCliente
import ligacao.Preparo

@Composable
internal fun ligacaoComConfirmacao(db: AppDatabase, context: Context): LigacaoComConfirmacao = remember(db, context) {
    val ligar = LigarCliente(db, context, { clientesNowEpochMs() })
    val ligacao: LigacaoComConfirmacao = { conversa, cliente ->
        when (val preparo = ligar.preparar(conversa, cliente)) {
            Preparo.CaminhoDeSempre -> null
            is Preparo.Recusado -> throw FeedbackNotice(preparo.motivo)
            is Preparo.Pronto -> PedidoDeLigacao(
                conversa = conversa,
                titulo = "Ligar a este cliente?",
                aviso = preparo.aviso,
                confirmar = "Ligar",
                ligar = { ligar.ligar(preparo) },
            )
        }
    }
    ligacao
}
