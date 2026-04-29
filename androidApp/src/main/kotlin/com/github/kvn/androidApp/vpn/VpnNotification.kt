package com.github.kvn.androidApp.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.github.kvn.androidApp.AppActivity
import com.github.kvn.androidApp.R
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.formatBytesCompact
import com.github.kvn.engine.formatRateCompact

/**
 * Pure-function state → notification title text. Server tag in the title slot
 * for Connected; status word otherwise. Extracted so it stays unit-testable
 * on plain JVM (no Android `Context` required).
 */
internal fun notificationTitle(
    state: VpnState,
    tag: String?,
): String =
    when (state) {
        VpnState.Connecting -> "Connecting…"
        is VpnState.Connected -> tag?.takeIf { it.isNotBlank() } ?: "Connected"
        VpnState.Disconnecting -> "Disconnecting…"
        VpnState.Disconnected -> "KVN"
        is VpnState.Error -> "Error"
    }

/**
 * Pure-function (state, rates) → notification body text. Live throughput when
 * Connected; static status string otherwise (rates argument ignored on those
 * branches).
 */
internal fun notificationText(
    state: VpnState,
    rates: TrafficRates,
): String =
    when (state) {
        VpnState.Connecting -> "Establishing tunnel"
        is VpnState.Connected ->
            "↑${formatRateCompact(rates.uploadBytesPerSec)} · ${formatBytesCompact(state.uploadBytes)}  " +
                "↓${formatRateCompact(rates.downloadBytesPerSec)} · ${formatBytesCompact(state.downloadBytes)}"
        VpnState.Disconnecting -> "Tearing down"
        VpnState.Disconnected -> "Disconnected"
        is VpnState.Error -> state.reason
    }

object VpnNotification {
    const val NOTIFICATION_ID = 1
    const val CHANNEL_ID = "vpn_status"
    private const val CHANNEL_NAME = "VPN status"

    /** Idempotent. Safe to call from `Application.onCreate`. */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Persistent status of the KVN VPN tunnel"
                setShowBadge(false)
            }
        mgr.createNotificationChannel(channel)
    }

    /**
     * Build a notification representing [state]. Caller is responsible for
     * showing/updating it via `startForeground` or `NotificationManagerCompat.notify`.
     *
     * For non-Connected states, [rates] is ignored (the body branches don't read
     * it). Callers may pass `TrafficRates(0, 0)` from non-traffic paths.
     *
     * Disconnect action is included only for live-connection states (Connecting,
     * Connected). Disconnecting and Error omit it — the service is already
     * tearing down, so the action would be a no-op.
     */
    fun build(
        context: Context,
        state: VpnState,
        serverTag: String? = null,
        rates: TrafficRates = TrafficRates(0L, 0L),
    ): Notification {
        val tapIntent =
            Intent(context, AppActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tapPi =
            PendingIntent.getActivity(
                context,
                0,
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher_monochrome)
                .setContentTitle(notificationTitle(state, serverTag))
                .setContentText(notificationText(state, rates))
                .setContentIntent(tapPi)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)

        if (state is VpnState.Connecting || state is VpnState.Connected) {
            val stopIntent =
                Intent(context, KVNVpnService::class.java)
                    .setAction(KVNVpnService.ACTION_STOP)
            val stopPi =
                PendingIntent.getService(
                    context,
                    0,
                    stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            builder.addAction(0, "Disconnect", stopPi)
        }

        return builder.build()
    }
}
