// "Trazer dos contatos" e "Bloquear dos contatos" leem a agenda do celular. O computador não tem essa agenda: o mesmo toque
// abre um aviso que diz isso, e nada é lido nem gravado.
package com.barberflow.app.contatos

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.OutboxEntity

internal const val SEM_CONTATOS_TITULO = "Este computador não tem os contatos do celular"
internal const val SEM_CONTATOS_TRAZER = "Para incluir alguém, use Novo cliente."
internal const val SEM_CONTATOS_BLOQUEAR = "Para bloquear alguém, abra a pessoa na lista e toque em Bloquear."

internal enum class EtapaContatos { FECHADO, PERMISSAO, LISTA, RESULTADO }

internal enum class ContatosCaminho { TRAZER, BLOQUEAR }

internal class ContatosFluxo {
    var etapa by mutableStateOf(EtapaContatos.FECHADO)
        private set
    var caminho by mutableStateOf(ContatosCaminho.TRAZER)
        private set

    val salvando: Boolean get() = false

    @Suppress("UNUSED_PARAMETER")
    fun abrir(caminho: ContatosCaminho, jaTemPermissao: Boolean) {
        this.caminho = caminho
        etapa = EtapaContatos.PERMISSAO
    }

    fun fechar() {
        etapa = EtapaContatos.FECHADO
    }

    fun aoSairDaTela() = fechar()
}

@Composable
internal fun rememberContatosFluxo(): ContatosFluxo = remember { ContatosFluxo() }

internal fun Context.activityEstaGirando(): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun temPermissaoDeContatos(context: Context): Boolean = false

internal class AndroidContatosFonte(@Suppress("UNUSED_PARAMETER") resolver: Any) : ContatosFonte {
    override suspend fun ler(): LeituraContatos = LeituraContatos.SemPermissao
}

/** Nomes novos dos contatos: não há contatos para reler. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SincronizarNomesAoEntrar(db: AppDatabase, fonte: ContatosFonte?, fluxo: ContatosFluxo) = Unit

/** A importação nunca é criada aqui: [ContatosFluxoTela] só mostra o aviso. Se alguém a pedir, é defeito e tem de aparecer. */
internal class ContatosImportacao(
    @Suppress("UNUSED_PARAMETER") db: AppDatabase,
    @Suppress("UNUSED_PARAMETER") fonte: ContatosFonte,
    @Suppress("UNUSED_PARAMETER") onLeftWaiting: (String) -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onCancelledConfirmations: suspend (String?, List<OutboxEntity>) -> Unit = { _, _ -> },
) {
    init {
        error("o computador não importa contatos")
    }
}

@Suppress("UNUSED_PARAMETER")
internal fun importacaoDosContatos(
    context: Context,
    db: AppDatabase,
    onLeftWaiting: (String) -> Unit = {},
    onCancelledConfirmations: suspend (String?, List<OutboxEntity>) -> Unit = { _, _ -> },
): ContatosImportacao = error("o computador não importa contatos")

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun ContatosFluxoTela(
    fluxo: ContatosFluxo,
    db: AppDatabase,
    fonte: ContatosFonte,
    clientes: List<ClientEntity>,
    conversas: List<MessagingBindingEntity>,
    criarImportacao: () -> ContatosImportacao,
    bancoCarregado: Boolean = true,
) {
    if (fluxo.etapa == EtapaContatos.FECHADO) return
    AlertDialog(
        onDismissRequest = { fluxo.fechar() },
        title = { Text(SEM_CONTATOS_TITULO) },
        text = { Text(if (fluxo.caminho == ContatosCaminho.TRAZER) SEM_CONTATOS_TRAZER else SEM_CONTATOS_BLOQUEAR) },
        confirmButton = { TextButton(onClick = { fluxo.fechar() }) { Text("Entendi") } },
    )
}
