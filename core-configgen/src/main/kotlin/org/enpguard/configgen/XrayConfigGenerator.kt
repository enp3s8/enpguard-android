// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.configgen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.enpguard.model.Engine
import org.enpguard.model.IpNetUtils
import org.enpguard.model.Profile
import org.enpguard.model.ProfileSecurity
import org.enpguard.model.Protocol
import org.enpguard.model.RoutingMode

/**
 * Generates Android-optimized xray-core 26+ JSON configuration for VLESS profiles:
 * - Built-in FakeDNS (198.18.0.0/15, optional fc00::/18) with zero-RTT local DNS answers
 * - Sniffing always enabled with destOverride containing "fakedns" and routeOnly=false
 * - Strict rejection of allowInsecure (removed in Xray 26+)
 * - Strict IPv6 drop rule (::/0 -> block) + UseIPv4 when enableIpv6=false
 * - No sockopt.mark / sockopt.interface (all sockets protected globally via VpnService.protect)
 * - In-process stats (no external gRPC API port needed)
 */
object XrayConfigGenerator {

    private val prettyJson = Json { prettyPrint = true }

    fun supports(profile: Profile) {
        if (profile.engine != Engine.XRAY) {
            throw ConfigGenException("xray: unsupported engine '${profile.engine}'")
        }
        if (profile.protocol != Protocol.VLESS) {
            throw ConfigGenException("xray: unsupported protocol '${profile.protocol}'")
        }
    }

