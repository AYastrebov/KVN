package com.github.kvn.androidApp.vpn

import android.content.Intent
import android.net.VpnService
import co.touchlab.kermit.Logger
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.decodeDnsChoice
import com.github.kvn.notification.loadNotificationStrings
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.SessionLog
import com.github.kvn.session.TunnelController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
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
 *   the mirror sees Disconnected or Error → the engine is confirmed down,
 *     then stopForeground (REMOVE or DETACH), stopSelf()
 *   onRevoke → controller.stop(), and the mirror ends the service as above;
 *     onDestroy → engine.shutdown() as the synchronous safety net.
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

    /** Rates from the engine's own ticks, for the service's life — see [trackRates]. */
    private var rates: Job? = null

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

    /**
     * Every start goes through the controller, a blank link included: it
     * fails to parse there and ends as any failed start does, through the
     * mirror's cleanup. Short-circuiting it here with an Error written
     * straight to the holder left a live session's controller at Connected,
     * its TUN established — so `stopSelf()` could not take effect — and its
     * next traffic tick overwrote the Error.
     */
    private fun start(intent: Intent): Int {
        val url = intent.getStringExtra(EXTRA_SHARE_LINK).orEmpty()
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
        trackRates()
        return START_STICKY
    }

    /**
     * Feeds the controller's state into [VpnStateHolder] for the UI and the
     * notification, and ends the service on a terminal state. Started after
     * the first [TunnelController.start], so the first value it sees is that
     * request's Connecting, never the idle Disconnected from before it.
     *
     * Runs on the main thread, so its bookkeeping is serialised with
     * `onStartCommand`. A terminal state is acted on in two steps: first
     * [TunnelController.settleEngine] confirms the engine down — a service
     * that stops itself with its TUN still established keeps its system
     * binding, and `onDestroy`, the safety net, never runs — under the
     * controller's engine lock, so it can never land on a session a newer
     * start brought up (the view model's server switch starts the next
     * session after a bounded wait, Disconnected seen or not); and then the
     * state is read again here. If it is still that terminal state, it is
     * published and the session ends. If it moved on meanwhile (a start that
     * arrived: its Connecting, or already its own failure), that is what is
     * acted on instead, so a newer session is never ended for an older one's
     * exit and no terminal state is published without a stop before it.
     */
    private fun mirrorState() {
        if (mirror != null) return
        mirror =
            scope.launch(Dispatchers.Main) {
                controller.state.collect { collected ->
                    var state = collected
                    var settling = state.isTerminal()
                    while (settling) {
                        val settlement = controller.settleEngine()
                        val now = controller.state.value
                        when (settlement) {
                            // Down — unless a newer request moved the state on
                            // in the meantime, which is then settled in turn.
                            TunnelController.Settlement.DOWN -> {
                                settling = now != state && now.isTerminal()
                                state = now
                            }
                            // A newer request's state: its Connecting, or
                            // already its own terminal outcome, settled next.
                            TunnelController.Settlement.MOVED_ON -> {
                                state = now
                                settling = state.isTerminal()
                            }
                            // The engine cannot confirm the tunnel down — a
                            // leaked descriptor — and the state is now the
                            // Error that says so. Not retried: the engine has
                            // said all it can, it refuses every start until
                            // the app is restarted, and the TUN stays up until
                            // then. The session ends on that Error.
                            TunnelController.Settlement.UNCONFIRMED -> {
                                log.e { "engine not confirmed down; ending the session on its Error" }
                                state = now
                                settling = false
                            }
                        }
                    }
                    publish(state)
                    if (state.isTerminal()) endSession(keepNotification = state is VpnState.Error)
                }
            }
    }

    private fun VpnState.isTerminal(): Boolean = this is VpnState.Disconnected || this is VpnState.Error

    /** Main thread only. */
    private fun publish(state: VpnState) {
        if (state is VpnState.Connected && rotation == null) {
            rotation = AndroidLogFiles.startRotation(scope, this@KVNVpnService)
        }
        VpnStateHolder.update(state)
    }

    /**
     * The rates for the notification, from the engine's ticks rather than
     * from the state: `controller.state` is a `StateFlow`, so two equal
     * Connected values — counters that stopped moving — are one emission,
     * and a rate computed there would freeze at the last speed seen instead
     * of falling to zero. Each tick re-posts the notification while
     * Connected; nothing else does between state changes. On the main
     * thread, serialised with the mirror and [endSession]: a tick buffered
     * across a session's end must not refill the samples that were just
     * reset, so ticks count only while the published state is Connected.
     */
    private fun trackRates() {
        if (rates != null) return
        rates =
            scope.launch(Dispatchers.Main) {
                engine.events.filterIsInstance<EngineEvent.Traffic>().collect { tick ->
                    if (VpnStateHolder.state.value !is VpnState.Connected) return@collect
                    currentRates = trafficRateTracker.update(tick.uploadBytes, tick.downloadBytes)
                    foreground.refreshNotification()
                }
            }
    }

    /**
     * The service's own part of a session's end — the engine's part is done
     * by the time this runs. Demotes from foreground (REMOVE on a stop,
     * DETACH on Error so the failure reason stays visible) and lets the
     * service die; a later ACTION_START starts a fresh mirror on the same
     * controller. Main thread only.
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

    /**
     * Not `super.onRevoke()`: its default is `stopSelf()` on the spot, which
     * would destroy the service — cancelling the stop in flight and the
     * mirror with it — before Disconnected reached the UI. The mirror ends
     * the service once the controller has landed there.
     */
    override fun onRevoke() {
        log.w { "VPN revoked by system" }
        if (mirror == null) stopSelf() else controller.stop()
    }

    override fun onDestroy() {
        log.i { "onDestroy — shutting the engine down" }
        val shutdown = engine.shutdown()
        scope.cancel()
        // Whatever the mirror did not get to publish — only while a session
        // of this instance was still in progress: after one ended, the
        // holder may already carry a newer instance's Connecting. Error
        // stays, as everywhere; otherwise the tunnel is down, or, when the
        // descriptor is known leaked, the UI must not say so. A native start
        // still in flight reads as down: see AndroidTunnelEngine.Shutdown.
        if (mirror != null && VpnStateHolder.state.value !is VpnState.Error) {
            VpnStateHolder.update(
                if (shutdown == AndroidTunnelEngine.Shutdown.LEAKED) {
                    TunnelController.unconfirmedStopError()
                } else {
                    VpnState.Disconnected
                },
            )
        }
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
