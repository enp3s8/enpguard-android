// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.configgen

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.enpguard.model.Engine
import org.enpguard.model.IpNetUtils
import org.enpguard.model.Profile
import org.enpguard.model.ProfileSecurity
import org.enpguard.model.Protocol
import org.enpguard.model.RoutingMode
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.common.FlowStyle

/**
 * Generates Android-optimized MetaCubeX/mihomo YAML configuration:
 * - Direct TUN intake over Android VpnService ParcelFileDescriptor (tun.file-descriptor)
 * - gVisor netstack with auto-route=false & auto-detect-interface=false
 * - Built-in FakeIP DNS (198.18.0.0/15) with dns-hijack ["any:53", "tcp://any:53"]
 * - IPv6 gated strictly by options.enableIpv6 (default false + IP-CIDR6,::/0,REJECT)
 * - No routing-mark / interface-name / external-controller (protected via DefaultSocketHook, stats in-process)
 *
 * Parity with desktop vpn-daemon internal/core/mihomo/config.go for Hysteria2, Trojan, TUIC, WireGuard, mihomo-raw.
 */
object MihomoConfigGenerator {

    private val yamlDumper = Dump(
        DumpSettings.builder()
            .setDefaultFlowStyle(FlowStyle.BLOCK)
            .setIndent(2)
            .setWidth(200)
            .build(),
    )

    fun supports(profile: Profile) {
        if (profile.engine != Engine.MIHOMO) {
            throw ConfigGenException("mihomo: unsupported engine '${profile.engine}'")
        }
        when (profile.protocol) {
            Protocol.HYSTERIA2,
            Protocol.TROJAN,
            Protocol.TUIC,
            Protocol.WIREGUARD,
            Protocol.MIHOMO_RAW,
            -> Unit
            else -> throw ConfigGenException("mihomo: unsupported protocol '${profile.protocol}'")
        }
    }

    fun buildConfig(profile: Profile, options: CoreRuntimeOptions): String {
        supports(profile)

        val listenIp = IpNetUtils.parseIp(options.listenAddr)
        if (listenIp == null || !listenIp.isLoopback()) {
            throw ConfigGenException("mihomo: listen address '${options.listenAddr}' must be loopback")
        }

        val proxyMap = buildProxyMap(profile, options)
        val logLevel = options.logLevel.ifEmpty { "warning" }

        val root = LinkedHashMap<String, Any>()
        root["allow-lan"] = false
        root["mode"] = "rule"
        root["log-level"] = logLevel
        root["ipv6"] = options.enableIpv6
        root["unified-delay"] = options.unifiedDelay
        root["geo-auto-update"] = false
        root["geodata-mode"] = false
        root["find-process-mode"] = "off"
        root["profile"] = linkedMapOf(
            "store-selected" to false,
            "store-fake-ip" to false,
        )

        if (options.sniffing) {
            root["sniffer"] = linkedMapOf(
                "enable" to true,
                "parse-pure-ip" to true,
                "override-destination" to false,
                "sniff" to linkedMapOf(
                    "HTTP" to linkedMapOf("ports" to listOf(80, "8080-8880")),
                    "TLS" to linkedMapOf("ports" to listOf(443, 8443)),
                    "QUIC" to linkedMapOf("ports" to listOf(443, 8443)),
                ),
            )
        }

        root["tun"] = buildTunSection(options)
        root["dns"] = buildDnsSection(profile, options)
        root["proxies"] = listOf(proxyMap)
        root["rules"] = buildRules(options)

        return yamlDumper.dumpToString(root)
    }

    /**
     * Generates a minimal proxies-only YAML payload for standalone in-memory end-to-end
     * delay probing via adapter.ParseProxy() without touching TUN or listeners.
     */
    fun buildProbeConfig(profile: Profile, options: CoreRuntimeOptions): String {
        supports(profile)
        val proxyMap = buildProxyMap(profile, options)
        val root = LinkedHashMap<String, Any>()
        root["proxies"] = listOf(proxyMap)
        return yamlDumper.dumpToString(root)
    }

    private fun buildTunSection(options: CoreRuntimeOptions): Map<String, Any> {
        val tun = LinkedHashMap<String, Any>()
        tun["enable"] = true
        tun["stack"] = "gvisor"
        tun["mtu"] = options.tunMtu
        tun["auto-route"] = false
        tun["auto-detect-interface"] = false
        tun["strict-route"] = false
        tun["dns-hijack"] = listOf("any:53", "tcp://any:53")
        if (options.tunFd > 0) {
            tun["file-descriptor"] = options.tunFd
        }
        return tun
    }