    fun buildConfig(profile: Profile, options: CoreRuntimeOptions): String {
        val proxyOutbound = buildProxyOutbound(profile, options)
        val listenIp = IpNetUtils.parseIp(options.listenAddr)
            ?.takeIf { it.isLoopback() }
            ?: throw ConfigGenException("xray: listen address '${options.listenAddr}' must be loopback")
        val canonicalListen = listenIp.toCanonicalString()
        if (options.socksUsername.isBlank() || options.socksPassword.isBlank()) {
            throw ConfigGenException("xray: per-session socks5 credentials are required")
        }

        val isHostname = IpNetUtils.isDomainName(profile.server)
        val logLevel = options.logLevel.ifEmpty { "warning" }

        val destOverride = if (options.sniffing) {
            listOf("fakedns", "http", "tls", "quic")
        } else {
            // Even when TLS/HTTP sniffing is disabled, fakedns override must stay active
            // so FakeIP destinations (198.18.0.0/15) resolve back to domains before VLESS dial.
            listOf("fakedns")
        }

        val root = buildJsonObject {
            putJsonObject("log") {
                put("loglevel", logLevel)
                put("access", "none")
            }
            putJsonObject("stats") {}
            putJsonObject("policy") {
                putJsonObject("system") {
                    put("statsOutboundUplink", true)
                    put("statsOutboundDownlink", true)
                }
            }
            put("fakedns", buildFakeDns(options))
            put("dns", buildDns(profile, options, isHostname))
            putJsonArray("inbounds") {
                addJsonObject {
                    put("tag", "socks-in")
                    put("listen", canonicalListen)
                    put("port", options.socksPort)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("auth", "password")
                        putJsonArray("accounts") {
                            addJsonObject {
                                put("user", options.socksUsername)
                                put("pass", options.socksPassword)
                            }
                        }
                        put("udp", true)
                        put("ip", canonicalListen)
                    }
                    putJsonObject("sniffing") {
                        put("enabled", true)
                        putJsonArray("destOverride") {
                            destOverride.forEach { add(it) }
                        }
                        // MUST be false when fakedns is active so Xray replaces FakeIP with real domain.
                        put("routeOnly", false)
                    }
                }
            }
            putJsonArray("outbounds") {
                add(proxyOutbound)
                addJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                    putJsonObject("settings") {
                        put("domainStrategy", if (options.enableIpv6) "UseIP" else "UseIPv4")
                    }
                }
                addJsonObject {
                    put("tag", "direct-loopback")
                    put("protocol", "freedom")
                }
                addJsonObject {
                    put("tag", "block")
                    put("protocol", "blackhole")
                }
                addJsonObject {
                    put("tag", "dns-out")
                    put("protocol", "dns")
                }
            }
            putJsonObject("routing") {
                put("domainStrategy", "AsIs")
                put("rules", buildRoutingRules(options))
            }
        }

        return prettyJson.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    /**
     * Generates a minimal outbound-only xray-core JSON config for in-memory end-to-end
     * delay probing via core.Dial() (no inbounds, no FakeDNS, no ports).
     */
    fun buildProbeConfig(profile: Profile, options: CoreRuntimeOptions): String {
        val proxyOutbound = buildProxyOutbound(profile, options)
        val root = buildJsonObject {
            putJsonObject("log") {
                put("loglevel", "error")
                put("access", "none")
            }
            putJsonArray("outbounds") {
                add(proxyOutbound)
                addJsonObject {
                    put("tag", "block")
                    put("protocol", "blackhole")
                }
            }
            putJsonObject("routing") {
                put("domainStrategy", "AsIs")
                putJsonArray("rules") {
                    addJsonObject {
                        put("type", "field")
                        put("network", "tcp,udp")
                        put("outboundTag", "proxy")
                    }
                }
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    private fun buildProxyOutbound(profile: Profile, options: CoreRuntimeOptions): JsonObject {
        supports(profile)

        val listenIp = IpNetUtils.parseIp(options.listenAddr)
        if (listenIp == null || !listenIp.isLoopback()) {
            throw ConfigGenException("xray: listen address '${options.listenAddr}' must be loopback")
        }
        if (profile.security.type == "tls" && profile.security.insecure) {
            throw ConfigGenException("xray 26+ does not support allowInsecure; configure a trusted TLS certificate")
        }

        val serverAddr = options.serverAddr.ifEmpty { profile.server }
        val isHostname = IpNetUtils.isDomainName(profile.server)

        val netName = when (val t = profile.transport.type) {
            "", "tcp" -> "raw"
            "raw", "ws", "grpc", "xhttp", "httpupgrade" -> t
            else -> throw ConfigGenException("xray: unsupported transport '$t'")
        }

        val secType = profile.security.type.ifEmpty { "none" }
        val sni = profile.security.sni.ifEmpty { if (isHostname) profile.server else "" }
        val hostHeader = profile.transport.host.ifEmpty { if (isHostname) profile.server else "" }

        val streamSettings = buildStreamSettings(profile, netName, secType, sni, hostHeader, isHostname)
        val encryption = profile.encryption.ifEmpty { "none" }

        return buildJsonObject {
            put("tag", "proxy")
            put("protocol", "vless")
            putJsonObject("settings") {
                putJsonArray("vnext") {
                    addJsonObject {
                        put("address", serverAddr)
                        put("port", profile.port)
                        putJsonArray("users") {
                            addJsonObject {
                                put("id", profile.uuid)
                                put("encryption", encryption)
                                if (profile.flow.isNotEmpty()) {
                                    put("flow", profile.flow)
                                }
                            }
                        }
                    }
                }
            }
            put("streamSettings", streamSettings)
            if (options.muxEnabled && profile.flow.isBlank()) {
                val conc = if (options.muxConcurrency > 0) options.muxConcurrency else 8
                putJsonObject("mux") {
                    put("enabled", true)
                    put("concurrency", conc)
                }
            }
        }
    }

    private fun buildStreamSettings(
        profile: Profile,
        netName: String,
        secType: String,
        sni: String,
        hostHeader: String,
        isHostname: Boolean,
    ): JsonObject = buildJsonObject {
        put("network", netName)
        put("security", secType)

        when (secType) {
            "tls" -> putJsonObject("tlsSettings") {
                if (sni.isNotEmpty()) put("serverName", sni)
                if (profile.security.fingerprint.isNotEmpty()) put("fingerprint", profile.security.fingerprint)
                if (profile.security.alpn.isNotEmpty()) {
                    putJsonArray("alpn") { profile.security.alpn.forEach { add(it) } }
                }
            }
            "reality" -> {
                if (profile.security.publicKey.isEmpty()) {
                    throw ConfigGenException("xray: reality requires publicKey")
                }
                val fp = profile.security.fingerprint.ifEmpty { "chrome" }
                val spx = profile.security.spiderX.ifEmpty { "/" }
                putJsonObject("realitySettings") {
                    if (sni.isNotEmpty()) put("serverName", sni)
                    put("fingerprint", fp)
                    put("publicKey", profile.security.publicKey)
                    if (profile.security.shortId.isNotEmpty()) put("shortId", profile.security.shortId)
                    put("spiderX", spx)
                    if (profile.security.mldsa65Verify.isNotEmpty()) {
                        put("mldsa65Verify", profile.security.mldsa65Verify)
                    }
                }
            }
            "none" -> Unit
            else -> throw ConfigGenException("xray: unsupported security '$secType'")
        }

        when (netName) {
            "raw" -> Unit
            "ws" -> putJsonObject("wsSettings") {
                if (profile.transport.path.isNotEmpty()) put("path", profile.transport.path)
                if (hostHeader.isNotEmpty()) put("host", hostHeader)
            }
            "grpc" -> putJsonObject("grpcSettings") {
                if (profile.transport.serviceName.isNotEmpty()) {
                    put("serviceName", profile.transport.serviceName)
                }
                if (profile.transport.mode == "multi") {
                    put("multiMode", true)
                }
                val auth = profile.transport.authority.ifEmpty { if (isHostname) profile.server else "" }
                if (auth.isNotEmpty()) put("authority", auth)
            }
            "xhttp" -> putJsonObject("xhttpSettings") {
                if (profile.transport.path.isNotEmpty()) put("path", profile.transport.path)
                if (hostHeader.isNotEmpty()) put("host", hostHeader)
                if (profile.transport.mode.isNotEmpty()) put("mode", profile.transport.mode)
                profile.transport.extra?.let { rawExtra ->
                    val sanitized = try {
                        ProfileSecurity.sanitizeXhttpExtra(rawExtra)
                    } catch (e: Exception) {
                        throw ConfigGenException("xray: invalid xhttp extra: ${e.message}", e)
                    }
                    put("extra", sanitized)
                }
            }
            "httpupgrade" -> putJsonObject("httpupgradeSettings") {
                if (profile.transport.path.isNotEmpty()) put("path", profile.transport.path)
                if (hostHeader.isNotEmpty()) put("host", hostHeader)
            }
        }
    }

    private fun buildFakeDns(options: CoreRuntimeOptions): JsonArray = buildJsonArray {
        addJsonObject {
            put("ipPool", options.fakeIpV4Pool)
            put("poolSize", 65535)
        }
        if (options.enableIpv6) {
            addJsonObject {
                put("ipPool", options.fakeIpV6Pool)
                put("poolSize", 65535)
            }
        }
    }

    private fun buildDns(
        profile: Profile,
        options: CoreRuntimeOptions,
        isHostname: Boolean,
    ): JsonObject {
        val realPrefix = if (options.routingMode == RoutingMode.DIRECT) "tcp+local://" else "tcp://"
        val realDnsAddresses = buildList {
            for (raw in options.dnsServers) {
                val parsed = IpNetUtils.parseIp(raw) ?: continue
                if (!options.enableIpv6 && parsed.isV6) continue
                val formatted = if (parsed.isV6) {
                    "$realPrefix[${parsed.toCanonicalString()}]"
                } else {
                    "$realPrefix${parsed.toCanonicalString()}"
                }
                add(formatted)
            }
            if (isEmpty()) {
                add("${realPrefix}1.1.1.1")
                add("${realPrefix}8.8.8.8")
            }
        }

        // Domains that should never receive FakeIP (local/NTP/bypass/server hostname)
        val realDnsDomains = LinkedHashSet<String>()
        for (d in CoreRuntimeOptions.DEFAULT_FAKE_IP_FILTER_DOMAINS) {
            realDnsDomains.add("domain:$d")
        }
        if (isHostname) {
            realDnsDomains.add("full:${profile.server}")
        }
        for (raw in options.bypassDomains) {
            val valid = ProfileSecurity.validateBypassDomain(raw).getOrNull() ?: continue
            val d = valid.removePrefix(".")
            realDnsDomains.add(if (d.contains(':')) d else "domain:$d")
        }

        return buildJsonObject {
            put("queryStrategy", if (options.enableIpv6) "UseIP" else "UseIPv4")
            putJsonArray("servers") {
                if (options.routingMode != RoutingMode.DIRECT) {
                    // Bypass/local/NTP domains resolve via real upstream DNS instead of FakeDNS.
                    addJsonObject {
                        put("address", realDnsAddresses.first())
                        putJsonArray("domains") {
                            realDnsDomains.forEach { add(it) }
                        }
                    }
                    add("fakedns")
                }
                realDnsAddresses.forEach { add(it) }
            }
        }
    }

    private fun buildRoutingRules(options: CoreRuntimeOptions): JsonArray = buildJsonArray {
        // 1. Intercept all port-53 queries from TUN/hev-socks5-tunnel via Xray internal FakeDNS/DNS client.
        addJsonObject {
            put("type", "field")
            putJsonArray("inboundTag") { add("socks-in") }
            put("port", "53")
            put("outboundTag", "dns-out")
        }

        // 2. Always keep loopback local.
        addJsonObject {
            put("type", "field")
            putJsonArray("ip") {
                add("127.0.0.0/8")
                add("::1/128")
            }
            put("outboundTag", "direct-loopback")
        }

        // 3. Strictly block IPv6 traffic unless explicitly enabled.
        if (!options.enableIpv6) {
            addJsonObject {
                put("type", "field")
                putJsonArray("ip") { add("::/0") }
                put("outboundTag", "block")
            }
        }

        // 4. Optional QUIC block (UDP/443).
        if (options.blockQuic) {
            addJsonObject {
                put("type", "field")
                put("network", "udp")
                put("port", "443")
                put("outboundTag", "block")
            }
        }

        when (options.routingMode) {
            RoutingMode.DIRECT -> {
                addJsonObject {
                    put("type", "field")
                    put("network", "tcp,udp")
                    put("outboundTag", "direct")
                }
            }
            RoutingMode.GLOBAL -> {
                addJsonObject {
                    put("type", "field")
                    put("network", "tcp,udp")
                    put("outboundTag", "proxy")
                }
            }
            RoutingMode.RULE -> {
                val directIps = mutableListOf(
                    "10.0.0.0/8",
                    "172.16.0.0/12",
                    "192.168.0.0/16",
                    "169.254.0.0/16",
                )
                if (options.enableIpv6) {
                    directIps.add("fc00::/7")
                    directIps.add("fe80::/10")
                }
                for (raw in options.bypassCidrs) {
                    val c = raw.trim()
                    if (c.isNotEmpty()) directIps.add(c)
                }
                addJsonObject {
                    put("type", "field")
                    putJsonArray("ip") { directIps.forEach { add(it) } }
                    put("outboundTag", "direct")
                }

                val domains = options.bypassDomains
                    .mapNotNull { ProfileSecurity.validateBypassDomain(it).getOrNull() }
                    .map { it.removePrefix(".") }
                    .map { if (it.contains(':')) it else "domain:$it" }
                if (domains.isNotEmpty()) {
                    addJsonObject {
                        put("type", "field")
                        putJsonArray("domain") { domains.forEach { add(it) } }
                        put("outboundTag", "direct")
                    }
                }

                addJsonObject {
                    put("type", "field")
                    put("network", "tcp,udp")
                    put("outboundTag", "proxy")
                }
            }
        }
    }
}
