// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure ranking helper for selecting the best physical underlying network.
 * Strictly rejects any network lacking NET_CAPABILITY_INTERNET or NET_CAPABILITY_NOT_VPN
 * so EnpGuardVpnService never feeds its own TUN interface into setUnderlyingNetworks().
 */
object PhysicalNetworkRanker {

    enum class TransportPriority(val score: Int) {
        ETHERNET(40),
        WIFI(30),
        CELLULAR(20),
        OTHER(10),
    }

    data class Candidate<T>(
        val handle: T,
        val hasInternet: Boolean,
        val isNotVpn: Boolean,
        val isValidated: Boolean,
        val transport: TransportPriority,
    )

    fun <T> pickBest(candidates: Collection<Candidate<T>>): T? {
        return candidates
            .asSequence()
            .filter { it.hasInternet && it.isNotVpn }
            .maxWithOrNull(
                compareBy<Candidate<T>>(
                    { if (it.isValidated) 1 else 0 },
                    { it.transport.score },
                ),
            )
            ?.handle
    }
}

/**
 * Pure state machine tracking physical network handovers (e.g., Wi-Fi -> Mobile Data,
 * Wi-Fi -> Offline -> Mobile Data, or IP/CLAT link changes on the active interface).
 *
 * Guarantees that rapid Android callback bursts (e.g. onAvailable immediately followed by
 * onCapabilitiesChanged) never clobber a pending network-change signal.
 */
class NetworkHandoverTracker<T> {

    data class Decision<T>(
        val network: T?,
        val shouldNotify: Boolean,
        val networkChanged: Boolean,
    )

    private var lastReportedNetwork: T? = null
    private var lastOnlineNetwork: T? = null
    private var lastLinkFingerprint: String? = null
    private var pendingLinkChanged: Boolean = false

    fun markLinkChanged() {
        pendingLinkChanged = true
    }

    fun reset() {
        lastReportedNetwork = null
        lastOnlineNetwork = null
        lastLinkFingerprint = null
        pendingLinkChanged = false
    }

    fun evaluate(picked: T?, linkFingerprint: String?): Decision<T> {
        val hadPendingLinkChange = pendingLinkChanged
        pendingLinkChanged = false

        if (picked == null) {
            val shouldNotify = lastReportedNetwork != null
            lastReportedNetwork = null
            // Preserve lastOnlineNetwork so when any network returns (even the same Wi-Fi),
            // wasOffline is detected and stale sockets are reset cleanly.
            return Decision(network = null, shouldNotify = shouldNotify, networkChanged = false)
        }

        val wasOffline = lastReportedNetwork == null && lastOnlineNetwork != null
        val netSwitched = (picked != lastReportedNetwork) || (picked != lastOnlineNetwork)
        val fpChanged = lastOnlineNetwork == picked &&
            linkFingerprint != null &&
            lastLinkFingerprint != null &&
            linkFingerprint != lastLinkFingerprint

        val networkChanged = netSwitched || wasOffline || fpChanged || hadPendingLinkChange
        val shouldNotify = (picked != lastReportedNetwork) || networkChanged

        lastReportedNetwork = picked
        lastOnlineNetwork = picked
        if (linkFingerprint != null) {
            lastLinkFingerprint = linkFingerprint
        }

        return Decision(
            network = picked,
            shouldNotify = shouldNotify,
            networkChanged = networkChanged,
        )
    }
}

/**
 * Monitors physical networks (Wi-Fi / Cellular / Ethernet) strictly excluding VPN interfaces
 * (NET_CAPABILITY_INTERNET + NET_CAPABILITY_NOT_VPN, prioritizing NET_CAPABILITY_VALIDATED).
 *
 * Uses dual debounce:
 * - Fast handover (250 ms) when switching to an available physical network (e.g. Wi-Fi -> LTE).
 * - Offline grace period (1200 ms) when all physical networks vanish so brief Wi-Fi -> Cellular
 *   radio bring-up gaps do not flap the VPN into an offline state unnecessarily.
 */
class NetworkMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val onUnderlyingNetworkChanged: (bestPhysical: Network?, networkChanged: Boolean) -> Unit,
) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val lock = Any()
    private val activePhysical = LinkedHashMap<Network, NetworkCapabilities>()
    private val activeLinkProps = LinkedHashMap<Network, LinkProperties>()
    private val tracker = NetworkHandoverTracker<Network>()

    @Volatile
    private var registered = false
    private var debounceJob: Job? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = cm.getNetworkCapabilities(network) ?: return
            if (!isEligiblePhysical(caps)) return
            val lp = runCatching { cm.getLinkProperties(network) }.getOrNull()
            synchronized(lock) {
                activePhysical[network] = caps
                if (lp != null) activeLinkProps[network] = lp
                tracker.markLinkChanged()
            }
            scheduleUpdate()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            synchronized(lock) {
                if (isEligiblePhysical(networkCapabilities)) {
                    activePhysical[network] = networkCapabilities
                } else {
                    activePhysical.remove(network)
                    activeLinkProps.remove(network)
                }
            }
            scheduleUpdate()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val shouldSchedule = synchronized(lock) {
                if (network !in activePhysical) return@synchronized false
                val prevFp = activeLinkProps[network]?.let(::linkFingerprintOf)
                val nextFp = linkFingerprintOf(linkProperties)
                activeLinkProps[network] = linkProperties
                val best = selectBestLocked()
                if (network == best && prevFp != nextFp) {
                    tracker.markLinkChanged()
                    true
                } else {
                    false
                }
            }
            if (shouldSchedule) {
                scheduleUpdate()
            }
        }

        override fun onLost(network: Network) {
            synchronized(lock) {
                activePhysical.remove(network)
                activeLinkProps.remove(network)
                tracker.markLinkChanged()
            }
            scheduleUpdate()
        }
    }

    fun start() {
        if (registered) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(request, callback)
            registered = true
            // Seed with all existing eligible physical networks so handover tracking works
            // immediately even if VPN is already up when start() runs.
            var seeded = false
            val initialNets = buildSet {
                cm.activeNetwork?.let { add(it) }
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach { add(it) }
            }
            synchronized(lock) {
                for (net in initialNets) {
                    val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
                    if (isEligiblePhysical(caps)) {
                        activePhysical[net] = caps
                        runCatching { cm.getLinkProperties(net) }.getOrNull()?.let { lp ->
                            activeLinkProps[net] = lp
                        }
                        seeded = true
                    }
                }
            }
            if (seeded) {
                scheduleUpdate()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register NetworkCallback: ${e.message}")
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        if (registered) {
            runCatching { cm.unregisterNetworkCallback(callback) }
            registered = false
        }
        synchronized(lock) {
            activePhysical.clear()
            activeLinkProps.clear()
            tracker.reset()
        }
    }

    fun currentBestPhysicalNetwork(): Network? = synchronized(lock) {
        selectBestLocked()
    }

    private fun scheduleUpdate() {
        val delayMs = synchronized(lock) {
            if (selectBestLocked() != null) HANDOVER_DEBOUNCE_MS else OFFLINE_GRACE_MS
        }
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(delayMs)
            val decision = synchronized(lock) {
                val picked = selectBestLocked()
                val fp = picked?.let { activeLinkProps[it]?.let(::linkFingerprintOf) }
                tracker.evaluate(picked, fp)
            }
            if (decision.shouldNotify) {
                onUnderlyingNetworkChanged(decision.network, decision.networkChanged)
            }
        }
    }

    private fun selectBestLocked(): Network? {
        val candidates = activePhysical.map { (net, caps) ->
            PhysicalNetworkRanker.Candidate(
                handle = net,
                hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                isNotVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                transport = transportPriority(caps),
            )
        }
        return PhysicalNetworkRanker.pickBest(candidates)
    }

    private fun isEligiblePhysical(caps: NetworkCapabilities): Boolean =
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    private fun transportPriority(caps: NetworkCapabilities): PhysicalNetworkRanker.TransportPriority = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> PhysicalNetworkRanker.TransportPriority.ETHERNET
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> PhysicalNetworkRanker.TransportPriority.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> PhysicalNetworkRanker.TransportPriority.CELLULAR
        else -> PhysicalNetworkRanker.TransportPriority.OTHER
    }

    private fun linkFingerprintOf(lp: LinkProperties): String {
        val iface = lp.interfaceName.orEmpty()
        val addrs = lp.linkAddresses.mapNotNull { it.address?.hostAddress }.sorted().joinToString(",")
        val dns = lp.dnsServers.mapNotNull { it.hostAddress }.sorted().joinToString(",")
        return "$iface|$addrs|$dns"
    }

    companion object {
        private const val TAG = "NetworkMonitor"
        private const val HANDOVER_DEBOUNCE_MS = 250L
        private const val OFFLINE_GRACE_MS = 1200L
    }
}
