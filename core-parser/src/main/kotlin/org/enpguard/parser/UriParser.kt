// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.enpguard.model.Engine
import org.enpguard.model.Hysteria2Opts
import org.enpguard.model.IpNetUtils
import org.enpguard.model.Profile
import org.enpguard.model.ProfileSecurity
import org.enpguard.model.Protocol
import org.enpguard.model.Security
import org.enpguard.model.TUICOpts
import org.enpguard.model.Transport
import org.enpguard.model.WireGuardOpts

/**
 * Parses proxy share URIs into Profile instances with automatic engine selection:
 * VLESS -> XRAY; Hysteria2 / Trojan / TUIC / WireGuard -> MIHOMO.
 *
 * 1:1 port of desktop vpn-daemon internal/parser/{parser,vless,hysteria2,trojan,tuic,wireguard}.go.
 */
object UriParser {

    fun parseUri(raw: String): Profile {
        val trimmed = raw.trim()
        val u = RawUriParser.parse(
            raw = trimmed,
            defaultPortFn = ::defaultPortForScheme,
            allowPortSpecFn = ::allowPortSpecForScheme,
        )

        val parsed = when (u.scheme) {
            "vless" -> parseVless(u)
            "hy2", "hysteria2" -> parseHysteria2(u)
            "trojan" -> parseTrojan(u)
            "tuic" -> parseTuic(u)
            "wireguard", "wg" -> parseWireGuard(u)
            else -> throw ParseException("unsupported scheme '${u.scheme}'")
        }

        if (parsed.server.isEmpty()) {
            throw ParseException("${parsed.protocol.wireName()}: missing server host")
        }
        if (parsed.port !in 1..65535) {
            throw ParseException("${parsed.protocol.wireName()}: invalid port ${parsed.port}")
        }

        val name = u.fragment.trim().ifEmpty {
            "${parsed.protocol.wireName()} ${parsed.server}:${parsed.port}"
        }
        return parsed.copy(
            name = name,
            sourceUri = trimmed,
        )
    }

    private fun defaultPortForScheme(scheme: String): Int? = when (scheme) {
        "vless", "hy2", "hysteria2", "trojan", "tuic" -> 443
        "wireguard", "wg" -> 51820
        else -> null
    }

    private fun allowPortSpecForScheme(scheme: String): Boolean =
        scheme == "hy2" || scheme == "hysteria2"

    private fun parseVless(u: ParsedRawUri): Profile {
        if (u.userinfo.isEmpty()) throw ParseException("vless: missing UUID/user ID")

        val encryption = firstNonEmpty(u.query["encryption"], "none")
        val secType = firstNonEmpty(u.query["security"], "none").lowercase()
        if (secType !in setOf("none", "tls", "reality")) {
            throw ParseException("vless: unsupported security '$secType'")
        }

        val netType = when (val rawNet = firstNonEmpty(u.query["type"], "tcp").lowercase()) {
            "tcp", "raw" -> "tcp"
            "ws", "grpc", "httpupgrade" -> rawNet
            "xhttp", "splithttp" -> "xhttp"
            else -> throw ParseException("vless: unsupported transport '$rawNet'")
        }

        var fp = u.query["fp"].orEmpty()
        val pbk = u.query["pbk"].orEmpty()
        if (secType == "reality") {
            if (pbk.isEmpty()) {
                throw ParseException("vless: reality security requires pbk (publicKey)")
            }
            if (fp.isEmpty()) fp = "chrome"
        }

        val extra: JsonElement? = u.query["extra"]?.trim()?.takeIf { it.isNotEmpty() }?.let { rawExtra ->
            try {
                val parsed = Json.parseToJsonElement(rawExtra)
                if (!isStrictJsonElement(parsed)) {
                    throw ParseException("vless: invalid JSON in extra parameter")
                }
                ProfileSecurity.sanitizeXhttpExtra(parsed)
            } catch (e: ParseException) {
                throw e
            } catch (e: Exception) {
                throw ParseException("vless: invalid JSON in extra parameter: ${e.message}", e)
            }
        }

        return Profile(
            protocol = Protocol.VLESS,
            engine = Engine.XRAY,
            server = u.host,
            port = u.port,
            uuid = u.userinfo,
            flow = u.query["flow"].orEmpty(),
            encryption = encryption,
            transport = Transport(
                type = netType,
                path = u.query["path"].orEmpty(),
                host = u.query["host"].orEmpty(),
                serviceName = u.query["serviceName"].orEmpty(),
                mode = u.query["mode"].orEmpty(),
                authority = u.query["authority"].orEmpty(),
                extra = extra,
            ),
            security = Security(
                type = secType,
                sni = firstNonEmpty(u.query["sni"], u.query["serverName"]),
                alpn = splitCsv(u.query["alpn"]),
                fingerprint = fp,
                insecure = parseBoolParam(firstNonEmpty(u.query["allowInsecure"], u.query["insecure"])),
                publicKey = pbk,
                shortId = u.query["sid"].orEmpty(),
                spiderX = u.query["spx"].orEmpty(),
                mldsa65Verify = u.query["pqv"].orEmpty(),
            ),
        )
    }