    private fun buildDnsSection(profile: Profile, options: CoreRuntimeOptions): Map<String, Any> {
        val bootstrapIps = options.bootstrapDns.mapNotNull { entry ->
            val host = entry.trim().substringBeforeLast(':').removePrefix("[").removeSuffix("]")
            IpNetUtils.parseIp(host)?.let { ip ->
                if (!options.enableIpv6 && ip.isV6) null else ip.toCanonicalString()
            }
        }.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }

        val upstreamDns = options.dnsServers.mapNotNull { raw ->
            val ip = IpNetUtils.parseIp(raw) ?: return@mapNotNull null
            if (!options.enableIpv6 && ip.isV6) return@mapNotNull null
            if (ip.isV6) "tcp://[${ip.toCanonicalString()}]" else "tcp://${ip.toCanonicalString()}"
        }.ifEmpty { listOf("tcp://1.1.1.1", "tcp://8.8.8.8") }

        val fakeIpFilter = LinkedHashSet<String>()
        for (d in CoreRuntimeOptions.DEFAULT_FAKE_IP_FILTER_DOMAINS) {
            fakeIpFilter.add("*.$d")
            fakeIpFilter.add(d)
        }
        fakeIpFilter.add("+.stun.*.*")
        fakeIpFilter.add("+.stun.*.*.*")
        if (IpNetUtils.isDomainName(profile.server)) {
            fakeIpFilter.add(profile.server)
        }
        for (raw in options.bypassDomains) {
            val valid = ProfileSecurity.validateBypassDomain(raw).getOrNull() ?: continue
            val d = valid.substringAfter(':').removePrefix(".")
            if (d.isNotEmpty()) {
                fakeIpFilter.add("*.$d")
                fakeIpFilter.add(d)
            }
        }

