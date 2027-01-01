// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.configgen

import org.enpguard.model.IpNetUtils

/**
 * Generates in-memory YAML configuration for hev-socks5-tunnel (used exclusively with :core_xray).
 *
 * Key invariants:
 * - mapdns is intentionally omitted (disabled) so hev-socks5-tunnel performs zero local DNS caching
 *   or rewriting that could conflict with xray-core's FakeDNS (198.18.0.0/15).
 * - Full-cone UDP relay ("udp: 'udp'") forwards DNS (UDP/53) and app UDP packets into Xray's socks-in.
 * - IPv6 tunnel address is omitted when enableIpv6=false so lwIP drops IPv6 at the TUN boundary.
 */
object HevTunnelConfigGenerator {

    fun buildConfig(options: CoreRuntimeOptions): String {
        val listenIp = IpNetUtils.parseIp(options.listenAddr)
        if (listenIp == null || !listenIp.isLoopback()) {
            throw ConfigGenException("hev-tunnel: listen address '${options.listenAddr}' must be loopback")
        }
        val tunV4 = IpNetUtils.parseBareIp(options.tunIpv4)
            ?.takeIf { it.isV4 }
            ?: throw ConfigGenException("hev-tunnel: invalid tun.ipv4 '${options.tunIpv4}'")

        val tunV6 = if (options.enableIpv6) {
            IpNetUtils.parseBareIp(options.tunIpv6)
                ?.takeIf { it.isV6 }
                ?: throw ConfigGenException("hev-tunnel: invalid tun.ipv6 '${options.tunIpv6}'")
        } else {
            null
        }

        val hasUser = options.socksUsername.isNotEmpty()
        val hasPass = options.socksPassword.isNotEmpty()
        if (hasUser != hasPass) {
            throw ConfigGenException("hev-tunnel: socks5 username and password must both be set or both empty")
        }
        if (hasUser) {
            validateYamlCredential("username", options.socksUsername)
            validateYamlCredential("password", options.socksPassword)
        }

        val canonicalListen = listenIp.toCanonicalString()
        val hevLogLevel = when (options.logLevel.lowercase()) {
            "debug" -> "debug"
            "info" -> "info"
            "error" -> "error"
            else -> "warn"
        }

        return buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${options.tunMtu}")
            appendLine("  ipv4: ${tunV4.toCanonicalString()}")
            if (tunV6 != null) {
                appendLine("  ipv6: '${tunV6.toCanonicalString()}'")
            }
            appendLine()
            appendLine("socks5:")
            appendLine("  port: ${options.socksPort}")
            appendLine("  address: '$canonicalListen'")
            appendLine("  udp: 'udp'")
            if (hasUser) {
                appendLine("  username: '${options.socksUsername}'")
                appendLine("  password: '${options.socksPassword}'")
            }
            appendLine()
            appendLine("misc:")
            appendLine("  task-stack-size: 81920")
            appendLine("  tcp-buffer-size: 65536")
            appendLine("  connect-timeout: 5000")
            appendLine("  read-write-timeout: 60000")
            appendLine("  log-file: stderr")
            appendLine("  log-level: $hevLogLevel")
        }
    }

    private fun validateYamlCredential(field: String, value: String) {
        if (value.length > 128 || value.any { it == '\'' || it == '"' || it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
            throw ConfigGenException("hev-tunnel: invalid socks5 $field")
        }
    }
}
