// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import org.enpguard.ipc.IEnpGuardVpnControl
import org.enpguard.ipc.IVpnStateCallback
import org.enpguard.model.EnpGuardJson
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus
import org.enpguard.storage.ConfigStore
import org.enpguard.storage.ProfileStore

/**
 * Quick Settings tile for one-tap VPN connect/disconnect from Android's notification shade.
 */
class VpnTileService : TileService() {

    @Volatile
    private var control: IEnpGuardVpnControl? = null

    @Volatile
    private var latestState: VpnStateSnapshot = VpnStateSnapshot()

    private var bound = false

    private val stateCallback = object : IVpnStateCallback.Stub() {
        override fun onStateChanged(stateJson: String?) {
            if (stateJson.isNullOrBlank()) return
            runCatching {
                EnpGuardJson.ipc.decodeFromString<VpnStateSnapshot>(stateJson)
            }.onSuccess { st ->
                latestState = st
                renderTile(st)
            }
        }

        override fun onLogEntry(logEntryJson: String?) = Unit
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val ctrl = IEnpGuardVpnControl.Stub.asInterface(binder) ?: return
            control = ctrl
            runCatching {
                ctrl.registerCallback(stateCallback)
                ctrl.stateJson?.let { raw ->
                    latestState = EnpGuardJson.ipc.decodeFromString(raw)
                    renderTile(latestState)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            control = null
            latestState = VpnStateSnapshot(status = VpnStatus.DISCONNECTED)
            renderTile(latestState)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        if (!bound) {
            val intent = Intent(this, EnpGuardVpnService::class.java).apply {
                action = EnpGuardVpnService.ACTION_CONTROL
            }
            bound = runCatching {
                bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
        }
        renderTile(latestState)
    }

    override fun onStopListening() {
        if (bound) {
            control?.let { runCatching { it.unregisterCallback(stateCallback) } }
            runCatching { unbindService(connection) }
            bound = false
            control = null
        }
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (latestState.status != VpnStatus.DISCONNECTED) {
            val ctrl = control
            if (ctrl != null) {
                runCatching { ctrl.disconnect() }
            } else {
                val stopIntent = Intent(this, EnpGuardVpnService::class.java).apply {
                    action = EnpGuardVpnService.ACTION_DISCONNECT
                }
                runCatching { startService(stopIntent) }
            }
            return
        }

        // Check VPN consent first; if missing, open app UI to prompt VpnService.prepare().
        if (VpnService.prepare(this) != null) {
            openMainApp()
            return
        }

        val targetId = runCatching {
            val cfg = ConfigStore.fromDeviceProtectedStorage(this).load()
            val profiles = ProfileStore.fromDeviceProtectedStorage(this).list()
            ConfigStore.pickAutoConnectProfileId(cfg, profiles, null)
        }.getOrNull()

        if (targetId == null) {
            openMainApp()
            return
        }

        val connectIntent = Intent(this, EnpGuardVpnService::class.java).apply {
            action = EnpGuardVpnService.ACTION_CONNECT
            putExtra(EnpGuardVpnService.EXTRA_PROFILE_ID, targetId)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(connectIntent)
            } else {
                startService(connectIntent)
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                Log.w(TAG, "QS tile FGS start rejected; opening main app", e)
                openMainApp()
            } else {
                Log.w(TAG, "QS tile connect failed: ${e.message}", e)
            }
        }
    }

    private fun renderTile(state: VpnStateSnapshot) {
        val tile = qsTile ?: return
        when (state.status) {
            VpnStatus.CONNECTED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "enpguard"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = state.profile?.name ?: "Connected"
                }
            }
            VpnStatus.CONNECTING -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Connecting…"
                }
            }
            VpnStatus.RECONNECTING -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Reconnecting…"
                }
            }
            VpnStatus.ERROR -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Fail-closed error"
                }
            }
            VpnStatus.DISCONNECTED -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "enpguard"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Off"
                }
            }
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                3,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launch)
        }
    }

    companion object {
        private const val TAG = "VpnTileService"
    }
}
