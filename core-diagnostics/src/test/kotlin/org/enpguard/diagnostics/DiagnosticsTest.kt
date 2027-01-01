// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {

    @Test
    fun pingHttpEndpointsMeasuresUnifiedDelaySteadyStateSecondRequest() {
        var calls = 0
        val res = ProfilePinger.pingHttpEndpoints(
            profileId = "chain-us",
            probeUrls = listOf("https://cp.cloudflare.com/generate_204"),
            unifiedDelay = true,
            requestFn = {
                calls++
                if (calls == 1) 204 to 240L else 204 to 122L
            },
        )
        assertTrue("Expected ping OK, got error=${res.error}", res.ok)
        assertEquals(2, calls)
        assertEquals(122L, res.latencyMs)

        var singleCalls = 0
        val single = ProfilePinger.pingHttpEndpoints(
            profileId = "chain-us",
            probeUrls = listOf("https://cp.cloudflare.com/generate_204"),
            unifiedDelay = false,
            requestFn = {
                singleCalls++
                204 to 185L
            },
        )
        assertTrue(single.ok)
        assertEquals(1, singleCalls)
        assertEquals(185L, single.latencyMs)
    }

    @Test
    fun pingHttpEndpointsFailsOnBrokenExitAndSupportsFallbackUrl() {
        val failed = ProfilePinger.pingHttpEndpoints(
            profileId = "broken-exit",
            probeUrls = listOf("https://cp.cloudflare.com/generate_204"),
            unifiedDelay = true,
            requestFn = { 502 to 15L },
        )
        assertFalse("HTTP 502 from exit must fail ping", failed.ok)
        assertTrue(failed.error.contains("502"))

        val recovered = ProfilePinger.pingHttpEndpoints(
            profileId = "fallback-ok",
            probeUrls = listOf(
                "https://cp.cloudflare.com/generate_204",
                "https://www.gstatic.com/generate_204",
            ),
            unifiedDelay = true,
            requestFn = { url ->
                if (url.contains("cloudflare")) {
                    throw java.io.IOException("blocked")
                }
                204 to 118L
            },
        )
        assertTrue("Fallback probe should succeed", recovered.ok)
        assertEquals(118L, recovered.latencyMs)
    }

    @Test
    fun unlockTesterParsesCloudflareTraceAndCoversAll11Services() {
        val trace = """
            fl=123f45
            h=www.cloudflare.com
            ip=203.0.113.55
            loc=de
        """.trimIndent()
        val (ip, loc) = UnlockTester.parseCloudflareTrace(trace)
        assertEquals("203.0.113.55", ip)
        assertEquals("DE", loc)
        assertEquals(11, UnlockTester.supportedServiceIds.size)
        assertTrue(UnlockTester.supportedServiceIds.containsAll(listOf("chatgpt", "claude", "gemini", "netflix", "youtube")))
    }
}
