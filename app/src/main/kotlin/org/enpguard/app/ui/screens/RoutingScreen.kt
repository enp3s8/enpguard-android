// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.ui.InstalledAppInfo
import org.enpguard.app.ui.components.M3Card
import org.enpguard.app.ui.components.M3Divider
import org.enpguard.app.ui.components.M3PrimaryButton
import org.enpguard.app.ui.components.M3SectionLabel
import org.enpguard.app.ui.components.M3SegmentedControl
import org.enpguard.app.ui.components.M3TextField
import org.enpguard.app.ui.components.M3ToggleRow
import org.enpguard.app.ui.i18n.AppStrings
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.AppConfig
import org.enpguard.model.RoutingMode
import org.enpguard.model.SplitTunnelMode
import kotlin.math.roundToInt

@Composable
fun RoutingScreen(
    strings: AppStrings,
    config: AppConfig,
    installedApps: List<InstalledAppInfo>,
    bottomClearance: Dp,
    onSaveConfig: (AppConfig) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var mode by remember(config) { mutableStateOf(config.routing.mode) }
    var sniffing by remember(config) { mutableStateOf(config.routing.sniffing) }
    var blockQuic by remember(config) { mutableStateOf(config.routing.blockQuic) }
    var allowInsecure by remember(config) { mutableStateOf(config.routing.allowInsecure) }
    var muxEnabled by remember(config) { mutableStateOf(config.routing.muxEnabled) }
    var muxConcurrency by remember(config) { mutableFloatStateOf(config.routing.muxConcurrency.toFloat()) }
    var bypassDomainsText by remember(config) { mutableStateOf(config.routing.bypassDomains.joinToString("\n")) }
    var bypassCidrsText by remember(config) { mutableStateOf(config.routing.bypassCidrs.joinToString("\n")) }
    var splitMode by remember(config) { mutableStateOf(config.routing.splitTunnelMode) }
    var selectedPackages by remember(config) { mutableStateOf(config.routing.splitTunnelPackages.toSet()) }
    var appQuery by remember { mutableStateOf("") }

    LaunchedEffect(config) {
        mode = config.routing.mode
        sniffing = config.routing.sniffing
        blockQuic = config.routing.blockQuic
        allowInsecure = config.routing.allowInsecure
        muxEnabled = config.routing.muxEnabled
        muxConcurrency = config.routing.muxConcurrency.toFloat()
        bypassDomainsText = config.routing.bypassDomains.joinToString("\n")
        bypassCidrsText = config.routing.bypassCidrs.joinToString("\n")
        splitMode = config.routing.splitTunnelMode
        selectedPackages = config.routing.splitTunnelPackages.toSet()
    }

    val filteredApps = remember(installedApps, appQuery) {
        val q = appQuery.trim().lowercase()
        if (q.isEmpty()) installedApps
        else installedApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.tabRouting,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = bottomClearance + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "sec_mode") {
                M3SectionLabel(title = strings.labelRoutingMode)
            }

            item(key = "card_policy") {
                M3Card {
                    Column(modifier = Modifier.padding(14.dp)) {
                        M3SegmentedControl(
                            options = listOf(
                                RoutingMode.RULE to strings.labelModeRule,
                                RoutingMode.GLOBAL to strings.labelModeGlobal,
                                RoutingMode.DIRECT to strings.labelModeDirect,
                            ),
                            selected = mode,
                            onSelect = { mode = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    M3Divider()
                    M3ToggleRow(
                        title = strings.labelSniffing,
                        checked = sniffing,
                        onCheckedChange = { sniffing = it },
                    )
                    M3Divider()
                    M3ToggleRow(
                        title = strings.labelBlockQuic,
                        checked = blockQuic,
                        onCheckedChange = { blockQuic = it },
                    )
                    M3Divider()
                    M3ToggleRow(
                        title = strings.labelAllowInsecure,
                        checked = allowInsecure,
                        onCheckedChange = { allowInsecure = it },
                    )
                    M3Divider()
                    M3ToggleRow(
                        title = strings.labelMux,
                        checked = muxEnabled,
                        onCheckedChange = { muxEnabled = it },
                    )
                    if (muxEnabled) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = strings.labelMuxConcurrency,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                Text(
                                    text = "${muxConcurrency.roundToInt()}",
                                    style = AppTheme.tabularStyle(13.sp, FontWeight.SemiBold, colors.primary),
                                )
                            }
                            Slider(
                                value = muxConcurrency,
                                onValueChange = { muxConcurrency = it },
                                valueRange = 1f..32f,
                            )
                        }
                    }
                }
            }

            item(key = "card_bypass") {
                M3Card {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        M3TextField(
                            value = bypassDomainsText,
                            onValueChange = { bypassDomainsText = it },
                            label = strings.labelBypassDomains,
                            singleLine = false,
                            minLines = 2,
                            maxLines = 4,
                        )
                        M3TextField(
                            value = bypassCidrsText,
                            onValueChange = { bypassCidrsText = it },
                            label = strings.labelBypassCidrs,
                            singleLine = false,
                            minLines = 2,
                            maxLines = 4,
                        )
                    }
                }
            }

            item(key = "sec_split") {
                Spacer(Modifier.height(2.dp))
                M3SectionLabel(
                    title = strings.labelSplitTunnel,
                    trailing = {
                        if (splitMode != SplitTunnelMode.DISABLED) {
                            Text(
                                text = "${selectedPackages.size}",
                                style = AppTheme.tabularStyle(13.sp, FontWeight.SemiBold, colors.primary),
                            )
                        }
                    },
                )
            }

            item(key = "card_split") {
                M3Card {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        M3SegmentedControl(
                            options = listOf(
                                SplitTunnelMode.DISABLED to strings.labelSplitDisabled,
                                SplitTunnelMode.ALLOW_LIST to strings.labelSplitAllow,
                                SplitTunnelMode.DISALLOW_LIST to strings.labelSplitDisallow,
                            ),
                            selected = splitMode,
                            onSelect = { splitMode = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (splitMode != SplitTunnelMode.DISABLED) {
                            M3TextField(
                                value = appQuery,
                                onValueChange = { appQuery = it },
                                placeholder = strings.labelSearchApps,
                                singleLine = true,
                            )
                        }
                    }
                }
            }

            if (splitMode != SplitTunnelMode.DISABLED) {
                items(filteredApps, key = { it.packageName }) { app ->
                    val checked = app.packageName in selectedPackages
                    val shape = RoundedCornerShape(14.dp)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .clickable {
                                selectedPackages = if (checked) {
                                    selectedPackages - app.packageName
                                } else {
                                    selectedPackages + app.packageName
                                }
                            },
                        shape = shape,
                        color = if (checked) colors.surfaceContainerHigh else colors.surfaceContainerLow,
                        border = BorderStroke(
                            0.5.dp,
                            if (checked) colors.primary.copy(alpha = 0.45f) else colors.outlineVariant.copy(alpha = 0.35f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedPackages = if (isChecked) {
                                        selectedPackages + app.packageName
                                    } else {
                                        selectedPackages - app.packageName
                                    }
                                },
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = app.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "save_routing") {
                Spacer(Modifier.height(4.dp))
                M3PrimaryButton(
                    text = strings.btnSave,
                    onClick = {
                        val domains = splitTokens(bypassDomainsText)
                        val cidrs = splitTokens(bypassCidrsText)
                        onSaveConfig(
                            config.copy(
                                routing = config.routing.copy(
                                    mode = mode,
                                    sniffing = sniffing,
                                    blockQuic = blockQuic,
                                    allowInsecure = allowInsecure,
                                    muxEnabled = muxEnabled,
                                    muxConcurrency = muxConcurrency.roundToInt().coerceIn(1, 128),
                                    bypassDomains = domains,
                                    bypassCidrs = cidrs,
                                    splitTunnelMode = splitMode,
                                    splitTunnelPackages = selectedPackages.sorted(),
                                ),
                            ),
                        )
                    },
                    icon = Icons.Outlined.Save,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun splitTokens(raw: String): List<String> = raw
    .split(',', '\n', ';', ' ')
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
