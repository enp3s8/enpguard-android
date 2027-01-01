// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui

import org.enpguard.model.Protocol
import java.util.Locale

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1_099_511_627_776L -> String.format(Locale.US, "%.2f TiB", b / 1_099_511_627_776.0)
            b >= 1_073_741_824L -> String.format(Locale.US, "%.2f GiB", b / 1_073_741_824.0)
            b >= 1_048_576L -> String.format(Locale.US, "%.1f MiB", b / 1_048_576.0)
            b >= 1_024L -> String.format(Locale.US, "%.1f KiB", b / 1_024.0)
            else -> "$b B"
        }
    }

    fun formatRate(bytesPerSec: Double): String {
        if (!bytesPerSec.isFinite() || bytesPerSec < 1.0) return "0 B/s"
        if (bytesPerSec < 1024.0) return "${bytesPerSec.toLong()} B/s"
        val units = arrayOf("KiB/s", "MiB/s", "GiB/s", "TiB/s")
        var v = bytesPerSec / 1024.0
        var idx = 0
        while (v >= 1024.0 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return String.format(Locale.US, "%.1f %s", v, units[idx])
    }

    fun formatUptime(sec: Long): String {
        val s = sec.coerceAtLeast(0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, r)
    }

    fun shortProtocol(protocol: Protocol): String = when (protocol) {
        Protocol.VLESS -> "VLESS"
        Protocol.HYSTERIA2 -> "HY2"
        Protocol.TROJAN -> "TROJAN"
        Protocol.TUIC -> "TUIC"
        Protocol.WIREGUARD -> "WG"
        Protocol.MIHOMO_RAW -> "YAML"
    }
}
