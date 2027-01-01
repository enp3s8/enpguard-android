// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.diagnostics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.enpguard.model.UnlockReport
import org.enpguard.model.UnlockResult
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Geo-unlock and regional availability tester covering all 11 services from desktop vpn-daemon
 * internal/core/unlock.go (ChatGPT, Claude, Gemini, Netflix, Disney+, YouTube Premium,
 * Prime Video, Spotify, TikTok, Bahamut Anime, Muse AI).
 *
 * When VPN is active, :app traffic routes through VpnService TUN automatically.
 */
object UnlockTester {

    private const val PROBE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val MAX_BODY_BYTES = 256 * 1024

    private val reYtCountry = Regex(""""(?:countryCode|INNERTUBE_CONTEXT_GL)":"([A-Z]{2})"""")
    private val reTtRegion = Regex(""""region":"([A-Z]{2})"""")
    private val rePrimeRegion = Regex(""""currentTerritory":"([A-Z]{2})"""")
    private val reSpotCountry = Regex(""""country":"([A-Z]{2})"""")
    private val reDisneyLocale = Regex("""/([a-z]{2})-([a-z]{2})(?:/|$)""")
    private val reNetflixLoc = Regex("""netflix\.com/([a-z]{2})(?:-[a-z]{2})?/title""")

    private data class ServiceSpec(
        val id: String,
        val name: String,
        val category: String,
        val check: (OkHttpClient, String) -> UnlockResult,
    )

    private val allSpecs = listOf(
        ServiceSpec("bahamut", "Bahamut Anime", "streaming", ::checkBahamut),
        ServiceSpec("chatgpt", "ChatGPT Web", "ai", ::checkChatGpt),
        ServiceSpec("claude", "Claude", "ai", ::checkClaude),
        ServiceSpec("disney", "Disney+", "streaming", ::checkDisney),
        ServiceSpec("gemini", "Gemini", "ai", ::checkGemini),
        ServiceSpec("museai", "Muse AI", "media", ::checkMuseAi),
        ServiceSpec("netflix", "Netflix", "streaming", ::checkNetflix),
        ServiceSpec("primevideo", "Prime Video", "streaming", ::checkPrimeVideo),
        ServiceSpec("spotify", "Spotify", "media", ::checkSpotify),
        ServiceSpec("tiktok", "TikTok", "media", ::checkTikTok),
        ServiceSpec("youtube", "YouTube Premium", "streaming", ::checkYouTubePremium),
    )

    val supportedServiceIds: List<String> = allSpecs.map { it.id }

    suspend fun runUnlockTest(
        viaProxy: Boolean,
        serviceId: String? = null,
    ): UnlockReport = withContext(Dispatchers.IO) {
        val client = buildClient(followRedirects = true)
        val (exitIp, exitLoc) = probeCloudflareTrace(client)

        val selected = if (!serviceId.isNullOrBlank()) {
            allSpecs.filter { it.id == serviceId }.ifEmpty { allSpecs }
        } else {
            allSpecs
        }

        val results = coroutineScope {
            selected.map { spec ->
                async(Dispatchers.IO) {
                    val startNs = System.nanoTime()
                    val raw = runCatching { spec.check(client, exitLoc) }
                        .getOrElse { err ->
                            UnlockResult(
                                id = spec.id,
                                name = spec.name,
                                category = spec.category,
                                status = "error",
                                detail = err.message ?: "probe failed",
                            )
                        }
                    val elapsed = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    raw.copy(
                        id = spec.id,
                        name = spec.name,
                        category = spec.category,
                        latencyMs = elapsed,
                    )
                }
            }.awaitAll()
        }

        UnlockReport(
            exitIp = exitIp,
            exitLoc = exitLoc,
            viaProxy = viaProxy,
            results = results,
        )
    }

    private fun buildClient(followRedirects: Boolean): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .build()

    private data class ProbeResponse(
        val code: Int,
        val finalUrl: String,
        val locationHeader: String,
        val originatingUrl: String,
        val body: String,
    )

    private fun doProbeGet(
        baseClient: OkHttpClient,
        url: String,
        followRedirects: Boolean = true,
    ): ProbeResponse {
        val client = if (followRedirects) {
            baseClient
        } else {
            baseClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", PROBE_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val stream = resp.body?.byteStream()
            val out = ByteArrayOutputStream()
            if (stream != null) {
                val buf = ByteArray(8192)
                var total = 0
                while (total < MAX_BODY_BYTES) {
                    val n = stream.read(buf, 0, minOf(buf.size, MAX_BODY_BYTES - total))
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                }
            }
            return ProbeResponse(
                code = resp.code,
                finalUrl = resp.request.url.toString(),
                locationHeader = resp.header("Location").orEmpty(),
                originatingUrl = resp.header("X-Originating-URL").orEmpty(),
                body = out.toString(Charsets.UTF_8.name()),
            )
        }
    }

    private fun probeCloudflareTrace(client: OkHttpClient): Pair<String, String> = try {
        val resp = doProbeGet(client, "https://www.cloudflare.com/cdn-cgi/trace")
        parseCloudflareTrace(resp.body)
    } catch (_: Exception) {
        "" to ""
    }

    internal fun parseCloudflareTrace(body: String): Pair<String, String> {
        var ip = ""
        var loc = ""
        for (line in body.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val k = line.substring(0, eq).trim()
            val v = line.substring(eq + 1).trim()
            when (k) {
                "ip" -> ip = v
                "loc" -> loc = v.uppercase()
            }
        }
        return ip to loc
    }

    private fun isRegionBlocked(loc: String, blocked: Set<String>): Boolean =
        loc.isNotEmpty() && loc.uppercase() in blocked

    private fun checkBahamut(client: OkHttpClient, @Suppress("UNUSED_PARAMETER") exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://ani.gamer.com.tw/ajax/token.php?adID=89422&sn=14667")
        return when {
            r.body.contains("\"animeSn\"") -> res("available", "TW", "Unlocked")
            r.body.contains("\"error\"") || r.code == 403 -> res("blocked", "", "Region restricted (TW only)")
            else -> res("blocked", "", "HTTP ${r.code}")
        }
    }

    private fun checkChatGpt(client: OkHttpClient, exitLoc: String): UnlockResult {
        var loc = exitLoc
        runCatching {
            val (_, traceLoc) = parseCloudflareTrace(doProbeGet(client, "https://chatgpt.com/cdn-cgi/trace").body)
            if (traceLoc.isNotEmpty()) loc = traceLoc
        }
        val r = doProbeGet(client, "https://api.openai.com/v1/models")
        val lower = r.body.lowercase()
        if (lower.contains("unsupported_country") || isRegionBlocked(loc, AI_BLOCKED_REGIONS)) {
            return res("blocked", loc, "Unsupported region")
        }
        if (r.code == 401 || r.code == 200) {
            return res("available", loc, "Accessible")
        }
        return res("blocked", loc, "HTTP ${r.code}")
    }

    private fun checkClaude(client: OkHttpClient, exitLoc: String): UnlockResult {
        var loc = exitLoc
        runCatching {
            val (_, traceLoc) = parseCloudflareTrace(doProbeGet(client, "https://claude.ai/cdn-cgi/trace").body)
            if (traceLoc.isNotEmpty()) loc = traceLoc
        }
        val r = doProbeGet(client, "https://claude.ai/login", followRedirects = false)
        val redirect = r.locationHeader.lowercase()
        val lower = r.body.lowercase()
        if (redirect.contains("unavailable") ||
            r.finalUrl.lowercase().contains("unavailable") ||
            lower.contains("app-unavailable-in-region") ||
            isRegionBlocked(loc, AI_BLOCKED_REGIONS)
        ) {
            return res("blocked", loc, "Unsupported region")
        }
        if (r.code in setOf(200, 302, 307, 403)) {
            return res("available", loc, "Accessible")
        }
        return res("blocked", loc, "HTTP ${r.code}")
    }

    private fun checkDisney(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://www.disneyplus.com/")
        val lower = r.body.lowercase()
        if (r.code == 403 || r.code == 451 ||
            r.finalUrl.lowercase().contains("unavailable") ||
            lower.contains("not available in your region") ||
            lower.contains("unavailable in your location") ||
            isRegionBlocked(exitLoc, STREAMING_BLOCKED_REGIONS)
        ) {
            return res("blocked", exitLoc, "Geo-blocked")
        }
        val region = reDisneyLocale.find(r.finalUrl.lowercase())?.groupValues?.getOrNull(2)?.uppercase() ?: exitLoc
        return if (r.code == 200) res("available", region, "Unlocked") else res("blocked", region, "HTTP ${r.code}")
    }

    private fun checkGemini(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://gemini.google.com/")
        val lower = r.body.lowercase()
        if (lower.contains("not available in your country") ||
            r.finalUrl.lowercase().contains("unsupported") ||
            isRegionBlocked(exitLoc, AI_BLOCKED_REGIONS)
        ) {
            return res("blocked", exitLoc, "Unsupported region")
        }
        if (r.code == 200 && (r.body.contains("45631641,null,true") || lower.contains("gemini"))) {
            return res("available", exitLoc, "Accessible")
        }
        return res("blocked", exitLoc, "HTTP ${r.code}")
    }

    private fun checkMuseAi(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://muse.ai/")
        return if (r.code == 200 && r.body.lowercase().contains("muse")) {
            res("available", exitLoc, "Accessible")
        } else {
            res("blocked", exitLoc, "HTTP ${r.code}")
        }
    }

    private fun checkNetflix(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r1 = doProbeGet(client, "https://www.netflix.com/title/81280792")
        val region = reNetflixLoc.find(r1.finalUrl.lowercase())?.groupValues?.getOrNull(1)?.uppercase()
            ?: reNetflixLoc.find(r1.originatingUrl.lowercase())?.groupValues?.getOrNull(1)?.uppercase()
            ?: exitLoc
        if (r1.code == 200) {
            return res("available", region, "Full Unlock")
        }
        val r2 = runCatching { doProbeGet(client, "https://www.netflix.com/title/80018499") }.getOrNull()
        if (r2 != null && r2.code == 200) {
            return res("partial", region, "Originals Only")
        }
        return res("blocked", region, "HTTP ${r1.code}")
    }

    private fun checkPrimeVideo(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://www.primevideo.com/")
        val region = rePrimeRegion.find(r.body)?.groupValues?.getOrNull(1) ?: exitLoc
        val lower = r.body.lowercase()
        if (r.code == 403 || r.code == 451 ||
            lower.contains("vpn or proxy") ||
            lower.contains("not available in your location") ||
            isRegionBlocked(region, STREAMING_BLOCKED_REGIONS)
        ) {
            return res("blocked", region, "Geo/VPN blocked")
        }
        return if (r.code == 200) res("available", region, "Unlocked") else res("blocked", region, "HTTP ${r.code}")
    }

    private fun checkSpotify(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://open.spotify.com/")
        val region = reSpotCountry.find(r.body)?.groupValues?.getOrNull(1) ?: exitLoc
        val lower = r.body.lowercase()
        if (r.code == 403 || r.code == 451 ||
            lower.contains("spotify is currently not available in your country") ||
            isRegionBlocked(region, STREAMING_BLOCKED_REGIONS)
        ) {
            return res("blocked", region, "Not available in region")
        }
        return if (r.code == 200) res("available", region, "Unlocked") else res("blocked", region, "HTTP ${r.code}")
    }

    private fun checkTikTok(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://www.tiktok.com/")
        val region = reTtRegion.find(r.body)?.groupValues?.getOrNull(1) ?: exitLoc
        if (r.code == 403 || r.code == 451 || isRegionBlocked(region, setOf("CN", "HK", "IN", "IR", "KP"))) {
            return res("blocked", region, "Blocked in region")
        }
        return if (r.code == 200) res("available", region, "Unlocked") else res("blocked", region, "HTTP ${r.code}")
    }

    private fun checkYouTubePremium(client: OkHttpClient, exitLoc: String): UnlockResult {
        val r = doProbeGet(client, "https://www.youtube.com/premium")
        val region = reYtCountry.find(r.body)?.groupValues?.getOrNull(1) ?: exitLoc
        val lower = r.body.lowercase()
        if (lower.contains("youtube premium is not available in your country") ||
            lower.contains("premium is not available in your country") ||
            isRegionBlocked(region, STREAMING_BLOCKED_REGIONS)
        ) {
            return res("blocked", region, "Not available in region")
        }
        return if (r.code == 200) res("available", region, "Unlocked") else res("blocked", region, "HTTP ${r.code}")
    }

    private fun res(status: String, region: String, detail: String): UnlockResult =
        UnlockResult(id = "", name = "", category = "", status = status, region = region, detail = detail)

    private val AI_BLOCKED_REGIONS = setOf("RU", "BY", "CN", "HK", "MO", "IR", "KP", "SY", "CU")
    private val STREAMING_BLOCKED_REGIONS = setOf("RU", "BY", "CN", "IR", "KP")
}
