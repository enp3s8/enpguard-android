// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.parser

import java.io.ByteArrayOutputStream

class ParseException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

internal data class ParsedRawUri(
    val scheme: String,
    val userinfo: String,
    val host: String,
    val port: Int,
    val portSpec: String,
    val path: String,
    val query: Map<String, String>,
    val fragment: String,
)

/**
 * Custom proxy URI parser avoiding java.net.URI / URLDecoder pitfalls:
 * - Preserves literal '+' in base64 query values (does NOT turn '+' into space)
 * - Preserves literal '/' in base64 userinfo (WireGuard private keys)
 * - Supports bracketed [IPv6] hosts and Hysteria2 port lists/ranges ("443,20000-30000")
 *
 * 1:1 port of desktop vpn-daemon internal/parser/uri.go.
 */
internal object RawUriParser {

    fun parse(
        raw: String,
        defaultPortFn: (String) -> Int?,
        allowPortSpecFn: (String) -> Boolean,
    ): ParsedRawUri {
        val s = raw.trim()
        if (s.isEmpty()) throw ParseException("empty URI")

        val schemeEnd = s.indexOf("://")
        if (schemeEnd <= 0) throw ParseException("missing URI scheme")
        val scheme = s.substring(0, schemeEnd).lowercase()
        var rest = s.substring(schemeEnd + 3)

        var fragment = ""
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) {
            val fragRaw = rest.substring(hashIdx + 1)
            rest = rest.substring(0, hashIdx)
            fragment = percentUnescape(fragRaw, "URI fragment")
        }

        val query: Map<String, String>
        val qIdx = rest.indexOf('?')
        if (qIdx >= 0) {
            val qRaw = rest.substring(qIdx + 1)
            rest = rest.substring(0, qIdx)
            query = parseQueryPreservePlus(qRaw)
        } else {
            query = emptyMap()
        }

        val atIdx = rest.lastIndexOf('@')
        if (atIdx < 0) throw ParseException("missing userinfo (@) in URI")
        val userinfo = percentUnescape(rest.substring(0, atIdx), "URI userinfo")

        val afterAt = rest.substring(atIdx + 1)
        val slashIdx = afterAt.indexOf('/')
        val hostport: String
        val path: String
        if (slashIdx >= 0) {
            hostport = afterAt.substring(0, slashIdx)
            path = afterAt.substring(slashIdx)
        } else {
            hostport = afterAt
            path = ""
        }

        val defPort = defaultPortFn(scheme)
        val allowPortSpec = allowPortSpecFn(scheme)
        val (host, port, portSpec) = parseHostPortSpec(hostport, defPort, allowPortSpec)

        return ParsedRawUri(
            scheme = scheme,
            userinfo = userinfo,
            host = host,
            port = port,
            portSpec = portSpec,
            path = path,
            query = query,
            fragment = fragment,
        )
    }

    /**
     * Strict RFC 3986 percent-unescaping identical to Go's url.PathUnescape
     * (never converts '+' into a space).
     */
    fun percentUnescape(raw: String, context: String): String {
        if (!raw.contains('%')) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%') {
                if (i + 2 >= raw.length) {
                    throw ParseException("invalid $context: truncated percent-encoding in '$raw'")
                }
                val hi = hexVal(raw[i + 1])
                val lo = hexVal(raw[i + 2])
                if (hi < 0 || lo < 0) {
                    throw ParseException("invalid $context: bad percent-encoding '${raw.substring(i, i + 3)}'")
                }
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val utf8 = c.toString().toByteArray(Charsets.UTF_8)
                out.write(utf8)
                i++
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun parseQueryPreservePlus(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (seg in raw.split('&')) {
            if (seg.isEmpty()) continue
            val eq = seg.indexOf('=')
            val kRaw: String
            val vRaw: String?
            if (eq >= 0) {
                kRaw = seg.substring(0, eq)
                vRaw = seg.substring(eq + 1)
            } else {
                kRaw = seg
                vRaw = null
            }
            val k = percentUnescape(kRaw, "query key '$kRaw'")
            val v = if (vRaw != null) percentUnescape(vRaw, "query value for '$k'") else ""
            if (!out.containsKey(k)) {
                out[k] = v
            }
        }
        return out
    }

    private data class HostPortSpec(val host: String, val port: Int, val portSpec: String)

    private fun parseHostPortSpec(
        hostport: String,
        defaultPort: Int?,
        allowPortSpec: Boolean,
    ): HostPortSpec {
        if (hostport.isEmpty()) throw ParseException("missing server host")

        val host: String
        var portPart = ""
        if (hostport.startsWith('[')) {
            val end = hostport.indexOf(']')
            if (end < 0) throw ParseException("unclosed IPv6 host bracket")
            host = hostport.substring(1, end)
            val rem = hostport.substring(end + 1)
            if (rem.isNotEmpty()) {
                if (!rem.startsWith(':')) throw ParseException("invalid IPv6 host/port '$hostport'")
                portPart = rem.substring(1)
                if (portPart.isEmpty()) throw ParseException("empty port after ':'")
            }
        } else {
            val colon = hostport.lastIndexOf(':')
            if (colon >= 0) {
                host = hostport.substring(0, colon)
                portPart = hostport.substring(colon + 1)
                if (portPart.isEmpty()) throw ParseException("empty port after ':'")
            } else {
                host = hostport
            }
        }

        if (host.isEmpty()) throw ParseException("missing server host")

        if (portPart.isEmpty()) {
            if (defaultPort == null) throw ParseException("missing port")
            return HostPortSpec(host, defaultPort, "")
        }

        if (allowPortSpec && (portPart.contains(',') || portPart.contains('-'))) {
            val firstPort = validatePortSpec(portPart)
            return HostPortSpec(host, firstPort, portPart)
        }

        val p = parsePortNum(portPart)
        return HostPortSpec(host, p, "")
    }

    fun parsePortNum(s: String): Int {
        val p = s.toIntOrNull()
        if (p == null || p !in 1..65535) {
            throw ParseException("invalid port '$s'")
        }
        return p
    }

    /**
     * Validates port lists/ranges like "443,20000-30000" and returns the first port.
     */
    fun validatePortSpec(spec: String): Int {
        if (spec.isEmpty()) throw ParseException("empty port spec")
        var firstPort = 0
        for (rawPart in spec.split(',')) {
            val part = rawPart.trim()
            if (part.isEmpty()) throw ParseException("invalid port spec '$spec'")
            val dash = part.indexOf('-')
            if (dash >= 0) {
                val startStr = part.substring(0, dash).trim()
                val endStr = part.substring(dash + 1).trim()
                val start = parsePortNum(startStr)
                val end = parsePortNum(endStr)
                if (start > end) {
                    throw ParseException("invalid port range '$part' in '$spec'")
                }
                if (firstPort == 0) firstPort = start
            } else {
                val p = parsePortNum(part)
                if (firstPort == 0) firstPort = p
            }
        }
        return firstPort
    }
}
