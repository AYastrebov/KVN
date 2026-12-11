package com.github.kvn.androidApp.vpn

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.github.kvn.androidApp.KvnApplication
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.customJson
import com.github.kvn.engine.providerName
import com.github.kvn.notification.NotificationStrings
import com.github.kvn.notification.loadNotificationStrings
import com.github.kvn.session.SessionLog
import com.github.kvn.session.StartTarget
import com.github.kvn.session.TunnelController
import com.github.kvn.storage.KSafeConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Foreground VPN service that hosts the shoes engine.
 *
 * The connect pipeline — parse, judge the resolver, resolve the proxy, build
 * the config, order the engine's start and stop — is the shared
 * [TunnelController], the same state machine the desktop runs; what is
 * Android's is [AndroidTunnelEngine] (the TUN, shoes over JNI, the network
 * watch), [SessionHost] (when a session is in progress, when the service
 * may end, what the notification and the UI show) and this service, the
 * adapter around them: it turns each intent into a [StartKind] for the host
 * and carries out the host's [SessionEffects] — the foreground, the
 * notification, `stopSelfResult`, [VpnStateHolder] for the UI in this
 * process, the log rotation.
 *
 * The app flags its own intents (ACTION_START with a link, the tile's
 * ACTION_START_SAVED without one, ACTION_STOP);
 * anything else is a start from the system ([StartKind.System]), which
 * connects what [systemTarget] finds. `onRevoke` is a stop; `onDestroy`
 * calls `engine.shutdown()` as the synchronous safety net.
 */
class KVNVpnService : VpnService() {
    private val log = Logger.withTag("KVN")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** [host]'s thread: the service's scope on main, where `onStartCommand` and `onDestroy` run too. */
    private val main = CoroutineScope(scope.coroutineContext + Dispatchers.Main)

    private val engine by lazy { AndroidTunnelEngine(this, scope) }

    private val host by lazy {
        SessionHost(
            controller = TunnelController(engine, SessionLog { log.i { "session: $it" } }, scope),
            engineEvents = engine.events,
            systemTarget = ::systemTarget,
            serverTag = { engine.serverTag },
            effects = effects,
            scope = main,
        )
    }

    private val configStore by lazy { KSafeConfigStore(KvnApplication.from(this).kSafe) }

