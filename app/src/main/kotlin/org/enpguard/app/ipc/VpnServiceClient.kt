// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import org.enpguard.ipc.IEnpGuardVpnControl
import org.enpguard.ipc.IVpnStateCallback
import org.enpguard.model.EnpGuardJson
import org.enpguard.model.LogEntry
import org.enpguard.model.PingResult
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.vpn.EnpGuardVpnService

/**
 * Binder client running in :app that binds to isolated EnpGuardVpnService (:vpn)
 * and exposes live connection state and log stream via StateFlow.
 */
class VpnServiceClient(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(VpnStateSnapshot())
    val state: StateFlow<VpnStateSnapshot> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val _bound = MutableStateFlow(false)
    val bound: StateFlow<Boolean> = _bound.asStateFlow()

    @Volatile
    private var service: IEnpGuardVpnControl? = null

    private val callback = object : IVpnStateCallback.Stub() {
        override fun onStateChanged(stateJson: String?) {
            if (stateJson.isNullOrBlank()) return
            runCatching {
                EnpGuardJson.ipc.decodeFromString<VpnStateSnapshot>(stateJson)
            }.onSuccess { _state.value = it }
        }

        override fun onLogEntry(logEntryJson: String?) {
            if (logEntryJson.isNullOrBlank()) return
            runCatching {
                EnpGuardJson.ipc.decodeFromString<LogEntry>(logEntryJson)
            }.onSuccess { entry ->
                val cur = _logs.value
                _logs.value = (cur + entry).takeLast(500)
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val ctrl = IEnpGuardVpnControl.Stub.asInterface(binder) ?: return
            service = ctrl
            _bound.value = true
            scope.launch(Dispatchers.IO) {
                runCatching {
                    ctrl.registerCallback(callback)
                    ctrl.stateJson?.let { raw ->
                        _state.value = EnpGuardJson.ipc.decodeFromString(raw)
                    }
                    ctrl.getRecentLogsJson(200)?.let { rawLogs ->
                        _logs.value = EnpGuardJson.ipc.decodeFromString(
                            ListSerializer(LogEntry.serializer()),
                            rawLogs,
                        )
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            _bound.value = false
        }
    }

    fun clearLogsView() {
        _logs.value = emptyList()
    }

    fun bind() {
        val intent = Intent(context, EnpGuardVpnService::class.java).apply {
            action = EnpGuardVpnService.ACTION_CONTROL
        }
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun unbind() {
        service?.let { ctrl ->
            runCatching { ctrl.unregisterCallback(callback) }
        }
        runCatching { context.unbindService(connection) }
        service = null
        _bound.value = false
    }

    suspend fun connect(profileId: String): String? = withContext(Dispatchers.IO) {
        // Ensure foreground VPN service is started so it survives :app UI closure.
        val startIntent = Intent(context, EnpGuardVpnService::class.java).apply {
            action = EnpGuardVpnService.ACTION_CONNECT
            putExtra(EnpGuardVpnService.EXTRA_PROFILE_ID, profileId)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(startIntent)
        } else {
            context.startService(startIntent)
        }

        if (service == null) {
            bind()
        }
        null
    }

    suspend fun reloadConfig() = withContext(Dispatchers.IO) {
        service?.let { ctrl ->
            runCatching { ctrl.reloadConfig() }
        }
    }

    /**
     * Measures real end-to-end proxy chain latency via :vpn's native xray/mihomo core.
     */
    suspend fun pingProfile(profileId: String): PingResult? = withContext(Dispatchers.IO) {
        var ctrl = service
        if (ctrl == null) {
            bind()
            val deadline = System.currentTimeMillis() + 3_000L
            while (ctrl == null && System.currentTimeMillis() < deadline) {
                delay(50L)
                ctrl = service
            }
        }
        val activeCtrl = ctrl ?: return@withContext null
        runCatching {
            val raw = activeCtrl.pingProfileJson(profileId) ?: return@runCatching null
            EnpGuardJson.ipc.decodeFromString(PingResult.serializer(), raw)
        }.getOrNull()
    }

    suspend fun disconnect(): String? = withContext(Dispatchers.IO) {
        val ctrl = service
        if (ctrl != null) {
            runCatching { ctrl.disconnect() }.getOrElse { it.message }
        } else {
            val stopIntent = Intent(context, EnpGuardVpnService::class.java).apply {
                action = EnpGuardVpnService.ACTION_DISCONNECT
            }
            context.startService(stopIntent)
            null
        }
    }
}
