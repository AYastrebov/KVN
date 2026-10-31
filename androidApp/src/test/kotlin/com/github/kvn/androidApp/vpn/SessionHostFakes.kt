package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.TrafficRateTracker
import com.github.kvn.engine.VpnState
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.SessionLog
import com.github.kvn.session.StartTarget
import com.github.kvn.session.TunnelController
import com.github.kvn.session.TunnelEngine
import com.github.kvn.session.TunnelPlan
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

// The engine and the service that SessionHostTest drives the host between;
// in their own file so the test class stays within the size the gate allows.

private const val UUID = "00000000-0000-0000-0000-000000000000"

/** A link the controller parses without a lookup: an IP literal, and the engine below doesn't ask for one. */
internal const val LINK = "vless://$UUID@127.0.0.1:443?security=tls&sni=example.com"
internal const val NEXT_LINK = "vless://$UUID@127.0.0.2:443?security=tls&sni=next.example"

/**
 * The engine behind the real `TunnelController`: it accepts every start and
 * stop, and emits what the test tells it to.
 */
internal class FakeTunnelEngine : TunnelEngine {
    private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
    override val events: Flow<EngineEvent> = flow
    override val resolvesProxy: Boolean = false

    override suspend fun start(plan: TunnelPlan) = Unit

    override suspend fun stop() = Unit

    fun emit(event: EngineEvent) {
        check(flow.tryEmit(event))
    }
}

/**
 * The service as the host sees it: what it was asked to do, in order, and
 * the UI's state, which [publish] replaces. Start ids work as Android's do:
 * [stopSelf] takes only with the newest id Android has handed out, which a
 * test can move ahead of what it has delivered to queue a start.
 */
internal class FakeService : SessionEffects {
    val calls = mutableListOf<String>()

    /** What the UI shows: the last state published, or what was there before the service. */
    var shown: VpnState = VpnState.Disconnected

    var newestStartId = 0
    var refuseForeground = false
    var stopped = false
        private set

    /** Runs inside [publish], after the state is shown, as the view model's collector resumed inline does. */
    var onPublish: (VpnState) -> Unit = {}

    val frames = mutableListOf<NotificationFrame>()
    val rotations = mutableListOf<Job>()

    override fun enterForeground(frame: NotificationFrame): Boolean {
        calls += if (refuseForeground) "foreground refused" else "foreground ${frame.state.name()}"
        return !refuseForeground
    }

    override fun post(frame: NotificationFrame) {
        frames += frame
        calls += "post ${frame.state.name()}"
    }

    override fun leaveForeground(kept: NotificationFrame?) {
        kept?.let { frames += it }
        calls += kept?.let { "detach ${it.state.name()}" } ?: "remove"
    }

    override fun stopSelf(startId: Int): Boolean {
        val took = startId == newestStartId
        if (took) stopped = true
        calls += "stopSelf $startId" + if (took) "" else " not taken"
        return took
    }

    override fun publish(state: VpnState): VpnState {
        val before = shown
        shown = state
        calls += "publish ${state.name()}"
        onPublish(state)
        return before
    }

    override fun startLogRotation(): Job {
        calls += "rotation"
        return Job().also { rotations += it }
    }
}

internal fun VpnState.name(): String = this::class.simpleName.orEmpty()

/**
 * One service instance under test: its host over the real controller and
 * [FakeTunnelEngine], everything on the test's scheduler, the rates timed by
 * its virtual clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class HostFixture(
    val test: TestScope,
    systemTarget: suspend () -> StartTarget = { StartTarget.Session(LINK, DnsChoice.Default) },
    /** Where the controller runs; the test scheduler's queue, as the host's, unless a test needs it ahead. */
    controllerContext: CoroutineContext = EmptyCoroutineContext,
) {
    val engine = FakeTunnelEngine()
    val service = FakeService()
    val host =
        SessionHost(
            controller = TunnelController(engine, SessionLog {}, test.backgroundScope + controllerContext),
            engineEvents = engine.events,
            systemTarget = systemTarget,
            serverTag = { "tag" },
            effects = service,
            scope = test.backgroundScope,
            rateTracker = TrafficRateTracker { test.testScheduler.currentTime },
        )

    /** A start as Android delivers it: the next start id, then `onStartCommand`. */
    fun deliver(kind: StartKind): Boolean = host.start(++service.newestStartId, kind)

    /** A user start that reaches Connected. */
    fun connect(link: String = LINK) {
        deliver(user(link))
        test.runCurrent()
        engine.emit(EngineEvent.Running)
        test.runCurrent()
        check(service.shown is VpnState.Connected) { "not connected: ${service.calls}" }
    }

    /** The app's Disconnect, run until the service has ended or stayed. */
    fun disconnect() {
        deliver(StartKind.Stop)
        test.runCurrent()
    }
}

internal fun user(link: String) = StartKind.User(StartTarget.Session(link, DnsChoice.Default))
