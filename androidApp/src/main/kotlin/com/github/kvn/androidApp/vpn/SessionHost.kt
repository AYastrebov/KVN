package com.github.kvn.androidApp.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.StartTarget
import com.github.kvn.session.TunnelController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch

private val log = Logger.withTag("KVN")

/** One frame of the foreground notification: what it shows, and whether the user can swipe it away. */
internal data class NotificationFrame(
    val state: VpnState,
    val serverTag: String?,
    val rates: TrafficRates,
    val ongoing: Boolean = true,
)

/** What [SessionHost] asks of the service: the Android calls, none of the decisions. */
internal interface SessionEffects {
    /**
     * `startForeground` with [frame]; false when Android refused it, as it
     * can a start from the background on API 31+.
     */
    fun enterForeground(frame: NotificationFrame): Boolean

    /** Re-posts the foreground notification. */
    fun post(frame: NotificationFrame)

    /**
     * `stopForeground`. With [kept], that frame is made the foreground
     * notification first and then detached, so it stays in the shade after
     * the service ends; without, the notification is removed.
     */
    fun leaveForeground(kept: NotificationFrame?)

    /** `stopSelfResult`: whether the service will end, which it won't when a newer start is queued. */
    @IgnorableReturnValue
    fun stopSelf(startId: Int): Boolean

    /** Publishes [state] for the UI; returns the state it replaced. */
    @IgnorableReturnValue
    fun publish(state: VpnState): VpnState

    /** Caps the engine log until the returned job is cancelled. */
    fun startLogRotation(): Job
}

/**
 * The Android service's side of a session, from the first start until the
 * service may end; owns what the foreground notification and the UI show.
 * One per service instance. [KVNVpnService] is the adapter: it turns each
 * `onStartCommand` into a [StartKind] for [start], and carries out the
 * [SessionEffects].
 *
 * Everything here — the decisions and the effects — runs on one thread,
 * [scope]'s (main in production, which also runs `onStartCommand`), so a
 * post can't race the foreground exit and needs no lock. The controller
 * runs on its own scope.
 *
 * What it decides from is its own record of what it last published, never
 * the UI's state, which can carry another service instance's Connecting.
 */
