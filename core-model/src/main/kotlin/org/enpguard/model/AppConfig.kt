// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class RoutingMode {
    @SerialName("rule")
    RULE,

    @SerialName("global")
    GLOBAL,

    @SerialName("direct")
    DIRECT,
}

@Serializable
enum class SplitTunnelMode {
    @SerialName("disabled")
    DISABLED,

    @SerialName("allow_list")
    ALLOW_LIST,

    @SerialName("disallow_list")
    DISALLOW_LIST,
}

@Serializable
data class RoutingConfig(
    val mode: RoutingMode = RoutingMode.RULE,
    @SerialName("bypass_domains")
    val bypassDomains: List<String> = listOf("localhost", "local"),
    @SerialName("bypass_cidrs")
    val bypassCidrs: List<String> = emptyList(),
    @SerialName("block_quic")
    val blockQuic: Boolean = false,
    val sniffing: Boolean = true,
    @SerialName("mux_enabled")
    val muxEnabled: Boolean = false,
    @SerialName("mux_concurrency")
    val muxConcurrency: Int = 8,
    @SerialName("allow_insecure")
    val allowInsecure: Boolean = false,
    @SerialName("split_tunnel_mode")
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DISABLED,
    @SerialName("split_tunnel_packages")
    val splitTunnelPackages: List<String> = emptyList(),
)

@Serializable
data class AutoConnectConfig(
    val enabled: Boolean = false,
    @SerialName("profile_id")
    val profileId: String = "",
)

/**
 * Android VpnService TUN and FakeIP DNS configuration.
 *
 * Defaults intentionally place the TUN interface on 172.19.0.1/30 (DNS 172.19.0.2)
 * so it NEVER overlaps with the unified FakeIP pool 198.18.0.0/15, and keep IPv6
 * disabled by default (blocked inside TUN) unless explicitly enabled.
 */
@Serializable
data class TunConfig(
    val mtu: Int = 1500,
    val ipv4: String = DEFAULT_TUN_IPV4,
    val ipv6: String = DEFAULT_TUN_IPV6,
    @SerialName("enable_ipv6")
    val enableIpv6: Boolean = false,
    @SerialName("bypass_lan")
    val bypassLan: Boolean = true,
    @SerialName("virtual_dns")
    val virtualDns: String = DEFAULT_VIRTUAL_DNS,
    @SerialName("fake_ip_v4_pool")
    val fakeIpV4Pool: String = DEFAULT_FAKE_IP_V4_POOL,
    @SerialName("fake_ip_v6_pool")
    val fakeIpV6Pool: String = DEFAULT_FAKE_IP_V6_POOL,
    val dns: List<String> = listOf("1.1.1.1", "8.8.8.8"),
) {
    companion object {
        const val DEFAULT_TUN_IPV4 = "172.19.0.1/30"
        const val DEFAULT_TUN_IPV6 = "fd76:706e:6400::1/126"
        const val DEFAULT_VIRTUAL_DNS = "172.19.0.2"
        const val DEFAULT_FAKE_IP_V4_POOL = "198.18.0.0/15"
        const val DEFAULT_FAKE_IP_V6_POOL = "fc00::/18"
    }
}

