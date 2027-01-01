// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Shared validation and sanitization rules for imported profiles, Mihomo raw proxy maps,
 * Xray XHTTP extra payloads, and routing bypass domains.
 */
object ProfileSecurity {

    const val MAX_NESTING_DEPTH = 32

    /**
     * Explicit allowlist of encrypted/tunnel proxy types accepted for MIHOMO_RAW profiles.
     * Blocks plaintext/bypass/local-escape types such as direct, reject, http, socks5, ssh.
     */
    val ALLOWED_MIHOMO_RAW_TYPES: Set<String> = setOf(
        "vless",
        "vmess",
        "trojan",
        "ss",
        "shadowsocks",
        "ssr",
        "hysteria",
        "hysteria2",
        "tuic",
        "wireguard",
        "anytls",
        "snell",
        "mieru",
    )

    /**
     * Proxy-level keys that could interfere with Android VpnService.protect() routing or
     * chain outbound sockets unexpectedly.
     */
    val FORBIDDEN_MIHOMO_RAW_KEYS: Set<String> = setOf(
        "interface-name",
        "routing-mark",
        "dialer-proxy",
    )

    private val FORBIDDEN_SS_CIPHERS: Set<String> = setOf("none", "plain", "dummy")

    private val VALID_DOMAIN_REGEX = Regex("^[A-Za-z0-9._-]+$")

    fun isAllowedMihomoRawType(rawType: String): Boolean =
        rawType.trim().lowercase() in ALLOWED_MIHOMO_RAW_TYPES

