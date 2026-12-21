package com.barberflow.app.conversas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.instalacao.GuiaAllDoneBannerBackground
import com.barberflow.app.instalacao.GuiaAllDoneBannerBorder
import com.barberflow.app.instalacao.GuiaCardFutureBackground
import com.barberflow.app.instalacao.GuiaCardShape
import com.barberflow.app.instalacao.InstalacaoCard
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.ui.theme.BarberColors

/** Faixa de retorno discreta após cada ação do operador (pausar, bloquear, devolver, trocar cliente). */
@Composable
internal fun ConversasFeedbackBanner(
    message: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    val isWarning = isError ||
        message == UNSUPPORTED_ANDROID_ROBOT_MESSAGE ||
        message.contains("não ", ignoreCase = true) ||
        message.contains("Termine o passo a passo", ignoreCase = true) ||
        message.contains("já está ligado", ignoreCase = true) ||
        message.contains("Instale o WhatsApp Business", ignoreCase = true) ||
        message.contains("Abra as Configurações", ignoreCase = true) ||
        message.contains("Abra Configurações", ignoreCase = true)
    val background = when {
        isError -> MaterialTheme.colorScheme.errorContainer
        isWarning -> MaterialTheme.colorScheme.primaryContainer
        else -> GuiaAllDoneBannerBackground
    }
    val border = when {
        isError -> MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
        isWarning -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
        else -> GuiaAllDoneBannerBorder
    }
    val contentColor = when {
        isError -> MaterialTheme.colorScheme.onErrorContainer
        isWarning -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> BarberColors.OkText
    }
    val regionMode = if (isError) LiveRegionMode.Assertive else LiveRegionMode.Polite

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = regionMode },
        shape = GuiaCardShape,
        color = background,
        border = BorderStroke(1.dp, border),
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!isWarning) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(BarberColors.Ok),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = Color.White,
                    )
                }
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Ilustração simples + orientação amigável quando ainda não chegou nenhuma conversa. */
@Composable
internal fun EmptyConversationsCard(modifier: Modifier = Modifier) {
    InstalacaoCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(GuiaCardFutureBackground),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Forum,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = "Nenhuma conversa ainda",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Quando alguém escrever no WhatsApp Business, aparece aqui.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun ConversationAvatar(
    name: String,
    muted: Boolean,
    size: Dp = 44.dp,
) {
    val colors = avatarColorsFor(name)
    val bg = if (muted) MaterialTheme.colorScheme.surfaceVariant else colors.container
    val fg = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else colors.content
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = avatarInitial(name),
            fontSize = if (size >= 40.dp) 18.sp else 15.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Confirmação antes de bloquear qualquer conversa. */
@Composable
internal fun BlockConfirmationDialog(
    name: String,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(blockConfirmationTitle(name)) },
        text = { Text(BLOCK_CONFIRMATION_MESSAGE) },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Bloquear")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}

/** Confirmação antes de separar uma conversa do cadastro de cliente atual. */
@Composable
internal fun SeparateConfirmationDialog(
    contactName: String,
    clientName: String,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(separateConfirmationTitle(contactName, clientName)) },
        text = { Text(separateConfirmationMessage(clientName)) },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = onConfirm,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Separar")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text("Cancelar")
            }
        },
    )
}
