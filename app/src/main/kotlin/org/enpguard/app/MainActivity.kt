// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.enpguard.app.ui.EnpGuardViewModel
import org.enpguard.app.ui.components.M3SegmentedControl
import org.enpguard.app.ui.i18n.Strings
import org.enpguard.app.ui.screens.DashboardScreen
import org.enpguard.app.ui.screens.DiagnosticsScreen
import org.enpguard.app.ui.screens.LogsScreen
import org.enpguard.app.ui.screens.ProfilesScreen
import org.enpguard.app.ui.screens.RoutingScreen
import org.enpguard.app.ui.screens.SettingsScreen
import org.enpguard.app.ui.theme.EnpGuardTheme
import org.enpguard.vpn.SystemSettingsHelper
import java.io.ByteArrayOutputStream

class MainActivity : ComponentActivity() {

    private val viewModel: EnpGuardViewModel by viewModels()

    private val needsNotifPermission = MutableStateFlow(false)
    private val batteryUnrestricted = MutableStateFlow(false)
    private var pendingConnectProfileId: String? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pid = pendingConnectProfileId
        pendingConnectProfileId = null
        if (result.resultCode == RESULT_OK && pid != null) {
            viewModel.connect(pid)
        } else {
            viewModel.showMessage("VPN permission denied")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        needsNotifPermission.value = !granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_JSON_BYTES) {
                            error("Selected file exceeds ${MAX_IMPORT_JSON_BYTES / (1024 * 1024)} MiB limit")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: error("Unable to read selected file")
            }.onSuccess { raw ->
                viewModel.importDesktopJson(raw)
            }.onFailure { err ->
                viewModel.showMessage("Read error: ${err.message}")
            }
        }
    }

    private val exportJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val json = viewModel.exportDesktopJson()
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(json) }
                    ?: error("Unable to write selected file")
            }.onSuccess {
                viewModel.showMessage("Exported profiles.json")
            }.onFailure { err ->
                viewModel.showMessage("Export failed: ${err.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        refreshSystemPermissions()
        maybePromptNotificationPermissionOnFirstLaunch()

        setContent {
            val darkTheme by viewModel.darkTheme.collectAsState()
            val needsNotif by needsNotifPermission.collectAsState()
            val isBatteryFree by batteryUnrestricted.collectAsState()

            SideEffect {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            EnpGuardTheme(darkTheme = darkTheme) {
                EnpGuardAppRoot(
                    viewModel = viewModel,
                    needsNotificationPermission = needsNotif,
                    isBatteryUnrestricted = isBatteryFree,
                    onRequestNotificationPermission = ::requestNotificationPermission,
                    onConnectRequest = ::requestConnect,
                    onImportDesktopJson = {
                        importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    onExportDesktopJson = {
                        exportJsonLauncher.launch("profiles.json")
                    },
                    onOpenAlwaysOnSettings = {
                        runCatching { startActivity(SystemSettingsHelper.vpnSettingsIntent()) }
                            .onFailure { viewModel.showMessage("Unable to open VPN settings") }
                    },
                    onRequestBatteryExemption = {
                        runCatching { startActivity(SystemSettingsHelper.requestIgnoreBatteryOptimizationsIntent(this)) }
                            .onFailure { viewModel.showMessage("Unable to open battery settings") }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onStartUi()
    }

    override fun onResume() {
        super.onResume()
        refreshSystemPermissions()
    }

    override fun onStop() {
        viewModel.onStopUi()
        super.onStop()
    }

    private fun refreshSystemPermissions() {
        needsNotifPermission.value = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        batteryUnrestricted.value = SystemSettingsHelper.isIgnoringBatteryOptimizations(this)
    }

    private fun maybePromptNotificationPermissionOnFirstLaunch() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!needsNotifPermission.value) return
        val prefs = getSharedPreferences("enpguard_ui_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("notif_prompted", false)) {
            prefs.edit().putBoolean("notif_prompted", true).apply()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = getSharedPreferences("enpguard_ui_prefs", Context.MODE_PRIVATE)
        val alreadyPrompted = prefs.getBoolean("notif_prompted", false)
        val canShowRationale = shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        if (!alreadyPrompted || canShowRationale) {
            prefs.edit().putBoolean("notif_prompted", true).apply()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            runCatching { startActivity(intent) }
        }
    }

    private fun requestConnect(profileId: String) {
        val prepIntent = VpnService.prepare(this)
        if (prepIntent != null) {
            pendingConnectProfileId = profileId
            vpnPermissionLauncher.launch(prepIntent)
        } else {
            viewModel.connect(profileId)
        }
    }

    companion object {
        private const val MAX_IMPORT_JSON_BYTES = 10 * 1024 * 1024
    }
}

private enum class SubScreen { NONE, SETTINGS, TOOLS }

private data class FloatingTabItem(
    val label: String,
    val icon: ImageVector,
)

private val FloatingNavHeight = 62.dp
private val FloatingNavBottomMargin = 10.dp

@Composable
private fun EnpGuardAppRoot(
    viewModel: EnpGuardViewModel,
    needsNotificationPermission: Boolean,
    isBatteryUnrestricted: Boolean,
    onRequestNotificationPermission: () -> Unit,
    onConnectRequest: (String) -> Unit,
    onImportDesktopJson: () -> Unit,
    onExportDesktopJson: () -> Unit,
    onOpenAlwaysOnSettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val lang by viewModel.lang.collectAsState()
    val strings = Strings.of(lang)
    val darkTheme by viewModel.darkTheme.collectAsState()
    val vpnState by viewModel.vpnState.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val selectedProfileId by viewModel.selectedProfileId.collectAsState()
    val config by viewModel.config.collectAsState()
    val pings by viewModel.pings.collectAsState()
    val pingingIds by viewModel.pingingIds.collectAsState()
    val pingingAll by viewModel.pinging.collectAsState()
    val traffic by viewModel.traffic.collectAsState()
    val importing by viewModel.importing.collectAsState()
    val unlockReport by viewModel.unlockReport.collectAsState()
    val unlockTesting by viewModel.unlockTesting.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()

    // 0 = Proxies (Config), 1 = Home (default, center like XrayFA), 2 = Routing
    var mainTab by rememberSaveable { mutableIntStateOf(1) }
    var subScreen by rememberSaveable { mutableStateOf(SubScreen.NONE) }
    var toolsSubTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Unlock Test, 1 = Logs
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    BackHandler(enabled = subScreen != SubScreen.NONE) {
        subScreen = SubScreen.NONE
    }

    val navTabs = listOf(
        FloatingTabItem(strings.tabProfiles, Icons.Outlined.Tune),
        FloatingTabItem(strings.tabDashboard, Icons.Outlined.Language),
        FloatingTabItem(strings.tabRouting, Icons.AutoMirrored.Outlined.AltRoute),
    )

    val navBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val floatingClearance: Dp = navBarInset + FloatingNavHeight + FloatingNavBottomMargin + 16.dp

    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(
                    bottom = if (subScreen == SubScreen.NONE) floatingClearance else navBarInset + 8.dp,
                ),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    shape = RoundedCornerShape(14.dp),
                    containerColor = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        },
    ) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
        ) {
            Crossfade(
                targetState = subScreen,
                animationSpec = tween(160),
                label = "rootScreenTransition",
            ) { screen ->
                when (screen) {
                    SubScreen.SETTINGS -> {
                        SettingsScreen(
                            strings = strings,
                            config = config,
                            lang = lang,
                            darkTheme = darkTheme,
                            isBatteryUnrestricted = isBatteryUnrestricted,
                            onBack = { subScreen = SubScreen.NONE },
                            onSaveConfig = viewModel::saveConfig,
                            onChangeLang = viewModel::setLanguage,
                            onChangeDarkTheme = viewModel::setDarkTheme,
                            onOpenAlwaysOnSettings = onOpenAlwaysOnSettings,
                            onRequestBatteryExemption = onRequestBatteryExemption,
                            onOpenRouting = {
                                subScreen = SubScreen.NONE
                                mainTab = 2
                            },
                            onOpenUnlockTest = {
                                toolsSubTab = 0
                                subScreen = SubScreen.TOOLS
                            },
                            onOpenLogs = {
                                toolsSubTab = 1
                                subScreen = SubScreen.TOOLS
                            },
                        )
                    }

                    SubScreen.TOOLS -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.background)
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .windowInsetsPadding(WindowInsets.navigationBars),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { subScreen = SubScreen.NONE }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back",
                                        tint = colors.onSurface,
                                    )
                                }
                                Text(
                                    text = if (toolsSubTab == 0) strings.tabDiagnostics else strings.tabLogs,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = colors.onSurface,
                                )
                            }
                            M3SegmentedControl(
                                options = listOf(
                                    0 to strings.tabDiagnostics,
                                    1 to strings.tabLogs,
                                ),
                                selected = toolsSubTab,
                                onSelect = { toolsSubTab = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                height = 38.dp,
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (toolsSubTab == 0) {
                                    DiagnosticsScreen(
                                        strings = strings,
                                        report = unlockReport,
                                        testing = unlockTesting,
                                        onRunUnlockTest = viewModel::runUnlockTest,
                                    )
                                } else {
                                    LogsScreen(
                                        strings = strings,
                                        logs = logs,
                                        onClearLogs = viewModel::clearLogs,
                                        onCopied = viewModel::showMessage,
                                    )
                                }
                            }
                        }
                    }

                    SubScreen.NONE -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Crossfade(
                                targetState = mainTab,
                                animationSpec = tween(140),
                                label = "mainTabCrossfade",
                            ) { tab ->
                                when (tab) {
                                    0 -> ProfilesScreen(
                                        strings = strings,
                                        profiles = profiles,
                                        selectedProfileId = selectedProfileId,
                                        vpnState = vpnState,
                                        pings = pings,
                                        pingingIds = pingingIds,
                                        pingingAll = pingingAll,
                                        importing = importing,
                                        bottomClearance = floatingClearance,
                                        onSelectProfile = viewModel::selectProfile,
                                        onImportInput = viewModel::importInput,
                                        onImportDesktopJson = onImportDesktopJson,
                                        onExportDesktopJson = onExportDesktopJson,
                                        onPingAll = viewModel::pingAllProfiles,
                                        onPingOne = viewModel::pingProfile,
                                        onConnect = onConnectRequest,
                                        onDisconnect = viewModel::disconnect,
                                        onToggleInsecure = viewModel::toggleProfileInsecure,
                                        onDelete = viewModel::deleteProfile,
                                        onShowMessage = viewModel::showMessage,
                                    )

                                    1 -> DashboardScreen(
                                        strings = strings,
                                        vpnState = vpnState,
                                        config = config,
                                        profiles = profiles,
                                        selectedProfileId = selectedProfileId,
                                        pings = pings,
                                        pingingIds = pingingIds,
                                        traffic = traffic,
                                        needsNotificationPermission = needsNotificationPermission,
                                        bottomClearance = floatingClearance,
                                        onRequestNotificationPermission = onRequestNotificationPermission,
                                        onChangeRoutingMode = viewModel::setRoutingMode,
                                        onConnect = onConnectRequest,
                                        onDisconnect = viewModel::disconnect,
                                        onPingOne = viewModel::pingProfile,
                                        onOpenProfilesTab = { mainTab = 0 },
                                        onOpenSettings = { subScreen = SubScreen.SETTINGS },
                                    )

                                    else -> RoutingScreen(
                                        strings = strings,
                                        config = config,
                                        installedApps = installedApps,
                                        bottomClearance = floatingClearance,
                                        onSaveConfig = viewModel::saveConfig,
                                    )
                                }
                            }

                            // Soft bottom fade gradient beneath the floating nav pill (XrayFA style)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(floatingClearance + 20.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color.Transparent,
                                            0.45f to colors.background.copy(alpha = 0.65f),
                                            0.78f to colors.background.copy(alpha = 0.92f),
                                            1f to colors.background,
                                        ),
                                    ),
                            )

                            // XrayFA-style Floating Capsule Nav + Detached Circle Action Button
                            FloatingBottomNav(
                                items = navTabs,
                                selectedIndex = mainTab,
                                onSelect = { mainTab = it },
                                onOpenTools = { subScreen = SubScreen.TOOLS },
                                toolsContentDescription = "${strings.tabDiagnostics} & ${strings.tabLogs}",
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(
                                        start = 16.dp,
                                        end = 16.dp,
                                        bottom = navBarInset + FloatingNavBottomMargin,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * XrayFA-style floating pill bottom navigation bar with spring-animated selection capsule
 * and a detached circular action button on the right for Diagnostics & Logs.
 */
@Composable
private fun FloatingBottomNav(
    items: List<FloatingTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onOpenTools: () -> Unit,
    toolsContentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val pillSurfaceColor = colors.surfaceContainerHigh
    val pillBorderColor = colors.outlineVariant.copy(alpha = 0.35f)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier
                .weight(1f, fill = false)
                .width(268.dp)
                .height(FloatingNavHeight),
            shape = CircleShape,
            color = pillSurfaceColor,
            border = BorderStroke(0.5.dp, pillBorderColor),
            shadowElevation = 4.dp,
        ) {
            BoxWithConstraints(modifier = Modifier.padding(5.dp)) {
                val itemWidth = maxWidth / items.size.coerceAtLeast(1)
                val animatedIndex by animateFloatAsState(
                    targetValue = selectedIndex.toFloat(),
                    animationSpec = spring(dampingRatio = 0.92f, stiffness = 460f),
                    label = "floatingNavSelection",
                )

                // Sliding rounded selection indicator
                Box(
                    modifier = Modifier
                        .offset(x = itemWidth * animatedIndex)
                        .width(itemWidth)
                        .fillMaxHeight()
                        .background(colors.onSurface.copy(alpha = 0.09f), CircleShape),
                )

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .selectableGroup(),
                ) {
                    items.forEachIndexed { index, item ->
                        val selected = index == selectedIndex
                        val tint by animateColorAsState(
                            targetValue = if (selected) colors.primary else colors.onSurfaceVariant,
                            animationSpec = tween(180),
                            label = "floatingNavTint",
                        )
                        val interactionSource = remember { MutableInteractionSource() }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .selectable(
                                    selected = selected,
                                    role = Role.Tab,
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = { onSelect(index) },
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier.size(21.dp),
                            )
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.width(12.dp))

        // Detached circular floating button (XrayFA right floating circle) -> Tools (Unlock Test + Logs)
        Surface(
            modifier = Modifier.size(FloatingNavHeight),
            shape = CircleShape,
            color = pillSurfaceColor,
            border = BorderStroke(0.5.dp, pillBorderColor),
            shadowElevation = 4.dp,
            onClick = onOpenTools,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.TravelExplore,
                    contentDescription = toolsContentDescription,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
