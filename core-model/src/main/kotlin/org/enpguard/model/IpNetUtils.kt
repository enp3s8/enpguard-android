// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import java.math.BigInteger

/**
 * Pure numeric IPv4/IPv6 and CIDR parsing utilities.
 * Never triggers DNS lookups (unlike InetAddress.getByName).
 */
object IpNetUtils {

    data class IpAddr(val bytes: ByteArray) {
        val isV4: Boolean get() = bytes.size == 4
        val isV6: Boolean get() = bytes.size == 16

        fun isLoopback(): Boolean = if (isV4) {
            (bytes[0].toInt() and 0xFF) == 127
        } else {
            (0 until 15).all { bytes[it].toInt() == 0 } && bytes[15].toInt() == 1
        }

        /**
         * Returns true for loopback, unspecified, RFC1918 private, CGNAT (100.64.0.0/10),
         * link-local, FakeIP/benchmark (198.18.0.0/15), multicast/reserved, IPv6 ULA/link-local,
         * and IPv4-mapped private IPv6 addresses.
         */
        fun isNonPublic(): Boolean {
            if (isV4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                return when {
                    b0 == 0 -> true                                // 0.0.0.0/8 unspecified
                    b0 == 10 -> true                               // 10.0.0.0/8 RFC1918
                    b0 == 100 && (b1 in 64..127) -> true           // 100.64.0.0/10 CGNAT
                    b0 == 127 -> true                              // 127.0.0.0/8 loopback
                    b0 == 169 && b1 == 254 -> true                 // 169.254.0.0/16 link-local / metadata
                    b0 == 172 && (b1 in 16..31) -> true            // 172.16.0.0/12 RFC1918
                    b0 == 192 && b1 == 0 && b2 == 0 -> true        // 192.0.0.0/24 IETF protocol
                    b0 == 192 && b1 == 168 -> true                 // 192.168.0.0/16 RFC1918
                    b0 == 198 && (b1 == 18 || b1 == 19) -> true    // 198.18.0.0/15 benchmark / FakeIP
                    b0 >= 224 -> true                              // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved
                    else -> false
                }
            }
            val allZero = bytes.all { it.toInt() == 0 }
            if (allZero || isLoopback()) return true
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return true             // fc00::/7 ULA
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10 link-local
            if (b0 == 0xFF) return true                        // ff00::/8 multicast
            // IPv4-mapped IPv6 (::ffff:a.b.c.d)
            val isV4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
                (bytes[10].toInt() and 0xFF) == 0xFF &&
                (bytes[11].toInt() and 0xFF) == 0xFF
            return if (isV4Mapped) {
                IpAddr(bytes.copyOfRange(12, 16)).isNonPublic()
            } else {
                false
            }
        }

        fun toCanonicalString(): String = if (isV4) {
            bytes.joinToString(".") { (it.toInt() and 0xFF).toString() }
        } else {
            formatIPv6(bytes)
        }

        fun toUnsignedBigInt(): BigInteger = BigInteger(1, bytes)

        override fun equals(other: Any?): Boolean =
            other is IpAddr && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data class CidrPrefix(val addr: IpAddr, val prefixLength: Int) {
        val maxBits: Int get() = if (addr.isV4) 32 else 128

        fun networkStart(): BigInteger {
            val shift = maxBits - prefixLength
            return if (shift == 0) addr.toUnsignedBigInt()
            else addr.toUnsignedBigInt().shiftRight(shift).shiftLeft(shift)
        }

        fun networkEnd(): BigInteger {
            val shift = maxBits - prefixLength
            val hostMask = BigInteger.ONE.shiftLeft(shift).subtract(BigInteger.ONE)
            return networkStart().or(hostMask)
        }

        fun contains(ip: IpAddr): Boolean {
            if (ip.isV4 != addr.isV4) return false
            val v = ip.toUnsignedBigInt()
            return v >= networkStart() && v <= networkEnd()
        }

        fun overlaps(other: CidrPrefix): Boolean {
            if (addr.isV4 != other.addr.isV4) return false
            return networkStart() <= other.networkEnd() && other.networkStart() <= networkEnd()
        }

        fun toNormalizedString(): String = "${addr.toCanonicalString()}/$prefixLength"
    }

    fun isIpLiteral(host: String): Boolean = parseIp(host) != null

    fun isDomainName(host: String): Boolean = host.isNotEmpty() && parseIp(host) == null

    fun parseIp(raw: String): IpAddr? {
        val s = raw.trim().removePrefix("[").removeSuffix("]")
        if (s.isEmpty()) return null
        parseIPv4(s)?.let { return IpAddr(it) }
        parseIPv6(s)?.let { return IpAddr(it) }
        return null
    }