@Serializable
data class AppConfig(
    @SerialName("listen_addr")
    val listenAddr: String = "127.0.0.1",
    @SerialName("socks_port")
    val socksPort: Int = 10808,
    @SerialName("http_port")
    val httpPort: Int = 10809,
    @SerialName("unified_delay")
    val unifiedDelay: Boolean = true,
    @SerialName("log_level")
    val logLevel: String = "warning",
    @SerialName("log_buffer_lines")
    val logBufferLines: Int = 2000,
    @SerialName("auto_restart")
    val autoRestart: Boolean = true,
    @SerialName("max_restarts")
    val maxRestarts: Int = 5,
    @SerialName("bootstrap_dns")
    val bootstrapDns: List<String> = listOf("1.1.1.1:53", "8.8.8.8:53"),
    val routing: RoutingConfig = RoutingConfig(),
    @SerialName("auto_connect")
    val autoConnect: AutoConnectConfig = AutoConnectConfig(),
    val tun: TunConfig = TunConfig(),
) {
    fun validate(): Result<Unit> = runCatching {
        val listenIp = IpNetUtils.parseIp(listenAddr)
        require(listenIp != null && listenIp.isLoopback()) {
            "listen_addr '$listenAddr' must be a loopback IP (e.g. 127.0.0.1)"
        }

        require(socksPort in 1..65535) { "socks_port ($socksPort) must be in 1..65535" }
        require(httpPort in 1..65535) { "http_port ($httpPort) must be in 1..65535" }
        require(socksPort != httpPort) {
            "socks_port and http_port must not share the same port $socksPort"
        }

        require(logLevel in VALID_LOG_LEVELS) {
            "log_level '$logLevel' must be one of ${VALID_LOG_LEVELS.joinToString()}"
        }
        require(logBufferLines in 1..50000) { "log_buffer_lines must be in 1..50000" }
        require(maxRestarts in 0..50) { "max_restarts must be in 0..50" }

        require(routing.muxConcurrency in 1..128) {
            "routing.mux_concurrency (${routing.muxConcurrency}) must be in 1..128"
        }
        for (rawDomain in routing.bypassDomains) {
            if (rawDomain.isBlank()) continue
            ProfileSecurity.validateBypassDomain(rawDomain).getOrThrow()
        }
        for (rawCidr in routing.bypassCidrs) {
            val trimmed = rawCidr.trim()
            if (trimmed.isEmpty()) continue
            require(IpNetUtils.parseCidr(trimmed) != null) {
                "routing.bypass_cidrs entry '$rawCidr' is not a valid CIDR"
            }
        }

        require(bootstrapDns.isNotEmpty()) { "bootstrap_dns must not be empty" }
        for (entry in bootstrapDns) {
            require(IpNetUtils.isValidHostPort(entry)) {
                "invalid bootstrap_dns entry '$entry'"
            }
        }

        require(tun.mtu in 576..65535) { "tun.mtu (${tun.mtu}) must be in 576..65535" }
        val tunV4 = IpNetUtils.parseCidr(tun.ipv4)
        require(tunV4 != null && tunV4.addr.isV4) {
            "tun.ipv4 '${tun.ipv4}' must be a valid IPv4 CIDR"
        }
        val fakeV4 = IpNetUtils.parseCidr(tun.fakeIpV4Pool)
        require(fakeV4 != null && fakeV4.addr.isV4) {
            "tun.fake_ip_v4_pool '${tun.fakeIpV4Pool}' must be a valid IPv4 CIDR"
        }
        require(!tunV4.overlaps(fakeV4)) {
            "tun.ipv4 (${tun.ipv4}) overlaps tun.fake_ip_v4_pool (${tun.fakeIpV4Pool})"
        }

        val vDns = IpNetUtils.parseIp(tun.virtualDns)
        require(vDns != null && vDns.isV4) {
            "tun.virtual_dns '${tun.virtualDns}' must be a valid IPv4 address"
        }
        require(!fakeV4.contains(vDns)) {
            "tun.virtual_dns (${tun.virtualDns}) must not lie inside tun.fake_ip_v4_pool (${tun.fakeIpV4Pool})"
        }

        val tunV6 = IpNetUtils.parseCidr(tun.ipv6)
        require(tunV6 != null && tunV6.addr.isV6) {
            "tun.ipv6 '${tun.ipv6}' must be a valid IPv6 CIDR"
        }
        val fakeV6 = IpNetUtils.parseCidr(tun.fakeIpV6Pool)
        require(fakeV6 != null && fakeV6.addr.isV6) {
            "tun.fake_ip_v6_pool '${tun.fakeIpV6Pool}' must be a valid IPv6 CIDR"
        }
        require(!tunV6.overlaps(fakeV6)) {
            "tun.ipv6 (${tun.ipv6}) overlaps tun.fake_ip_v6_pool (${tun.fakeIpV6Pool})"
        }

        for (dnsIp in tun.dns) {
            require(IpNetUtils.parseIp(dnsIp) != null) {
                "tun.dns entry '$dnsIp' is not a valid IP address"
            }
        }
    }

    companion object {
        private val VALID_LOG_LEVELS = setOf("debug", "info", "warning", "error")

        fun default(): AppConfig = AppConfig()
    }
}
