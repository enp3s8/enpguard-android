// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.ipc;

oneway interface ICoreLogCallback {
    void onLog(String source, String level, String line);
}
