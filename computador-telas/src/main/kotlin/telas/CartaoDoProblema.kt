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

internal const val PROBLEMA_TITULO = "O computador parou de ver o WhatsApp"
internal const val BOTAO_ABRIR_WHATSAPP = "Abrir o WhatsApp"
internal const val BOTAO_TENTAR_DE_NOVO = "Tentar de novo"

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
                        PROBLEMA_TITULO,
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
                Text("O que fazer", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                PassoDoConserto(1, "Abra o WhatsApp do Windows", "Espere aparecer a lista de conversas.")
                PassoDoConserto(2, "Se ele pedir, conecte de novo pelo celular", "No WhatsApp do celular, abra “Aparelhos conectados”.")
                PassoDoConserto(3, "Volte aqui e clique em “Tentar de novo”", "O robô volta a responder quando a ligação voltar.")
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
