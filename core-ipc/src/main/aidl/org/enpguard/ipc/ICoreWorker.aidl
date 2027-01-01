// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.ipc;

import android.os.ParcelFileDescriptor;
import org.enpguard.ipc.CoreStatsParcel;
import org.enpguard.ipc.ICoreLogCallback;

interface ICoreWorker {
    /**
     * Starts the isolated native proxy core inside its dedicated worker process.
     *
     * @param configPayload    Generated core configuration (Xray JSON or Mihomo YAML) kept in memory.
     * @param auxConfigPayload Optional secondary payload (hev-socks5-tunnel YAML for Xray, empty for Mihomo).
     * @param tunFd            Duplicated ParcelFileDescriptor of the TUN interface owned by :vpn.
     * @param protectSockName  Abstract UDS name (without leading NUL) served by :vpn ProtectSocketServer.
     * @param bootstrapDnsCsv  Comma-separated bootstrap DNS servers (e.g. "1.1.1.1:53,8.8.8.8:53").
     * @param workDir          Private working directory for core runtime state.
     * @param logCallback      Asynchronous log callback to :vpn ring buffer.
     * @return null on success, or an error description string on failure.
     */
    String start(
        String configPayload,
        String auxConfigPayload,
        in ParcelFileDescriptor tunFd,
        String protectSockName,
        String bootstrapDnsCsv,
        String workDir,
        ICoreLogCallback logCallback
    );

    /** Stops the running core and closes its duplicated TUN fd. Returns null on success. */
    String stop();

    boolean isRunning();

    CoreStatsParcel getStats();

    void notifyNetworkChanged();

    /**
     * Measures real end-to-end HTTP(S) delay through the currently running core's proxy outbound.
     * Returns JSON: {"ok":bool,"latency_ms":long,"error":string}.
     */
    String probeActiveDelay(boolean unifiedDelay, int timeoutMs);

    /**
     * Measures real end-to-end HTTP(S) delay for an arbitrary profile using a standalone
     * ephemeral in-memory proxy instance without disturbing any active tunnel.
     * Returns JSON: {"ok":bool,"latency_ms":long,"error":string}.
     */
    String probeDelay(
        String configPayload,
        String protectSockName,
        String bootstrapDnsCsv,
        boolean unifiedDelay,
        int timeoutMs
    );
}
