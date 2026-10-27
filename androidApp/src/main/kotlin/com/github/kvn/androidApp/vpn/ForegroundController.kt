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
import com.github.kvn.notification.loadNotificationStrings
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
 *   When [keepNotification] is true, makes the final state the foreground
 *   notification, dismissible, and uses `STOP_FOREGROUND_DETACH`, so the
 *   failure reason stays visible (Error path); otherwise removes it.
 * - [refreshNotification] is called by the service whenever traffic ticks, to
 *   re-post the notification with fresh rates. Doesn't depend on a state
 *   change, only on having a current connection.
 *
 * Every post and the exit are ordered by one [NotificationGate].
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

    /** The gate session of the current [enter]; main thread only. */
    private var session = 0

    @Volatile var strings: NotificationStrings? = null
        private set

    /** Localized notification strings (suspend, CMP resources); the next state change re-posts with them. */
    suspend fun loadStrings() {
        strings = loadNotificationStrings()
        VpnNotification.ensureChannel(service, strings)
    }

    private val gate =
        NotificationGate(
            post = { s -> postNotification(build(s)) },
            foreground = { s -> startForeground(build(s, ongoing = false)) },
            stopForeground = { keepNotification ->
                // No SDK_INT guard: minSdk is 24, which is N itself, so the int
                // overload is always available and the boolean one it replaced --
                // deprecated since N -- was unreachable.
                service.stopForeground(
                    if (keepNotification) {
                        Service.STOP_FOREGROUND_DETACH
                    } else {
                        Service.STOP_FOREGROUND_REMOVE
                    },
                )
            },
        )

    fun enter() {
        startForeground(build(state.value))
        // A second ACTION_START while the service runs keeps the session the
        // refresh job posts for
        if (refreshJob == null) {
            val opened = gate.open()
            session = opened
            refreshJob = scope.launch { state.collect { gate.refresh(it, opened) } }
        }
    }

    fun exit(keepNotification: Boolean) {
        refreshJob?.cancel()
        refreshJob = null
        gate.close(state.value, keepNotification)
    }

    /**
     * Re-post the notification with fresh rates. Called by the service on each
     * `onTrafficUpdate` tick so the body line shows live throughput between
     * state changes.
     */
    fun refreshNotification() {
        gate.refresh(state.value, session)
    }

    private fun startForeground(notification: Notification) {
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
    }

    private fun build(
        s: VpnState,
        ongoing: Boolean = true,
    ): Notification = VpnNotification.build(service, s, serverTagProvider(), ratesProvider(), strings, ongoing)

    /**
     * Post/refresh the ongoing notification, but only when we're allowed to.
     * On API 33+ `POST_NOTIFICATIONS` is a runtime permission the user can
     * deny; if it's not granted we skip the update rather than risk a
     * `SecurityException`. (The foreground-service notification from
     * `startForeground` is exempt from this permission, so the tunnel stays
     * visible regardless, the final frame of an Error included — this only
     * gates the refreshes.)
     */
    private fun postNotification(notification: Notification) {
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
        }.onFailure { log.w(it) { "Notification post failed" } }
    }
}
