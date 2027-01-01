// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Network
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.RemoteCallbackList
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.enpguard.ipc.IEnpGuardVpnControl
import org.enpguard.ipc.IVpnStateCallback
import org.enpguard.model.EnpGuardJson
import org.enpguard.model.LogEntry
import org.enpguard.model.PingResult
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus
import org.enpguard.storage.ConfigStore
import org.enpguard.storage.ProfileStore

/**
 * Isolated VPN ForegroundService (:vpn).
 * - Runs with foregroundServiceType="specialUse" (targetSdk 35)
 * - Tracks physical Wi-Fi/LTE networks via NetworkMonitor (strictly NOT_VPN) and updates setUnderlyingNetworks()
 * - Supports Always-on VPN, Lockdown Mode ("Block connections without VPN"), Direct Boot, and fail-closed auto-restart
 */
class EnpGuardVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val callbacks = RemoteCallbackList<IVpnStateCallback>()

    private lateinit var profileStore: ProfileStore
    private lateinit var configStore: ConfigStore
    private lateinit var logRing: LogRingBuffer
    private lateinit var notifications: NotificationHelper
    private lateinit var controller: CoreBridgeController
    private lateinit var networkMonitor: NetworkMonitor

    @Volatile
    private var isForegroundStarted = false

    private val controlBinder = object : IEnpGuardVpnControl.Stub() {
        private fun verifySameUidCaller() {
            val callingUid = Binder.getCallingUid()
            if (callingUid != Process.myUid()) {
                throw SecurityException("Unauthorized IPC caller uid=$callingUid")
            }
        }

        override fun connect(profileId: String?): String? {
            verifySameUidCaller()
            if (profileId.isNullOrBlank()) return "profileId must not be empty"
            ensureForeground(controller.currentState)
            val result = runBlocking { controller.connect(profileId) }
            return result.exceptionOrNull()?.message
        }

        override fun disconnect(): String? {
            verifySameUidCaller()
            runBlocking { controller.disconnect() }
            stopForegroundCompat()
            return null
        }

        override fun getStateJson(): String {
            verifySameUidCaller()
            return EnpGuardJson.ipc.encodeToString(VpnStateSnapshot.serializer(), controller.currentState)
        }

        override fun getRecentLogsJson(tail: Int): String {
            verifySameUidCaller()
            return EnpGuardJson.ipc.encodeToString(
                ListSerializer(LogEntry.serializer()),
                logRing.snapshot(tail),
            )
        }

        override fun reloadConfig() {
            verifySameUidCaller()
            serviceScope.launch {
                controller.reloadConfigIfActive()
            }
        }

        override fun pingProfileJson(profileId: String?): String {
            verifySameUidCaller()
            val id = profileId.orEmpty()
            val result = if (id.isBlank()) {
                PingResult(profileId = id, ok = false, error = "profileId must not be empty")
            } else {
                runBlocking { controller.pingProfile(id) }
            }
            return EnpGuardJson.ipc.encodeToString(PingResult.serializer(), result)
        }

        override fun registerCallback(callback: IVpnStateCallback?) {
            verifySameUidCaller()
            if (callback == null) return
            callbacks.register(callback)
            runCatching { callback.onStateChanged(getStateJson()) }
        }

        override fun unregisterCallback(callback: IVpnStateCallback?) {
            verifySameUidCaller()
            if (callback != null) {
                callbacks.unregister(callback)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        profileStore = ProfileStore.fromDeviceProtectedStorage(this)
        configStore = ConfigStore.fromDeviceProtectedStorage(this)
        val initialCfg = runCatching { configStore.load() }.getOrNull()
        logRing = LogRingBuffer(initialCfg?.logBufferLines ?: 2000)
        notifications = NotificationHelper(this)
        networkMonitor = NetworkMonitor(
            context = this,
            scope = serviceScope,
            onUnderlyingNetworkChanged = ::handleUnderlyingNetworkChanged,
        )
        controller = CoreBridgeController(
            service = this,
            scope = serviceScope,
            profileStore = profileStore,
            configStore = configStore,
            physicalNetworkProvider = { networkMonitor.currentBestPhysicalNetwork() },
            onStateChanged = ::handleStateChanged,
            onLog = ::handleLog,
        )
        networkMonitor.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground(controller.currentState)

        when (intent?.action) {
            ACTION_DISCONNECT -> {
                serviceScope.launch {
                    controller.disconnect()
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_RETRY -> {
                serviceScope.launch {
                    controller.retryLastProfile()
                }
                return START_STICKY
            }
            ACTION_CONNECT -> {
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
                if (!profileId.isNullOrBlank()) {
                    serviceScope.launch {
                        val res = controller.connect(profileId)
                        if (res.isFailure && controller.currentState.status == VpnStatus.DISCONNECTED) {
                            stopForegroundCompat()
                            stopSelf()
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_AUTO_CONNECT -> {
                controller.startBootAutoConnect(forceEvenIfAutoConnectDisabled = false)
                return START_STICKY
            }
            SERVICE_INTERFACE, null -> {
                // Triggered directly by Android system Always-on VPN / Lockdown Mode
                handleLog("vpn", "info", "Started by system Always-on VPN (action=${intent?.action})")
                controller.startBootAutoConnect(forceEvenIfAutoConnectDisabled = true)
                return START_STICKY
            }
            else -> return START_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action == ACTION_CONTROL) {
            return controlBinder
        }
        return super.onBind(intent)
    }

    override fun onRevoke() {
        handleLog("vpn", "warn", "VPN permission revoked by system")
        serviceScope.launch {
            controller.disconnect()
            stopForegroundCompat()
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        networkMonitor.stop()
        runBlocking { runCatching { controller.disconnect() } }
        stopForegroundCompat()
        callbacks.kill()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun handleUnderlyingNetworkChanged(bestPhysical: Network?, networkChanged: Boolean) {
        try {
            val underlying: Array<Network> = if (bestPhysical != null) {
                arrayOf(bestPhysical)
            } else {
                emptyArray()
            }
            setUnderlyingNetworks(underlying)
            handleLog(
                "vpn",
                "info",
                "Underlying physical network updated: ${bestPhysical?.toString() ?: "offline"} (networkChanged=$networkChanged)",
            )
        } catch (e: Exception) {
            handleLog("vpn", "warn", "setUnderlyingNetworks failed: ${e.message}")
        }

        controller.onUnderlyingNetworkChanged(bestPhysical, networkChanged)
    }

    private fun ensureForeground(state: VpnStateSnapshot) {
        val notification = notifications.build(state)
        if (!isForegroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationHelper.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NotificationHelper.NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } else {
            notifications.update(state)
        }
    }

    private fun stopForegroundCompat() {
        if (isForegroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
    }

    private fun handleStateChanged(state: VpnStateSnapshot) {
        if (isForegroundStarted) {
            notifications.update(state)
        }
        val json = EnpGuardJson.ipc.encodeToString(VpnStateSnapshot.serializer(), state)
        broadcastToCallbacks { it.onStateChanged(json) }
    }

    private fun handleLog(source: String, level: String, line: String) {
        val entry = logRing.append(source, level, line)
        if (BuildConfig.DEBUG) {
            Log.d("EnpGuard[$source]", entry.line)
        }
        val json = EnpGuardJson.ipc.encodeToString(LogEntry.serializer(), entry)
        broadcastToCallbacks { it.onLogEntry(json) }
    }

    private inline fun broadcastToCallbacks(action: (IVpnStateCallback) -> Unit) {
        val count = callbacks.beginBroadcast()
        try {
            for (i in 0 until count) {
                runCatching { action(callbacks.getBroadcastItem(i)) }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    companion object {
        const val ACTION_CONTROL = "org.enpguard.vpn.ACTION_CONTROL"
        const val ACTION_CONNECT = "org.enpguard.vpn.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "org.enpguard.vpn.ACTION_DISCONNECT"
        const val ACTION_RETRY = "org.enpguard.vpn.ACTION_RETRY"
        const val ACTION_AUTO_CONNECT = "org.enpguard.vpn.ACTION_AUTO_CONNECT"
        const val EXTRA_PROFILE_ID = "profile_id"
    }
}
