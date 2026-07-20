package com.github.kvn.androidApp.vpn

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.notification.NotificationStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Owns the foreground-service status and the state-aware notification refresh.
 *
 * - [enter] promotes the service to foreground and starts a coroutine that
 *   re-posts the notification on every state change. Idempotent.
 * - [exit] cancels the refresh job and demotes the service from foreground.
 *   When [keepNotification] is true, uses `STOP_FOREGROUND_DETACH` so the
 *   notification stays visible (Error path); otherwise removes it.
 * - [refreshNotification] is called by the service whenever traffic ticks, to
 *   re-post the notification with fresh rates. Doesn't depend on a state
 *   change, only on having a current connection.
 *
 * The [serverTagProvider] and [ratesProvider] are called every time we build
 * a notification — both can change after the connection is established.
 */
class ForegroundController(
    private val service: Service,
    private val state: StateFlow<VpnState>,
    private val serverTagProvider: () -> String?,
    private val ratesProvider: () -> TrafficRates,
    private val scope: CoroutineScope,
    private val log: Logger = Logger.withTag("KVN"),
) {
    @Volatile private var refreshJob: Job? = null

    @Volatile var strings: NotificationStrings? = null

    fun enter() {
        val notification =
            VpnNotification.build(
                service,
                state.value,
                serverTagProvider(),
                ratesProvider(),
                strings,
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            service.startForeground(
                VpnNotification.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            @Suppress("DEPRECATION")
            service.startForeground(VpnNotification.NOTIFICATION_ID, notification)
        }
        if (refreshJob == null) {
            refreshJob =
                scope.launch {
                    state.collect { s ->
                        postNotification(
                            VpnNotification.build(service, s, serverTagProvider(), ratesProvider(), strings),
                            "Notification update failed",
                        )
                    }
                }
        }
    }

    fun exit(keepNotification: Boolean) {
        refreshJob?.cancel()
        refreshJob = null
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            service.stopForeground(
                if (keepNotification) {
                    Service.STOP_FOREGROUND_DETACH
                } else {
                    Service.STOP_FOREGROUND_REMOVE
                },
            )
        } else {
            service.stopForeground(!keepNotification)
        }
    }

    /**
     * Re-post the notification with fresh rates. Called by the service on each
     * `onTrafficUpdate` tick so the body line shows live throughput between
     * state changes.
     */
    fun refreshNotification() {
        postNotification(
            VpnNotification.build(
                service,
                state.value,
                serverTagProvider(),
                ratesProvider(),
                strings,
            ),
            "Notification refresh failed",
        )
    }

    /**
     * Post/refresh the ongoing notification, but only when we're allowed to.
     * On API 33+ `POST_NOTIFICATIONS` is a runtime permission the user can
     * deny; if it's not granted we skip the update rather than risk a
     * `SecurityException`. (The foreground-service notification from
     * `startForeground` is exempt from this permission, so the tunnel stays
     * visible regardless — this only gates the live-throughput refreshes.)
     */
    private fun postNotification(
        notification: Notification,
        failureMessage: String,
    ) {
        // Inline guard (not a helper) so Lint's data-flow recognises it and
        // doesn't flag the notify() call as MissingPermission.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(service, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            NotificationManagerCompat.from(service).notify(VpnNotification.NOTIFICATION_ID, notification)
        }.onFailure { log.w(it) { failureMessage } }
    }
}
