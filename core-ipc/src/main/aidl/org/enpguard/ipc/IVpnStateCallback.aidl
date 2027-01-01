// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.ipc;

oneway interface IVpnStateCallback {
    void onStateChanged(String stateJson);
    void onLogEntry(String logEntryJson);
}
