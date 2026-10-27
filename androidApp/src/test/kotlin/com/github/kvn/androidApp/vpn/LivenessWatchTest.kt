package com.github.kvn.androidApp.vpn

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class LivenessWatchTest {
    /** A shoes stand-in: the probe the watch polls, and a log of what it was asked to do. */
    private class FakeEngine {
        var running = true
        var lastError: String? = null
        var stillThisSession = true

        /** How long the death takes to go out, for a stop that lands meanwhile. */
        var diedTakes = Duration.ZERO
        var probes = 0
        val calls = mutableListOf<String>()

        /** Runs inside the probe, after it has answered: what lands while a check is in flight. */
        var duringProbe: () -> Unit = {}

        fun isRunning(): Boolean {
            probes++
            return running.also { duringProbe() }
        }
    }

    private fun TestScope.watch(engine: FakeEngine): LivenessWatch =
        LivenessWatch(
            scope = backgroundScope,
            isRunning = engine::isRunning,
            lastError = { engine.lastError },
            release = {
                engine.calls += "release"
                engine.stillThisSession
            },
            died = {
                delay(engine.diedTakes)
                engine.calls += "died: $it"
            },
        )

    private fun TestScope.advance(by: Duration) {
        advanceTimeBy(by)
        runCurrent()
    }

    @Test
    fun `a session that stops on its own is released and then reported with the engine's reason`() =
        runTest {
            val engine = FakeEngine()
            watch(engine)
            advance(2.seconds)
            engine.running = false
            engine.lastError = "amneziawg receive loop terminated"

            advance(2.seconds)

            assertEquals(listOf("release", "died: amneziawg receive loop terminated"), engine.calls)
        }

    @Test
    fun `a death without a reason is reported without one`() =
        runTest {
            val engine = FakeEngine().apply { running = false }
            watch(engine)

            advance(2.seconds)

            assertEquals(listOf("release", "died: null"), engine.calls)
        }

    @Test
    fun `a session is reported dead at most once`() =
        runTest {
            val engine = FakeEngine().apply { running = false }
            watch(engine)

            advance(20.seconds)

            assertEquals(listOf("release", "died: null"), engine.calls)
            assertEquals(1, engine.probes)
        }

    @Test
    fun `a running session is checked every 2 seconds and never reported`() =
        runTest {
            val engine = FakeEngine()
            watch(engine)

            advance(1.seconds)
            assertEquals(0, engine.probes)
            advance(9.seconds)

            assertEquals(5, engine.probes)
            assertEquals(emptyList(), engine.calls)
        }

    @Test
    fun `an ended watch checks nothing more`() =
        runTest {
            val engine = FakeEngine()
            val watch = watch(engine)
            advance(2.seconds)

            watch.end()
            engine.running = false
            advance(10.seconds)

            assertEquals(1, engine.probes)
            assertEquals(emptyList(), engine.calls)
        }

    @Test
    fun `a stop that lands while a check is in flight keeps the session and no death is reported`() =
        runTest {
            val engine = FakeEngine()
            val watch = watch(engine)
            // shoes reports not running once a requested stop is under way;
            // the stop ends the watch before it stops shoes, and here that
            // happens between the probe's answer and the watch acting on it.
            engine.running = false
            engine.duringProbe = { backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { watch.end() } }

            advance(2.seconds)

            assertEquals(emptyList(), engine.calls)
        }

    @Test
    fun `a release that finds a newer session in place reports no death`() =
        runTest {
            val engine =
                FakeEngine().apply {
                    running = false
                    stillThisSession = false
                }
            watch(engine)

            advance(2.seconds)

            assertEquals(listOf("release"), engine.calls)
        }

    @Test
    fun `a stop that lands while a death is reported returns after the death is out`() =
        runTest {
            // A reconnect stops the engine first; the death must be out by
            // then, or the controller could take it for the newer session.
            val engine =
                FakeEngine().apply {
                    running = false
                    diedTakes = 1.seconds
                }
            val watch = watch(engine)
            advance(2.seconds)

            launch {
                watch.end()
                engine.calls += "stopped"
            }
            advance(1.seconds)

            assertEquals(listOf("release", "died: null", "stopped"), engine.calls)
        }
}
