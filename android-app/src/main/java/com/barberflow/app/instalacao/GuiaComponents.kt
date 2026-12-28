package com.barberflow.app.instalacao

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.theme.BarberColors

internal val GuiaProgressFutureColor = Color(0xFFE2DDD4)
internal val GuiaCardDoneBackground = Color(0xFFFBFAF8)
internal val GuiaCardFutureBackground = Color(0xFFF4F1EC)
internal val GuiaFutureCircleBorder = Color(0xFF827B71)
internal val GuiaFutureTitleColor = Color(0xFF66625B)
internal val GuiaFutureBodyColor = Color(0xFF6B6760)
internal val GuiaAllDoneBannerBackground = Color(0xFFE8F3EC)
internal val GuiaAllDoneBannerBorder = Color(0xFFCFE6D8)
internal val GuiaAllDoneBannerBody = Color(0xFF2D4A3A)

internal val GuiaCardShape = RoundedCornerShape(16.dp)
internal val GuiaButtonShape = RoundedCornerShape(16.dp)

internal fun visualStateOf(step: Int, done: Boolean, current: Int?): EstadoPasso = when {
    done -> EstadoPasso.FEITO
    current == step -> EstadoPasso.ATUAL
    else -> EstadoPasso.FUTURO
}

@Composable
internal fun GuiaBackRow(
    onBack: () -> Unit,
    enabled: Boolean = true,
) {
    // Mesmo offset do SubHeader (ui/shell/ScreenParts.kt): start = 12.dp + 12.dp internos do IconButton (48.dp) = 24.dp.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 24.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, enabled = enabled) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Voltar",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
internal fun GuiaProgressHeader(
    states: List<EstadoPasso>,
    currentStep: Int?,
    label: String? = null,
) {
    val total = states.size
    val allDone = states.isNotEmpty() && states.all { it == EstadoPasso.FEITO }
    val resolvedLabel = label ?: if (currentStep == null) "$total de $total feitos" else "Passo $currentStep de $total"
    Layout(
        contents = listOf(
            {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    states.forEach { state ->
                        val dashColor = when (state) {
                            EstadoPasso.FEITO -> BarberColors.Ok
                            EstadoPasso.ATUAL -> MaterialTheme.colorScheme.primary
                            EstadoPasso.FUTURO -> GuiaProgressFutureColor
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 28.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(dashColor),
                        )
                    }
                }
            },
            {
                Text(
                    text = resolvedLabel,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = if (allDone) BarberColors.OkText else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) { (tracosLista, rotuloLista), limites ->
        val solto = limites.copy(minWidth = 0, minHeight = 0)
        val tracos = tracosLista.first().measure(solto)
        val rotuloMedivel = rotuloLista.first()
        val vao = 12.dp.roundToPx()
        val largura = limites.maxWidth
        val sobra = if (largura == Constraints.Infinity) {
            Constraints.Infinity
        } else {
            (largura - tracos.width - vao).coerceAtLeast(0)
        }
        if (largura == Constraints.Infinity || rotuloMedivel.minIntrinsicWidth(Constraints.Infinity) <= sobra) {
            val rotulo = rotuloMedivel.measure(solto.copy(maxWidth = sobra))
            val larguraTotal = if (largura == Constraints.Infinity) tracos.width + vao + rotulo.width else largura
            val altura = maxOf(tracos.height, rotulo.height)
            layout(larguraTotal, altura) {
                tracos.placeRelative(0, (altura - tracos.height) / 2)
                rotulo.placeRelative(tracos.width + vao, (altura - rotulo.height) / 2)
            }
        } else {
            val rotulo = rotuloMedivel.measure(solto.copy(maxWidth = largura))
            val vaoEmbaixo = 6.dp.roundToPx()
            layout(largura, tracos.height + vaoEmbaixo + rotulo.height) {
                tracos.placeRelative(0, 0)
                rotulo.placeRelative(0, tracos.height + vaoEmbaixo)
            }
        }
    }
}

@Composable
internal fun GuiaAllDoneBannerCard(
    title: String,
    body: String? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = GuiaCardShape,
        color = GuiaAllDoneBannerBackground,
        border = BorderStroke(1.dp, GuiaAllDoneBannerBorder),
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = if (body != null) Alignment.Top else Alignment.CenterVertically,
        ) {
            GuiaDoneCheckBadge()
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = BarberColors.OkText,
                )
                if (body != null) {
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = GuiaAllDoneBannerBody,
                    )
                }
            }
        }
    }
}