        val dns = LinkedHashMap<String, Any>()
        dns["enable"] = true
        dns["ipv6"] = options.enableIpv6
        dns["enhanced-mode"] = "fake-ip"
        dns["fake-ip-range"] = options.fakeIpV4Pool
        if (options.enableIpv6) {
            dns["fake-ip-range6"] = options.fakeIpV6Pool
        }
        dns["fake-ip-filter"] = fakeIpFilter.toList()
        if (options.routingMode != RoutingMode.DIRECT) {
            dns["respect-rules"] = true
        }
        dns["default-nameserver"] = bootstrapIps
        dns["proxy-server-nameserver"] = bootstrapIps
        dns["nameserver"] = upstreamDns
        return dns
    }

    private fun buildRules(options: CoreRuntimeOptions): List<String> {
        val rules = mutableListOf<String>()

        if (!options.enableIpv6) {
            rules.add("IP-CIDR6,::1/128,DIRECT,no-resolve")
            rules.add("IP-CIDR6,::/0,REJECT,no-resolve")
        }

        if (options.blockQuic) {
            rules.add("AND,((NETWORK,UDP),(DST-PORT,443)),REJECT")
        }

        when (options.routingMode) {
            RoutingMode.DIRECT -> {
                rules.add("MATCH,DIRECT")
            }
            RoutingMode.GLOBAL -> {
                rules.add("IP-CIDR,127.0.0.0/8,DIRECT,no-resolve")
                if (options.enableIpv6) {
                    rules.add("IP-CIDR6,::1/128,DIRECT,no-resolve")
                }
                rules.add("MATCH,proxy")
            }
            RoutingMode.RULE -> {
                rules.add("IP-CIDR,127.0.0.0/8,DIRECT,no-resolve")
                rules.add("IP-CIDR,10.0.0.0/8,DIRECT,no-resolve")
                rules.add("IP-CIDR,172.16.0.0/12,DIRECT,no-resolve")
                rules.add("IP-CIDR,192.168.0.0/16,DIRECT,no-resolve")
                if (options.enableIpv6) {
                    rules.add("IP-CIDR6,fc00::/7,DIRECT,no-resolve")
                    rules.add("IP-CIDR6,fe80::/10,DIRECT,no-resolve")
                    rules.add("IP-CIDR6,::1/128,DIRECT,no-resolve")
                }
                for (raw in options.bypassCidrs) {
                    val c = raw.trim()
                    if (c.isEmpty()) continue
                    val pref = IpNetUtils.parseCidr(c) ?: continue
                    if (pref.addr.isV6) {
                        if (options.enableIpv6) {
                            rules.add("IP-CIDR6,${pref.toNormalizedString()},DIRECT,no-resolve")
                        }
                    } else {
                        rules.add("IP-CIDR,${pref.toNormalizedString()},DIRECT,no-resolve")
                    }
                }
                for (rawDom in options.bypassDomains) {
                    val valid = ProfileSecurity.validateBypassDomain(rawDom).getOrNull() ?: continue
                    val isFull = valid.startsWith("full:", ignoreCase = true)
                    val d = valid.substringAfter(':').removePrefix(".")
                    if (d.isNotEmpty() && !d.any { it == ',' || it.isWhitespace() }) {
                        val ruleType = if (isFull) "DOMAIN" else "DOMAIN-SUFFIX"
                        rules.add("$ruleType,$d,DIRECT")
                    }
                }
                rules.add("MATCH,proxy")
            }
        }
        return rules
    }

    private fun buildProxyMap(profile: Profile, options: CoreRuntimeOptions): Map<String, Any> {
        val serverAddr = options.serverAddr.ifEmpty { profile.server }
        val isHostname = IpNetUtils.isDomainName(profile.server)

        return when (profile.protocol) {
            Protocol.HYSTERIA2 -> {
                val hy2 = profile.hysteria2 ?: throw ConfigGenException("mihomo: missing hysteria2 options")
                val sni = profile.security.sni.ifEmpty { if (isHostname) profile.server else "" }
                val pin = normalizePinSha256(hy2.pinSha256)
                val skipVerify = profile.security.insecure || (options.allowInsecure && pin.isEmpty())
                val m = LinkedHashMap<String, Any>()
                m["name"] = "proxy"
                m["type"] = "hysteria2"
                m["server"] = serverAddr
                m["port"] = profile.port
                m["password"] = profile.password
                m["skip-cert-verify"] = skipVerify
                if (sni.isNotEmpty()) m["sni"] = sni
                if (profile.security.alpn.isNotEmpty()) m["alpn"] = profile.security.alpn
                if (hy2.ports.isNotEmpty()) m["ports"] = hy2.ports
                if (hy2.obfs.isNotEmpty() && hy2.obfs != "none") {
                    m["obfs"] = hy2.obfs
                    if (hy2.obfsPassword.isNotEmpty()) {
                        m["obfs-password"] = hy2.obfsPassword
                    }
                }
                if (pin.isNotEmpty()) {
                    m["fingerprint"] = pin
                }
                if (hy2.upMbps > 0) m["up"] = "${hy2.upMbps} Mbps"
                if (hy2.downMbps > 0) m["down"] = "${hy2.downMbps} Mbps"
                m
            }

            Protocol.TROJAN -> {
                val sni = profile.security.sni.ifEmpty { if (isHostname) profile.server else "" }
                val m = LinkedHashMap<String, Any>()
                m["name"] = "proxy"
                m["type"] = "trojan"
                m["server"] = serverAddr
                m["port"] = profile.port
                m["password"] = profile.password
                m["skip-cert-verify"] = profile.security.insecure || options.allowInsecure
                m["udp"] = true
                if (sni.isNotEmpty()) m["sni"] = sni
                if (profile.security.alpn.isNotEmpty()) m["alpn"] = profile.security.alpn
                if (profile.security.fingerprint.isNotEmpty()) {
                    m["client-fingerprint"] = profile.security.fingerprint
                }
                when (profile.transport.type) {
                    "", "tcp" -> Unit
                    "ws" -> {
                        m["network"] = "ws"
                        val wsOpts = LinkedHashMap<String, Any>()
                        if (profile.transport.path.isNotEmpty()) wsOpts["path"] = profile.transport.path
                        val host = profile.transport.host.ifEmpty { if (isHostname) profile.server else "" }
                        if (host.isNotEmpty()) wsOpts["headers"] = linkedMapOf("Host" to host)
                        if (wsOpts.isNotEmpty()) m["ws-opts"] = wsOpts
                    }
                    "grpc" -> {
                        m["network"] = "grpc"
                        if (profile.transport.serviceName.isNotEmpty()) {
                            m["grpc-opts"] = linkedMapOf("grpc-service-name" to profile.transport.serviceName)
                        }
                    }
                    else -> throw ConfigGenException("mihomo: unsupported trojan transport '${profile.transport.type}'")
                }
                m
            }

            Protocol.TUIC -> {
                val tuic = profile.tuic ?: throw ConfigGenException("mihomo: missing tuic options")
                val alpn = profile.security.alpn.ifEmpty { listOf("h3") }
                val m = LinkedHashMap<String, Any>()
                m["name"] = "proxy"
                m["type"] = "tuic"
                m["server"] = serverAddr
                m["port"] = profile.port
                m["uuid"] = profile.uuid
                m["password"] = profile.password
                m["alpn"] = alpn
                m["congestion-controller"] = tuic.congestionControl
                m["udp-relay-mode"] = tuic.udpRelayMode
                m["reduce-rtt"] = tuic.reduceRtt
                m["disable-sni"] = tuic.disableSni
                m["skip-cert-verify"] = profile.security.insecure || options.allowInsecure
                val sni = profile.security.sni.ifEmpty {
                    if (isHostname && !tuic.disableSni) profile.server else ""
                }
                if (sni.isNotEmpty()) m["sni"] = sni
                m
            }

            Protocol.WIREGUARD -> {
                val wg = profile.wireguard ?: throw ConfigGenException("mihomo: missing wireguard options")
                var ip4 = ""
                var ip6 = ""
                for (a in wg.address) {
                    val addr = IpNetUtils.parseBareIp(a) ?: continue
                    if (addr.isV4 && ip4.isEmpty()) ip4 = addr.toCanonicalString()
                    else if (addr.isV6 && ip6.isEmpty()) ip6 = addr.toCanonicalString()
                }
                if (ip4.isEmpty() && ip6.isEmpty()) {
                    throw ConfigGenException("mihomo: wireguard has no valid tunnel IP address")
                }
                val m = LinkedHashMap<String, Any>()
                m["name"] = "proxy"
                m["type"] = "wireguard"
                m["server"] = serverAddr
                m["port"] = profile.port
                m["private-key"] = wg.privateKey
                m["public-key"] = wg.publicKey
                m["allowed-ips"] = if (options.enableIpv6) listOf("0.0.0.0/0", "::/0") else listOf("0.0.0.0/0")
                m["udp"] = true
                if (ip4.isNotEmpty()) m["ip"] = ip4
                if (ip6.isNotEmpty() && options.enableIpv6) m["ipv6"] = ip6
                if (wg.preSharedKey.isNotEmpty()) m["pre-shared-key"] = wg.preSharedKey
                if (wg.reserved.size == 3) m["reserved"] = wg.reserved
                if (wg.mtu > 0) m["mtu"] = wg.mtu
                m
            }

            Protocol.MIHOMO_RAW -> {
                val raw = profile.raw ?: throw ConfigGenException("mihomo: missing raw proxy map")
                val sanitized = try {
                    ProfileSecurity.sanitizeMihomoRawObject(raw)
                } catch (e: Exception) {
                    throw ConfigGenException(e.message ?: "mihomo: invalid raw proxy map", e)
                }
                @Suppress("UNCHECKED_CAST")
                val m = (jsonToPlain(sanitized, 0) as Map<String, Any?>)
                    .filterValues { it != null }
                    .mapValues { it.value!! }
                    .toMutableMap()
                m["name"] = "proxy"
                m["server"] = serverAddr
                val rawType = (m["type"] as? String)?.lowercase().orEmpty()
                if (isHostname) {
                    when (rawType) {
                        "vless", "vmess" -> {
                            if ((m["servername"] as? String).isNullOrEmpty()) {
                                m["servername"] = profile.server
                            }
                        }
                        "trojan", "hysteria", "hysteria2", "tuic", "anytls" -> {
                            if ((m["sni"] as? String).isNullOrEmpty()) {
                                m["sni"] = profile.server
                            }
                        }
                    }
                }
                if (supportsRawSkipCertVerify(rawType)) {
                    val fp = (m["fingerprint"] as? String)?.trim().orEmpty()
                    val allowViaGlobal = options.allowInsecure && fp.isEmpty()
                    m["skip-cert-verify"] = profile.security.insecure || allowViaGlobal
                }
                m
            }

            else -> throw ConfigGenException("mihomo: unsupported protocol '${profile.protocol}'")
        }
    }

    private fun normalizePinSha256(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        val lower = s.lowercase()
        for (prefix in listOf("sha256/", "sha256:", "sha-256:")) {
            if (lower.startsWith(prefix)) {
                s = s.substring(prefix.length)
                break
            }
        }
        return s.trim().replace(":", "").lowercase()
    }

    private fun supportsRawSkipCertVerify(proxyType: String): Boolean = when (proxyType) {
        "vless", "vmess", "trojan", "hysteria", "hysteria2", "tuic", "anytls" -> true
        else -> false
    }

    private fun jsonToPlain(el: JsonElement, depth: Int): Any? {
        if (depth > ProfileSecurity.MAX_NESTING_DEPTH) {
            throw ConfigGenException("mihomo: JSON nesting depth exceeds ${ProfileSecurity.MAX_NESTING_DEPTH}")
        }
        return when (el) {
            is JsonNull -> null
            is JsonPrimitive -> {
                if (el.isString) {
                    el.content
                } else {
                    el.booleanOrNull ?: el.longOrNull ?: el.doubleOrNull ?: el.content
                }
            }
            is JsonArray -> el.map { jsonToPlain(it, depth + 1) }
            is JsonObject -> {
                val out = LinkedHashMap<String, Any?>(el.size)
                for ((k, v) in el) {
                    out[k] = jsonToPlain(v, depth + 1)
                }
                out
            }
        }
    }
}
