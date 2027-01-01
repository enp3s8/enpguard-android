// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.worker.mihomo

internal interface NativeLogReceiver {
    fun onNativeLog(level: Int, line: String)
}

internal object MihomoNativeBridge {
    init {
        System.loadLibrary("mihomo_jni")
    }

    external fun nativeStart(
        configYaml: String,
        tunFd: Int,
        protectSockName: String,
        bootstrapDnsCsv: String,
        workDir: String,
        logReceiver: NativeLogReceiver?,
    ): String?

    external fun nativeStop(): String?

    external fun nativeIsRunning(): Boolean

    external fun nativeGetStatsJson(): String?

    external fun nativeNotifyNetworkChanged()

    external fun nativeProbeActiveDelay(unifiedDelay: Boolean, timeoutMs: Int): String?

    external fun nativeProbeDelay(
        configYaml: String,
        protectSockName: String,
        bootstrapDnsCsv: String,
        unifiedDelay: Boolean,
        timeoutMs: Int,
    ): String?
}
