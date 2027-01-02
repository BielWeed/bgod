package telas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab

/** O menu à esquerda dos desenhos: as quatro abas do celular e, embaixo, a Ativação e a Instalação. */
@Composable
internal fun MenuLateral(nav: AppNavigationState, comAtivacao: Boolean, onIr: (Destination) -> Unit) {
    val cores = MaterialTheme.colorScheme
    val destino = nav.destination
    val aba = when (destino) {
        is Destination.Tab -> destino.tab
        is Destination.NovoAgendamento -> nav.origin
        else -> null
    }
    Surface(color = cores.surface, modifier = Modifier.width(216.dp).fillMaxHeight()) {
        Row {
            Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.padding(start = 8.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF00695C)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.ContentCut, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("Barber Flow", style = MaterialTheme.typography.titleLarge)
                }
                MainTab.entries.forEach { item ->
                    ItemDoMenu(item.name, item.label, item.icone(), aba == item) { onIr(Destination.Tab(item)) }
                }
                Spacer(Modifier.weight(1f))
                HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 8.dp), color = cores.outlineVariant)
                Spacer(Modifier.height(8.dp))
                val naAtivacao = comAtivacao && (destino as? Destination.InstalacaoItem)?.item == InstallItem.ATIVACAO
                if (comAtivacao) {
                    ItemDoMenu("ATIVACAO", "Ativação", Icons.Outlined.VpnKey, naAtivacao) {
                        onIr(Destination.InstalacaoItem(InstallItem.ATIVACAO))
                    }
                }
                ItemDoMenu("INSTALACAO", "Instalação", Icons.Outlined.Settings, aba == null && !naAtivacao) {
                    onIr(Destination.Instalacao)
                }
            }
            VerticalDivider(color = cores.outlineVariant)
        }
    }
}

@Composable
private fun ItemDoMenu(chave: String, rotulo: String, icone: ImageVector, escolhido: Boolean, onClick: () -> Unit) {
    val cores = MaterialTheme.colorScheme
    val tinta = if (escolhido) cores.onPrimaryContainer else cores.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(CircleShape)
            .background(if (escolhido) cores.primaryContainer else Color.Transparent)
            .selectable(selected = escolhido, role = Role.Tab, onClick = onClick)
            .testTag("menu-$chave")
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icone, contentDescription = null, tint = tinta)
        Spacer(Modifier.width(16.dp))
        Text(rotulo, style = MaterialTheme.typography.titleMedium.copy(fontWeight = if (escolhido) FontWeight.Bold else FontWeight.Medium), color = tinta)
    }
}

private fun MainTab.icone(): ImageVector = when (this) {
    MainTab.HOJE -> Icons.Outlined.Home
    MainTab.AGENDA -> Icons.Outlined.CalendarMonth
    MainTab.CLIENTES -> Icons.Outlined.Person
    MainTab.BARBEARIA -> Icons.Outlined.ContentCut
}
