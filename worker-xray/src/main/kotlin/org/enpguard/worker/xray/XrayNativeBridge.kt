// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.worker.xray

internal interface NativeLogReceiver {
    fun onNativeLog(level: Int, line: String)
}

internal object XrayNativeBridge {
    init {
        System.loadLibrary("xray_jni")
    }

    external fun nativeStart(
        configJson: String,
        hevConfigYaml: String,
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
        configJson: String,
        protectSockName: String,
        bootstrapDnsCsv: String,
        unifiedDelay: Boolean,
        timeoutMs: Int,
    ): String?
}
