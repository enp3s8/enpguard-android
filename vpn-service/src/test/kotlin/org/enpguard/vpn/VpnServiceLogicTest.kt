// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import org.enpguard.model.AppConfig
import org.enpguard.model.RoutingConfig
import org.enpguard.model.SplitTunnelMode
import org.enpguard.model.TunConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnServiceLogicTest {

    @Test
    fun reconnectPolicyMatchesDesktopBackoffAndBootSchedules() {
        assertEquals(1_000L, ReconnectPolicy.workerBackoffDelayMs(0))
        assertEquals(2_000L, ReconnectPolicy.workerBackoffDelayMs(1))
        assertEquals(4_000L, ReconnectPolicy.workerBackoffDelayMs(2))
        assertEquals(8_000L, ReconnectPolicy.workerBackoffDelayMs(3))
        assertEquals(16_000L, ReconnectPolicy.workerBackoffDelayMs(4))
        assertEquals(16_000L, ReconnectPolicy.workerBackoffDelayMs(10))

        assertEquals(listOf(500L, 2_000L, 4_000L, 8_000L, 15_000L), ReconnectPolicy.BOOT_RETRY_DELAYS_MS)
    }

    @Test
    fun physicalNetworkRankerStrictlyExcludesVpnAndPrefersValidatedPhysical() {
        val ownTun = PhysicalNetworkRanker.Candidate(
            handle = "tun0",
            hasInternet = true,
            isNotVpn = false,
            isValidated = true,
            transport = PhysicalNetworkRanker.TransportPriority.ETHERNET,
        )
        val noInternetWifi = PhysicalNetworkRanker.Candidate(
            handle = "wlan-captive",
            hasInternet = false,
            isNotVpn = true,
            isValidated = false,
            transport = PhysicalNetworkRanker.TransportPriority.WIFI,
        )
        val unvalidatedWifi = PhysicalNetworkRanker.Candidate(
            handle = "wlan0-unvalidated",
            hasInternet = true,
            isNotVpn = true,
            isValidated = false,
            transport = PhysicalNetworkRanker.TransportPriority.WIFI,
        )
        val validatedCellular = PhysicalNetworkRanker.Candidate(
            handle = "rmnet0",
            hasInternet = true,
            isNotVpn = true,
            isValidated = true,
            transport = PhysicalNetworkRanker.TransportPriority.CELLULAR,
        )
        val validatedWifi = PhysicalNetworkRanker.Candidate(
            handle = "wlan0",
            hasInternet = true,
            isNotVpn = true,
            isValidated = true,
            transport = PhysicalNetworkRanker.TransportPriority.WIFI,
        )

        // Never picks own TUN or non-internet interface
        assertNull(PhysicalNetworkRanker.pickBest(listOf(ownTun, noInternetWifi)))

        // Validated cellular beats unvalidated Wi-Fi (prevents dead Wi-Fi blackhole)
        assertEquals("rmnet0", PhysicalNetworkRanker.pickBest(listOf(ownTun, unvalidatedWifi, validatedCellular)))

        // Validated Wi-Fi beats validated cellular
        assertEquals("wlan0", PhysicalNetworkRanker.pickBest(listOf(ownTun, validatedCellular, validatedWifi)))

        // Fallback to unvalidated physical Wi-Fi when Lockdown Mode blocks Android connectivity probes
        assertEquals("wlan0-unvalidated", PhysicalNetworkRanker.pickBest(listOf(ownTun, unvalidatedWifi)))
    }

    @Test
    fun logRingBufferEnforcesCapacitySequenceAndLineLimit() {
        val ring = LogRingBuffer(capacity = 3)
        ring.append("vpn", "info", "line-1")
        ring.append("xray", "warn", "line-2")
        ring.append("mihomo", "info", "line-3")
        val e4 = ring.append("vpn", "error", "x".repeat(10_000))

        assertEquals(4L, e4.seq)
        assertEquals(8 * 1024, e4.line.length)

        val all = ring.snapshot(10)
        assertEquals(3, all.size)
        assertEquals(listOf(2L, 3L, 4L), all.map { it.seq })

        val tail2 = ring.snapshot(2)
        assertEquals(2, tail2.size)
        assertEquals(listOf(3L, 4L), tail2.map { it.seq })

        val redacted = ring.append(
            "vpn",
            "error",
            "failed hy2://mysecretpass@vpn.example.com:443 password=topsecret private-key: abc123",
        )
        assertFalse(redacted.line.contains("mysecretpass"))
        assertFalse(redacted.line.contains("topsecret"))
        assertFalse(redacted.line.contains("abc123"))
        assertTrue(redacted.line.contains("hy2://***@vpn.example.com:443"))
    }

    @Test
    fun tunSignatureDetectsTunChangesAndIgnoresUnrelatedSettings() {
        val base = AppConfig.default()
        val sameTunDifferentLog = base.copy(logLevel = "debug", maxRestarts = 10)
        assertEquals(TunBuilder.signatureOf(base), TunBuilder.signatureOf(sameTunDifferentLog))

        val ipv6Changed = base.copy(tun = TunConfig(enableIpv6 = true))
        assertNotEquals(TunBuilder.signatureOf(base), TunBuilder.signatureOf(ipv6Changed))

        val splitChanged = base.copy(
            routing = RoutingConfig(
                splitTunnelMode = SplitTunnelMode.DISALLOW_LIST,
                splitTunnelPackages = listOf("com.example.bank"),
            ),
        )
        assertNotEquals(TunBuilder.signatureOf(base), TunBuilder.signatureOf(splitChanged))

        // Package list order should not trigger needless TUN recreation
        val splitOrderA = base.copy(
            routing = RoutingConfig(
                splitTunnelMode = SplitTunnelMode.ALLOW_LIST,
                splitTunnelPackages = listOf("b.app", "a.app"),
            ),
        )
        val splitOrderB = base.copy(
            routing = RoutingConfig(
                splitTunnelMode = SplitTunnelMode.ALLOW_LIST,
                splitTunnelPackages = listOf("a.app", "b.app"),
            ),
        )
        assertEquals(TunBuilder.signatureOf(splitOrderA), TunBuilder.signatureOf(splitOrderB))
        assertTrue(TunBuilder.signatureOf(base).mtu == 1500)
    }

    @Test
    fun handoverTrackerDetectsWifiToCellularOfflineGapAndLinkChangesWithoutFlapping() {
        val tracker = NetworkHandoverTracker<String>()

        // 1. Initial Wi-Fi online
        val d1 = tracker.evaluate(picked = "wifi-1", linkFingerprint = "wlan0|192.168.1.10|192.168.1.1")
        assertTrue(d1.shouldNotify)
        assertEquals("wifi-1", d1.network)
        assertTrue(d1.networkChanged)

        // 2. Spurious capability update on same stable Wi-Fi -> no notification / no reset
        val d2 = tracker.evaluate(picked = "wifi-1", linkFingerprint = "wlan0|192.168.1.10|192.168.1.1")
        assertFalse(d2.shouldNotify)
        assertFalse(d2.networkChanged)

        // 3. Home Wi-Fi turned off -> briefly offline (after offline grace period)
        val d3 = tracker.evaluate(picked = null, linkFingerprint = null)
        assertTrue(d3.shouldNotify)
        assertNull(d3.network)
        assertFalse(d3.networkChanged)

        // 4. Mobile data arrives: onAvailable marks linkChanged, followed immediately by
        //    onCapabilitiesChanged (which must NOT clear the handover signal).
        tracker.markLinkChanged()
        val d4 = tracker.evaluate(picked = "cell-2", linkFingerprint = "rmnet0|2001:db8::2|2001:db8::53")
        assertTrue(d4.shouldNotify)
        assertEquals("cell-2", d4.network)
        assertTrue(d4.networkChanged)

        // 5. CLAT IPv4 address appears on cellular via onLinkPropertiesChanged
        val d5 = tracker.evaluate(picked = "cell-2", linkFingerprint = "rmnet0|192.0.0.4,2001:db8::2|2001:db8::53")
        assertTrue(d5.shouldNotify)
        assertEquals("cell-2", d5.network)
        assertTrue(d5.networkChanged)

        // 6. Direct switch back to Wi-Fi without an offline gap (even without markLinkChanged)
        val d6 = tracker.evaluate(picked = "wifi-1", linkFingerprint = "wlan0|192.168.1.10|192.168.1.1")
        assertTrue(d6.shouldNotify)
        assertEquals("wifi-1", d6.network)
        assertTrue(d6.networkChanged)
    }
}
