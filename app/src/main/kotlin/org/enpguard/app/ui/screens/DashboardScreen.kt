// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.ui.FormatUtils
import org.enpguard.app.ui.TrafficHistory
import org.enpguard.app.ui.components.EnpGuardMark
import org.enpguard.app.ui.components.M3Card
import org.enpguard.app.ui.components.M3DelayChip
import org.enpguard.app.ui.components.M3SegmentedControl
import org.enpguard.app.ui.i18n.AppStrings
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.AppConfig
import org.enpguard.model.Engine
import org.enpguard.model.PingResult
import org.enpguard.model.Profile
import org.enpguard.model.RoutingMode
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus

/**
 * XrayFA-inspired Home screen:
 * clean top bar (title + settings icon), calm centered status label,
 * unified Traffic + Selected Node card, and centerpiece circular connect button
 * bearing the EnpGuard vector logo.
 */
@Composable
fun DashboardScreen(
    strings: AppStrings,
    vpnState: VpnStateSnapshot,
    config: AppConfig,
    profiles: List<Profile>,
    selectedProfileId: String?,
    pings: Map<String, PingResult>,
    pingingIds: Set<String>,
    traffic: TrafficHistory,
    needsNotificationPermission: Boolean,
    bottomClearance: Dp,
    onRequestNotificationPermission: () -> Unit,
    onChangeRoutingMode: (RoutingMode) -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onPingOne: (Profile) -> Unit,
    onOpenProfilesTab: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val palette = AppTheme.palette

    val activeProfile = profiles.firstOrNull { it.id == vpnState.profile?.id }
        ?: profiles.firstOrNull { it.id == selectedProfileId }
        ?: profiles.firstOrNull()

    val isConnected = vpnState.status == VpnStatus.CONNECTED
    val isBusy = vpnState.status == VpnStatus.CONNECTING || vpnState.status == VpnStatus.RECONNECTING
    val isError = vpnState.status == VpnStatus.ERROR
    val isRunning = isConnected || isBusy

    val statusText = when (vpnState.status) {
        VpnStatus.CONNECTED -> strings.statusConnected
        VpnStatus.CONNECTING -> strings.statusConnecting
        VpnStatus.RECONNECTING -> strings.statusReconnecting
        VpnStatus.ERROR -> strings.statusError
        VpnStatus.DISCONNECTED -> strings.statusDisconnected
    }
    val statusColor by animateColorAsState(
        targetValue = when (vpnState.status) {
            VpnStatus.CONNECTED -> colors.primary
            VpnStatus.CONNECTING, VpnStatus.RECONNECTING -> colors.primary.copy(alpha = 0.8f)
            VpnStatus.ERROR -> colors.error
            VpnStatus.DISCONNECTED -> colors.onSurfaceVariant
        },
        animationSpec = tween(220),
        label = "homeStatusColor",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        // Minimal XrayFA Top Bar: App title left, Settings gear right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "EnpGuard",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
            )
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = strings.tabSettings,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(23.dp),
                )
            }
        }

        // Centered Home Content (fits cleanly on screen, scrolls gracefully on smaller phones)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = bottomClearance + 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (needsNotificationPermission) {
                    Spacer(Modifier.height(8.dp))
                    M3Card(
                        radius = 16.dp,
                        containerColor = colors.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = strings.notifBannerTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onRequestNotificationPermission) {
                                Text(strings.notifBannerAction)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // 1. Centerpiece 180.dp Circular Connect Button with EnpGuard Moon+Bat Mark
                EnpGuardConnectCircleButton(
                    isConnected = isConnected,
                    isBusy = isBusy,
                    isError = isError,
                    enabled = isRunning || activeProfile != null || profiles.isEmpty(),
                    onClick = {
                        when {
                            isRunning -> onDisconnect()
                            activeProfile != null -> onConnect(activeProfile.id)
                            else -> onOpenProfilesTab()
                        }
                    },
                )

                Spacer(Modifier.height(18.dp))

                // 2. Centered Status Header & Timer below the connect circle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = statusColor,
                    )
                }

                Spacer(Modifier.height(6.dp))

                val subtitleLine = when {
                    isConnected -> {
                        val coreLabel = if (vpnState.core == Engine.MIHOMO) "Mihomo" else "Xray"
                        "${FormatUtils.formatUptime(vpnState.uptimeSec)} · $coreLabel · ${FormatUtils.formatBytes(vpnState.rxBytes + vpnState.txBytes)}"
                    }
                    isError && vpnState.lastError.isNotBlank() -> vpnState.lastError
                    activeProfile == null -> strings.labelNoProfile
                    else -> "${activeProfile.server}:${activeProfile.port}"
                }
                Text(
                    text = subtitleLine,
                    style = AppTheme.tabularStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                        color = if (isError) colors.error else colors.onSurfaceVariant,
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )

                if (isError && vpnState.tun.up) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = onDisconnect) {
                        Text(
                            text = strings.btnDisconnect,
                            color = colors.error,
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))

                // 3. Unified XrayFA Session Bundle Card (Upload/Download + Selected Node)
                M3Card(
                    radius = 22.dp,
                    containerColor = colors.surfaceContainerLow,
                    borderColor = colors.outlineVariant.copy(alpha = 0.35f),
                ) {
                    // Top Half: Upload / Download speed row with vertical divider
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TrafficSpeedItem(
                            modifier = Modifier.weight(1f),
                            label = strings.labelUpload,
                            rate = FormatUtils.formatRate(if (isConnected) traffic.txBps else 0.0),
                            icon = Icons.Default.KeyboardArrowUp,
                            tint = palette.uploadAccent,
                            sparkSeries = null,
                        )
                        VerticalDivider(
                            modifier = Modifier
                                .height(34.dp)
                                .width(1.dp),
                            color = colors.outlineVariant.copy(alpha = 0.45f),
                        )
                        TrafficSpeedItem(
                            modifier = Modifier.weight(1f),
                            label = strings.labelDownload,
                            rate = FormatUtils.formatRate(if (isConnected) traffic.rxBps else 0.0),
                            icon = Icons.Default.KeyboardArrowDown,
                            tint = palette.downloadAccent,
                            sparkSeries = if (isConnected) traffic.rxSeries.takeLast(14) else null,
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        thickness = 0.5.dp,
                        color = colors.outlineVariant.copy(alpha = 0.4f),
                    )

                    // Bottom Half: Selected Node row (tappable -> Proxies) + single speed test button
                    SelectedNodeRow(
                        profile = activeProfile,
                        emptyLabel = strings.btnAdd,
                        ping = activeProfile?.let { pings[it.id] },
                        isPinging = activeProfile != null && activeProfile.id in pingingIds,
                        onOpenProfiles = onOpenProfilesTab,
                        onPing = activeProfile?.let { p -> { onPingOne(p) } },
                    )
                }

                Spacer(Modifier.height(14.dp))

                // 4. Compact Routing Mode selector (Rule / Global / Direct)
                M3SegmentedControl(
                    options = listOf(
                        RoutingMode.RULE to strings.labelModeRule,
                        RoutingMode.GLOBAL to strings.labelModeGlobal,
                        RoutingMode.DIRECT to strings.labelModeDirect,
                    ),
                    selected = config.routing.mode,
                    onSelect = onChangeRoutingMode,
                    modifier = Modifier.fillMaxWidth(),
                    height = 38.dp,
                )

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun EnpGuardConnectCircleButton(
    isConnected: Boolean,
    isBusy: Boolean,
    isError: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val lunarYellow = Color(0xFFFCD34D)
    val buttonDarkBg = Color(0xFF1A1B20)

    val scale by animateFloatAsState(
        targetValue = if (isConnected) 1.03f else 1f,
        animationSpec = tween(320),
        label = "connectBtnScale",
    )

    val moonTint by animateColorAsState(
        targetValue = when {
            isConnected -> lunarYellow
            isBusy -> lunarYellow.copy(alpha = 0.55f)
            isError -> colors.error
            else -> Color(0xFF8E95A3)
        },
        animationSpec = tween(420),
        label = "moonTint",
    )

    val batTint by animateColorAsState(
        targetValue = when {
            isConnected -> Color(0xFFF5F7FB)
            isBusy -> Color(0xFFE6EAF2)
            isError -> Color(0xFFE2E5EC)
            else -> Color(0xFFD4D8E2)
        },
        animationSpec = tween(420),
        label = "batTint",
    )

    val moonGlowAlpha by animateFloatAsState(
        targetValue = when {
            isConnected -> 1f
            isBusy -> 0.4f
            else -> 0f
        },
        animationSpec = tween(450),
        label = "moonGlowAlpha",
    )

    val ringBorderColor by animateColorAsState(
        targetValue = when {
            isConnected -> lunarYellow.copy(alpha = 0.34f)
            isBusy -> lunarYellow.copy(alpha = 0.20f)
            isError -> colors.error.copy(alpha = 0.45f)
            else -> Color(0xFF43474E).copy(alpha = 0.45f)
        },
        animationSpec = tween(420),
        label = "ringBorderColor",
    )

    val circleSize = 180.dp
    Box(
        modifier = Modifier
            .size(circleSize + 14.dp)
            .scale(scale),
        contentAlignment = Alignment.Center,
    ) {
        if (isBusy) {
            CircularProgressIndicator(
                modifier = Modifier.size(circleSize + 10.dp),
                strokeWidth = 2.5.dp,
                color = lunarYellow.copy(alpha = 0.85f),
                trackColor = lunarYellow.copy(alpha = 0.14f),
            )
        }

        Surface(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick),
            shape = CircleShape,
            color = buttonDarkBg,
            border = BorderStroke(1.dp, ringBorderColor),
            shadowElevation = if (isConnected) 8.dp else 2.dp,
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                // Full-circle soft lunar glow scaled proportionally to the 180.dp circle
                if (moonGlowAlpha > 0.01f) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width * 0.50f, size.height * 0.41f)
                        val radius = size.minDimension * 0.48f
                        drawCircle(
                            brush = Brush.radialGradient(
                                0f to lunarYellow.copy(alpha = 0.30f * moonGlowAlpha),
                                0.50f to lunarYellow.copy(alpha = 0.10f * moonGlowAlpha),
                                1f to Color.Transparent,
                                center = center,
                                radius = radius,
                            ),
                            radius = radius,
                            center = center,
                        )
                    }
                }
                // 168.dp viewBox yields ~92.dp visible moon+bat silhouette centered cleanly in 180.dp
                EnpGuardMark(
                    moonTint = moonTint,
                    batTint = batTint,
                    moonGlowAlpha = 0f,
                    size = 168.dp,
                )
            }
        }
    }
}

