// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.parser

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.enpguard.model.Engine
import org.enpguard.model.IpNetUtils
import org.enpguard.model.Profile
import org.enpguard.model.ProfileSecurity
import org.enpguard.model.Protocol
import org.enpguard.model.Security
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.TimeUnit

data class SubscriptionParseResult(
    val profiles: List<Profile>,
    val warnings: List<String> = emptyList(),
)

/**
 * Fetches and parses Mihomo YAML ("proxies:") or Base64/plain-text URI subscriptions.
 *
 * 1:1 port of desktop vpn-daemon internal/parser/subscription.go.
 */
object SubscriptionParser {

    const val MAX_SUBSCRIPTION_BYTES: Int = 10 * 1024 * 1024 // 10 MiB
    private const val MAX_REDIRECTS: Int = 5

    /**
     * Rejects non-public (loopback, RFC1918, CGNAT, link-local, ULA, multicast) DNS answers
     * prior to socket connect to prevent SSRF against localhost or LAN services.
     */
    private val safeDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addrs = Dns.SYSTEM.lookup(hostname)
            val publicAddrs = addrs.filter { addr ->
                val raw = addr.address
                raw != null && !IpNetUtils.IpAddr(raw).isNonPublic()
            }
            if (publicAddrs.isEmpty()) {
                throw IOException("subscription host '$hostname' resolved to disallowed private/local address")
            }
            return publicAddrs
        }
    }

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(safeDns)
            .build()
    }

    suspend fun fetchSubscription(subUrl: String): SubscriptionParseResult =
        fetchSubscription(subUrl, defaultClient)

    suspend fun fetchSubscription(
        subUrl: String,
        client: OkHttpClient,
    ): SubscriptionParseResult = withContext(Dispatchers.IO) {
        val initialUrl = subUrl.trim().toHttpUrlOrNull()
            ?: throw ParseException("invalid subscription URL '$subUrl'")
        validateSubscriptionUrl(initialUrl, enforcePublicHost = (client === defaultClient))

        val effectiveClient = if (client === defaultClient) {
            client
        } else {
            client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        var currentUrl = initialUrl
        var redirects = 0
        val bodyBytes: ByteArray
        while (true) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "clash.meta")
                .get()
                .build()

            val nextRedirectOrBody: Any = effectiveClient.newCall(req).execute().use { resp ->
                if (resp.code in setOf(301, 302, 303, 307, 308)) {
                    val loc = resp.header("Location")
                        ?: throw ParseException("subscription redirect missing Location header")
                    if (redirects >= MAX_REDIRECTS) {
                        throw ParseException("subscription exceeded maximum redirects ($MAX_REDIRECTS)")
                    }
                    val target = currentUrl.resolve(loc)
                        ?: throw ParseException("invalid subscription redirect URL '$loc'")
                    validateSubscriptionUrl(target, enforcePublicHost = (client === defaultClient))
                    target
                } else {
                    if (!resp.isSuccessful) {
                        throw ParseException("subscription HTTP ${resp.code}")
                    }
                    val stream = resp.body?.byteStream() ?: throw ParseException("empty subscription response")
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = stream.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > MAX_SUBSCRIPTION_BYTES) {
                            throw ParseException("subscription body exceeds $MAX_SUBSCRIPTION_BYTES bytes")
                        }
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }
            }

            if (nextRedirectOrBody is HttpUrl) {
                currentUrl = nextRedirectOrBody
                redirects++
            } else {
                bodyBytes = nextRedirectOrBody as ByteArray
                break
            }
        }

        val normalizedUrl = initialUrl.toString()
        val result = parseSubscription(bodyBytes)
        result.copy(
            profiles = result.profiles.map { it.copy(subscription = normalizedUrl) },
        )
    }

    private fun validateSubscriptionUrl(url: HttpUrl, enforcePublicHost: Boolean) {
        if (url.scheme != "https" || url.host.isEmpty()) {
            throw ParseException("subscription URL must use https://")
        }
        if (enforcePublicHost) {
            val hostLower = url.host.lowercase()
            if (hostLower == "localhost" || hostLower.endsWith(".localhost") || hostLower.endsWith(".local")) {
                throw ParseException("subscription host '${url.host}' is not allowed")
            }
            val literalIp = IpNetUtils.parseIp(url.host)
            if (literalIp != null && literalIp.isNonPublic()) {
                throw ParseException("subscription IP '${url.host}' is a disallowed private/local address")
            }
        }
    }

    fun parseSubscription(body: ByteArray): SubscriptionParseResult {
        tryParseYamlSubscription(body)?.let { return it }

        val text = decodeSubscriptionText(body)
        val profiles = mutableListOf<Profile>()
        val warnings = mutableListOf<String>()

        text.lineSequence().forEachIndexed { idx, rawLine ->
            val lineNo = idx + 1
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) return@forEachIndexed
            try {
                profiles.add(UriParser.parseUri(line))
            } catch (e: Exception) {
                warnings.add("line $lineNo: ${e.message}")
            }
        }

        if (profiles.isEmpty()) {
            if (warnings.isNotEmpty()) {
                throw ParseException("no valid profiles in subscription (${warnings[0]})")
            }
            throw ParseException("no valid profiles in subscription")
        }
        return SubscriptionParseResult(profiles = profiles, warnings = warnings)
    }

    private fun tryParseYamlSubscription(body: ByteArray): SubscriptionParseResult? {
        val doc: Any? = try {
            val settings = LoadSettings.builder()
                .setCodePointLimit(MAX_SUBSCRIPTION_BYTES)
                .setAllowDuplicateKeys(true)
                .setAllowRecursiveKeys(false)
                .setMaxAliasesForCollections(0)
                .build()
            Load(settings).loadFromString(body.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            return null
        }

        val rootMap = doc as? Map<*, *> ?: return null
        val rawList = rootMap["proxies"] as? List<*> ?: return null

        val profiles = mutableListOf<Profile>()
        val warnings = mutableListOf<String>()

        for ((i, item) in rawList.withIndex()) {
            val m = item as? Map<*, *>
            if (m == null) {
                warnings.add("proxies[$i]: expected map")
                continue
            }
            val name = (m["name"] as? String)?.trim().orEmpty()
            val ptype = (m["type"] as? String)?.trim().orEmpty()
            val server = (m["server"] as? String)?.trim().orEmpty()
            val port = toIntPort(m["port"])
            if (name.isEmpty() || ptype.isEmpty() || server.isEmpty() || port == null) {
                warnings.add("proxies[$i] ('$name'): missing/invalid name, type, server or port")
                continue
            }
            if (!ProfileSecurity.isAllowedMihomoRawType(ptype)) {
                warnings.add("proxies[$i] ('$name'): disallowed proxy type '$ptype'")
                continue
            }

            val rawJson = try {
                val obj = anyToJsonElement(m, 0) as? JsonObject
                    ?: throw ParseException("expected proxy map")
                ProfileSecurity.sanitizeMihomoRawObject(obj)
            } catch (e: Exception) {
                warnings.add("proxies[$i] ('$name'): ${e.message ?: "failed to encode proxy map"}")
                continue
            }

            profiles.add(
                Profile(
                    name = name,
                    protocol = Protocol.MIHOMO_RAW,
                    engine = Engine.MIHOMO,
                    server = server,
                    port = port,
                    security = Security(insecure = ProfileSecurity.hasRawSkipCertVerify(rawJson)),
                    raw = rawJson,
                ),
            )
        }

        if (profiles.isEmpty()) {
            if (warnings.isNotEmpty()) {
                throw ParseException("no valid proxies in YAML subscription (${warnings[0]})")
            }
            throw ParseException("no valid proxies in YAML subscription")
        }
        return SubscriptionParseResult(profiles = profiles, warnings = warnings)
    }

    private fun toIntPort(v: Any?): Int? {
        val p = when (v) {
            is Int -> v
            is Long -> v.toInt()
            is Double -> v.toInt()
            is Float -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: return null
            else -> return null
        }
        return p.takeIf { it in 1..65535 }
    }

    private fun decodeSubscriptionText(body: ByteArray): String {
        val trimmed = body.toString(Charsets.UTF_8).trim()
        if (trimmed.isEmpty() || trimmed.contains("://")) {
            return trimmed
        }

        val compact = buildString(trimmed.length) {
            for (ch in trimmed) {
                if (ch != ' ' && ch != '\t' && ch != '\r' && ch != '\n') append(ch)
            }
        }

        val decoders = listOf(
            Base64.getDecoder(),
            Base64.getUrlDecoder(),
        )
        for (dec in decoders) {
            val candidates = listOf(compact, padBase64(compact))
            for (cand in candidates) {
                try {
                    val decoded = dec.decode(cand).toString(Charsets.UTF_8)
                    if (decoded.contains("://")) {
                        return decoded
                    }
                } catch (_: IllegalArgumentException) {
                    // Try next encoding variant
                }
            }
        }
        return trimmed
    }

    private fun padBase64(s: String): String {
        val mod = s.length % 4
        return if (mod == 0) s else s + "=".repeat(4 - mod)
    }

    private fun anyToJsonElement(value: Any?, depth: Int): JsonElement {
        if (depth > ProfileSecurity.MAX_NESTING_DEPTH) {
            throw ParseException("YAML nesting depth exceeds ${ProfileSecurity.MAX_NESTING_DEPTH}")
        }
        return when (value) {
            null -> JsonNull
            is Boolean -> JsonPrimitive(value)
            is Int -> JsonPrimitive(value)
            is Long -> JsonPrimitive(value)
            is Double -> JsonPrimitive(value)
            is Float -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value.toDouble())
            is String -> JsonPrimitive(value)
            is Map<*, *> -> {
                val entries = LinkedHashMap<String, JsonElement>()
                for ((k, v) in value) {
                    if (k != null) {
                        entries[k.toString()] = anyToJsonElement(v, depth + 1)
                    }
                }
                JsonObject(entries)
            }
            is Iterable<*> -> JsonArray(value.map { anyToJsonElement(it, depth + 1) })
            else -> JsonPrimitive(value.toString())
        }
    }
}
