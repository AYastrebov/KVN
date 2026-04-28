package com.github.kvn.androidApp.vpn

import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import co.touchlab.kermit.Logger
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/**
 * Owns the foreground-service status and the state-aware notification refresh.
 *
 * - [enter] promotes the service to foreground with the right
 *   `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` (API 34+) or two-arg fallback (older),
 *   and starts a coroutine that re-posts the notification on every state
 *   change. Idempotent.
 * - [exit] cancels the refresh job and demotes the service from foreground.
 *   When [keepNotification] is true, uses `STOP_FOREGROUND_DETACH` so the
 *   notification stays visible (Error path); otherwise removes it.
 *
 * The [serverTagProvider] is called every time we build a notification — the
 * tag is set later by the connect pipeline, so we read it lazily.
 */
class ForegroundController(
    private val service: Service,
    private val state: StateFlow<VpnState>,
    private val serverTagProvider: () -> String?,
    private val scope: CoroutineScope,
    private val log: Logger = Logger.withTag("KVN"),
) {
    @Volatile private var refreshJob: Job? = null

    fun enter() {
        val notification = VpnNotification.build(service, state.value, serverTagProvider())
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
            refreshJob = scope.launch {
                state.collect { s ->
                    runCatching {
                        NotificationManagerCompat.from(service).notify(
                            VpnNotification.NOTIFICATION_ID,
                            VpnNotification.build(service, s, serverTagProvider()),
                        )
                    }.onFailure { log.w(it) { "Notification update failed" } }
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
                if (keepNotification) Service.STOP_FOREGROUND_DETACH
                else Service.STOP_FOREGROUND_REMOVE,
            )
        } else {
            service.stopForeground(!keepNotification)
        }
    }
}
