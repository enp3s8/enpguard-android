// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.ui.FormatUtils
import org.enpguard.app.ui.components.M3DelayChip
import org.enpguard.app.ui.components.M3Divider
import org.enpguard.app.ui.components.M3PrimaryButton
import org.enpguard.app.ui.components.M3TextField
import org.enpguard.app.ui.components.M3TonalButton
import org.enpguard.app.ui.i18n.AppStrings
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.Engine
import org.enpguard.model.PingResult
import org.enpguard.model.Profile
import org.enpguard.model.ProfileSecurity
import org.enpguard.model.Protocol
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus

/**
 * XrayFA-style flat, calm Config / Proxies list:
 * minimal top bar with outline icons, subtle underline filter tabs,
 * clean rows with 3.dp vertical active bar, 40.dp circular node badge,
 * muted delay chip, and secondary actions tucked neatly in a Material 3 bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilesScreen(
    strings: AppStrings,
    profiles: List<Profile>,
    selectedProfileId: String?,
    vpnState: VpnStateSnapshot,
    pings: Map<String, PingResult>,
    pingingIds: Set<String>,
    pingingAll: Boolean,
    importing: Boolean,
    bottomClearance: Dp,
    onSelectProfile: (String) -> Unit,
    onImportInput: (String) -> Unit,
    onImportDesktopJson: () -> Unit,
    onExportDesktopJson: () -> Unit,
    onPingAll: () -> Unit,
    onPingOne: (Profile) -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onToggleInsecure: (Profile) -> Unit,
    onDelete: (String) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var input by remember { mutableStateOf("") }
    var filterTab by remember { mutableIntStateOf(0) } // 0 = All, 1 = Xray, 2 = Mihomo
    var showImportSheet by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var pendingQrUrl by remember { mutableStateOf<String?>(null) }
    var actionTarget by remember { mutableStateOf<Profile?>(null) }

    val activeRunningId = if (vpnState.status != VpnStatus.DISCONNECTED) vpnState.profile?.id else null
    val isRunning = vpnState.status == VpnStatus.CONNECTED ||
        vpnState.status == VpnStatus.CONNECTING ||
        vpnState.status == VpnStatus.RECONNECTING

    val visibleProfiles = remember(profiles, filterTab) {
        when (filterTab) {
            1 -> profiles.filter { it.engine == Engine.XRAY }
            2 -> profiles.filter { it.engine == Engine.MIHOMO }
            else -> profiles
        }
    }

    if (showQrScanner) {
        QrScannerDialog(
            strings = strings,
            onDismiss = { showQrScanner = false },
            onDecoded = { decoded ->
                showQrScanner = false
                val trimmed = decoded.trim()
                if (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    pendingQrUrl = trimmed
                } else {
                    onImportInput(decoded)
                }
            },
            onError = { err -> onShowMessage(err) },
        )
    }

    pendingQrUrl?.let { urlToConfirm ->
        AlertDialog(
            onDismissRequest = { pendingQrUrl = null },
            title = { Text(strings.qrConfirmUrlTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = strings.qrConfirmUrlBody,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = urlToConfirm,
                        style = AppTheme.tabularStyle(12.sp, FontWeight.Medium, colors.primary),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingQrUrl = null
                        onImportInput(urlToConfirm)
                    },
                ) {
                    Text(strings.btnAdd)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingQrUrl = null }) {
                    Text(strings.btnCancel)
                }
            },
        )
    }

    if (showImportSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showImportSheet = false },
            sheetState = sheetState,
            containerColor = colors.surfaceContainerLow,
            contentColor = colors.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = strings.btnAdd,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                )

                M3TextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = strings.labelImportHint,
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    M3TonalButton(
                        text = strings.btnPaste,
                        onClick = { clipboard.getText()?.text?.let { input = it } },
                        icon = Icons.Outlined.ContentPaste,
                        modifier = Modifier.weight(1f),
                    )
                    M3TonalButton(
                        text = strings.btnQr,
                        onClick = {
                            showImportSheet = false
                            showQrScanner = true
                        },
                        enabled = !importing,
                        icon = Icons.Outlined.QrCodeScanner,
                        modifier = Modifier.weight(1f),
                    )
                }

                M3PrimaryButton(
                    text = if (importing) "…" else strings.btnAdd,
                    onClick = {
                        if (input.isNotBlank()) {
                            onImportInput(input)
                            input = ""
                            showImportSheet = false
                        }
                    },
                    enabled = !importing && input.isNotBlank(),
                    icon = Icons.Rounded.Add,
                    modifier = Modifier.fillMaxWidth(),
                )

                M3Divider(insetHorizontal = 0.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    M3TonalButton(
                        text = strings.btnImportJson,
                        onClick = {
                            showImportSheet = false
                            onImportDesktopJson()
                        },
                        icon = Icons.Outlined.Download,
                        modifier = Modifier.weight(1f),
                    )
                    M3TonalButton(
                        text = strings.btnExportJson,
                        onClick = {
                            showImportSheet = false
                            onExportDesktopJson()
                        },
                        enabled = profiles.isNotEmpty(),
                        icon = Icons.Outlined.Upload,
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(10.dp))
            }
        }
    }

    actionTarget?.let { target ->
        val isActive = target.id == activeRunningId
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actionTarget = null },
            sheetState = sheetState,
            containerColor = colors.surfaceContainerLow,
            contentColor = colors.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = target.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${FormatUtils.shortProtocol(target.protocol).lowercase()} · ${target.server}:${target.port}",
                        style = AppTheme.tabularStyle(12.5.sp, FontWeight.Normal, colors.onSurfaceVariant),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                M3Divider(insetHorizontal = 16.dp)

                SheetActionRow(
                    icon = Icons.Outlined.PowerSettingsNew,
                    label = if (isActive) strings.btnDisconnect else strings.btnConnect,
                    tint = colors.primary,
                    onClick = {
                        actionTarget = null
                        if (isActive) onDisconnect() else onConnect(target.id)
                    },
                )

                SheetActionRow(
                    icon = Icons.Outlined.Speed,
                    label = strings.btnPingAll.replace("All", "").replace("всех", "").trim().ifEmpty { "Ping" },
                    tint = colors.onSurface,
                    onClick = {
                        actionTarget = null
                        onPingOne(target)
                    },
                )

                if (target.engine == Engine.MIHOMO && target.protocol != Protocol.WIREGUARD) {
                    val insecure = target.security.insecure
                    SheetActionRow(
                        icon = if (insecure) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                        label = "${strings.labelToggleInsecure} (${if (insecure) "ON" else "OFF"})",
                        tint = if (insecure) AppTheme.palette.warn else colors.onSurface,
                        onClick = {
                            actionTarget = null
                            onToggleInsecure(target)
                        },
                    )
                }

                SheetActionRow(
                    icon = Icons.Outlined.Delete,
                    label = "Delete",
                    tint = if (isActive) colors.onSurfaceVariant.copy(alpha = 0.4f) else colors.error,
                    enabled = !isActive,
                    onClick = {
                        actionTarget = null
                        onDelete(target.id)
                    },
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        // Minimal XrayFA Config Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = strings.tabProfiles,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { showQrScanner = true },
                    enabled = !importing,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QrCodeScanner,
                        contentDescription = strings.btnQr,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }

                val pulse = rememberInfiniteTransition(label = "pingAllPulse")
                val pulseScale by pulse.animateFloat(
                    initialValue = 1f,
                    targetValue = if (pingingAll) 1.18f else 1f,
                    animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
                    label = "pingAllScale",
                )
                IconButton(
                    onClick = onPingAll,
                    enabled = !pingingAll && profiles.isNotEmpty(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Speed,
                        contentDescription = strings.btnPingAll,
                        tint = if (pingingAll) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier
                            .size(22.dp)
                            .scale(pulseScale),
                    )
                }

                IconButton(
                    onClick = { showImportSheet = true },
                    enabled = !importing,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = strings.btnAdd,
                        tint = colors.onSurface,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        // XrayFA-style understated filter tab bar (All | Xray | Mihomo)
        val filterLabels = listOf(
            strings.labelAllLogs,
            "Xray",
            "Mihomo",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            filterLabels.forEachIndexed { idx, title ->
                val selected = idx == filterTab
                Column(
                    modifier = Modifier
                        .clickable { filterTab = idx }
                        .padding(top = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(if (selected) colors.primary else Color.Transparent),
                    )
                }
            }
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = colors.outlineVariant.copy(alpha = 0.4f),
        )

        if (visibleProfiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp)
                    .padding(bottom = bottomClearance),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Dns,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Text(
                        text = strings.labelNoProfile,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    M3PrimaryButton(
                        text = strings.btnAdd,
                        onClick = { showImportSheet = true },
                        icon = Icons.Rounded.Add,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomClearance + 8.dp),
            ) {
                itemsIndexed(visibleProfiles, key = { _, p -> p.id }) { idx, profile ->
                    val isActive = profile.id == activeRunningId
                    val isSelected = profile.id == selectedProfileId || isActive
                    XrayNodeListRow(
                        profile = profile,
                        selected = isSelected,
                        connected = isActive,
                        ping = pings[profile.id],
                        isPinging = profile.id in pingingIds,
                        onClick = {
                            onSelectProfile(profile.id)
                            if (isRunning && !isActive) {
                                onConnect(profile.id)
                            }
                        },
                        onPing = { onPingOne(profile) },
                        onMore = { actionTarget = profile },
                    )
                    if (idx < visibleProfiles.lastIndex) {
                        M3Divider(insetHorizontal = 16.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun XrayNodeListRow(
    profile: Profile,
    selected: Boolean,
    connected: Boolean,
    ping: PingResult?,
    isPinging: Boolean,
    onClick: () -> Unit,
    onPing: () -> Unit,
    onMore: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val palette = AppTheme.palette

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // XrayFA signature 3.dp vertical selection indicator bar
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(36.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) colors.primary else Color.Transparent),
        )

        Spacer(Modifier.width(12.dp))

        // 40.dp soft circular node icon (secondaryContainer, connected dot on corner)
        Box(
            modifier = Modifier.size(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.secondaryContainer else colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Dns,
                    contentDescription = null,
                    tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (connected) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(12.dp),
                    shape = CircleShape,
                    color = colors.background,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(2.dp)
                            .clip(CircleShape)
                            .background(palette.ok),
                    )
                }
            }
        }

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = FormatUtils.shortProtocol(profile.protocol).lowercase(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (profile.engine == Engine.MIHOMO &&
                    (profile.security.insecure || ProfileSecurity.hasRawSkipCertVerify(profile.raw))
                ) {
                    Text(
                        text = "insecure",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.warn,
                    )
                }
                M3DelayChip(
                    ping = ping,
                    testing = isPinging,
                    onClick = onPing,
                )
            }
        }

        IconButton(
            onClick = onPing,
            enabled = !isPinging,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Speed,
                contentDescription = "Ping",
                tint = if (isPinging) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
        }

        IconButton(
            onClick = onMore,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.MoreHoriz,
                contentDescription = "Actions",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
        )
    }
}
