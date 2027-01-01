// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.enpguard.app.ipc.VpnServiceClient
import org.enpguard.app.ui.i18n.AppLang
import org.enpguard.diagnostics.ProfilePinger
import org.enpguard.diagnostics.UnlockTester
import org.enpguard.model.AppConfig
import org.enpguard.model.Engine
import org.enpguard.model.LogEntry
import org.enpguard.model.PingResult
import org.enpguard.model.Profile
import org.enpguard.model.Protocol
import org.enpguard.model.RoutingMode
import org.enpguard.model.UnlockReport
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus
import org.enpguard.parser.SubscriptionParser
import org.enpguard.parser.UriParser
import org.enpguard.storage.ConfigStore
import org.enpguard.storage.ProfileStore
import java.util.Locale

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
)

data class TrafficHistory(
    val rxBps: Double = 0.0,
    val txBps: Double = 0.0,
    val rxSeries: List<Double> = List(TRAFFIC_POINTS) { 0.0 },
    val txSeries: List<Double> = List(TRAFFIC_POINTS) { 0.0 },
) {
    companion object {
        const val TRAFFIC_POINTS = 60
    }
}

class EnpGuardViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx: Context = application.applicationContext
    private val prefs = ctx.getSharedPreferences("enpguard_ui_prefs", Context.MODE_PRIVATE)
    private val profileStore = ProfileStore.fromDeviceProtectedStorage(ctx)
    private val configStore = ConfigStore.fromDeviceProtectedStorage(ctx)
    val vpnClient = VpnServiceClient(ctx, viewModelScope)

    val vpnState: StateFlow<VpnStateSnapshot> = vpnClient.state
    val logs: StateFlow<List<LogEntry>> = vpnClient.logs

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    private val _selectedProfileId = MutableStateFlow<String?>(null)
    val selectedProfileId: StateFlow<String?> = _selectedProfileId.asStateFlow()

    private val _config = MutableStateFlow(AppConfig.default())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    private val _pings = MutableStateFlow<Map<String, PingResult>>(emptyMap())
    val pings: StateFlow<Map<String, PingResult>> = _pings.asStateFlow()

    private val _pingingIds = MutableStateFlow<Set<String>>(emptySet())
    val pingingIds: StateFlow<Set<String>> = _pingingIds.asStateFlow()

    private val _pinging = MutableStateFlow(false)
    val pinging: StateFlow<Boolean> = _pinging.asStateFlow()

    private val _traffic = MutableStateFlow(TrafficHistory())
    val traffic: StateFlow<TrafficHistory> = _traffic.asStateFlow()

    private val _unlockReport = MutableStateFlow<UnlockReport?>(null)
    val unlockReport: StateFlow<UnlockReport?> = _unlockReport.asStateFlow()

    private val _unlockTesting = MutableStateFlow(false)
    val unlockTesting: StateFlow<Boolean> = _unlockTesting.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _lang = MutableStateFlow(loadSavedLang())
    val lang: StateFlow<AppLang> = _lang.asStateFlow()

    private val _darkTheme = MutableStateFlow(prefs.getBoolean("dark_theme", true))
    val darkTheme: StateFlow<Boolean> = _darkTheme.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        refreshFromDisk()
        loadInstalledApps()
        startTrafficSampler()
    }

    private fun startTrafficSampler() {
        viewModelScope.launch(Dispatchers.Default) {
            val rxRing = ArrayDeque<Double>(TrafficHistory.TRAFFIC_POINTS).apply {
                repeat(TrafficHistory.TRAFFIC_POINTS) { addLast(0.0) }
            }
            val txRing = ArrayDeque<Double>(TrafficHistory.TRAFFIC_POINTS).apply {
                repeat(TrafficHistory.TRAFFIC_POINTS) { addLast(0.0) }
            }
            var prevRx = -1L
            var prevTx = -1L
            var prevSampleNs = System.nanoTime()

            while (isActive) {
                delay(1000L)
                val snap = vpnState.value
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - prevSampleNs) / 1_000_000_000.0).coerceAtLeast(0.25)
                prevSampleNs = nowNs

                val rxBps: Double
                val txBps: Double
                if (snap.status == VpnStatus.CONNECTED) {
                    if (prevRx >= 0L && snap.rxBytes >= prevRx && snap.txBytes >= prevTx) {
                        rxBps = (snap.rxBytes - prevRx) / dtSec
                        txBps = (snap.txBytes - prevTx) / dtSec
                    } else {
                        rxBps = 0.0
                        txBps = 0.0
                    }
                    prevRx = snap.rxBytes
                    prevTx = snap.txBytes
                } else {
                    prevRx = -1L
                    prevTx = -1L
                    rxBps = 0.0
                    txBps = 0.0
                }

                if (rxRing.size >= TrafficHistory.TRAFFIC_POINTS) rxRing.removeFirst()
                if (txRing.size >= TrafficHistory.TRAFFIC_POINTS) txRing.removeFirst()
                rxRing.addLast(rxBps)
                txRing.addLast(txBps)

                _traffic.value = TrafficHistory(
                    rxBps = rxBps,
                    txBps = txBps,
                    rxSeries = rxRing.toList(),
                    txSeries = txRing.toList(),
                )
            }
        }
    }

    fun onStartUi() {
        vpnClient.bind()
        refreshFromDisk()
    }

    fun onStopUi() {
        vpnClient.unbind()
    }

    fun refreshFromDisk() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = runCatching { profileStore.list() }.getOrDefault(emptyList())
            val cfg = runCatching { configStore.load() }.getOrDefault(AppConfig.default())
            _profiles.value = list
            _config.value = cfg
            val curSel = _selectedProfileId.value
            if (curSel == null || list.none { it.id == curSel }) {
                _selectedProfileId.value = ConfigStore.pickAutoConnectProfileId(
                    cfg,
                    list,
                    vpnState.value.profile?.id,
                )
            }
        }
    }

    fun selectProfile(profileId: String) {
        _selectedProfileId.value = profileId
    }

    fun importInput(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _importing.value = true
            try {
                if (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    val res = SubscriptionParser.fetchSubscription(trimmed)
                    val saved = profileStore.addMany(res.profiles)
                    _profiles.value = profileStore.list()
                    if (_selectedProfileId.value == null && saved.isNotEmpty()) {
                        _selectedProfileId.value = saved.first().id
                    }
                    val warnNote = if (res.warnings.isNotEmpty()) " (${res.warnings.size} skipped)" else ""
                    _messages.tryEmit("Imported ${saved.size} profile(s)$warnNote")
                } else {
                    val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    if (lines.size == 1 && lines[0].contains("://")) {
                        val parsed = UriParser.parseUri(lines[0])
                        val saved = profileStore.add(parsed)
                        _profiles.value = profileStore.list()
                        _selectedProfileId.value = saved.id
                        _messages.tryEmit("Imported '${saved.name}' [${saved.engine.name}]")
                    } else {
                        val res = SubscriptionParser.parseSubscription(trimmed.toByteArray(Charsets.UTF_8))
                        val saved = profileStore.addMany(res.profiles)
                        _profiles.value = profileStore.list()
                        if (saved.isNotEmpty()) _selectedProfileId.value = saved.first().id
                        _messages.tryEmit("Imported ${saved.size} profile(s)")
                    }
                }
            } catch (e: Exception) {
                _messages.tryEmit("Import failed: ${e.message}")
            } finally {
                _importing.value = false
            }
        }
    }

    fun importDesktopJson(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { profileStore.importDesktopJson(rawJson) }
                .onSuccess { saved ->
                    _profiles.value = profileStore.list()
                    if (_selectedProfileId.value == null && saved.isNotEmpty()) {
                        _selectedProfileId.value = saved.first().id
                    }
                    _messages.tryEmit("Imported ${saved.size} profile(s) from profiles.json")
                }
                .onFailure { err ->
                    _messages.tryEmit("JSON import failed: ${err.message}")
                }
        }
    }

    fun exportDesktopJson(): String = profileStore.exportJson()

    fun deleteProfile(profileId: String) {
        val activeId = vpnState.value.profile?.id
        if (activeId == profileId && vpnState.value.status != VpnStatus.DISCONNECTED) {
            _messages.tryEmit("Cannot delete active profile while VPN is running")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { profileStore.delete(profileId) }
                .onSuccess {
                    val list = profileStore.list()
                    _profiles.value = list
                    if (_selectedProfileId.value == profileId) {
                        _selectedProfileId.value = list.firstOrNull()?.id
                    }
                    _messages.tryEmit("Profile deleted")
                }
                .onFailure { _messages.tryEmit("Delete failed: ${it.message}") }
        }
    }

    fun connect(profileId: String) {
        _selectedProfileId.value = profileId
        viewModelScope.launch {
            val err = vpnClient.connect(profileId)
            if (err != null) _messages.tryEmit("Connect error: $err")
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            val err = vpnClient.disconnect()
            if (err != null) _messages.tryEmit("Disconnect error: $err")
        }
    }

    fun setRoutingMode(mode: RoutingMode) {
        val current = _config.value
        if (current.routing.mode == mode) return
        saveConfig(current.copy(routing = current.routing.copy(mode = mode)))
    }

    fun toggleProfileInsecure(profile: Profile) {
        if (profile.engine != Engine.MIHOMO || profile.protocol == Protocol.WIREGUARD) {
            _messages.tryEmit("Insecure TLS toggle is only supported for Mihomo profiles")
            return
        }
        val next = !profile.security.insecure
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { profileStore.setInsecure(profile.id, next) }
                .onSuccess { updated ->
                    _profiles.value = profileStore.list()
                    if (vpnState.value.profile?.id == profile.id && vpnState.value.status != VpnStatus.DISCONNECTED) {
                        vpnClient.reloadConfig()
                    }
                    _messages.tryEmit(
                        if (updated.security.insecure) {
                            "Disabled TLS certificate check for ${updated.name}"
                        } else {
                            "Enabled strict TLS certificate check for ${updated.name}"
                        },
                    )
                }
                .onFailure { err ->
                    _messages.tryEmit("Update failed: ${err.message}")
                }
        }
    }

    fun saveConfig(updated: AppConfig) {
        viewModelScope.launch(Dispatchers.IO) {
            val validation = updated.validate()
            if (validation.isFailure) {
                _messages.tryEmit("Invalid config: ${validation.exceptionOrNull()?.message}")
                return@launch
            }
            runCatching { configStore.save(updated) }
                .onSuccess { saved ->
                    _config.value = saved
                    vpnClient.reloadConfig()
                    _messages.tryEmit("Settings saved")
                }
                .onFailure { err ->
                    _messages.tryEmit("Save failed: ${err.message}")
                }
        }
    }

    fun pingProfile(profile: Profile) {
        if (profile.id in _pingingIds.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _pingingIds.value = _pingingIds.value + profile.id
            try {
                val res = measureProfileEndToEndPing(profile)
                _pings.value = _pings.value + (profile.id to res)
            } finally {
                _pingingIds.value = _pingingIds.value - profile.id
            }
        }
    }

    fun pingAllProfiles() {
        if (_pinging.value) return
        val targets = _profiles.value
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _pinging.value = true
            _pingingIds.value = _pingingIds.value + targets.map { it.id }
            try {
                val sem = Semaphore(4)
                val results = coroutineScope {
                    targets.map { profile ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                val r = measureProfileEndToEndPing(profile)
                                _pings.value = _pings.value + (profile.id to r)
                                profile.id to r
                            }
                        }
                    }.awaitAll().toMap()
                }
                _pings.value = _pings.value + results
            } finally {
                _pingingIds.value = _pingingIds.value - targets.map { it.id }.toSet()
                _pinging.value = false
            }
        }
    }

    private suspend fun measureProfileEndToEndPing(profile: Profile): PingResult {
        val nativeResult = vpnClient.pingProfile(profile.id)
        if (nativeResult != null) {
            return nativeResult
        }
        // Fallback when :vpn binder is temporarily unavailable while VPN tunnel is already active.
        val snap = vpnState.value
        if (snap.status == VpnStatus.CONNECTED &&
            snap.profile?.id == profile.id &&
            _config.value.routing.mode != RoutingMode.DIRECT
        ) {
            return ProfilePinger.pingActiveTunnel(profile.id, _config.value.unifiedDelay)
        }
        return PingResult(
            profileId = profile.id,
            ok = false,
            error = "VPN service unavailable for end-to-end probe",
        )
    }

    fun runUnlockTest() {
        if (_unlockTesting.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _unlockTesting.value = true
            try {
                val viaVpn = vpnState.value.status == VpnStatus.CONNECTED
                _unlockReport.value = UnlockTester.runUnlockTest(viaProxy = viaVpn)
            } catch (e: Exception) {
                _messages.tryEmit("Unlock test error: ${e.message}")
            } finally {
                _unlockTesting.value = false
            }
        }
    }

    fun clearLogs() {
        vpnClient.clearLogsView()
    }

    fun showMessage(text: String) {
        _messages.tryEmit(text)
    }

    fun setLanguage(next: AppLang) {
        _lang.value = next
        prefs.edit().putString("lang", next.name).apply()
    }

    fun setDarkTheme(dark: Boolean) {
        _darkTheme.value = dark
        prefs.edit().putBoolean("dark_theme", dark).apply()
    }

    private fun loadSavedLang(): AppLang {
        val saved = prefs.getString("lang", null)
        if (saved != null) {
            return runCatching { AppLang.valueOf(saved) }.getOrDefault(AppLang.EN)
        }
        return if (Locale.getDefault().language.equals("ru", ignoreCase = true)) {
            AppLang.RU
        } else {
            AppLang.EN
        }
    }

    private fun loadInstalledApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = ctx.packageManager
                val ownPkg = ctx.packageName
                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(launcherIntent, 0)
                    .mapNotNull { info ->
                        val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                        if (pkg == ownPkg) return@mapNotNull null
                        val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                        InstalledAppInfo(packageName = pkg, label = label)
                    }
                    .distinctBy { it.packageName }
                    .sortedBy { it.label.lowercase() }
            }
            _installedApps.value = apps
        }
    }
}
