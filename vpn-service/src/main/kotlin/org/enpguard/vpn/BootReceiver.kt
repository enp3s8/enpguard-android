// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log
import org.enpguard.storage.ConfigStore

/**
 * Direct-boot-aware receiver for LOCKED_BOOT_COMPLETED, BOOT_COMPLETED, and MY_PACKAGE_REPLACED.
 *
 * Reads AutoConnectConfig from Device Protected Storage (safe before first unlock) and guards
 * startForegroundService() against Android 12+ ForegroundServiceStartNotAllowedException
 * (which occurs on strict ROMs when neither system Always-on VPN nor battery exemption is granted).
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val cfg = try {
            ConfigStore.fromDeviceProtectedStorage(context).load()
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading config during $action: ${e.message}")
            return
        }

        if (!cfg.autoConnect.enabled) {
            Log.d(TAG, "Auto-connect disabled; ignoring $action")
            return
        }

        // Cannot start VpnService silently if user has not granted VPN consent yet.
        val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
        if (prepareIntent != null) {
            Log.w(TAG, "VPN permission not granted yet; skipping boot auto-connect ($action)")
            return
        }

        val svcIntent = Intent(context, EnpGuardVpnService::class.java).apply {
            this.action = EnpGuardVpnService.ACTION_AUTO_CONNECT
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svcIntent)
            } else {
                context.startService(svcIntent)
            }
            Log.i(TAG, "Requested EnpGuardVpnService auto-connect on $action")
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            ) {
                Log.w(
                    TAG,
                    "Background FGS start blocked by Android on $action. " +
                        "Enable system Always-on VPN or grant battery optimization exemption.",
                    e,
                )
            } else {
                Log.w(TAG, "Failed to start EnpGuardVpnService on $action: ${e.message}", e)
            }
        }
    }

    companion object {
        private const val TAG = "EnpGuardBootReceiver"
    }
}
