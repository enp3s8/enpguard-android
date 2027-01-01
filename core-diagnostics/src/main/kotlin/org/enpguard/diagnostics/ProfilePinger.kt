// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.diagnostics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.enpguard.model.PingResult
import java.net.HttpURLConnection
import java.net.URL

/**
 * End-to-end HTTP(S) 204 tunnel latency prober.
 *
 * Unlike direct TCP SYN checks to the entry VPS (which only measure RTT to the first hop in
 * a multi-hop proxy chain), probing HTTPS generate_204 endpoints through the active tunnel
 * measures true end-to-end RTT all the way through the exit IP.
 *
 * For inactive profiles (or direct active core probing), CoreBridgeController invokes
 * native CoreProbeDelay / CoreProbeActiveDelay inside :core_xray and :core_mihomo using
 * the identical HTTPS generate_204 keep-alive algorithm.
 */
object ProfilePinger {

    private const val CONNECT_TIMEOUT_MS = 6000
    private const val READ_TIMEOUT_MS = 6000

    val DEFAULT_PROBE_URLS: List<String> = listOf(
        "https://cp.cloudflare.com/generate_204",
        "https://www.gstatic.com/generate_204",
    )

    suspend fun pingActiveTunnel(
        profileId: String,
        unifiedDelay: Boolean = true,
        probeUrls: List<String> = DEFAULT_PROBE_URLS,
    ): PingResult = withContext(Dispatchers.IO) {
        pingHttpEndpoints(
            profileId = profileId,
            probeUrls = probeUrls,
            unifiedDelay = unifiedDelay,
        )
    }

    internal fun pingHttpEndpoints(
        profileId: String,
        probeUrls: List<String>,
        unifiedDelay: Boolean,
        requestFn: (String) -> Pair<Int, Long> = ::performHttpGet,
    ): PingResult {
        if (probeUrls.isEmpty()) {
            return PingResult(profileId = profileId, ok = false, error = "no probe URLs configured")
        }

        var lastErr: String? = null
        for (targetUrl in probeUrls) {
            val first = try {
                requestFn(targetUrl)
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
                continue
            }
            val (code1, ms1) = first
            if (code1 !in 200..399) {
                lastErr = "probe $targetUrl returned HTTP $code1"
                continue
            }
            if (!unifiedDelay) {
                return PingResult(profileId = profileId, latencyMs = ms1.coerceAtLeast(1L), ok = true)
            }

            // Unified Delay: second request reuses keep-alive TLS stream to measure steady-state 1-RTT.
            val second = runCatching { requestFn(targetUrl) }.getOrNull()
            if (second != null && second.first in 200..399) {
                return PingResult(profileId = profileId, latencyMs = second.second.coerceAtLeast(1L), ok = true)
            }
            return PingResult(profileId = profileId, latencyMs = ms1.coerceAtLeast(1L), ok = true)
        }

        return PingResult(profileId = profileId, ok = false, error = lastErr ?: "unreachable")
    }

    private fun performHttpGet(targetUrl: String): Pair<Int, Long> {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "enpguard-ping/1.0")
            setRequestProperty("Connection", "keep-alive")
            setRequestProperty("Accept-Encoding", "identity")
        }
        val startNs = System.nanoTime()
        try {
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            stream?.use { s ->
                val buf = ByteArray(1024)
                while (s.read(buf) > 0) {
                    // Drain body so HttpURLConnection can reuse the keep-alive socket.
                }
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            return code to elapsedMs
        } finally {
            // Do not call conn.disconnect() here so JVM keep-alive pool can reuse the connection
            // for the Unified Delay steady-state second request.
        }
    }
}
