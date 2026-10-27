package com.github.kvn.androidApp.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import co.touchlab.kermit.Logger
import com.github.kvn.androidApp.KvnApplication
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.customJson
import com.github.kvn.engine.providerName
import com.github.kvn.session.EngineEvent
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
 * Lifecycle — the app flags its own intents, and anything else is a start
 * from the system ([StartKind.System]):
 *   onStartCommand(ACTION_START, EXTRA_SHARE_LINK=…)
 *     → startForeground(NOTIFICATION_ID, Connecting-notification, SPECIAL_USE)
 *     → controller.start(link, dns); the state mirror begins
 *   onStartCommand(a system start) → the same, with the saved server
 *     read inside the controller's request — see [systemStart]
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

    /** The most recent `onStartCommand`, for [endSession]: a stop that a newer start has overtaken must not take. */
    private var lastStartId = 0

    private val configStore by lazy { KSafeConfigStore(KvnApplication.from(this).kSafe) }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        lastStartId = startId
        val kind =
            startKind(
                action = intent?.action,
                fromApp = intent?.getBooleanExtra(EXTRA_FROM_APP, false) == true,
                link = intent?.getStringExtra(EXTRA_SHARE_LINK),
                dnsProvider = intent?.getStringExtra(EXTRA_DNS_PROVIDER),
                dnsCustom = intent?.getStringExtra(EXTRA_DNS_CUSTOM),
            )
        return when (kind) {
            is StartKind.User -> start(kind.session)
            StartKind.System ->
                if (mirror == null) {
                    systemStart(intent?.action)
                } else {
                    log.i { "system start (${intent?.action}) while a session is in progress — ignored" }
                    START_STICKY
                }
            StartKind.Stop -> {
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
    private fun start(session: StartTarget.Session): Int {
        foreground.enter()
        scope.launch { foreground.loadStrings() }
        controller.start(session.shareLink, session.dns)
        mirrorState()
        trackRates()
        return START_STICKY
    }

    /**
     * Android's start without the app ([StartKind.System]). It connects what
     * the app would: the saved server with the saved DNS choice, read inside
     * the controller's request, so a Connect or a Stop from the app while it
     * loads supersedes it as it would any request. Withdrawn VPN consent and
     * an empty list end that request in an Error that says so; the strings
     * are read alongside, so the Error's notification is in the user's
     * language.
     *
     * The foreground comes first, as for a user start. On API 31+ Android
     * can refuse it to a start from the background; the start then ends
     * not-sticky, so a refusal cannot become a crash-and-restart loop.
     */
    private fun systemStart(action: String?): Int {
        log.i { "system start ($action): always-on, or a restart after the process died" }
        val before = VpnStateHolder.state.value
        // What the app publishes before its own start; the mirror takes over.
        VpnStateHolder.update(VpnState.Connecting)
        try {
            foreground.enter()
        } catch (refused: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException, API 31+.
            log.e(refused) { "Android refused the foreground to a system start" }
            VpnStateHolder.update(before)
            stopSelfResult(lastStartId)
            return START_NOT_STICKY
        }
        controller.start {
            coroutineScope {
                launch { foreground.loadStrings() }
                if (VpnService.prepare(this@KVNVpnService) != null) {
                    StartTarget.Refused(StartFailure.NO_VPN_CONSENT)
                } else {
                    configStore.load().systemStartTarget()
                }
            }
        }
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
     * On the main thread, serialised with `onStartCommand`, and a
     * `StateFlow` hands a collector the value current when it resumes: a
     * server switch that starts the next session the moment the UI sees
     * Disconnected is seen here as that session's Connecting, never as the
     * Disconnected before it, so the new session is not ended for the old
     * one's exit. A terminal state means the engine is down — the controller
     * stops a live session before it starts another, and a stop it could not
     * confirm is its own Error — so the service may end: a `VpnService` that
     * stops itself with its TUN established would keep its system binding
     * and never reach `onDestroy`.
     */
    private fun mirrorState() {
        if (mirror != null) return
        mirror =
            scope.launch(Dispatchers.Main) {
                controller.state.collect { state ->
                    publish(state)
                    // Publishing a terminal state can resume the view model's
                    // server switch inline, on this thread, inside publish():
                    // it starts the next session before publish() returns,
                    // and the controller is already at that request's
                    // Connecting. A session that has been replaced like that
                    // is not ended — the mirror and the foreground carry on
                    // for the new one.
                    if (state.isTerminal() && controller.state.value.isTerminal()) {
                        endSession(keepNotification = state is VpnState.Error)
                    }
                }
            }
    }

    private fun VpnState.isTerminal(): Boolean = this is VpnState.Disconnected || this is VpnState.Error

    /** Main thread only. A new session's Connecting starts the rates afresh. */
    private fun publish(state: VpnState) {
        if (state is VpnState.Connecting) {
            trafficRateTracker.reset()
            currentRates = TrafficRates(0L, 0L)
        }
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
        // By start id: an ACTION_START already queued behind this one — the
        // view model's next session, sent before the cleanup ran — keeps the
        // service alive, and its onStartCommand enters the foreground again.
        if (!stopSelfResult(lastStartId)) log.i { "a newer start is queued; the service stays" }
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