@Composable
private fun TrafficSpeedItem(
    label: String,
    rate: String,
    icon: ImageVector,
    tint: Color,
    sparkSeries: List<Double>?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
                if (sparkSeries != null) {
                    Spacer(Modifier.width(6.dp))
                    MiniSparkline(series = sparkSeries, color = tint)
                }
            }
            Text(
                text = rate,
                style = AppTheme.tabularStyle(15.sp, FontWeight.Bold, colors.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MiniSparkline(series: List<Double>, color: Color) {
    Canvas(modifier = Modifier.size(width = 24.dp, height = 11.dp)) {
        val peak = maxOf(1024.0, series.maxOrNull() ?: 0.0)
        val hasTraffic = series.any { it > 16.0 }
        val pts = if (hasTraffic && series.size >= 2) {
            val step = size.width / (series.size - 1).toFloat()
            series.mapIndexed { i, v ->
                val y = size.height - ((v / peak).coerceIn(0.0, 1.0).toFloat() * size.height * 0.85f) - size.height * 0.08f
                Offset(i * step, y)
            }
        } else {
            listOf(
                Offset(0f, size.height * 0.65f),
                Offset(size.width * 0.28f, size.height * 0.65f),
                Offset(size.width * 0.45f, size.height * 0.30f),
                Offset(size.width * 0.62f, size.height * 0.80f),
                Offset(size.width * 0.80f, size.height * 0.48f),
                Offset(size.width, size.height * 0.56f),
            )
        }
        val path = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            pts.drop(1).forEach { lineTo(it.x, it.y) }
        }
        drawPath(
            path = path,
            color = color.copy(alpha = 0.85f),
            style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun SelectedNodeRow(
    profile: Profile?,
    emptyLabel: String,
    ping: PingResult?,
    isPinging: Boolean,
    onOpenProfiles: () -> Unit,
    onPing: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenProfiles)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(colors.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Dns,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile?.name ?: emptyLabel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                modifier = Modifier.basicMarquee(),
            )
            if (profile != null) {
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${FormatUtils.shortProtocol(profile.protocol).lowercase()} · ${profile.engine.name.lowercase()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    M3DelayChip(
                        ping = ping,
                        testing = isPinging,
                        onClick = onPing,
                    )
                }
            }
        }

        if (onPing != null) {
            val pulse = rememberInfiniteTransition(label = "pingPulse")
            val pulseScale by pulse.animateFloat(
                initialValue = 1f,
                targetValue = if (isPinging) 1.18f else 1f,
                animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
                label = "pingScale",
            )
            IconButton(
                onClick = onPing,
                enabled = !isPinging,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Speed,
                    contentDescription = "Test latency",
                    tint = colors.primary,
                    modifier = Modifier
                        .size(20.dp)
                        .scale(pulseScale),
                )
            }
        }
    }
}
