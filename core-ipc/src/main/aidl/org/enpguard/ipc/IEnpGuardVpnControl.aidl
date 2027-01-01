// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.ipc;

import org.enpguard.ipc.IVpnStateCallback;

interface IEnpGuardVpnControl {
    String connect(String profileId);
    String disconnect();
    String getStateJson();
    String getRecentLogsJson(int tail);
    void reloadConfig();
    /**
     * Measures real end-to-end proxy chain latency for profileId through the native proxy core.
     * Returns JSON-encoded PingResult.
     */
    String pingProfileJson(String profileId);
    void registerCallback(IVpnStateCallback callback);
    void unregisterCallback(IVpnStateCallback callback);
}