    private fun parseHysteria2(u: ParsedRawUri): Profile {
        if (u.userinfo.isEmpty()) throw ParseException("hysteria2: missing password/auth")

        var ports = u.portSpec
        val mport = firstNonEmpty(u.query["mport"], u.query["ports"]).trim()
        if (mport.isNotEmpty()) {
            try {
                RawUriParser.validatePortSpec(mport)
            } catch (e: ParseException) {
                throw ParseException("hysteria2: invalid mport: ${e.message}", e)
            }
            ports = mport
        }

        val upMbps = parseBandwidthMbps(firstNonEmpty(u.query["upmbps"], u.query["up"]), "upmbps")
        val downMbps = parseBandwidthMbps(firstNonEmpty(u.query["downmbps"], u.query["down"]), "downmbps")
        val rawObfs = u.query["obfs"]?.trim()?.lowercase().orEmpty()
        val obfs = if (rawObfs == "none") "" else rawObfs

        return Profile(
            protocol = Protocol.HYSTERIA2,
            engine = Engine.MIHOMO,
            server = u.host,
            port = u.port,
            password = u.userinfo,
            security = Security(
                type = "tls",
                sni = firstNonEmpty(u.query["sni"], u.query["peer"], u.query["serverName"]),
                alpn = splitCsv(u.query["alpn"]),
                insecure = parseBoolParam(
                    firstNonEmpty(
                        u.query["insecure"],
                        u.query["allowInsecure"],
                        u.query["allow_insecure"],
                        u.query["skip-cert-verify"],
                    ),
                ),
            ),
            hysteria2 = Hysteria2Opts(
                ports = ports,
                obfs = obfs,
                obfsPassword = u.query["obfs-password"].orEmpty(),
                upMbps = upMbps,
                downMbps = downMbps,
                pinSha256 = firstNonEmpty(u.query["pinSHA256"], u.query["pinsha256"]),
            ),
        )
    }

    private fun parseTrojan(u: ParsedRawUri): Profile {
        if (u.userinfo.isEmpty()) throw ParseException("trojan: missing password")

        val secType = firstNonEmpty(u.query["security"], "tls").lowercase()
        when (secType) {
            "tls", "none" -> Unit
            "reality" -> throw ParseException("trojan: reality security is unsupported")
            else -> throw ParseException("trojan: unsupported security '$secType'")
        }

        val netType = when (val rawNet = firstNonEmpty(u.query["type"], "tcp").lowercase()) {
            "tcp", "raw" -> "tcp"
            "ws", "grpc" -> rawNet
            else -> throw ParseException("trojan: unsupported transport '$rawNet'")
        }

        return Profile(
            protocol = Protocol.TROJAN,
            engine = Engine.MIHOMO,
            server = u.host,
            port = u.port,
            password = u.userinfo,
            transport = Transport(
                type = netType,
                path = u.query["path"].orEmpty(),
                host = u.query["host"].orEmpty(),
                serviceName = u.query["serviceName"].orEmpty(),
            ),
            security = Security(
                type = secType,
                sni = firstNonEmpty(u.query["sni"], u.query["peer"]),
                alpn = splitCsv(u.query["alpn"]),
                fingerprint = u.query["fp"].orEmpty(),
                insecure = parseBoolParam(firstNonEmpty(u.query["allowInsecure"], u.query["insecure"])),
            ),
        )
    }

