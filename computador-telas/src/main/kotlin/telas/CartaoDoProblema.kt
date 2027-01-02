package telas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.barberflow.app.ui.theme.BarberColors
import ligacao.MotivoDoProblema

internal const val PROBLEMA_TITULO = "O computador parou de ver o WhatsApp"
internal const val BOTAO_ABRIR_WHATSAPP = "Abrir o WhatsApp"
internal const val BOTAO_TENTAR_DE_NOVO = "Tentar de novo"
internal const val PROBLEMA_SEM_PERMISSAO = "O Windows não deixa o Barber ler os avisos"
internal const val PROBLEMA_PAUSOU = "O robô se pausou por segurança"
internal const val PROBLEMA_LIMITE = "O robô chegou no limite desta hora"
internal const val PROBLEMA_RECUSOU = "Este programa ainda não pode usar esse WhatsApp"
internal const val PROBLEMA_NAO_LIGADO = "O robô não está ligado"
internal const val PAROU_DE_TENTAR = "O computador parou de tentar. Se continuar assim, reinicie o computador."
internal const val RECUSA_NAO_SE_REPETE = "O computador não vai tentar de novo sozinho. Responda pelo celular."
internal const val VOLTA_SOZINHO =
    "O computador vai tentar ligar o robô de novo sozinho. Se for usar o robô do celular, clique antes em " +
        "“$BOTAO_DESLIGAR”, aqui embaixo."

private fun titulo(motivo: MotivoDoProblema) = when (motivo) {
    MotivoDoProblema.SEM_VER_O_WHATSAPP -> PROBLEMA_TITULO
    MotivoDoProblema.SEM_PERMISSAO -> PROBLEMA_SEM_PERMISSAO
    MotivoDoProblema.PAUSOU_SOZINHO -> PROBLEMA_PAUSOU
    MotivoDoProblema.LIMITE_DA_HORA -> PROBLEMA_LIMITE
    MotivoDoProblema.PONTE_RECUSOU -> PROBLEMA_RECUSOU
    MotivoDoProblema.NAO_LIGADO -> PROBLEMA_NAO_LIGADO
}

private fun passos(motivo: MotivoDoProblema): List<Pair<String, String>> = when (motivo) {
    MotivoDoProblema.SEM_VER_O_WHATSAPP -> listOf(
        "Abra o WhatsApp do Windows" to "Espere aparecer a lista de conversas.",
        "Se ele pedir, conecte de novo pelo celular" to "No WhatsApp do celular, abra “Aparelhos conectados”.",
        "Volte aqui e clique em “Tentar de novo”" to "O robô volta a responder quando a ligação voltar.",
    )
    MotivoDoProblema.SEM_PERMISSAO -> listOf(
        "Abra as Configurações do Windows" to "Privacidade e segurança, depois Notificações.",
        "Permita o acesso às notificações" to "Sem isso o robô não vê as mensagens.",
        "Volte aqui e clique em “Tentar de novo”" to "O robô tenta ligar outra vez.",
    )
    MotivoDoProblema.PAUSOU_SOZINHO -> listOf(
        "Abra o WhatsApp do Windows" to "Confira as conversas que ficaram sem resposta.",
        "Volte aqui e clique em “Tentar de novo”" to "O robô volta a responder.",
    )
    MotivoDoProblema.LIMITE_DA_HORA -> listOf("Espere" to "Ele volta a responder sozinho.")
    MotivoDoProblema.PONTE_RECUSOU, MotivoDoProblema.NAO_LIGADO -> emptyList()
}

/** O problema do desenho 4: o que aconteceu, o que fazer e o que não esperar do robô enquanto isso. */
@Composable
internal fun CartaoDoProblema(
    problema: ProblemaDoRobo,
    aoAbrirWhatsApp: () -> Unit,
    aoTentarDeNovo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cores = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = cores.surface,
        border = BorderStroke(2.dp, cores.error),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().background(cores.errorContainer).padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(cores.error), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = cores.onError)
                }
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(
                        titulo(problema.motivo),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = cores.onErrorContainer,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        "Desde ${problema.desde} o robô não responde ninguém.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = cores.onErrorContainer,
                    )
                }
            }
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                problema.detalhe?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                // Quem volta sozinho pode responder junto com o celular: o cartão diz como evitar.
                val voltaSozinho = when (problema.motivo) {
                    MotivoDoProblema.SEM_VER_O_WHATSAPP -> !problema.desistiu
                    MotivoDoProblema.LIMITE_DA_HORA -> true
                    else -> problema.voltaSozinho
                }
                if (voltaSozinho) Text(VOLTA_SOZINHO, style = MaterialTheme.typography.bodyLarge)
                when (problema.motivo) {
                    MotivoDoProblema.SEM_VER_O_WHATSAPP ->
                        if (problema.desistiu) Text(PAROU_DE_TENTAR, style = MaterialTheme.typography.bodyLarge)
                    MotivoDoProblema.PONTE_RECUSOU -> Text(RECUSA_NAO_SE_REPETE, style = MaterialTheme.typography.bodyLarge)
                    else -> Unit
                }
                val passos = passos(problema.motivo)
                if (passos.isNotEmpty()) {
                    Text("O que fazer", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }
                passos.forEachIndexed { i, (passo, detalhe) -> PassoDoConserto(i + 1, passo, detalhe) }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button(onClick = aoAbrirWhatsApp, modifier = Modifier.weight(1f).heightIn(min = 60.dp)) {
                        Text(BOTAO_ABRIR_WHATSAPP, style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedButton(onClick = aoTentarDeNovo, modifier = Modifier.weight(1f).heightIn(min = 60.dp)) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, tint = cores.onSurface)
                        Spacer(Modifier.width(8.dp))
                        Text(BOTAO_TENTAR_DE_NOVO, style = MaterialTheme.typography.titleMedium, color = cores.onSurface)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = BarberColors.WaitingCard,
                    border = BorderStroke(1.dp, BarberColors.WaitingBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Enquanto isso, responda pelo celular",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = BarberColors.WaitingTitle,
                        )
                        Text(
                            "Confira as conversas que chegaram depois das ${problema.desde}.\nO robô pode não ter visto essas mensagens.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = BarberColors.WaitingHelp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PassoDoConserto(numero: Int, titulo: String, detalhe: String) {
    val cores = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(cores.primaryContainer), contentAlignment = Alignment.Center) {
            Text("$numero", style = MaterialTheme.typography.titleMedium, color = cores.onPrimaryContainer)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(titulo, style = MaterialTheme.typography.titleMedium)
            Text(detalhe, style = MaterialTheme.typography.bodyMedium, color = cores.onSurfaceVariant)
        }
    }
}
