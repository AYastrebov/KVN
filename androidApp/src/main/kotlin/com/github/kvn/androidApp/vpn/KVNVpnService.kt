package com.github.kvn.androidApp.vpn

import android.content.Intent
import android.net.VpnService
import co.touchlab.kermit.Logger
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.decodeDnsChoice
import com.github.kvn.notification.loadNotificationStrings
import com.github.kvn.session.SessionLog
import com.github.kvn.session.TunnelController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground VPN service that hosts the shoes engine.
 *
 * The connect pipeline — parse, judge the resolver, resolve the proxy, build
 * the config, order the engine's start and stop — is the shared
 * [TunnelController], the same state machine the desktop runs; what is
 * Android's is [AndroidTunnelEngine] (the TUN, shoes over JNI, the network
 * watch) and this service around it: the intents, the foreground
 * notification, and the mirror of the controller's state into
 * [VpnStateHolder], which the UI in this process reads.
 *
 * Lifecycle:
 *   onStartCommand(ACTION_START, EXTRA_SHARE_LINK=…)
 *     → startForeground(NOTIFICATION_ID, Connecting-notification, SPECIAL_USE)
 *     → controller.start(link, dns); the state mirror begins
 *   onStartCommand(ACTION_STOP) → controller.stop()
 *   the mirror sees Disconnected or Error → stopForeground (REMOVE or
 *     DETACH), stopSelf()
 *   onRevoke → controller.stop(); onDestroy → engine.shutdown() as the
 *     synchronous safety net.
 *
 * [VpnState.Error] is sticky: once published, nothing here overwrites it, and
 * [ForegroundController.exit] uses STOP_FOREGROUND_DETACH so the user sees
 * the failure reason in the notification shade after the service stops.
 */
class KVNVpnService : VpnService() {
    private val log = Logger.withTag("KVN")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val trafficRateTracker = TrafficRateTracker()

    private val engine by lazy { AndroidTunnelEngine(this, scope) }
    private val controller by lazy { TunnelController(engine, SessionLog { log.i { "session: $it" } }, scope) }

    private val foreground =
        ForegroundController(
            service = this,
            state = VpnStateHolder.state,
            serverTagProvider = { engine.serverTag },
            ratesProvider = { currentRates },
            scope = scope,
        )

    @Volatile private var currentRates: TrafficRates = TrafficRates(0L, 0L)

    /** The state mirror, alive from an ACTION_START until the session ends — so also "a session is in progress". */
    @Volatile private var mirror: Job? = null

    /** Caps the engine log while a session is up. */
    @Volatile private var rotation: Job? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int =
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_STOP -> {
                log.i { "ACTION_STOP received" }
                // VpnService holds an implicit system binding while the TUN is
                // established, so stopSelf() alone would not reach onDestroy()
                // until the TUN is released. The mirror calls it once the
                // controller has landed on Disconnected, which is after the
                // engine has released the descriptor. With no session in
                // progress — idle, or a session that already ended on Error,
                // whose sticky state the controller would otherwise be asked
                // to leave — there is nothing to stop but the service.
                if (mirror == null) stopSelf() else controller.stop()
                START_NOT_STICKY
            }
            else -> {
                log.w { "Unknown action: ${intent?.action}" }
                START_NOT_STICKY
            }
        }

    private fun start(intent: Intent): Int {
        val url = intent.getStringExtra(EXTRA_SHARE_LINK)
        if (url.isNullOrBlank()) {
            log.e { "ACTION_START without a share link" }
            VpnStateHolder.update(VpnState.Error("Missing share link"))
            stopSelf()
            return START_NOT_STICKY
        }
        val dns =
            decodeDnsChoice(
                intent.getStringExtra(EXTRA_DNS_PROVIDER),
                intent.getStringExtra(EXTRA_DNS_CUSTOM),
            )
        foreground.enter()
        scope.launch {
            // Localized notification strings (suspend, CMP resources); the
            // next state change re-posts with them.
            foreground.strings = loadNotificationStrings()
            VpnNotification.ensureChannel(this@KVNVpnService, foreground.strings)
        }
        controller.start(url, dns)
        mirrorState()
        return START_STICKY
    }

    /**
     * Feeds the controller's state into [VpnStateHolder] for the UI and the
     * notification, computing the rates first so the notification built on
     * each Connected tick carries them; and ends the service on a terminal
     * state. Started after the first [TunnelController.start], so the first
     * value it sees is that request's Connecting, never the idle Disconnected
     * from before it.
     */
    private fun mirrorState() {
        if (mirror != null) return
        mirror =
            scope.launch {
                controller.state.collect { state ->
                    if (state is VpnState.Connected) {
                        currentRates = trafficRateTracker.update(state.uploadBytes, state.downloadBytes)
                        if (rotation == null) rotation = AndroidLogFiles.startRotation(scope, this@KVNVpnService)
                    }
                    VpnStateHolder.update(state)
                    if (state is VpnState.Disconnected || state is VpnState.Error) {
                        endSession(keepNotification = state is VpnState.Error)
                    }
                }
            }
    }

    /**
     * The service's own part of a session's end — the engine's part is done
     * by the time the controller publishes a terminal state. Demotes from
     * foreground (REMOVE on a stop, DETACH on Error so the failure reason
     * stays visible) and lets the service die; a later ACTION_START starts a
     * fresh mirror on the same controller.
     */
    private fun endSession(keepNotification: Boolean) {
        mirror?.cancel()
        mirror = null
        rotation?.cancel()
        rotation = null
        // Drop the previous-tick samples and zero the cached rates so a fresh
        // connect doesn't carry stale numbers into the first notification frame.
        trafficRateTracker.reset()
        currentRates = TrafficRates(0L, 0L)
        foreground.exit(keepNotification)
        stopSelf()
    }

    override fun onRevoke() {
        log.w { "VPN revoked by system" }
        controller.stop()
        super.onRevoke()
    }

    override fun onDestroy() {
        log.i { "onDestroy — shutting the engine down" }
        engine.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.github.kvn.action.START"
        const val ACTION_STOP = "com.github.kvn.action.STOP"
        const val EXTRA_SHARE_LINK = "com.github.kvn.extra.VLESS_URL"
        const val EXTRA_DNS_PROVIDER = "com.github.kvn.extra.DNS_PROVIDER"
        const val EXTRA_DNS_CUSTOM = "com.github.kvn.extra.DNS_CUSTOM"
    }
}
