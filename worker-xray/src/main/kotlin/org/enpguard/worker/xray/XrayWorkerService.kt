// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.worker.xray

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import org.enpguard.ipc.CoreStatsParcel
import org.enpguard.ipc.ICoreLogCallback
import org.enpguard.ipc.ICoreWorker
import org.json.JSONObject

/**
 * Isolated worker process (:core_xray) hosting the single xray-core Go runtime
 * and hev-socks5-tunnel C/lwIP dataplane.
 *
 * Ownership rule: detaches tunFd via ParcelFileDescriptor.detachFd() and transfers
 * exclusive closing responsibility to libxray_jni.so (closed once in nativeStop / on start error).
 */
class XrayWorkerService : Service() {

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
                return "empty xray configPayload"
            }
            if (auxConfigPayload.isNullOrBlank()) {
                tunFd.close()
                return "empty hev-socks5-tunnel auxConfigPayload"
            }

            // Detach raw fd: libxray_jni.so now owns closing it exactly once.
            val rawFd = tunFd.detachFd()
            val receiver = logCallback?.let { cb ->
                object : NativeLogReceiver {
                    override fun onNativeLog(level: Int, line: String) {
                        try {
                            cb.onLog("xray", levelToName(level), line)
                        } catch (_: Exception) {
                            // Ignore remote dead callback during teardown
                        }
                    }
                }
            }

            return XrayNativeBridge.nativeStart(
                configJson = configPayload,
                hevConfigYaml = auxConfigPayload,
                tunFd = rawFd,
                protectSockName = protectSockName.orEmpty(),
                bootstrapDnsCsv = bootstrapDnsCsv.orEmpty(),
                workDir = workDir.orEmpty(),
                logReceiver = receiver,
            )
        }

        override fun stop(): String? = XrayNativeBridge.nativeStop()

        override fun isRunning(): Boolean = XrayNativeBridge.nativeIsRunning()

        override fun getStats(): CoreStatsParcel {
            val raw = XrayNativeBridge.nativeGetStatsJson() ?: return CoreStatsParcel()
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
            XrayNativeBridge.nativeNotifyNetworkChanged()
        }

        override fun probeActiveDelay(unifiedDelay: Boolean, timeoutMs: Int): String? =
            XrayNativeBridge.nativeProbeActiveDelay(unifiedDelay, timeoutMs)

        override fun probeDelay(
            configPayload: String?,
            protectSockName: String?,
            bootstrapDnsCsv: String?,
            unifiedDelay: Boolean,
            timeoutMs: Int,
        ): String? = XrayNativeBridge.nativeProbeDelay(
            configJson = configPayload.orEmpty(),
            protectSockName = protectSockName.orEmpty(),
            bootstrapDnsCsv = bootstrapDnsCsv.orEmpty(),
            unifiedDelay = unifiedDelay,
            timeoutMs = timeoutMs,
        )
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        runCatching { XrayNativeBridge.nativeStop() }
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
