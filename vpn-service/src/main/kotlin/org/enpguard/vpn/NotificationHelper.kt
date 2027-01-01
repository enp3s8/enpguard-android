// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import org.enpguard.model.VpnStateSnapshot
import org.enpguard.model.VpnStatus

class NotificationHelper(private val context: Context) {

    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "enpguard VPN Status",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Persistent notification for active enpguard VPN tunnel"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun build(state: VpnStateSnapshot): Notification {
        ensureChannel()

        val flagsSuffix = buildString {
            if (state.lockdown) append(" • Lockdown")
            else if (state.alwaysOn) append(" • Always-on")
        }

        val title = when (state.status) {
            VpnStatus.CONNECTED -> {
                val engineTag = state.core?.name ?: ""
                val profName = state.profile?.name ?: "VPN"
                "Connected • $profName [$engineTag]$flagsSuffix"
            }
            VpnStatus.CONNECTING -> "Connecting…"
            VpnStatus.RECONNECTING -> "Reconnecting (fail-closed)…"
            VpnStatus.ERROR -> "VPN Error (fail-closed)"
            VpnStatus.DISCONNECTED -> "Disconnected"
        }

        val body = when (state.status) {
            VpnStatus.CONNECTED ->
                "↑ ${formatBytes(state.txBytes)}  ↓ ${formatBytes(state.rxBytes)} • ${formatUptime(state.uptimeSec)}"
            VpnStatus.ERROR -> state.lastError.ifBlank { "Tunnel core stopped unexpectedly" }
            VpnStatus.RECONNECTING -> state.lastError.ifBlank { "Attempting automatic recovery…" }
            else -> state.profile?.let { "${it.server}:${it.port}" } ?: "enpguard"
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentPi = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val disconnectIntent = Intent(context, EnpGuardVpnService::class.java).apply {
            action = EnpGuardVpnService.ACTION_DISCONNECT
        }
        val disconnectPi = PendingIntent.getService(
            context,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val publicStatusText = when (state.status) {
            VpnStatus.CONNECTED -> "Connected"
            VpnStatus.CONNECTING -> "Connecting…"
            VpnStatus.RECONNECTING -> "Reconnecting…"
            VpnStatus.ERROR -> "VPN Error"
            VpnStatus.DISCONNECTED -> "Disconnected"
        }
        val publicNotification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_enpguard)
            .setContentTitle("EnpGuard VPN")
            .setContentText(publicStatusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_enpguard)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setContentIntent(contentPi)

        if (state.status == VpnStatus.ERROR) {
            val retryIntent = Intent(context, EnpGuardVpnService::class.java).apply {
                action = EnpGuardVpnService.ACTION_RETRY
            }
            val retryPi = PendingIntent.getService(
                context,
                2,
                retryIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(android.R.drawable.ic_menu_rotate, "Retry", retryPi)
        }

        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Disconnect", disconnectPi)
        return builder.build()
    }

    fun update(state: VpnStateSnapshot) {
        manager.notify(NOTIFICATION_ID, build(state))
    }

    private fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1_073_741_824L -> "%.2f GiB".format(b / 1_073_741_824.0)
            b >= 1_048_576L -> "%.1f MiB".format(b / 1_048_576.0)
            b >= 1_024L -> "%.1f KiB".format(b / 1_024.0)
            else -> "$b B"
        }
    }

    private fun formatUptime(sec: Long): String {
        val s = sec.coerceAtLeast(0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "%dh %02dm".format(h, m) else "%dm %02ds".format(m, r)
    }

    companion object {
        const val CHANNEL_ID = "enpguard_vpn_channel"
        const val NOTIFICATION_ID = 1001
    }
}
