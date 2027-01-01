// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import org.enpguard.model.LogEntry
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe bounded ring buffer mirroring desktop internal/logring/ring.go
 * (default 2000 lines, 8 KiB max line length).
 */
class LogRingBuffer(
    private val capacity: Int = 2000,
) {
    private val lock = Any()
    private val ring = ArrayDeque<LogEntry>(capacity.coerceAtLeast(16))
    private val seqGen = AtomicLong(0L)

    fun append(source: String, level: String, rawLine: String): LogEntry {
        val sanitized = redactSensitive(rawLine)
        val clipped = if (sanitized.length > MAX_LINE_CHARS) {
            sanitized.substring(0, MAX_LINE_CHARS)
        } else {
            sanitized
        }
        val entry = LogEntry(
            seq = seqGen.incrementAndGet(),
            timeEpochMs = System.currentTimeMillis(),
            source = source,
            level = level,
            line = clipped,
        )
        synchronized(lock) {
            while (ring.size >= capacity) {
                ring.removeFirst()
            }
            ring.addLast(entry)
        }
        return entry
    }

    fun snapshot(tail: Int): List<LogEntry> = synchronized(lock) {
        if (ring.isEmpty()) return emptyList()
        if (tail <= 0 || tail >= ring.size) return ring.toList()
        ring.toList().takeLast(tail)
    }

    fun clear() = synchronized(lock) {
        ring.clear()
    }

    companion object {
        private const val MAX_LINE_CHARS = 8 * 1024

        private val RE_URI_CREDS = Regex(
            """(?i)\b(vless|hy2|hysteria2|trojan|tuic|wireguard|wg)://[^@\s/]+@""",
        )
        private val RE_KV_SECRET = Regex(
            """(?i)("?(?:password|obfs[-_]?password|private[-_]?key|pre[-_]?shared[-_]?key|presharedkey|psk|secret|token|uuid)"?\s*[:=]\s*"?)([^\s,"'}\]]+)""",
        )
        private val RE_QUERY_SECRET = Regex(
            """(?i)([?&](?:password|obfs-password|presharedkey|psk|token|pbk)=)([^&\s]+)""",
        )

        fun redactSensitive(raw: String): String {
            if (raw.isEmpty()) return raw
            var s = RE_URI_CREDS.replace(raw) { m -> "${m.groupValues[1]}://***@" }
            s = RE_KV_SECRET.replace(s) { m -> "${m.groupValues[1]}***" }
            s = RE_QUERY_SECRET.replace(s) { m -> "${m.groupValues[1]}***" }
            return s
        }
    }
}
