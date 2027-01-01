// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelAndConfigTest {

    @Test
    fun defaultConfigValidatesCleanly() {
        val cfg = AppConfig.default()
        assertTrue(cfg.validate().isSuccess)
        assertFalse("IPv6 must be disabled by default on Android", cfg.tun.enableIpv6)
        assertEquals("172.19.0.1/30", cfg.tun.ipv4)
        assertEquals("198.18.0.0/15", cfg.tun.fakeIpV4Pool)
    }

    @Test
    fun rejectsNonLoopbackAndDuplicatePorts() {
        val badAddr = AppConfig.default().copy(listenAddr = "0.0.0.0")
        assertTrue(badAddr.validate().isFailure)

        val dupPorts = AppConfig.default().copy(socksPort = 10809, httpPort = 10809)
        assertTrue(dupPorts.validate().isFailure)
    }

    @Test
    fun rejectsTunOverlapWithFakeIpPool() {
        // Desktop default 198.19.0.1/30 sits inside 198.18.0.0/15 and MUST be rejected.
        val overlapping = AppConfig.default().copy(
            tun = TunConfig(ipv4 = "198.19.0.1/30", fakeIpV4Pool = "198.18.0.0/15"),
        )
        assertTrue(overlapping.validate().isFailure)

        val overlappingDns = AppConfig.default().copy(
            tun = TunConfig(virtualDns = "198.19.0.2", fakeIpV4Pool = "198.18.0.0/15"),
        )
        assertTrue(overlappingDns.validate().isFailure)
    }

    @Test
    fun strictConfigRejectsUnknownJsonField() {
        val result = runCatching {
            EnpGuardJson.strictConfig.decodeFromString<AppConfig>("""{"bogus":1}""")
        }
        assertTrue(result.isFailure)
    }

    @Test
    fun ipNetUtilsParsesIPv4IPv6AndCidrWithoutDns() {
        assertTrue(IpNetUtils.isIpLiteral("127.0.0.1"))
        assertTrue(IpNetUtils.parseIp("127.0.0.1")!!.isLoopback())
        assertTrue(IpNetUtils.parseIp("::1")!!.isLoopback())
        assertFalse(IpNetUtils.isIpLiteral("example.com"))
        assertTrue(IpNetUtils.isDomainName("example.com"))
        assertNull(IpNetUtils.parseIp("01.2.3.4"))

        val fakePool = IpNetUtils.parseCidr("198.18.0.0/15")
        val desktopTun = IpNetUtils.parseCidr("198.19.0.1/30")
        val androidTun = IpNetUtils.parseCidr("172.19.0.1/30")
        assertNotNull(fakePool)
        assertNotNull(desktopTun)
        assertNotNull(androidTun)
        assertTrue(fakePool!!.overlaps(desktopTun!!))
        assertFalse(fakePool.overlaps(androidTun!!))

        val v6 = IpNetUtils.parseIp("2001:0db8:0000:0000::0001")
        assertNotNull(v6)
        assertEquals("2001:db8::1", v6!!.toCanonicalString())
    }

    @Test
    fun desktopProfilesJsonRoundTripsCleanly() {
        val desktopJson = """
            {
              "profiles": [
                {
                  "id": "0123456789abcdef",
                  "name": "DE Сервер",
                  "protocol": "vless",
                  "engine": "xray",
                  "server": "203.0.113.10",
                  "port": 443,
                  "uuid": "11111111-2222-3333-4444-555555555555",
                  "flow": "xtls-rprx-vision",
                  "encryption": "none",
                  "transport": {
                    "type": "xhttp",
                    "mode": "auto",
                    "path": "/xh",
                    "extra": {"noGRPCHeader": false}
                  },
                  "security": {
                    "type": "reality",
                    "sni": "www.microsoft.com",
                    "fingerprint": "chrome",
                    "public_key": "pubKeyValue",
                    "short_id": "a1b2",
                    "spider_x": "/"
                  },
                  "source_uri": "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443",
                  "created_at": "2026-11-28T12:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val decoded = EnpGuardJson.profiles.decodeFromString<ProfilesDiskState>(desktopJson)
        assertEquals(1, decoded.profiles.size)
        val p = decoded.profiles[0]
        assertEquals("0123456789abcdef", p.id)
        assertEquals(Engine.XRAY, p.engine)
        assertEquals(Protocol.VLESS, p.protocol)
        assertEquals("xtls-rprx-vision", p.flow)
        assertEquals("pubKeyValue", p.security.publicKey)
        assertNotNull(p.transport.extra)

        val encoded = EnpGuardJson.profiles.encodeToString(ProfilesDiskState.serializer(), decoded)
        val decoded2 = EnpGuardJson.profiles.decodeFromString<ProfilesDiskState>(encoded)
        assertEquals(decoded, decoded2)
    }

    @Test
    fun rejectsInvalidBypassDomainsAndDetectsNonPublicIps() {
        val badExt = AppConfig.default().copy(
            routing = RoutingConfig(bypassDomains = listOf("ext:/etc/passwd:tag")),
        )
        assertTrue(badExt.validate().isFailure)

        val badRegexp = AppConfig.default().copy(
            routing = RoutingConfig(bypassDomains = listOf("regexp:.*")),
        )
        assertTrue(badRegexp.validate().isFailure)

        val badTab = AppConfig.default().copy(
            routing = RoutingConfig(bypassDomains = listOf("example.com\tDIRECT")),
        )
        assertTrue(badTab.validate().isFailure)

        val validDomains = AppConfig.default().copy(
            routing = RoutingConfig(bypassDomains = listOf("localhost", "domain:example.com", "full:api.example.com")),
        )
        assertTrue(validDomains.validate().isSuccess)

        assertTrue(IpNetUtils.parseIp("127.0.0.1")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("192.168.1.1")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("10.0.0.1")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("169.254.169.254")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("100.64.0.1")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("::1")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("fc00::1")!!.isNonPublic())
        assertTrue(IpNetUtils.parseIp("::ffff:127.0.0.1")!!.isNonPublic())
        assertFalse(IpNetUtils.parseIp("1.1.1.1")!!.isNonPublic())
        assertFalse(IpNetUtils.parseIp("2606:4700:4700::1111")!!.isNonPublic())
    }
}