    /**
     * Validates and sanitizes a MIHOMO_RAW JsonObject:
     * - Enforces type allowlist (rejecting direct, http, socks5, reject, ssh, etc.)
     * - Rejects unencrypted Shadowsocks cipher="none"/"plain"/"dummy"
     * - Strips forbidden routing/socket override keys (interface-name, routing-mark, dialer-proxy)
     * - Enforces max nesting depth
     */
    fun sanitizeMihomoRawObject(raw: JsonObject): JsonObject {
        checkJsonDepth(raw, 0)
        val rawType = (raw["type"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()
        require(rawType in ALLOWED_MIHOMO_RAW_TYPES) {
            "mihomo-raw: proxy type '$rawType' is not allowed"
        }
        if (rawType == "ss" || rawType == "shadowsocks") {
            val cipher = (raw["cipher"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()
            require(cipher !in FORBIDDEN_SS_CIPHERS) {
                "mihomo-raw: unencrypted shadowsocks cipher '$cipher' is not allowed"
            }
        }
        val filtered = LinkedHashMap<String, JsonElement>(raw.size)
        for ((k, v) in raw) {
            if (k.trim().lowercase() in FORBIDDEN_MIHOMO_RAW_KEYS) continue
            filtered[k] = v
        }
        return JsonObject(filtered)
    }

    /**
     * Returns true if a MIHOMO_RAW JsonObject has skip-cert-verify set to true.
     */
    fun hasRawSkipCertVerify(raw: JsonObject?): Boolean {
        val prim = raw?.get("skip-cert-verify") as? JsonPrimitive ?: return false
        return prim.booleanOrNull == true
    }

    /**
     * Sanitizes Xray xhttpSettings.extra JSON:
     * - Enforces max nesting depth
     * - Strips any "sockopt" block (Android protects sockets globally via VpnService.protect)
     * - Rejects allowInsecure=true inside nested tlsSettings
     * - Rejects downloadSettings targeting loopback hosts
     */
    fun sanitizeXhttpExtra(extra: JsonElement): JsonElement {
        checkJsonDepth(extra, 0)
        return sanitizeXhttpElement(extra, inDownloadSettings = false)
    }

    private fun sanitizeXhttpElement(el: JsonElement, inDownloadSettings: Boolean): JsonElement = when (el) {
        is JsonNull, is JsonPrimitive -> el
        is JsonArray -> JsonArray(el.map { sanitizeXhttpElement(it, inDownloadSettings) })
        is JsonObject -> {
            if (inDownloadSettings) {
                val addr = (el["address"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (addr.isNotEmpty()) {
                    val ip = IpNetUtils.parseIp(addr)
                    require(addr.lowercase() != "localhost" && (ip == null || !ip.isLoopback())) {
                        "xhttp extra downloadSettings.address must not target loopback"
                    }
                }
            }
            val out = LinkedHashMap<String, JsonElement>(el.size)
            for ((k, v) in el) {
                val lower = k.lowercase()
                if (lower == "sockopt") continue
                if (lower == "allowinsecure") {
                    val b = (v as? JsonPrimitive)?.booleanOrNull
                    require(b != true) { "xhttp extra must not enable allowInsecure" }
                    continue
                }
                val nextInDownload = inDownloadSettings || lower == "downloadsettings"
                out[k] = sanitizeXhttpElement(v, nextInDownload)
            }
            JsonObject(out)
        }
    }

    /**
     * Validates a single routing.bypass_domains entry.
     * Allows plain domain suffixes and explicit "domain:" / "full:" prefixes;
     * rejects whitespace, commas, control characters, "ext:", "regexp:", and unknown prefixes.
     */
    fun validateBypassDomain(raw: String): Result<String> = runCatching {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "bypass domain must not be empty" }
        require(trimmed.none { it.isWhitespace() || it == ',' || it.code < 0x20 || it.code == 0x7F }) {
            "bypass domain '$raw' contains invalid characters"
        }
        val domainPart = if (trimmed.contains(':')) {
            val prefix = trimmed.substringBefore(':').lowercase()
            require(prefix == "domain" || prefix == "full") {
                "bypass domain '$raw' uses unsupported prefix '$prefix:' (allowed: domain:, full:)"
            }
            trimmed.substringAfter(':').removePrefix(".")
        } else {
            trimmed.removePrefix(".")
        }
        require(domainPart.isNotEmpty() && VALID_DOMAIN_REGEX.matches(domainPart)) {
            "bypass domain '$raw' is not a valid domain name"
        }
        trimmed
    }

    /**
     * Validates and sanitizes a Profile loaded from external JSON (e.g. desktop profiles.json import).
     */
    fun validateImportedProfile(profile: Profile): Profile {
        val server = profile.server.trim()
        require(server.isNotEmpty() && server.none { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
            "profile '${profile.name}': invalid server '$server'"
        }
        require(profile.port in 1..65535) {
            "profile '${profile.name}': invalid port ${profile.port}"
        }
        val expectedEngine = when (profile.protocol) {
            Protocol.VLESS -> Engine.XRAY
            Protocol.HYSTERIA2,
            Protocol.TROJAN,
            Protocol.TUIC,
            Protocol.WIREGUARD,
            Protocol.MIHOMO_RAW,
            -> Engine.MIHOMO
        }
        require(profile.engine == expectedEngine) {
            "profile '${profile.name}': engine '${profile.engine}' does not match protocol '${profile.protocol}'"
        }

        val sanitizedExtra = profile.transport.extra?.let { sanitizeXhttpExtra(it) }
        val sanitizedRaw = if (profile.protocol == Protocol.MIHOMO_RAW) {
            val rawObj = profile.raw
                ?: throw IllegalArgumentException("profile '${profile.name}': missing raw object for mihomo-raw")
            sanitizeMihomoRawObject(rawObj)
        } else {
            profile.raw
        }
        val effectiveInsecure = profile.security.insecure || hasRawSkipCertVerify(sanitizedRaw)

        return profile.copy(
            server = server,
            transport = profile.transport.copy(extra = sanitizedExtra),
            security = profile.security.copy(insecure = effectiveInsecure),
            raw = sanitizedRaw,
        )
    }

    private fun checkJsonDepth(el: JsonElement, depth: Int) {
        require(depth <= MAX_NESTING_DEPTH) {
            "JSON nesting depth exceeds $MAX_NESTING_DEPTH"
        }
        when (el) {
            is JsonArray -> el.forEach { checkJsonDepth(it, depth + 1) }
            is JsonObject -> el.values.forEach { checkJsonDepth(it, depth + 1) }
            else -> Unit
        }
    }
}
