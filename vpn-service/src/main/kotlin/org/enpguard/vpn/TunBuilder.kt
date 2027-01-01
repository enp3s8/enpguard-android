// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import org.enpguard.model.AppConfig
import org.enpguard.model.IpNetUtils
import org.enpguard.model.SplitTunnelMode

/**
 * Configures Android VpnService.Builder with leak-proof IPv4, IPv6, and DNS routing.
 *
 * Key invariants:
 * - TUN subnet defaults to 172.19.0.1/30 + DNS 172.19.0.2 (non-overlapping with 198.18.0.0/15 FakeIP).
 * - IPv6 route ::/0 is ALWAYS captured into TUN so dual-stack Wi-Fi/LTE cannot leak IPv6 outside VPN;
 *   when enableIpv6=false, the active core drops IPv6 inside TUN (::/0 -> block/REJECT + UseIPv4).
 * - Own packageName is NOT excluded so Lockdown Mode ("Block connections without VPN") works cleanly
 *   and every core outbound socket is protected explicitly via VpnService.protect(fd).
 */
object TunBuilder {

    private const val TAG = "TunBuilder"

    data class TunSignature(
        val mtu: Int,
        val ipv4: String,
        val ipv6: String,
        val virtualDns: String,
        val enableIpv6: Boolean,
        val splitMode: SplitTunnelMode,
        val splitPackages: List<String>,
    )

    fun signatureOf(cfg: AppConfig): TunSignature = TunSignature(
        mtu = cfg.tun.mtu,
        ipv4 = cfg.tun.ipv4,
        ipv6 = cfg.tun.ipv6,
        virtualDns = cfg.tun.virtualDns,
        enableIpv6 = cfg.tun.enableIpv6,
        splitMode = cfg.routing.splitTunnelMode,
        splitPackages = cfg.routing.splitTunnelPackages.sorted(),
    )

    fun establish(service: VpnService, cfg: AppConfig): ParcelFileDescriptor {
        val v4 = IpNetUtils.parseCidr(cfg.tun.ipv4)
            ?: throw IllegalArgumentException("Invalid tun.ipv4: ${cfg.tun.ipv4}")
        val v6 = IpNetUtils.parseCidr(cfg.tun.ipv6)
            ?: throw IllegalArgumentException("Invalid tun.ipv6: ${cfg.tun.ipv6}")

        val builder = service.Builder()
            .setSession("enpguard")
            .setMtu(cfg.tun.mtu)
            .addAddress(v4.addr.toCanonicalString(), v4.prefixLength)
            .addRoute("0.0.0.0", 0)
            .addAddress(v6.addr.toCanonicalString(), v6.prefixLength)
            .addRoute("::", 0)
            .addDnsServer(cfg.tun.virtualDns)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val ownPkg = service.packageName
        when (cfg.routing.splitTunnelMode) {
            SplitTunnelMode.DISABLED -> Unit
            SplitTunnelMode.ALLOW_LIST -> {
                var addedAny = false
                for (pkg in cfg.routing.splitTunnelPackages) {
                    if (pkg.isBlank()) continue
                    try {
                        builder.addAllowedApplication(pkg)
                        addedAny = true
                    } catch (_: PackageManager.NameNotFoundException) {
                        Log.w(TAG, "Split-tunnel allow package not found: $pkg")
                    }
                }
                if (addedAny) {
                    // Keep :app (subscriptions, unlock diagnostics) routed through VPN while
                    // core outbound sockets stay explicitly protected via VpnService.protect().
                    runCatching { builder.addAllowedApplication(ownPkg) }
                }
            }
            SplitTunnelMode.DISALLOW_LIST -> {
                for (pkg in cfg.routing.splitTunnelPackages) {
                    if (pkg.isBlank() || pkg == ownPkg) continue
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                        Log.w(TAG, "Split-tunnel disallow package not found: $pkg")
                    }
                }
            }
        }

        return builder.establish()
            ?: throw IllegalStateException("VpnService.Builder.establish() returned null (VPN permission missing or revoked)")
    }
}