    fun parseCidr(raw: String): CidrPrefix? {
        val s = raw.trim()
        val slash = s.indexOf('/')
        if (slash <= 0 || slash == s.lastIndex) return null
        val ipPart = s.substring(0, slash)
        val bitsPart = s.substring(slash + 1)
        val addr = parseIp(ipPart) ?: return null
        val bits = bitsPart.toIntOrNull() ?: return null
        val maxBits = if (addr.isV4) 32 else 128
        if (bits < 0 || bits > maxBits) return null
        return CidrPrefix(addr, bits)
    }

    fun parseBareIp(raw: String): IpAddr? = parseCidr(raw)?.addr ?: parseIp(raw)

    fun isValidHostPort(raw: String): Boolean {
        val s = raw.trim()
        if (s.isEmpty()) return false
        val host: String
        val portStr: String
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end <= 1 || end + 2 > s.length || s[end + 1] != ':') return false
            host = s.substring(1, end)
            portStr = s.substring(end + 2)
        } else {
            val colon = s.lastIndexOf(':')
            if (colon <= 0 || colon == s.lastIndex) return false
            host = s.substring(0, colon)
            if (host.contains(':')) return false
            portStr = s.substring(colon + 1)
        }
        val port = portStr.toIntOrNull() ?: return false
        return host.isNotBlank() && port in 1..65535
    }

    private fun parseIPv4(s: String): ByteArray? {
        val parts = s.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || (p.length > 1 && p[0] == '0')) return null
            if (!p.all { it in '0'..'9' }) return null
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    private fun parseIPv6(input: String): ByteArray? {
        // Reject zone IDs or whitespace
        if (input.contains('%') || input.any { it.isWhitespace() }) return null
        if (!input.contains(':')) return null

        var s = input
        // Handle IPv4-mapped suffix like ::ffff:192.0.2.1
        val lastColon = s.lastIndexOf(':')
        if (lastColon >= 0 && s.indexOf('.', lastColon) >= 0) {
            val v4Bytes = parseIPv4(s.substring(lastColon + 1)) ?: return null
            val hi = ((v4Bytes[0].toInt() and 0xFF) shl 8) or (v4Bytes[1].toInt() and 0xFF)
            val lo = ((v4Bytes[2].toInt() and 0xFF) shl 8) or (v4Bytes[3].toInt() and 0xFF)
            s = s.substring(0, lastColon + 1) + "%x:%x".format(hi, lo)
        }

        val doubleColonIdx = s.indexOf("::")
        if (doubleColonIdx >= 0 && s.indexOf("::", doubleColonIdx + 2) >= 0) {
            return null // More than one "::"
        }

        val groups = IntArray(8)
        if (doubleColonIdx >= 0) {
            val leftStr = s.substring(0, doubleColonIdx)
            val rightStr = s.substring(doubleColonIdx + 2)
            val left = if (leftStr.isEmpty()) emptyList() else leftStr.split(':')
            val right = if (rightStr.isEmpty()) emptyList() else rightStr.split(':')
            if (left.size + right.size >= 8) return null
            for (i in left.indices) {
                groups[i] = parseHexGroup(left[i]) ?: return null
            }
            val rightOffset = 8 - right.size
            for (i in right.indices) {
                groups[rightOffset + i] = parseHexGroup(right[i]) ?: return null
            }
        } else {
            val parts = s.split(':')
            if (parts.size != 8) return null
            for (i in 0 until 8) {
                groups[i] = parseHexGroup(parts[i]) ?: return null
            }
        }

        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[i * 2] = ((groups[i] ushr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (groups[i] and 0xFF).toByte()
        }
        return out
    }

    private fun parseHexGroup(g: String): Int? {
        if (g.isEmpty() || g.length > 4) return null
        var value = 0
        for (c in g) {
            val digit = when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> return null
            }
            value = (value shl 4) or digit
        }
        return value
    }

    private fun formatIPv6(bytes: ByteArray): String {
        val groups = IntArray(8) { i ->
            ((bytes[i * 2].toInt() and 0xFF) shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF)
        }
        // RFC 5952 longest run of zeroes compression
        var bestStart = -1
        var bestLen = 0
        var curStart = -1
        var curLen = 0
        for (i in 0 until 8) {
            if (groups[i] == 0) {
                if (curStart < 0) curStart = i
                curLen++
                if (curLen > bestLen) {
                    bestStart = curStart
                    bestLen = curLen
                }
            } else {
                curStart = -1
                curLen = 0
            }
        }
        if (bestLen < 2) {
            bestStart = -1
            bestLen = 0
        }
        val sb = StringBuilder()
        var i = 0
        while (i < 8) {
            if (i == bestStart) {
                sb.append("::")
                i += bestLen
            } else {
                if (sb.isNotEmpty() && !sb.endsWith(':')) sb.append(':')
                sb.append(groups[i].toString(16))
                i++
            }
        }
        return sb.toString()
    }
}
