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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRegistryTest {
    /** A session: identity only, as the engine's TUN descriptor is. */
    private class Session(
        val name: String,
    ) {
        override fun toString() = name
    }

    /** shoes and the network observer, as the registry sees them: a probe and a log. */
    private class Host {
        var running = true
        var lastError: String? = null
        val calls = mutableListOf<String>()

        /** How long a death takes to go out, for a stop that lands meanwhile. */
        var diedTakes = Duration.ZERO

        /** Runs inside the probe, after it has answered. */
        var duringProbe: () -> Unit = {}

        /** Runs as the reason is read: after the watch took the session, before its release. */
        var duringLastError: () -> Unit = {}
    }

    private fun TestScope.registry(host: Host) =
        SessionRegistry<Session>(
            watchFor = { release ->
                LivenessWatch(
                    scope = backgroundScope,
                    isRunning = { host.running.also { host.duringProbe() } },
                    lastError = {
                        host.duringLastError()
                        host.lastError
                    },
                    release = release,
                    died = {
                        delay(host.diedTakes)
                        host.calls += "died: $it"
                    },
                )
            },
            onRegister = { host.calls += "observer on" },
            onUnregister = { host.calls += "observer off" },
            release = { host.calls += "release $it" },
        )

    private fun TestScope.advance(by: Duration) {
        advanceTimeBy(by)
        runCurrent()
    }

    /** A requested stop, the way the engine does it: the watch first, then the release. */
    private suspend fun SessionRegistry<Session>.stop(host: Host) {
        awaitWatch()
        host.calls += "stop"
        clear()
    }

    @Test
    fun `a death releases the session and is then reported and the next session registers`() =
        runTest {
            val host = Host()
            val registry = registry(host)
            val s1 = Session("s1")
            assertTrue(registry.register(s1))
            host.running = false
            host.lastError = "runtime panicked"

            advance(2.seconds)

            assertEquals(listOf("observer on", "observer off", "release s1", "died: runtime panicked"), host.calls)
            assertNull(registry.current)
            assertTrue(registry.register(Session("s2")))
        }

    @Test
    fun `a stop waits for a death being reported even after the session is released`() =
        runTest {
            // A reconnect stops the engine first; by then the dead session is
            // already released, but its death must be out before the stop returns.
            val host =
                Host().apply {
                    running = false
                    diedTakes = 1.seconds
                }
            val registry = registry(host)
            registry.register(Session("s1"))
            advance(2.seconds)
            assertNull(registry.current)

            launch { registry.stop(host) }
            advance(1.seconds)

            assertEquals(listOf("observer on", "observer off", "release s1", "died: null", "stop"), host.calls)
        }

    @Test
    fun `a stop that lands while a check is in flight is not a death`() =
        runTest {
            val host = Host()
            val registry = registry(host)
            registry.register(Session("s1"))
            // shoes reports not running once a requested stop is under way.
            host.running = false
            host.duringProbe = {
                backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { registry.stop(host) }
            }

            advance(10.seconds)

            assertEquals(listOf("observer on", "stop"), host.calls)
        }

    @Test
    fun `a check of an older session never touches the newer one`() =
        runTest {
            val host = Host()
            val registry = registry(host)
            registry.register(Session("s1"))
            val s2 = Session("s2")
            // The watch has taken s1 when a stop and a new start overtake it.
            host.running = false
            host.duringLastError = {
                host.duringLastError = {}
                registry.clear()
                registry.register(s2)
                host.running = true
            }

            advance(2.seconds)

            assertEquals(listOf("observer on", "observer on"), host.calls)
            assertSame(s2, registry.current)
        }

    @Test
    fun `after shutdown nothing registers and no death is reported`() =
        runTest {
            val host = Host()
            val registry = registry(host)
            registry.register(Session("s1"))

            registry.shutdown()
            host.running = false
            advance(10.seconds)

            assertFalse(registry.register(Session("s2")))
            assertEquals(listOf("observer on", "observer off"), host.calls)
            assertNull(registry.current)
        }
}
