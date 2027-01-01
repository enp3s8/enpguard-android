// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.worker.mihomo

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import org.enpguard.ipc.CoreStatsParcel
import org.enpguard.ipc.ICoreLogCallback
import org.enpguard.ipc.ICoreWorker
import org.json.JSONObject

/**
 * Isolated worker process (:core_mihomo) hosting the single mihomo Go runtime
 * operating directly on the Android VpnService TUN file descriptor.
 *
 * Ownership rule: detaches tunFd via ParcelFileDescriptor.detachFd() and transfers
 * exclusive closing responsibility into Go (libmihomo_bridge -> sing-tun NativeTun).
 */
class MihomoWorkerService : Service() {

    private val binder = object : ICoreWorker.Stub() {
        override fun start(
            configPayload: String?,
            auxConfigPayload: String?,
            tunFd: ParcelFileDescriptor?,
            protectSockName: String?,
            bootstrapDnsCsv: String?,
            workDir: String?,
            logCallback: ICoreLogCallback?,
        ): String? {
            if (tunFd == null) {
                return "missing tunFd"
            }
            if (configPayload.isNullOrBlank()) {
                tunFd.close()
                return "empty mihomo configPayload"
            }

            // Detach raw fd: libmihomo_bridge / sing-tun now owns closing it exactly once.
            val rawFd = tunFd.detachFd()
            val receiver = logCallback?.let { cb ->
                object : NativeLogReceiver {
                    override fun onNativeLog(level: Int, line: String) {
                        try {
                            cb.onLog("mihomo", levelToName(level), line)
                        } catch (_: Exception) {
                            // Ignore remote dead callback during teardown
                        }
                    }
                }
            }

            return MihomoNativeBridge.nativeStart(
                configYaml = configPayload,
                tunFd = rawFd,
                protectSockName = protectSockName.orEmpty(),
                bootstrapDnsCsv = bootstrapDnsCsv.orEmpty(),
                workDir = workDir.orEmpty(),
                logReceiver = receiver,
            )
        }

        override fun stop(): String? = MihomoNativeBridge.nativeStop()

        override fun isRunning(): Boolean = MihomoNativeBridge.nativeIsRunning()

        override fun getStats(): CoreStatsParcel {
            val raw = MihomoNativeBridge.nativeGetStatsJson() ?: return CoreStatsParcel()
            return try {
                val obj = JSONObject(raw)
                CoreStatsParcel(
                    txBytes = obj.optLong("tx_bytes", 0L),
                    rxBytes = obj.optLong("rx_bytes", 0L),
                    activeConnections = obj.optInt("active_conns", 0),
                )
            } catch (_: Exception) {
                CoreStatsParcel()
            }
        }

        override fun notifyNetworkChanged() {
            MihomoNativeBridge.nativeNotifyNetworkChanged()
        }

        override fun probeActiveDelay(unifiedDelay: Boolean, timeoutMs: Int): String? =
            MihomoNativeBridge.nativeProbeActiveDelay(unifiedDelay, timeoutMs)

        override fun probeDelay(
            configPayload: String?,
            protectSockName: String?,
            bootstrapDnsCsv: String?,
            unifiedDelay: Boolean,
            timeoutMs: Int,
        ): String? = MihomoNativeBridge.nativeProbeDelay(
            configYaml = configPayload.orEmpty(),
            protectSockName = protectSockName.orEmpty(),
            bootstrapDnsCsv = bootstrapDnsCsv.orEmpty(),
            unifiedDelay = unifiedDelay,
            timeoutMs = timeoutMs,
        )
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        runCatching { MihomoNativeBridge.nativeStop() }
        super.onDestroy()
    }

    private fun levelToName(level: Int): String = when (level) {
        1 -> "debug"
        2 -> "info"
        3 -> "warn"
        4 -> "error"
        else -> "info"
    }
}
