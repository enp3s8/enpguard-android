// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.R
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.PingResult

/**
 * Two-layer EnpGuard vector mark:
 *   Layer 1: ic_enpguard_moon (upper moon behind the bat head)
 *   Layer 2: ic_enpguard_bat  (lower bat silhouette)
 * Allows independent tinting and subtle radial moonlight behind the moon layer.
 */
@Composable
fun EnpGuardMark(
    moonTint: Color,
    batTint: Color,
    size: Dp = 64.dp,
    moonGlowAlpha: Float = 0f,
    moonGlowColor: Color = Color(0xFFFCD34D),
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        if (moonGlowAlpha > 0.01f) {
            Canvas(modifier = Modifier.size(size)) {
                val center = Offset(this.size.width * 0.50f, this.size.height * 0.40f)
                val radius = this.size.minDimension * 0.46f
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to moonGlowColor.copy(alpha = 0.34f * moonGlowAlpha),
                        0.55f to moonGlowColor.copy(alpha = 0.10f * moonGlowAlpha),
                        1f to Color.Transparent,
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }
        }
        Icon(
            painter = painterResource(id = R.drawable.ic_enpguard_moon),
            contentDescription = null,
            tint = moonTint,
            modifier = Modifier.size(size),
        )
        Icon(
            painter = painterResource(id = R.drawable.ic_enpguard_bat),
            contentDescription = "EnpGuard",
            tint = batTint,
            modifier = Modifier.size(size),
        )
    }
}

/**
 * Calm Material 3 surface card (XrayFA style: surfaceContainerLow / surfaceContainerLowest,
 * soft hairline outlineVariant at 0.35 alpha, 20.dp corners).
 */
@Composable
fun M3Card(
    modifier: Modifier = Modifier,
    radius: Dp = AppTheme.RadiusCard,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(radius),
        color = containerColor,
        border = if (borderColor.alpha > 0f) BorderStroke(0.5.dp, borderColor) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(content = content)
    }
}

/**
 * XrayFA-style calm primary-tinted section label above grouped Settings/Routing cards.
 */
@Composable
fun M3SectionLabel(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Quiet Material 3 latency chip (exact XrayFA proportion: compact rounded pill, soft 14% tint).
 */
@Composable
fun M3DelayChip(
    ping: PingResult?,
    testing: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val palette = AppTheme.palette
    val colors = MaterialTheme.colorScheme

    if (!testing && ping == null) return

    val (fg, bg, label) = when {
        testing -> Triple(colors.primary, colors.primary.copy(alpha = 0.12f), "")
        ping != null && !ping.ok -> Triple(palette.delaySlow, palette.delaySlow.copy(alpha = 0.14f), "timeout")
        ping != null && ping.latencyMs < 200 -> Triple(palette.delayFast, palette.delayFast.copy(alpha = 0.14f), "${ping.latencyMs}ms")
        ping != null && ping.latencyMs < 450 -> Triple(palette.delayMedium, palette.delayMedium.copy(alpha = 0.14f), "${ping.latencyMs}ms")
        else -> Triple(palette.delaySlow, palette.delaySlow.copy(alpha = 0.14f), "${ping?.latencyMs ?: 0}ms")
    }

    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (testing) {
            CircularProgressIndicator(
                modifier = Modifier.size(11.dp),
                strokeWidth = 1.5.dp,
                color = fg,
            )
        } else {
            Text(
                text = label,
                style = AppTheme.tabularStyle(11.sp, FontWeight.SemiBold, fg),
                maxLines = 1,
            )
        }
    }
}

/**
 * Quiet Material 3 segmented capsule control (used for Routing Mode, Split Tunnel, Log filters, Lang).
 */
@Composable
fun <T> M3SegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 40.dp,
) {
    val colors = MaterialTheme.colorScheme
    val outerShape = RoundedCornerShape(14.dp)
    val innerShape = RoundedCornerShape(10.dp)

    Row(
        modifier = modifier
            .height(height)
            .clip(outerShape)
            .background(colors.surfaceContainerHigh)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            val bg by animateColorAsState(
                targetValue = if (active) colors.secondaryContainer else Color.Transparent,
                animationSpec = tween(160),
                label = "m3SegBg",
            )
            val fg by animateColorAsState(
                targetValue = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                animationSpec = tween(160),
                label = "m3SegFg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(innerShape)
                    .background(bg)
                    .clickable { onSelect(value) }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Clean native Material 3 input field without harsh borders.
 */
@Composable
fun M3TextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 4,
    numeric: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceContainerHigh.copy(alpha = 0.65f))
                .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.45f), shape)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = if (singleLine) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                cursorBrush = SolidColor(colors.primary),
                textStyle = TextStyle(
                    fontSize = 14.sp,
                    fontFamily = FontFamily.SansSerif,
                    fontFeatureSettings = if (numeric) "tnum" else null,
                    color = colors.onSurface,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Standard Material 3 settings toggle row (XrayFA style: optional leading icon, title, subtitle, Switch).
 */
@Composable
fun M3ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(14.dp))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
fun M3PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = modifier.height(46.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun M3TonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier.height(42.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun M3Divider(insetHorizontal: Dp = 16.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = insetHorizontal),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
    )
}
