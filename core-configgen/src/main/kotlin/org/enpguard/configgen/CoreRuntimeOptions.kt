// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.configgen

import org.enpguard.model.AppConfig
import org.enpguard.model.RoutingMode
import org.enpguard.model.TunConfig
import java.security.SecureRandom

class ConfigGenException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/**
 * Runtime parameters supplied by :vpn when generating in-memory configs for xray-core,
 * mihomo, and hev-socks5-tunnel.
 */
data class CoreRuntimeOptions(
    val listenAddr: String = "127.0.0.1",
    val socksPort: Int = 10808,
    val httpPort: Int = 10809,
    val socksUsername: String = "",
    val socksPassword: String = "",
    val serverAddr: String = "",
    val tunFd: Int = -1,
    val tunMtu: Int = 1500,
    val tunIpv4: String = TunConfig.DEFAULT_TUN_IPV4,
    val tunIpv6: String = TunConfig.DEFAULT_TUN_IPV6,
    val virtualDns: String = TunConfig.DEFAULT_VIRTUAL_DNS,
    val enableIpv6: Boolean = false,
    val fakeIpV4Pool: String = TunConfig.DEFAULT_FAKE_IP_V4_POOL,
    val fakeIpV6Pool: String = TunConfig.DEFAULT_FAKE_IP_V6_POOL,
    val dnsServers: List<String> = listOf("1.1.1.1", "8.8.8.8"),
    val bootstrapDns: List<String> = listOf("1.1.1.1:53", "8.8.8.8:53"),
    val routingMode: RoutingMode = RoutingMode.RULE,
    val bypassDomains: List<String> = listOf("localhost", "local"),
    val bypassCidrs: List<String> = emptyList(),
    val blockQuic: Boolean = false,
    val sniffing: Boolean = true,
    val muxEnabled: Boolean = false,
    val muxConcurrency: Int = 8,
    val allowInsecure: Boolean = false,
    val unifiedDelay: Boolean = true,
    val logLevel: String = "warning",
) {
    companion object {
        private val rng = SecureRandom()
        private const val HEX = "0123456789abcdef"

        fun generateSessionToken(): String {
            val raw = ByteArray(16)
            rng.nextBytes(raw)
            return buildString(32) {
                for (b in raw) {
                    val v = b.toInt() and 0xFF
                    append(HEX[v ushr 4])
                    append(HEX[v and 0x0F])
                }
            }
        }

        val DEFAULT_FAKE_IP_FILTER_DOMAINS: List<String> = listOf(
            "lan",
            "local",
            "localhost",
            "localdomain",
            "home.arpa",
            "pool.ntp.org",
            "time.android.com",
            "time.google.com",
            "time.cloudflare.com",
            "time.apple.com",
            "time.windows.com",
        )

        fun fromAppConfig(
            cfg: AppConfig,
            serverAddr: String = "",
            tunFd: Int = -1,
            socksPortOverride: Int? = null,
            httpPortOverride: Int? = null,
            socksUsername: String = generateSessionToken(),
            socksPassword: String = generateSessionToken(),
        ): CoreRuntimeOptions = CoreRuntimeOptions(
            listenAddr = cfg.listenAddr,
            socksPort = socksPortOverride ?: cfg.socksPort,
            httpPort = httpPortOverride ?: cfg.httpPort,
            socksUsername = socksUsername,
            socksPassword = socksPassword,
            serverAddr = serverAddr,
            tunFd = tunFd,
            tunMtu = cfg.tun.mtu,
            tunIpv4 = cfg.tun.ipv4,
            tunIpv6 = cfg.tun.ipv6,
            virtualDns = cfg.tun.virtualDns,
            enableIpv6 = cfg.tun.enableIpv6,
            fakeIpV4Pool = cfg.tun.fakeIpV4Pool,
            fakeIpV6Pool = cfg.tun.fakeIpV6Pool,
            dnsServers = cfg.tun.dns,
            bootstrapDns = cfg.bootstrapDns,
            routingMode = cfg.routing.mode,
            bypassDomains = cfg.routing.bypassDomains,
            bypassCidrs = cfg.routing.bypassCidrs,
            blockQuic = cfg.routing.blockQuic,
            sniffing = cfg.routing.sniffing,
            muxEnabled = cfg.routing.muxEnabled,
            muxConcurrency = cfg.routing.muxConcurrency,
            allowInsecure = cfg.routing.allowInsecure,
            unifiedDelay = cfg.unifiedDelay,
            logLevel = cfg.logLevel,
        )
    }
}