@Composable
internal fun GuiaStepCard(
    number: Int,
    title: String,
    explanation: String,
    state: EstadoPasso,
    errorMessage: String?,
    illustration: (@Composable (highlighted: Boolean) -> Unit)? = null,
    showFutureExplanation: Boolean = true,
    onCompactClick: (() -> Unit)? = null,
    compactContentDescription: String? = null,
    actionContent: @Composable () -> Unit,
) {
    when (state) {
        EstadoPasso.FEITO -> {
            val surfaceModifier = if (onCompactClick != null) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { stateDescription = "Feito" }
            }
            val rowModifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .let { base ->
                    if (onCompactClick != null) {
                        base
                            .clickable(role = Role.Button, onClick = onCompactClick)
                            .semantics {
                                if (compactContentDescription != null) {
                                    contentDescription = compactContentDescription
                                } else {
                                    stateDescription = "Feito"
                                }
                            }
                    } else {
                        base
                    }
                }
                .padding(horizontal = 16.dp, vertical = 14.dp)
            Surface(
                modifier = surfaceModifier,
                shape = GuiaCardShape,
                color = GuiaCardDoneBackground,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.surfaceVariant),
                shadowElevation = 0.dp,
            ) {
                Row(
                    modifier = rowModifier,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GuiaDoneCheckBadge()
                    Spacer(Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val clearCompactChildren = onCompactClick != null && compactContentDescription != null
                        GuiaCardTitleText(
                            title = title,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            baseStyle = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            modifier = if (clearCompactChildren) {
                                Modifier
                                    .fillMaxWidth()
                                    .clearAndSetSemantics {}
                            } else {
                                Modifier.fillMaxWidth()
                            },
                        )
                        Text(
                            text = "Feito",
                            style = MaterialTheme.typography.bodySmall,
                            color = BarberColors.OkText,
                            modifier = if (clearCompactChildren) Modifier.clearAndSetSemantics {} else Modifier,
                        )
                    }
                }
            }
        }

        EstadoPasso.ATUAL -> {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { stateDescription = "Passo atual" },
                shape = GuiaCardShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
                shadowElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.semantics(mergeDescendants = true) {},
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 28.dp, minHeight = 28.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = number.toString(),
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(top = 3.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            GuiaCardTitleText(
                                title = title,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = explanation,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (illustration != null) {
                        illustration(true)
                    }
                    if (!errorMessage.isNullOrBlank()) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }
                    actionContent()
                }
            }
        }

        EstadoPasso.FUTURO -> {
            val clearCompactChildren = onCompactClick != null && compactContentDescription != null
            val surfaceModifier = if (onCompactClick != null) {
                Modifier.fillMaxWidth()
            } else {
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { stateDescription = "Próximo passo" }
            }
            val containerModifier = Modifier
                .fillMaxWidth()
                .let { base -> if (!showFutureExplanation) base.heightIn(min = 56.dp) else base }
                .let { base ->
                    if (onCompactClick != null) {
                        base
                            .clickable(role = Role.Button, onClick = onCompactClick)
                            .semantics {
                                if (compactContentDescription != null) {
                                    contentDescription = compactContentDescription
                                } else {
                                    stateDescription = "Próximo passo"
                                }
                            }
                    } else {
                        base
                    }
                }
                .padding(horizontal = 16.dp, vertical = 14.dp)
            Surface(
                modifier = surfaceModifier,
                shape = GuiaCardShape,
                color = GuiaCardFutureBackground,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 0.dp,
            ) {
                if (showFutureExplanation) {
                    Column(
                        modifier = containerModifier,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Box(
                                modifier = Modifier
                                    .sizeIn(minWidth = 28.dp, minHeight = 28.dp)
                                    .border(1.5.dp, GuiaFutureCircleBorder, CircleShape)
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = number.toString(),
                                    fontSize = 14.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = GuiaFutureTitleColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(top = 3.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                GuiaCardTitleText(
                                    title = title,
                                    color = GuiaFutureTitleColor,
                                    baseStyle = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = explanation,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = GuiaFutureBodyColor,
                                )
                            }
                        }
                        if (illustration != null) {
                            illustration(false)
                        }
                    }
                } else {
                    Row(
                        modifier = containerModifier,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 28.dp, minHeight = 28.dp)
                                .border(1.5.dp, GuiaFutureCircleBorder, CircleShape)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = number.toString(),
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Medium,
                                color = GuiaFutureTitleColor,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        GuiaCardTitleText(
                            title = title,
                            color = GuiaFutureTitleColor,
                            baseStyle = MaterialTheme.typography.titleMedium,
                            modifier = if (clearCompactChildren) {
                                Modifier
                                    .weight(1f)
                                    .clearAndSetSemantics {}
                            } else {
                                Modifier.weight(1f)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuiaCardTitleText(
    title: String,
    color: Color,
    baseStyle: TextStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Bold,
    ),
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val availablePx = constraints.maxWidth
        val titleStyle = remember(title, baseStyle, availablePx, density, measurer) {
            estiloSemPartirPalavra(title, baseStyle, availablePx, measurer)
        }
        Text(
            text = title,
            style = titleStyle,
            color = color,
        )
    }
}

@Composable
internal fun GuiaDoneCheckBadge() {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(BarberColors.Ok),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

@Composable
internal fun GuiaPrimaryStepButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = GuiaButtonShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
    }
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * Gancho mínimo para testes simularem [ActivityNotFoundException] ou [SecurityException] ao abrir
 * telas de configuração do Android. Em produção delega diretamente para [Context.startActivity].
 */
@Volatile
internal var settingsActivityLauncher: (Context, Intent) -> Unit = { context, intent ->
    context.startActivity(intent)
}

internal fun startSettingsActivitySafely(
    context: Context,
    intent: Intent,
    launcher: (Context, Intent) -> Unit = settingsActivityLauncher,
): Boolean {
    if (context.findActivity() == null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        launcher(context, intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
