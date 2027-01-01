// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.enpguard.configgen.CoreRuntimeOptions
import org.enpguard.configgen.HevTunnelConfigGenerator
import org.enpguard.configgen.MihomoConfigGenerator
import org.enpguard.configgen.XrayConfigGenerator
import org.enpguard.ipc.ICoreLogCallback
import org.enpguard.ipc.ICoreWorker
import org.enpguard.model.AppConfig
import org.enpguard.model.Engine
import org.enpguard.model.IpNetUtils
import org.enpguard.model.PingResult
import org.enpguard.model.Profile
import org.enpguard.model.RoutingMode
import org.enpguard.model.TunState
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus
import org.enpguard.storage.ConfigStore
import org.enpguard.storage.ProfileStore
import org.enpguard.worker.mihomo.MihomoWorkerService
import org.enpguard.worker.xray.XrayWorkerService
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates TUN lifecycle, ProtectSocketServer, isolated worker binding (:core_xray / :core_mihomo),
 * seamless engine switching without dropping tunFd, Wi-Fi <-> Cellular handover recovery,
 * end-to-end proxy chain delay probing, backoff auto-restart (1..16s), and live stats polling.
 */
class CoreBridgeController(
    private val service: VpnService,
    private val scope: CoroutineScope,
    private val profileStore: ProfileStore,
    private val configStore: ConfigStore,
    private val physicalNetworkProvider: () -> Network?,
    private val onStateChanged: (VpnStateSnapshot) -> Unit,
    private val onLog: (source: String, level: String, line: String) -> Unit,
) {
    private val opMutex = Mutex()
    private val handoverMutex = Mutex()
    private val probeBindMutex = Mutex()
    private val pingSemaphore = Semaphore(4)
    private val generation = AtomicLong(0L)

    @Volatile
    var currentState: VpnStateSnapshot = VpnStateSnapshot()
        private set

    @Volatile
    var lastRequestedProfileId: String? = null
        private set

    private var tunPfd: ParcelFileDescriptor? = null
    private var activeTunSig: TunBuilder.TunSignature? = null
    private var protectServer: ProtectSocketServer? = null

    private var activeEngine: Engine? = null
    private var activeProfileId: String? = null
    private var activeWorker: ICoreWorker? = null
    private var activeConnection: ServiceConnection? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null
    private var statsJob: Job? = null
    private var restartJob: Job? = null
    private var bootJob: Job? = null
    private var handoverJob: Job? = null

    private data class ProbeWorkerHandle(
        val worker: ICoreWorker,
        val connection: ServiceConnection,
        var refCount: Int,
    )

    private val probeWorkers = HashMap<Engine, ProbeWorkerHandle>()

    private val workerLogCallback = object : ICoreLogCallback.Stub() {
        override fun onLog(source: String?, level: String?, line: String?) {
            if (!line.isNullOrEmpty()) {
                this@CoreBridgeController.onLog(source ?: "core", level ?: "info", line)
                if (source == "mihomo") {
                    classifyMihomoTlsError(line)?.let { diag ->
                        scope.launch {
                            if (activeEngine == Engine.MIHOMO &&
                                currentState.status == VpnStatus.CONNECTED &&
                                currentState.lastError.isBlank()
                            ) {
                                publishState(enrichSystemFlags(currentState.copy(lastError = diag)))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun classifyMihomoTlsError(line: String): String? {
        val lower = line.lowercase()
        if ("use sans instead" in lower) {
            return "TLS certificate verification failed (legacy CN without SANs): enable allow_insecure in Routing or on this profile"
        }
        if ("tls: failed to verify certificate" in lower ||
            "crypto_error 0x12a" in lower ||
            "x509:" in lower
        ) {
            return "TLS certificate verification failed: enable allow_insecure in Routing or on this profile"
        }
        return null
    }

    suspend fun connect(profileId: String): Result<VpnStateSnapshot> {
        bootJob?.cancel()
        bootJob = null
        restartJob?.cancel()
        restartJob = null
        handoverJob?.cancel()
        handoverJob = null
        return connectInternal(profileId = profileId, isAutoRestart = false, restartCount = 0)
    }

    /**
     * Retries connecting the last requested/active profile (e.g., from Notification Retry button).
     */
    suspend fun retryLastProfile(): Result<VpnStateSnapshot> {
        val target = lastRequestedProfileId
            ?: currentState.profile?.id
            ?: runCatching {
                ConfigStore.pickAutoConnectProfileId(configStore.load(), profileStore.list(), null)
            }.getOrNull()
            ?: return Result.failure(IllegalStateException("No profile available to retry"))
        return connect(target)
    }

    /**
     * Re-applies updated configuration when connected (e.g., after changing routing, IPv6, or Split-App rules).
     */
    suspend fun reloadConfigIfActive() {
        profileStore.reload()
        val pid = activeProfileId ?: return
        val status = currentState.status
        if (status == VpnStatus.CONNECTED || status == VpnStatus.ERROR) {
            onLog("vpn", "info", "Configuration updated; re-applying active profile $pid")
            connect(pid)
        }
    }

    /**
     * Boot / Always-on retry loop (0.5s, 2s, 4s, 8s, 15s) mirroring desktop runBootAutoConnect
     * + ensure-tun.sh profile selection priority.
     */
    fun startBootAutoConnect(forceEvenIfAutoConnectDisabled: Boolean = false) {
        bootJob?.cancel()
        bootJob = scope.launch {
            val cfg = runCatching { configStore.load() }.getOrNull() ?: return@launch
            if (!forceEvenIfAutoConnectDisabled && !cfg.autoConnect.enabled) {
                onLog("vpn", "info", "Boot auto-connect skipped: disabled in config")
                return@launch
            }
            profileStore.reload()
            val targetId = ConfigStore.pickAutoConnectProfileId(
                config = cfg,
                profiles = profileStore.list(),
                activeProfileId = currentState.profile?.id,
            )
            if (targetId == null) {
                onLog("vpn", "warn", "Boot / Always-on auto-connect skipped: no profiles stored")
                return@launch
            }

            for ((idx, delayMs) in ReconnectPolicy.BOOT_RETRY_DELAYS_MS.withIndex()) {
                delay(delayMs)
                if (!isActive) return@launch
                if (currentState.status == VpnStatus.CONNECTED) return@launch

                onLog("vpn", "info", "Auto-connect attempt ${idx + 1}/${ReconnectPolicy.BOOT_RETRY_DELAYS_MS.size} (profile=$targetId)")
                val res = connectInternal(profileId = targetId, isAutoRestart = false, restartCount = 0)
                if (res.isSuccess) {
                    onLog("vpn", "info", "Auto-connect succeeded (profile=$targetId)")
                    return@launch
                }
                onLog("vpn", "warn", "Auto-connect attempt ${idx + 1} failed: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    suspend fun disconnect(): VpnStateSnapshot {
        bootJob?.cancel()
        bootJob = null
        restartJob?.cancel()
        restartJob = null
        handoverJob?.cancel()
        handoverJob = null

        return opMutex.withLock {
            generation.incrementAndGet()
            stopActiveWorkerLocked()
            closeTunLocked()
            stopProtectServerLocked()
            activeProfileId = null
            val disconnected = enrichSystemFlags(VpnStateSnapshot(status = VpnStatus.DISCONNECTED))
            publishState(disconnected)
            onLog("vpn", "info", "Disconnected")
            disconnected
        }
    }

    /**
     * Handles physical network handovers (e.g. home Wi-Fi off -> Mobile Data, or offline -> online):
     * - While CONNECTED: resets active worker outbound transports without tearing down TUN fd.
     *   If the worker died or failed to reset, seamlessly reconnects while keeping TUN fail-closed.
     * - While ERROR/RECONNECTING after an offline period: immediately triggers reconnect once a
     *   physical network returns instead of leaving the VPN stuck in ERROR.
     */
    fun onUnderlyingNetworkChanged(bestPhysical: Network?, networkChanged: Boolean) {
        if (bestPhysical == null) {
            if (currentState.status == VpnStatus.CONNECTED) {
                onLog("vpn", "warn", "Physical network lost; keeping fail-closed TUN active while waiting for mobile/Wi-Fi")
            }
            return
        }

        val status = currentState.status
        if (status == VpnStatus.DISCONNECTED || status == VpnStatus.CONNECTING) {
            return
        }

        if (status == VpnStatus.ERROR || status == VpnStatus.RECONNECTING) {
            val targetId = lastRequestedProfileId ?: activeProfileId ?: currentState.profile?.id ?: return
            val gen = generation.get()
            restartJob?.cancel()
            restartJob = null
            handoverJob?.cancel()
            handoverJob = scope.launch {
                handoverMutex.withLock {
                    if (generation.get() != gen) return@withLock
                    onLog("vpn", "info", "Physical network restored; reconnecting profile $targetId")
                    connectInternal(
                        profileId = targetId,
                        isAutoRestart = true,
                        restartCount = currentState.restarts + 1,
                        expectedGenForRestart = gen,
                    )
                }
            }
            return
        }

        if (status == VpnStatus.CONNECTED && networkChanged) {
            val worker = activeWorker
            val pid = activeProfileId ?: lastRequestedProfileId
            val gen = generation.get()
            handoverJob?.cancel()
            handoverJob = scope.launch(Dispatchers.IO) {
                handoverMutex.withLock {
                    if (generation.get() != gen || currentState.status != VpnStatus.CONNECTED) {
                        return@withLock
                    }
                    if (worker == null) {
                        if (pid != null) {
                            connectInternal(
                                profileId = pid,
                                isAutoRestart = true,
                                restartCount = currentState.restarts + 1,
                                expectedGenForRestart = gen,
                            )
                        }
                        return@withLock
                    }

                    onLog("vpn", "info", "Handover to new physical network; resetting ${activeEngine?.name?.lowercase() ?: "core"} sockets (TUN preserved)")
                    val resetOk = runCatching {
                        worker.notifyNetworkChanged()
                        worker.isRunning
                    }.getOrDefault(false)

                    if (!resetOk && generation.get() == gen && pid != null) {
                        onLog("vpn", "warn", "Worker transport reset did not recover; reconnecting seamlessly")
                        connectInternal(
                            profileId = pid,
                            isAutoRestart = true,
                            restartCount = currentState.restarts + 1,
                            expectedGenForRestart = gen,
                        )
                    }
                }
            }
        }
    }

    /**
     * Measures real end-to-end HTTP(S) RTT through profileId's complete proxy chain
     * (Client -> Entry VPS -> Exit IP -> Internet) via the native xray-core / mihomo worker.
     */
    suspend fun pingProfile(profileId: String): PingResult = pingSemaphore.withPermit {
        withContext(Dispatchers.IO) {
            val cfg = runCatching { configStore.load() }.getOrDefault(AppConfig.default())
            profileStore.reload()
            val profile = profileStore.get(profileId)
                ?: return@withContext PingResult(profileId = profileId, ok = false, error = "profile not found")

            val active = activeWorker
            val isActiveProfile = currentState.status == VpnStatus.CONNECTED &&
                activeProfileId == profile.id &&
                active != null &&
                cfg.routing.mode != RoutingMode.DIRECT

            if (isActiveProfile) {
                val raw = runCatching {
                    active!!.probeActiveDelay(cfg.unifiedDelay, PROBE_TIMEOUT_MS)
                }.getOrNull()
                if (!raw.isNullOrBlank()) {
                    return@withContext parseNativeProbeResult(profile.id, raw)
                }
            }

            // Inactive profile (or disconnected / direct mode): probe through an isolated
            // in-memory proxy instance inside the matching worker process without disturbing TUN.
            val resolvedServer = resolveOnPhysicalNetwork(profile.server)
            val runtimeOpts = CoreRuntimeOptions.fromAppConfig(
                cfg = cfg,
                serverAddr = resolvedServer.orEmpty(),
            )
            val probeConfig = try {
                when (profile.engine) {
                    Engine.XRAY -> XrayConfigGenerator.buildProbeConfig(profile, runtimeOpts)
                    Engine.MIHOMO -> MihomoConfigGenerator.buildProbeConfig(profile, runtimeOpts)
                }
            } catch (e: Exception) {
                return@withContext PingResult(profileId = profile.id, ok = false, error = e.message ?: "config error")
            }

            val protectName = if (tunPfd != null) {
                runCatching { ensureProtectServer().abstractSocketName }.getOrDefault("")
            } else {
                ""
            }
            val bootstrapCsv = cfg.bootstrapDns.joinToString(",")

            try {
                val raw = if (activeEngine == profile.engine && active != null) {
                    active.probeDelay(probeConfig, protectName, bootstrapCsv, cfg.unifiedDelay, PROBE_TIMEOUT_MS)
                } else {
                    withProbeWorker(profile.engine) { worker ->
                        worker.probeDelay(probeConfig, protectName, bootstrapCsv, cfg.unifiedDelay, PROBE_TIMEOUT_MS)
                    }
                }
                if (raw.isNullOrBlank()) {
                    PingResult(profileId = profile.id, ok = false, error = "empty probe response")
                } else {
                    parseNativeProbeResult(profile.id, raw)
                }
            } catch (e: Exception) {
                PingResult(profileId = profile.id, ok = false, error = e.message ?: "probe failed")
            }
        }
    }

    private fun parseNativeProbeResult(profileId: String, rawJson: String): PingResult = try {
        val obj = JSONObject(rawJson)
        PingResult(
            profileId = profileId,
            latencyMs = obj.optLong("latency_ms", 0L),
            ok = obj.optBoolean("ok", false),
            error = obj.optString("error", ""),
        )
    } catch (e: Exception) {
        PingResult(profileId = profileId, ok = false, error = "parse probe result: ${e.message}")
    }

    private fun resolveOnPhysicalNetwork(host: String): String? {
        if (IpNetUtils.parseIp(host) != null) return host
        val net = physicalNetworkProvider() ?: return null
        return runCatching {
            val addrs = net.getAllByName(host)
            (addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull())?.hostAddress
        }.getOrNull()
    }

    private suspend fun <R> withProbeWorker(engine: Engine, block: (ICoreWorker) -> R): R {
        val worker = acquireProbeWorker(engine)
        try {
            return block(worker)
        } finally {
            releaseProbeWorker(engine)
        }
    }

    private suspend fun acquireProbeWorker(engine: Engine): ICoreWorker = probeBindMutex.withLock {
        val existing = probeWorkers[engine]
        if (existing != null && existing.worker.asBinder().isBinderAlive) {
            existing.refCount++
            return existing.worker
        }
        if (existing != null) {
            runCatching { service.unbindService(existing.connection) }
            probeWorkers.remove(engine)
        }

        val targetClass = when (engine) {
            Engine.XRAY -> XrayWorkerService::class.java
            Engine.MIHOMO -> MihomoWorkerService::class.java
        }
        val intent = Intent(service, targetClass)
        val connected = CompletableDeferred<ICoreWorker>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val iface = ICoreWorker.Stub.asInterface(binder)
                if (iface != null) {
                    connected.complete(iface)
                } else {
                    connected.completeExceptionally(IllegalStateException("Null ICoreWorker binder"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                scope.launch {
                    probeBindMutex.withLock {
                        probeWorkers.remove(engine)
                    }
                }
            }
        }

        val bound = service.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        if (!bound) {
            throw IllegalStateException("Failed to bind probe worker for $engine")
        }
        val worker = try {
            withTimeout(8_000L) { connected.await() }
        } catch (e: Exception) {
            runCatching { service.unbindService(conn) }
            throw IllegalStateException("Timed out binding probe worker for $engine", e)
        }
        probeWorkers[engine] = ProbeWorkerHandle(worker, conn, refCount = 1)
        worker
    }

    private suspend fun releaseProbeWorker(engine: Engine) = probeBindMutex.withLock {
        val handle = probeWorkers[engine] ?: return@withLock
        handle.refCount--
        if (handle.refCount <= 0) {
            probeWorkers.remove(engine)
            runCatching { service.unbindService(handle.connection) }
        }
    }

    private suspend fun connectInternal(
        profileId: String,
        isAutoRestart: Boolean,
        restartCount: Int,
        expectedGenForRestart: Long? = null,
    ): Result<VpnStateSnapshot> = opMutex.withLock {
        if (expectedGenForRestart != null && generation.get() != expectedGenForRestart) {
            return Result.failure(IllegalStateException("Superseded by newer connect/disconnect"))
        }

        val gen = if (isAutoRestart && expectedGenForRestart != null) {
            expectedGenForRestart
        } else {
            generation.incrementAndGet()
        }

        val cfg = runCatching { configStore.load() }.getOrElse {
            return Result.failure(it)
        }
        profileStore.reload()
        val profile = profileStore.get(profileId)
            ?: return Result.failure(IllegalArgumentException("Profile not found: $profileId"))

        lastRequestedProfileId = profile.id
        val tunBefore = tunPfd != null
        publishState(
            enrichSystemFlags(
                currentState.copy(
                    status = if (isAutoRestart) VpnStatus.RECONNECTING else VpnStatus.CONNECTING,
                    core = profile.engine,
                    profile = profile.summary(),
                    restarts = restartCount,
                    lastError = if (isAutoRestart) currentState.lastError else "",
                ),
            ),
        )
        onLog(
            "vpn",
            "info",
            if (isAutoRestart) {
                "Auto-restarting '${profile.name}' via ${profile.engine.name.lowercase()} (restart #$restartCount)"
            } else {
                "Connecting profile '${profile.name}' via ${profile.engine.name.lowercase()}"
            },
        )

        try {
            val protectSrv = ensureProtectServer()

            // Reuse existing TUN fd when parameters didn't change (zero leak during xray <-> mihomo switches).
            val desiredSig = TunBuilder.signatureOf(cfg)
            val pfd = if (tunPfd != null && activeTunSig == desiredSig) {
                tunPfd!!
            } else {
                stopActiveWorkerLocked()
                closeTunLocked()
                TunBuilder.establish(service, cfg).also { created ->
                    tunPfd = created
                    activeTunSig = desiredSig
                }
            }

            stopActiveWorkerLocked()

            val socksPort = if (profile.engine == Engine.XRAY) {
                pickEphemeralLoopbackPort(cfg.listenAddr, cfg.socksPort)
            } else {
                cfg.socksPort
            }
            val runtimeOpts = CoreRuntimeOptions.fromAppConfig(
                cfg = cfg,
                socksPortOverride = socksPort,
            )

            val primaryConfig: String
            val auxConfig: String
            when (profile.engine) {
                Engine.XRAY -> {
                    primaryConfig = XrayConfigGenerator.buildConfig(profile, runtimeOpts)
                    auxConfig = HevTunnelConfigGenerator.buildConfig(runtimeOpts)
                }
                Engine.MIHOMO -> {
                    primaryConfig = MihomoConfigGenerator.buildConfig(profile, runtimeOpts)
                    auxConfig = ""
                }
            }

            val (worker, conn, death) = bindWorker(profile, gen, restartCount)
            activeEngine = profile.engine
            activeProfileId = profile.id
            activeWorker = worker
            activeConnection = conn
            activeDeathRecipient = death

            val workDir = File(
                service.createDeviceProtectedStorageContext().cacheDir,
                "core_${profile.engine.name.lowercase()}",
            ).apply { mkdirs() }

            val bootstrapCsv = cfg.bootstrapDns.joinToString(",")
            val startError = withContext(Dispatchers.IO) {
                val dupForWorker = pfd.dup()
                try {
                    worker.start(
                        primaryConfig,
                        auxConfig,
                        dupForWorker,
                        protectSrv.abstractSocketName,
                        bootstrapCsv,
                        workDir.absolutePath,
                        workerLogCallback,
                    )
                } finally {
                    try {
                        dupForWorker.close()
                    } catch (_: Exception) {
                    }
                }
            }

            if (startError != null) {
                throw IllegalStateException(startError)
            }

            val startedMs = System.currentTimeMillis()
            val connectedState = enrichSystemFlags(
                VpnStateSnapshot(
                    status = VpnStatus.CONNECTED,
                    core = profile.engine,
                    profile = profile.summary(),
                    tun = TunState(
                        enabled = true,
                        up = true,
                        ipv4 = cfg.tun.ipv4,
                        ipv6 = if (cfg.tun.enableIpv6) cfg.tun.ipv6 else "",
                        mtu = cfg.tun.mtu,
                    ),
                    startedAtEpochMs = startedMs,
                    uptimeSec = 0L,
                    txBytes = 0L,
                    rxBytes = 0L,
                    activeConnections = 0,
                    restarts = restartCount,
                    lastError = "",
                ),
            )
            publishState(connectedState)
            runCatching { configStore.updateLastConnectedProfile(profile.id) }
            startStatsLoop(gen, startedMs)

            onLog("vpn", "info", "Connected: ${profile.name} (${profile.engine.name.lowercase()})")
            Result.success(connectedState)
        } catch (e: Exception) {
            onLog("vpn", "error", "Connect failed: ${e.message}")
            stopActiveWorkerLocked()
            if (isAutoRestart) {
                // Keep TUN fail-closed while backoff supervisor decides next attempt.
                return Result.failure(e)
            }
            if (tunBefore && tunPfd != null) {
                publishState(
                    enrichSystemFlags(
                        currentState.copy(
                            status = VpnStatus.ERROR,
                            lastError = e.message ?: "Connect failed",
                        ),
                    ),
                )
            } else {
                closeTunLocked()
                stopProtectServerLocked()
                activeProfileId = null
                publishState(
                    enrichSystemFlags(
                        VpnStateSnapshot(
                            status = VpnStatus.DISCONNECTED,
                            lastError = e.message ?: "Connect failed",
                        ),
                    ),
                )
            }
            Result.failure(e)
        }
    }

    private fun startStatsLoop(gen: Long, startedMs: Long) {
        statsJob?.cancel()
        statsJob = scope.launch(Dispatchers.IO) {
            while (isActive && generation.get() == gen) {
                delay(1000L)
                val worker = activeWorker ?: break
                try {
                    val stats = worker.stats
                    val uptime = ((System.currentTimeMillis() - startedMs) / 1000L).coerceAtLeast(0L)
                    if (generation.get() == gen && currentState.status == VpnStatus.CONNECTED) {
                        publishState(
                            enrichSystemFlags(
                                currentState.copy(
                                    uptimeSec = uptime,
                                    txBytes = stats.txBytes,
                                    rxBytes = stats.rxBytes,
                                    activeConnections = stats.activeConnections,
                                ),
                            ),
                        )
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private suspend fun bindWorker(
        profile: Profile,
        gen: Long,
        currentRestarts: Int,
    ): Triple<ICoreWorker, ServiceConnection, IBinder.DeathRecipient> {
        val engine = profile.engine
        val targetClass = when (engine) {
            Engine.XRAY -> XrayWorkerService::class.java
            Engine.MIHOMO -> MihomoWorkerService::class.java
        }
        val intent = Intent(service, targetClass)
        val connected = CompletableDeferred<ICoreWorker>()
        val deathHandled = AtomicBoolean(false)

        val notifyDeath = {
            if (deathHandled.compareAndSet(false, true)) {
                onWorkerDied(gen, profile.id, engine, currentRestarts)
            }
        }

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val iface = ICoreWorker.Stub.asInterface(binder)
                if (iface != null) {
                    connected.complete(iface)
                } else {
                    connected.completeExceptionally(IllegalStateException("Null ICoreWorker binder"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) = notifyDeath()

            override fun onBindingDied(name: ComponentName?) = notifyDeath()
        }

        val bound = service.bindService(intent, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
        if (!bound) {
            throw IllegalStateException("Failed to bind isolated worker service for $engine")
        }

        val worker = try {
            withTimeout(10_000L) { connected.await() }
        } catch (e: Exception) {
            runCatching { service.unbindService(conn) }
            throw IllegalStateException("Timed out binding worker service for $engine", e)
        }

        val death = IBinder.DeathRecipient { notifyDeath() }
        runCatching { worker.asBinder().linkToDeath(death, 0) }
        return Triple(worker, conn, death)
    }

    private fun onWorkerDied(gen: Long, profileId: String, engine: Engine, prevRestarts: Int) {
        if (generation.get() != gen) return
        statsJob?.cancel()

        val cfgNow = runCatching { configStore.load() }.getOrDefault(AppConfig.default())
        if (!cfgNow.autoRestart || cfgNow.maxRestarts <= 0) {
            onLog("vpn", "error", "Worker ${engine.name.lowercase()} died (auto-restart disabled; fail-closed TUN retained)")
            publishState(
                enrichSystemFlags(
                    currentState.copy(
                        status = VpnStatus.ERROR,
                        lastError = "${engine.name.lowercase()} worker exited (auto-restart disabled)",
                    ),
                ),
            )
            return
        }

        onLog("vpn", "warn", "Worker ${engine.name.lowercase()} died unexpectedly; starting fail-closed backoff restart")
        publishState(
            enrichSystemFlags(
                currentState.copy(
                    status = VpnStatus.RECONNECTING,
                    lastError = "${engine.name.lowercase()} worker exited unexpectedly",
                ),
            ),
        )

        restartJob?.cancel()
        restartJob = scope.launch {
            var lastErr: String = "unknown error"
            val maxAttempts = cfgNow.maxRestarts
            for (attempt in 0 until maxAttempts) {
                val backoffMs = ReconnectPolicy.workerBackoffDelayMs(attempt)
                onLog("vpn", "info", "Restart attempt ${attempt + 1}/$maxAttempts in ${backoffMs}ms")
                delay(backoffMs)
                if (!isActive || generation.get() != gen) return@launch

                val res = connectInternal(
                    profileId = profileId,
                    isAutoRestart = true,
                    restartCount = prevRestarts + 1,
                    expectedGenForRestart = gen,
                )
                if (res.isSuccess) {
                    onLog("vpn", "info", "Worker ${engine.name.lowercase()} recovered on attempt ${attempt + 1}")
                    return@launch
                }
                lastErr = res.exceptionOrNull()?.message ?: "restart failed"
                onLog("vpn", "warn", "Worker restart attempt ${attempt + 1}/$maxAttempts failed: $lastErr")
            }

            if (generation.get() == gen) {
                onLog("vpn", "error", "Core restart exhausted ($maxAttempts attempts); keeping fail-closed TUN active")
                publishState(
                    enrichSystemFlags(
                        currentState.copy(
                            status = VpnStatus.ERROR,
                            lastError = "core restart exhausted ($maxAttempts attempts): $lastErr",
                        ),
                    ),
                )
            }
        }
    }

    private suspend fun stopActiveWorkerLocked() {
        statsJob?.cancel()
        statsJob = null

        val worker = activeWorker
        val conn = activeConnection
        val death = activeDeathRecipient
        activeWorker = null
        activeConnection = null
        activeDeathRecipient = null
        activeEngine = null

        if (worker != null) {
            if (death != null) {
                runCatching { worker.asBinder().unlinkToDeath(death, 0) }
            }
            withContext(Dispatchers.IO) {
                runCatching { worker.stop() }
            }
        }
        if (conn != null) {
            runCatching { service.unbindService(conn) }
        }
    }

    private fun ensureProtectServer(): ProtectSocketServer {
        protectServer?.let { return it }
        val srv = ProtectSocketServer { fdObj, rawFd ->
            // Bind to the active validated physical network BEFORE VpnService.protect(fd)
            // so outbound sockets follow mobile data immediately even while dead Wi-Fi is still up.
            physicalNetworkProvider()?.let { net ->
                runCatching { net.bindSocket(fdObj) }
            }
            service.protect(rawFd)
        }
        srv.start()
        protectServer = srv
        return srv
    }

    private fun stopProtectServerLocked() {
        protectServer?.close()
        protectServer = null
    }

    private fun closeTunLocked() {
        try {
            tunPfd?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing TUN fd", e)
        }
        tunPfd = null
        activeTunSig = null
    }

    private fun enrichSystemFlags(snapshot: VpnStateSnapshot): VpnStateSnapshot {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return snapshot
        val alwaysOn = runCatching { service.isAlwaysOn }.getOrDefault(false)
        val lockdown = runCatching { service.isLockdownEnabled }.getOrDefault(false)
        return snapshot.copy(alwaysOn = alwaysOn, lockdown = lockdown)
    }

    private fun publishState(next: VpnStateSnapshot) {
        currentState = next
        onStateChanged(next)
    }

    private fun pickEphemeralLoopbackPort(host: String, fallback: Int): Int {
        val canonicalHost = IpNetUtils.parseIp(host)?.toCanonicalString() ?: host
        repeat(10) {
            runCatching {
                ServerSocket(0, 1, InetAddress.getByName(canonicalHost)).use { sock ->
                    val p = sock.localPort
                    if (p in 1024..65535) return p
                }
            }
        }
        return fallback
    }

    companion object {
        private const val TAG = "CoreBridgeController"
        private const val PROBE_TIMEOUT_MS = 12_000
    }
}