internal class SessionHost(
    private val controller: TunnelController,
    private val engineEvents: Flow<EngineEvent>,
    private val systemTarget: suspend () -> StartTarget,
    private val serverTag: () -> String?,
    private val effects: SessionEffects,
    private val scope: CoroutineScope,
    private val rateTracker: TrafficRateTracker = TrafficRateTracker(),
) {
    /** The most recent start, for [endSession]: a stop that a newer start has overtaken must not take. */
    private var lastStartId = 0

    /** The state mirror, alive from a start until the session ends — so also "a session is in progress". */
    private var mirror: Job? = null

    /** Caps the engine log while a session is up. */
    private var rotation: Job? = null

    /** The engine's traffic ticks, collected from a start until the session ends, as the mirror is. */
    private var ticks: Job? = null

    /** The state this host last published; null before its first. */
    private var published: VpnState? = null

    private var rates = TrafficRates(0L, 0L)

    /** Carries out one `onStartCommand`; returns whether the start is sticky. */
    fun start(
        startId: Int,
        kind: StartKind,
    ): Boolean {
        lastStartId = startId
        return when (kind) {
            is StartKind.User -> {
                connecting()
                // Unhandled, as before this class: the app's start comes from
                // the foreground, which Android doesn't refuse.
                check(effects.enterForeground(frame(VpnState.Connecting))) { "foreground refused to the app's start" }
                // Every start goes through the controller, a blank link
                // included: it fails to parse there and ends as any failed
                // start does. An Error written straight to the UI left a live
                // session's controller at Connected, its TUN established, and
                // its next tick overwrote the Error.
                controller.start(kind.session.shareLink, kind.session.dns)
                mirrorState()
                true
            }
            StartKind.System, StartKind.Saved ->
                if (mirror == null) {
                    savedStart()
                } else {
                    log.i { "a session is in progress; the $kind start is ignored" }
                    true
                }
            StartKind.Stop -> {
                stop()
                false
            }
        }
    }

    /**
     * The app's Disconnect, and Android's revoke. A `VpnService` holds a
     * system binding while its TUN is established, so `stopSelf` alone would
     * not reach `onDestroy` until the TUN is released; the mirror ends the
     * service once the controller has landed on Disconnected. With no
     * session in progress — idle, or one that already ended on Error, which
     * the controller would otherwise be asked to leave — there is nothing to
     * stop but the service.
     *
     * So a revoke is not `VpnService`'s default, `stopSelf()` on the spot:
     * that would destroy the service, cancelling the stop in flight and the
     * mirror with it, before Disconnected reached the UI.
     */
    fun stop() {
        if (mirror == null) effects.stopSelf(lastStartId) else controller.stop()
    }

    /**
     * What the mirror did not get to publish before `onDestroy`, only while
     * a session is in progress: once one has ended, the UI may already show
     * a newer instance's Connecting. Error stays, as everywhere; otherwise
     * the tunnel is down or, when the descriptor [leaked], may not be.
     */
    fun destroy(leaked: Boolean) {
        if (mirror == null || published is VpnState.Error) return
        publish(if (leaked) TunnelController.unconfirmedStopError() else VpnState.Disconnected)
    }

    /**
     * A start without a link, Android's own or the tile's: the saved server, found by
     * [systemTarget] inside the controller's request, so a Connect or a Stop
     * from the app while it loads supersedes it as it would any request.
     *
     * The foreground comes first, as for the app's start, with the
     * Connecting the app would have published before its own. Android can
     * refuse it to a start from the background on API 31+; the UI then gets
     * back what it showed and the start ends not-sticky, so a refusal can't
     * become a crash-and-restart loop.
     */
    private fun savedStart(): Boolean {
        val before = connecting()
        if (!effects.enterForeground(frame(VpnState.Connecting))) {
            publish(before)
            effects.stopSelf(lastStartId)
            return false
        }
        controller.start(systemTarget)
        mirrorState()
        return true
    }

    /**
     * Feeds the controller's state to the UI and the notification, and ends
     * the session on a terminal state. Started anew by every accepted start,
     * after its [TunnelController.start], so the first value it sees is that
     * request's state, never the idle Disconnected from before it. Anew
     * rather than kept: a fresh collector is handed the controller's current
     * state first, so the host catches up with a request the controller
     * finished before main resumed, back at the value the old collector saw
     * last, which its `StateFlow` would not emit again.
     *
     * Serialised with [start], and a `StateFlow` hands a collector the value
     * current when it resumes: a server switch whose next start arrives
     * before the mirror sees Disconnected is seen as that session's
     * Connecting. A terminal state means the engine is down — the controller
     * stops a live session before it starts another, and a stop it could
     * not confirm is its own Error — so the service may end.
     *
     * The rates come from the engine's ticks rather than from the state: two
     * equal Connected values — counters that stopped moving — are one
     * `StateFlow` emission, and a rate computed there would freeze at the
     * last speed instead of falling to zero. Their collector is started anew
     * here too, after the mirror's, so a tick from the session before, still
     * on its way to main, goes with the old collector: once the next session
     * is up before main resumes, the mirror publishes its Connected first,
     * and the old tick would otherwise post its totals under the new server.
     */
    private fun mirrorState() {
        mirror?.cancel()
        mirror =
            scope.launch {
                controller.state.collect { state ->
                    // New counters on a Connected are the tick's to post, with
                    // its rates; posting them here too would build every
                    // frame twice.
                    val changed = published?.let { it::class } != state::class
                    if (state is VpnState.Connecting) resetRates()
                    if (state is VpnState.Connected && rotation == null) rotation = effects.startLogRotation()
                    // A start's Connecting is already out, from [connecting].
                    if (state != published) publish(state)
                    if (!state.isTerminal()) {
                        if (changed) effects.post(frame(state))
                    } else if (controller.state.value.isTerminal()) {
                        // Publishing a terminal state can resume the view
                        // model's server switch inline, inside publish(): it
                        // starts the next session before publish() returns,
                        // and the controller is already at that request's
                        // Connecting. A session replaced like that is not
                        // ended — the mirror and the foreground carry on.
                        endSession(state)
                    }
                }
            }
        ticks?.cancel()
        ticks =
            scope.launch {
                engineEvents.filterIsInstance<EngineEvent.Traffic>().collect { tick ->
                    // Only while Connected: a tick that comes while the session
                    // is Connecting, its own or the last of the session before,
                    // would refill the samples its Connecting just reset.
                    if (published !is VpnState.Connected) return@collect
                    rates = rateTracker.update(tick.uploadBytes, tick.downloadBytes)
                    // The totals from the tick too: the mirror may not have
                    // seen the Connected they make yet, and won't post it when
                    // it does.
                    effects.post(frame(VpnState.Connected(tick.uploadBytes, tick.downloadBytes)))
                }
            }
    }

    /**
     * The service's own part of a session's end — the engine's is done by
     * now. Leaves the foreground, keeping an Error's reason in the shade, and
     * lets the service end; a later start begins a fresh mirror on the same
     * controller.
     */
    private fun endSession(final: VpnState) {
        mirror?.cancel()
        mirror = null
        ticks?.cancel()
        ticks = null
        rotation?.cancel()
        rotation = null
        resetRates()
        effects.leaveForeground(if (final is VpnState.Error) frame(final).copy(ongoing = false) else null)
        // By start id: a start already queued behind this one — the view
        // model's next session, sent before this end ran — keeps the service,
        // and its start enters the foreground again.
        if (!effects.stopSelf(lastStartId)) log.i { "a newer start is queued; the service stays" }
    }

    /**
     * A start accepted: its Connecting published at once, not when the
     * mirror gets to it, so a tick still on its way from the session before
     * finds the host no longer Connected and posts nothing over the new one.
     * Returns what the UI showed before.
     */
    @IgnorableReturnValue
    private fun connecting(): VpnState {
        resetRates()
        return publish(VpnState.Connecting)
    }

    @IgnorableReturnValue
    private fun publish(state: VpnState): VpnState {
        published = state
        return effects.publish(state)
    }

    private fun resetRates() {
        rateTracker.reset()
        rates = TrafficRates(0L, 0L)
    }

    private fun frame(state: VpnState) = NotificationFrame(state, serverTag(), rates)
}

private fun VpnState.isTerminal(): Boolean = this is VpnState.Disconnected || this is VpnState.Error