    private fun parseTuic(u: ParsedRawUri): Profile {
        val colon = u.userinfo.indexOf(':')
        if (colon <= 0 || colon == u.userinfo.lastIndex) {
            throw ParseException("tuic: userinfo must be uuid:password")
        }
        val uuid = u.userinfo.substring(0, colon)
        val password = u.userinfo.substring(colon + 1)

        val alpn = splitCsv(u.query["alpn"]).ifEmpty { listOf("h3") }

        return Profile(
            protocol = Protocol.TUIC,
            engine = Engine.MIHOMO,
            server = u.host,
            port = u.port,
            uuid = uuid,
            password = password,
            security = Security(
                type = "tls",
                sni = u.query["sni"].orEmpty(),
                alpn = alpn,
                insecure = parseBoolParam(firstNonEmpty(u.query["allow_insecure"], u.query["insecure"])),
            ),
            tuic = TUICOpts(
                congestionControl = firstNonEmpty(u.query["congestion_control"], "bbr"),
                udpRelayMode = firstNonEmpty(u.query["udp_relay_mode"], "native"),
                reduceRtt = parseBoolParam(u.query["reduce_rtt"]),
                disableSni = parseBoolParam(u.query["disable_sni"]),
            ),
        )
    }

    private fun parseWireGuard(u: ParsedRawUri): Profile {
        if (u.userinfo.isEmpty()) throw ParseException("wireguard: missing private key")

        val pubKey = firstNonEmpty(u.query["publickey"], u.query["publicKey"])
        if (pubKey.isEmpty()) throw ParseException("wireguard: missing publickey")

        val addrs = splitCsv(firstNonEmpty(u.query["address"], u.query["ip"]))
        if (addrs.isEmpty()) throw ParseException("wireguard: missing address/ip parameter")
        for (a in addrs) {
            if (IpNetUtils.parseCidr(a) == null && IpNetUtils.parseIp(a) == null) {
                throw ParseException("wireguard: invalid address '$a'")
            }
        }

        val reserved = mutableListOf<Int>()
        val rawRes = u.query["reserved"]?.trim().orEmpty()
        if (rawRes.isNotEmpty()) {
            val parts = splitCsv(rawRes)
            if (parts.size != 3) {
                throw ParseException("wireguard: reserved must have 3 integers, got ${parts.size}")
            }
            for (part in parts) {
                val v = part.toIntOrNull()
                if (v == null || v !in 0..255) {
                    throw ParseException("wireguard: invalid reserved byte '$part'")
                }
                reserved.add(v)
            }
        }

        var mtu = 1420
        val rawMtu = u.query["mtu"]?.trim().orEmpty()
        if (rawMtu.isNotEmpty()) {
            val v = rawMtu.toIntOrNull()
            if (v == null || v !in 576..65535) {
                throw ParseException("wireguard: invalid mtu '$rawMtu'")
            }
            mtu = v
        }

        return Profile(
            protocol = Protocol.WIREGUARD,
            engine = Engine.MIHOMO,
            server = u.host,
            port = u.port,
            wireguard = WireGuardOpts(
                privateKey = u.userinfo,
                publicKey = pubKey,
                preSharedKey = firstNonEmpty(u.query["presharedkey"], u.query["psk"]),
                address = addrs,
                reserved = reserved,
                mtu = mtu,
            ),
        )
    }

    private fun parseBandwidthMbps(raw: String?, field: String): Int {
        val s = raw?.trim()?.lowercase().orEmpty()
        if (s.isEmpty()) return 0
        val stripped = s.removeSuffix("mbps").trim()
        val n = stripped.toIntOrNull()
        if (n == null || n < 0) {
            throw ParseException("hysteria2: invalid $field: invalid value '$raw'")
        }
        return n
    }

    private fun firstNonEmpty(vararg vals: String?): String {
        for (v in vals) {
            if (!v.isNullOrEmpty()) return v
        }
        return ""
    }

    private fun splitCsv(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun parseBoolParam(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
        "1", "true", "yes", "on" -> true
        else -> false
    }

    private fun isStrictJsonElement(el: JsonElement): Boolean = when (el) {
        is JsonNull -> true
        is JsonPrimitive -> el.isString ||
            el.booleanOrNull != null ||
            el.longOrNull != null ||
            (el.doubleOrNull != null && el.doubleOrNull!!.isFinite())
        is JsonArray -> el.all { isStrictJsonElement(it) }
        is JsonObject -> el.values.all { isStrictJsonElement(it) }
    }

    private fun Protocol.wireName(): String = when (this) {
        Protocol.VLESS -> "vless"
        Protocol.HYSTERIA2 -> "hysteria2"
        Protocol.TROJAN -> "trojan"
        Protocol.TUIC -> "tuic"
        Protocol.WIREGUARD -> "wireguard"
        Protocol.MIHOMO_RAW -> "mihomo-raw"
    }
}
