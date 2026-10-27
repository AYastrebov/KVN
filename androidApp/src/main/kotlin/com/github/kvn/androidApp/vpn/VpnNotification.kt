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
import com.github.kvn.notification.NotificationStrings

/**
 * Pure-function state → notification title text. Server tag in the title slot
 * for Connected; status word otherwise. Extracted so it stays unit-testable
 * on plain JVM (no Android `Context` required).
 */
internal fun notificationTitle(
    state: VpnState,
    tag: String?,
    strings: NotificationStrings? = null,
): String =
    when (state) {
        VpnState.Connecting -> strings?.connecting ?: "Connecting…"
        is VpnState.Connected -> tag?.takeIf { it.isNotBlank() } ?: (strings?.connected ?: "Connected")
        VpnState.Disconnecting -> strings?.disconnecting ?: "Disconnecting…"
        VpnState.Disconnected -> strings?.appName ?: "KVN"
        is VpnState.Error -> strings?.error ?: "Error"
    }

/**
 * Pure-function (state, rates) → notification body text. Live throughput when
 * Connected; static status string otherwise (rates argument ignored on those
 * branches).
 */
internal fun notificationText(
    state: VpnState,
    rates: TrafficRates,
    strings: NotificationStrings? = null,
): String =
    when (state) {
        VpnState.Connecting -> strings?.establishing ?: "Establishing tunnel"
        is VpnState.Connected ->
            "↑${formatRateCompact(rates.uploadBytesPerSec)} · ${formatBytesCompact(state.uploadBytes)}  " +
                "↓${formatRateCompact(rates.downloadBytesPerSec)} · ${formatBytesCompact(state.downloadBytes)}"
        VpnState.Disconnecting -> strings?.tearingDown ?: "Tearing down"
        VpnState.Disconnected -> strings?.disconnected ?: "Disconnected"
        is VpnState.Error -> state.refusal?.let { strings?.refusal(it) } ?: state.reason
    }

object VpnNotification {
    const val NOTIFICATION_ID = 1
    const val CHANNEL_ID = "vpn_status"

    /** Idempotent. Safe to call from `Application.onCreate`. */
    fun ensureChannel(context: Context, strings: NotificationStrings? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                strings?.channelName ?: "VPN status",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = strings?.channelDescription ?: "Persistent status of the KVN VPN tunnel"
                setShowBadge(false)
            }
        mgr.createNotificationChannel(channel)
    }

    /**
     * [ongoing] is false only for the frame left behind once the service has
     * stopped, which the user can swipe away.
     */
    fun build(
        context: Context,
        state: VpnState,
        serverTag: String? = null,
        rates: TrafficRates = TrafficRates(0L, 0L),
        strings: NotificationStrings? = null,
        ongoing: Boolean = true,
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
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher_monochrome)
                .setContentTitle(notificationTitle(state, serverTag, strings))
                .setContentText(notificationText(state, rates, strings))
                .setContentIntent(tapPi)
                .setOngoing(ongoing)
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
            builder.addAction(0, strings?.disconnect ?: "Disconnect", stopPi)
        }

        return builder.build()
    }
}