    /** Localized notification strings, loaded off the main thread; the next post uses them. */
    @Volatile private var strings: NotificationStrings? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val kind =
            startKind(
                action = intent?.action,
                fromApp = intent?.getBooleanExtra(EXTRA_FROM_APP, false) == true,
                link = intent?.getStringExtra(EXTRA_SHARE_LINK),
                dnsProvider = intent?.getStringExtra(EXTRA_DNS_PROVIDER),
                dnsCustom = intent?.getStringExtra(EXTRA_DNS_CUSTOM),
            )
        when (kind) {
            is StartKind.User -> scope.launch { loadStrings() }
            StartKind.System ->
                log.i {
                    "system start (${intent?.action}): always-on, or a restart after the process died"
                }
            StartKind.Saved -> log.i { "start from the Quick Settings tile" }
            StartKind.Stop -> log.i { "ACTION_STOP received" }
        }
        return if (host.start(startId, kind)) START_STICKY else START_NOT_STICKY
    }

    /**
     * What a system start or the tile connects: the saved server with the saved DNS
     * choice, as the app would. Withdrawn VPN consent and an empty list end
     * the request in an Error that says so; the strings are read alongside,
     * so the Error's notification is in the user's language.
     */
    private suspend fun systemTarget(): StartTarget =
        coroutineScope {
            launch { loadStrings() }
            if (VpnService.prepare(this@KVNVpnService) != null) {
                StartTarget.Refused(StartFailure.NO_VPN_CONSENT)
            } else {
                configStore.load().systemStartTarget()
            }
        }

    /** Localized notification strings (suspend, CMP resources). */
    private suspend fun loadStrings() {
        strings = loadNotificationStrings().also { VpnNotification.ensureChannel(this, it) }
    }

    override fun onRevoke() {
        log.w { "VPN revoked by system" }
        // Not super.onRevoke(), whose stopSelf() would destroy the service
        // before Disconnected reached the UI — see SessionHost.stop. Handed
        // to main: Android calls this on a binder thread, and the host is
        // confined to main
        main.launch { host.stop() }
    }

    override fun onDestroy() {
        log.i { "onDestroy — shutting the engine down" }
        // A native start still in flight reads as down: see AndroidTunnelEngine.Shutdown.
        host.destroy(leaked = engine.shutdown() == AndroidTunnelEngine.Shutdown.LEAKED)
        scope.cancel()
        super.onDestroy()
    }

    /** The Android calls [SessionHost] decides; on the main thread, as the host is. */
    private val effects =
        object : SessionEffects {
            override fun enterForeground(frame: NotificationFrame): Boolean =
                try {
                    startForeground(build(frame))
                    true
                } catch (refused: IllegalStateException) {
                    // ForegroundServiceStartNotAllowedException, API 31+.
                    log.e(refused) { "Android refused the foreground" }
                    false
                }

            override fun post(frame: NotificationFrame) = postNotification(build(frame))

            /**
             * On a detach Android keeps the notification registered as the
             * foreground one, so a frame posted after it loses to the one the
             * service started with: the kept frame becomes the foreground
             * notification first.
             */
            override fun leaveForeground(kept: NotificationFrame?) {
                if (kept == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    startForeground(build(kept))
                    stopForeground(STOP_FOREGROUND_DETACH)
                }
            }

            override fun stopSelf(startId: Int): Boolean = stopSelfResult(startId)

            override fun publish(state: VpnState): VpnState {
                val before = VpnStateHolder.state.value
                VpnStateHolder.update(state)
                return before
            }

            override fun startLogRotation(): Job = AndroidLogFiles.startRotation(scope, this@KVNVpnService)
        }

    private fun startForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                VpnNotification.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(VpnNotification.NOTIFICATION_ID, notification)
        }
    }

    private fun build(frame: NotificationFrame): Notification =
        VpnNotification.build(this, frame.state, frame.serverTag, frame.rates, strings, frame.ongoing)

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
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            NotificationManagerCompat.from(this).notify(VpnNotification.NOTIFICATION_ID, notification)
        }.onFailure { log.w(it) { "Notification post failed" } }
    }

    companion object {
        const val ACTION_START = "com.github.kvn.action.START"
        const val ACTION_START_SAVED = "com.github.kvn.action.START_SAVED"
        const val ACTION_STOP = "com.github.kvn.action.STOP"
        const val EXTRA_SHARE_LINK = "com.github.kvn.extra.VLESS_URL"
        const val EXTRA_DNS_PROVIDER = "com.github.kvn.extra.DNS_PROVIDER"
        const val EXTRA_DNS_CUSTOM = "com.github.kvn.extra.DNS_CUSTOM"

        /** Marks the app's own intents; a start without it is the system's — see [startKind]. */
        const val EXTRA_FROM_APP = "com.github.kvn.extra.FROM_APP"

        fun startIntent(
            context: Context,
            shareLink: String,
            dns: DnsChoice = DnsChoice.Default,
        ): Intent =
            appIntent(context, ACTION_START)
                .putExtra(EXTRA_SHARE_LINK, shareLink)
                .putExtra(EXTRA_DNS_PROVIDER, dns.providerName())
                .putExtra(EXTRA_DNS_CUSTOM, dns.customJson())

        /** A start with no link: the service finds the saved server itself. */
        fun startSavedIntent(context: Context): Intent = appIntent(context, ACTION_START_SAVED)

        fun stopIntent(context: Context): Intent = appIntent(context, ACTION_STOP)

        private fun appIntent(
            context: Context,
            action: String,
        ): Intent =
            Intent(context, KVNVpnService::class.java)
                .setAction(action)
                .putExtra(EXTRA_FROM_APP, true)
    }
}
