// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import android.os.Build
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.BuildConfig
import org.enpguard.app.ui.components.EnpGuardMark
import org.enpguard.app.ui.components.M3Card
import org.enpguard.app.ui.components.M3Divider
import org.enpguard.app.ui.components.M3PrimaryButton
import org.enpguard.app.ui.components.M3SectionLabel
import org.enpguard.app.ui.components.M3SegmentedControl
import org.enpguard.app.ui.components.M3TextField
import org.enpguard.app.ui.components.M3ToggleRow
import org.enpguard.app.ui.i18n.AppLang
import org.enpguard.app.ui.i18n.AppStrings
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.AppConfig

/**
 * XrayFA-style Settings screen:
 * back arrow + large clean headline, calm primary-tinted section headers,
 * grouped 20.dp rounded Material 3 surface cards with leading primary-tinted icons.
 */
@Composable
fun SettingsScreen(
    strings: AppStrings,
    config: AppConfig,
    lang: AppLang,
    darkTheme: Boolean,
    isBatteryUnrestricted: Boolean,
    onBack: () -> Unit,
    onSaveConfig: (AppConfig) -> Unit,
    onChangeLang: (AppLang) -> Unit,
    onChangeDarkTheme: (Boolean) -> Unit,
    onOpenAlwaysOnSettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenRouting: () -> Unit,
    onOpenUnlockTest: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val palette = AppTheme.palette

    var enableIpv6 by remember(config) { mutableStateOf(config.tun.enableIpv6) }
    var mtuText by remember(config) { mutableStateOf(config.tun.mtu.toString()) }
    var tunIpv4Text by remember(config) { mutableStateOf(config.tun.ipv4) }
    var fakeIpPoolText by remember(config) { mutableStateOf(config.tun.fakeIpV4Pool) }
    var dnsText by remember(config) { mutableStateOf(config.tun.dns.joinToString(", ")) }
    var bootstrapDnsText by remember(config) { mutableStateOf(config.bootstrapDns.joinToString(", ")) }
    var unifiedDelay by remember(config) { mutableStateOf(config.unifiedDelay) }
    var autoConnect by remember(config) { mutableStateOf(config.autoConnect.enabled) }
    var autoRestart by remember(config) { mutableStateOf(config.autoRestart) }
    var maxRestartsText by remember(config) { mutableStateOf(config.maxRestarts.toString()) }

    LaunchedEffect(config) {
        enableIpv6 = config.tun.enableIpv6
        mtuText = config.tun.mtu.toString()
        tunIpv4Text = config.tun.ipv4
        fakeIpPoolText = config.tun.fakeIpV4Pool
        dnsText = config.tun.dns.joinToString(", ")
        bootstrapDnsText = config.bootstrapDns.joinToString(", ")
        unifiedDelay = config.unifiedDelay
        autoConnect = config.autoConnect.enabled
        autoRestart = config.autoRestart
        maxRestartsText = config.maxRestarts.toString()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        // Back arrow top bar (exact XrayFA Settings header)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.onSurface,
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "headline") {
                Text(
                    text = strings.tabSettings,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
                )
            }

            // General section
            item(key = "sec_general") {
                M3SectionLabel(title = if (lang == AppLang.RU) "Основные" else "General")
            }
            item(key = "card_general") {
                M3Card {
                    M3ToggleRow(
                        icon = Icons.Outlined.Palette,
                        title = strings.labelDarkTheme,
                        checked = darkTheme,
                        onCheckedChange = onChangeDarkTheme,
                    )
                    M3Divider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Translate,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = strings.labelLanguage,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        M3SegmentedControl(
                            options = listOf(AppLang.EN to "EN", AppLang.RU to "RU"),
                            selected = lang,
                            onSelect = onChangeLang,
                            modifier = Modifier.width(116.dp),
                            height = 34.dp,
                        )
                    }
                    M3Divider()
                    M3ToggleRow(
                        icon = Icons.Outlined.PowerSettingsNew,
                        title = strings.labelAutoConnect,
                        checked = autoConnect,
                        onCheckedChange = { autoConnect = it },
                    )
                    M3Divider()
                    M3ToggleRow(
                        icon = Icons.Outlined.Refresh,
                        title = strings.labelAutoRestart,
                        checked = autoRestart,
                        onCheckedChange = { autoRestart = it },
                    )
                    M3Divider()
                    M3ToggleRow(
                        icon = Icons.Outlined.Speed,
                        title = strings.labelUnifiedDelay,
                        checked = unifiedDelay,
                        onCheckedChange = { unifiedDelay = it },
                    )
                }
            }

            // Network & TUN section
            item(key = "sec_network") {
                Spacer(Modifier.height(2.dp))
                M3SectionLabel(title = strings.labelTunDetails)
            }
            item(key = "card_network") {
                M3Card {
                    M3ToggleRow(
                        icon = Icons.Outlined.Public,
                        title = strings.labelIpv6Enable,
                        subtitle = if (!enableIpv6) strings.labelIpv6BlockedDesc else null,
                        checked = enableIpv6,
                        onCheckedChange = { enableIpv6 = it },
                    )
                    M3Divider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            M3TextField(
                                value = mtuText,
                                onValueChange = { mtuText = it.filter(Char::isDigit) },
                                label = strings.labelMtu,
                                numeric = true,
                                modifier = Modifier.weight(0.38f),
                            )
                            M3TextField(
                                value = tunIpv4Text,
                                onValueChange = { tunIpv4Text = it },
                                label = strings.labelTunIpv4,
                                numeric = true,
                                modifier = Modifier.weight(0.62f),
                            )
                        }
                        M3TextField(
                            value = fakeIpPoolText,
                            onValueChange = { fakeIpPoolText = it },
                            label = strings.labelFakeIpPool,
                            numeric = true,
                        )
                        M3TextField(
                            value = dnsText,
                            onValueChange = { dnsText = it },
                            label = strings.labelDnsServers,
                            numeric = true,
                        )
                        M3TextField(
                            value = bootstrapDnsText,
                            onValueChange = { bootstrapDnsText = it },
                            label = strings.labelBootstrapDns,
                            numeric = true,
                        )
                        M3TextField(
                            value = maxRestartsText,
                            onValueChange = { maxRestartsText = it.filter(Char::isDigit) },
                            label = strings.labelMaxRestarts,
                            numeric = true,
                        )
                        M3PrimaryButton(
                            text = strings.btnSave,
                            onClick = {
                                val parsedMtu = mtuText.toIntOrNull() ?: config.tun.mtu
                                val parsedMaxRestarts = maxRestartsText.toIntOrNull() ?: config.maxRestarts
                                val parsedDns = dnsText.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                                val parsedBootstrap = bootstrapDnsText.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                                onSaveConfig(
                                    config.copy(
                                        unifiedDelay = unifiedDelay,
                                        autoRestart = autoRestart,
                                        maxRestarts = parsedMaxRestarts,
                                        bootstrapDns = parsedBootstrap.ifEmpty { config.bootstrapDns },
                                        autoConnect = config.autoConnect.copy(enabled = autoConnect),
                                        tun = config.tun.copy(
                                            mtu = parsedMtu,
                                            ipv4 = tunIpv4Text.trim(),
                                            enableIpv6 = enableIpv6,
                                            fakeIpV4Pool = fakeIpPoolText.trim(),
                                            dns = parsedDns.ifEmpty { config.tun.dns },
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

            // System & Tools section (XrayFA style navigation rows)
            item(key = "sec_system") {
                Spacer(Modifier.height(2.dp))
                M3SectionLabel(title = "Android")
            }
            item(key = "card_system") {
                M3Card {
                    SettingsNavRow(
                        icon = Icons.AutoMirrored.Outlined.AltRoute,
                        title = strings.tabRouting,
                        subtitle = strings.labelSplitTunnel,
                        onClick = onOpenRouting,
                    )
                    M3Divider()
                    SettingsNavRow(
                        icon = Icons.Outlined.TravelExplore,
                        title = strings.tabDiagnostics,
                        subtitle = strings.btnRunUnlock,
                        onClick = onOpenUnlockTest,
                    )
                    M3Divider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Terminal,
                        title = strings.tabLogs,
                        subtitle = null,
                        onClick = onOpenLogs,
                    )
                    M3Divider()
                    SettingsNavRow(
                        icon = Icons.Outlined.VpnLock,
                        title = strings.labelAlwaysOnBtn,
                        subtitle = null,
                        onClick = onOpenAlwaysOnSettings,
                    )
                    M3Divider()
                    SettingsNavRow(
                        icon = Icons.Outlined.BatteryChargingFull,
                        title = strings.labelBatteryBtn,
                        subtitle = if (isBatteryUnrestricted) strings.labelBatteryGranted else strings.labelBatteryRestricted,
                        subtitleColor = if (isBatteryUnrestricted) palette.ok else palette.warn,
                        onClick = onRequestBatteryExemption,
                    )
                }
            }

            // About footer
            item(key = "about") {
                val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
                M3Card {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        EnpGuardMark(
                            moonTint = Color(0xFFFCD34D),
                            batTint = colors.onSurface,
                            size = 46.dp,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "EnpGuard v${BuildConfig.VERSION_NAME}",
                                style = AppTheme.tabularStyle(15.sp, FontWeight.SemiBold, colors.onSurface),
                            )
                            Text(
                                text = strings.labelAboutLicense,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                text = "$primaryAbi · API ${Build.VERSION.SDK_INT}",
                                style = AppTheme.tabularStyle(12.sp, FontWeight.Normal, colors.onSurfaceVariant),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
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
                    color = subtitleColor,
                )
            }
        }
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}
