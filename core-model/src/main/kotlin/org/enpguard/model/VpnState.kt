// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class VpnStatus {
    @SerialName("disconnected")
    DISCONNECTED,

    @SerialName("connecting")
    CONNECTING,

    @SerialName("connected")
    CONNECTED,

    @SerialName("reconnecting")
    RECONNECTING,

    @SerialName("error")
    ERROR,
}

@Serializable
data class TunState(
    val enabled: Boolean = false,
    val up: Boolean = false,
    val ipv4: String = "",
    val ipv6: String = "",
    val mtu: Int = 0,
)

@Serializable
data class VpnStateSnapshot(
    val status: VpnStatus = VpnStatus.DISCONNECTED,
    val core: Engine? = null,
    val profile: ProfileSummary? = null,
    val tun: TunState = TunState(),
    @SerialName("started_at_epoch_ms")
    val startedAtEpochMs: Long? = null,
    @SerialName("uptime_sec")
    val uptimeSec: Long = 0L,
    @SerialName("tx_bytes")
    val txBytes: Long = 0L,
    @SerialName("rx_bytes")
    val rxBytes: Long = 0L,
    @SerialName("active_connections")
    val activeConnections: Int = 0,
    val restarts: Int = 0,
    @SerialName("always_on")
    val alwaysOn: Boolean = false,
    val lockdown: Boolean = false,
    @SerialName("last_error")
    val lastError: String = "",
)

@Serializable
data class LogEntry(
    val seq: Long,
    @SerialName("time_epoch_ms")
    val timeEpochMs: Long,
    val source: String,
    val level: String,
    val line: String,
)

@Serializable
data class PingResult(
    @SerialName("profile_id")
    val profileId: String,
    @SerialName("latency_ms")
    val latencyMs: Long = 0L,
    val ok: Boolean = false,
    val error: String = "",
)

@Serializable
data class UnlockResult(
    val id: String,
    val name: String,
    val category: String,
    val status: String,
    val region: String = "",
    val detail: String = "",
    @SerialName("latency_ms")
    val latencyMs: Long = 0L,
)

@Serializable
data class UnlockReport(
    @SerialName("exit_ip")
    val exitIp: String = "",
    @SerialName("exit_loc")
    val exitLoc: String = "",
    @SerialName("via_proxy")
    val viaProxy: Boolean = false,
    val results: List<UnlockResult> = emptyList(),
)
