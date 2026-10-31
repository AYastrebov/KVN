package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.TrafficRates
import com.github.kvn.engine.VpnState
import com.github.kvn.session.EngineEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What the foreground notification shows and when, and the log rotation that goes with a session. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionHostNotificationTest {
    private val zero = TrafficRates(0L, 0L)

    @Test
    fun `Connecting resets the rates`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            f.tick(0, 0)
            f.tick(1_000, 2_000)

            assertEquals(
                TrafficRates(1_000, 2_000),
                f.service.frames
                    .last()
                    .rates,
            )

            // A network handover: the controller rebuilds the session, through Connecting.
            f.engine.emit(EngineEvent.NetworkChanged)
            runCurrent()

            val rebuilding = f.service.frames.last()
            assertEquals(VpnState.Connecting, rebuilding.state)
            assertEquals(zero, rebuilding.rates)
        }

    @Test
    fun `ticks count only while Connected and a tick after the end does not refill the rates`() =
        runTest {
            val f = HostFixture(this)
            f.deliver(user(LINK))
            runCurrent()
            val connecting = f.service.frames.size
            // The controller ignores a tick while Connecting; so does the host.
            f.tick(100, 100)

            assertEquals(connecting, f.service.frames.size)

            f.engine.emit(EngineEvent.Running)
            runCurrent()
            f.disconnect()
            f.tick(50_000, 50_000)
            val next = f.service.frames.size
            f.connect(NEXT_LINK)
            f.tick(60_000, 60_000)

            // The tick's own frame among them: the first sample after the reset.
            assertEquals(
                setOf(zero),
                f.service.frames
                    .drop(next)
                    .map { it.rates }
                    .toSet(),
            )
        }

    @Test
    fun `an Error leaves one dismissible notification with the reason`() =
        runTest {
            val f = HostFixture(this)
            f.connect()

            f.engine.emit(EngineEvent.Died("boom"))
            runCurrent()

            assertEquals(listOf("publish Error", "detach Error", "stopSelf 1"), f.service.calls.takeLast(3))
            val kept = f.service.frames.last()
            assertFalse(kept.ongoing)
            assertEquals("boom", assertIs<VpnState.Error>(kept.state).reason)
        }

    @Test
    fun `Disconnected leaves no notification`() =
        runTest {
            val f = HostFixture(this)
            f.connect()

            f.disconnect()

            assertEquals(listOf("publish Disconnected", "remove", "stopSelf 2"), f.service.calls.takeLast(3))
            assertTrue(f.service.frames.none { it.state == VpnState.Disconnected })
        }

    @Test
    fun `nothing posts after the foreground exit and the next session posts only its own frames`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            f.disconnect()
            val ended = f.service.calls.size

            f.tick(0, 0)
            f.tick(1_000, 1_000)

            assertEquals(ended, f.service.calls.size)

            f.connect(NEXT_LINK)

            assertEquals(
                listOf(
                    "publish Connecting",
                    "foreground Connecting",
                    "rotation",
                    "publish Connected",
                    "post Connected",
                ),
                f.service.calls.drop(ended),
            )
        }

    @Test
    fun `a tick shows the totals it brings with its rates`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            f.tick(0, 0)
            f.tick(1_000, 2_000)
            val shown = f.service.frames.last()

            assertEquals(VpnState.Connected(1_000, 2_000), shown.state)
        }

    @Test
    fun `a tick queued across the next start does not post the old session over it`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            f.tick(0, 0)

            // A tick on its way to the host when the next server's start
            // arrives, and the start before the mirror has seen its Connecting.
            f.engine.emit(EngineEvent.Traffic(1_000, 1_000))
            val next = f.service.calls.size
            f.deliver(user(NEXT_LINK))
            runCurrent()

            val afterStart = f.service.calls.drop(next)
            assertFalse("post Connected" in afterStart, "$afterStart")
        }

    @Test
    fun `a next start the controller finishes before the host resumes still shows Connected`() =
        runTest {
            // The controller runs ahead of the host, as on IO against a busy
            // main thread: the next session is up before the mirror resumes,
            // at the same Connected(0, 0) the mirror saw last, so the
            // controller's StateFlow has no change to hand it.
            val f = HostFixture(this, controllerContext = UnconfinedTestDispatcher(testScheduler))
            f.connect()

            f.deliver(user(NEXT_LINK))
            f.engine.emit(EngineEvent.Running)
            runCurrent()

            val shown = f.service.frames.last()

            assertEquals(VpnState.Connected(), f.service.shown)
            assertEquals(VpnState.Connected(), shown.state)
        }

    @Test
    fun `a tick from the session before does not reach the next one the controller finished first`() =
        runTest {
            // The previous engine's tick reaches the host after the next
            // start, and the next session is up before main resumes: the
            // mirror publishes its Connected first, then the old tick comes.
            val f = HostFixture(this, controllerContext = UnconfinedTestDispatcher(testScheduler))
            f.connect()
            f.tick(0, 0)
            val next = f.service.frames.size

            f.deliver(user(NEXT_LINK))
            f.engine.emit(EngineEvent.Traffic(5_000, 5_000))
            f.engine.emit(EngineEvent.Running)
            runCurrent()

            val after = f.service.frames.drop(next)
            assertTrue(after.none { it.state == VpnState.Connected(5_000, 5_000) }, "$after")
        }

    @Test
    fun `the log rotation starts at the first Connected and stops at the end`() =
        runTest {
            val f = HostFixture(this)
            f.deliver(user(LINK))
            runCurrent()

            assertTrue(f.service.rotations.isEmpty())

            f.engine.emit(EngineEvent.Running)
            runCurrent()
            f.tick(0, 0)
            f.tick(1_000, 1_000)
            val rotation = f.service.rotations.single()

            assertTrue(rotation.isActive)

            f.disconnect()

            assertTrue(rotation.isCancelled)
        }

    /** A traffic tick one second after the previous one. */
    private fun HostFixture.tick(
        up: Long,
        down: Long,
    ) {
        test.advanceTimeBy(1_000)
        engine.emit(EngineEvent.Traffic(up, down))
        test.runCurrent()
    }
}
