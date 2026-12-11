package com.github.kvn.androidApp.vpn

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRegistryTest {
    /** A session as shoes names it: by the id its start returned. */
    private class Session(
        override val handle: Long,
    ) : SessionRegistry.Entry

    /** The network observer and shoes' release, as the registry sees them: a log. */
    private val calls = mutableListOf<String>()

    /** How long shoes' stop takes, for a death that lands meanwhile. */
    private var releaseTakes = Duration.ZERO

    private val registry =
        SessionRegistry<Session>(
            onRegister = { calls += "observer on" },
            onUnregister = { calls += "observer off" },
            release = {
                calls += "release"
                delay(releaseTakes)
                true
            },
        )

    /** A start, as the engine does it: up after [takes], then Running. */
    private suspend fun start(
        handle: Long,
        takes: Duration = Duration.ZERO,
    ): Session {
        val new = Session(handle)
        registry.start(
            bringUp = {
                delay(takes)
                new
            },
            started = { calls += "running s$handle" },
        )
        return new
    }

    /** A death as the engine hands it over: reported after [takes]. */
    private suspend fun died(
        handle: Long,
        takes: Duration = Duration.ZERO,
    ) = registry.died(handle) {
        delay(takes)
        calls += "died s$handle"
    }

    private fun TestScope.advance(by: Duration) {
        advanceTimeBy(by)
        runCurrent()
    }

    @Test
    fun `a death releases the session and is then reported and the next session starts`() =
        runTest {
            start(1)

            died(1)

            assertEquals(listOf("observer on", "running s1", "observer off", "release", "died s1"), calls)
            assertNull(registry.current)
            val s2 = start(2)
            assertSame(s2, registry.current)
        }

    @Test
    fun `a death that arrives during its start is handled after the start reports Running`() =
        runTest {
            // shoes can deliver the death while the start is still on its way
            // from the native call to the registration.
            launch { start(1, takes = 1.seconds) }
            runCurrent()
            launch { died(1) }

            advance(1.seconds)

            assertEquals(listOf("observer on", "running s1", "observer off", "release", "died s1"), calls)
            assertNull(registry.current)
        }

    @Test
    fun `a stop waits for a death being reported`() =
        runTest {
            // A reconnect stops the engine first; the death must be out before
            // the stop returns, or the controller would take it for the next session.
            start(1)
            calls.clear()
            launch { died(1, takes = 1.seconds) }
            runCurrent()
            launch {
                val _ = registry.stop()
                calls += "stopped"
            }

            advance(1.seconds)

            assertEquals(listOf("observer off", "release", "died s1", "observer off", "release", "stopped"), calls)
        }

    @Test
    fun `a death handed over while a stop runs finds the session gone and reports nothing`() =
        runTest {
            start(1)
            calls.clear()
            releaseTakes = 1.seconds
            launch { val _ = registry.stop() }
            runCurrent()
            launch { died(1) }

            advance(1.seconds)

            assertEquals(listOf("observer off", "release"), calls)
        }

    @Test
    fun `a death of an older session never touches the newer one`() =
        runTest {
            start(1)
            val _ = registry.stop()
            val s2 = start(2)
            calls.clear()

            died(1)

            assertEquals(emptyList(), calls)
            assertSame(s2, registry.current)
        }

    @Test
    fun `a session is released and reported at most once`() =
        runTest {
            start(1)
            calls.clear()

            died(1)
            died(1)

            assertEquals(listOf("observer off", "release", "died s1"), calls)
        }

    @Test
    fun `a start is refused while a session runs`() =
        runTest {
            start(1)

            assertFailsWith<IllegalStateException> { start(2) }
            assertEquals(1L, registry.current?.handle)
        }

    @Test
    fun `after shutdown no death is reported and a start is refused`() =
        runTest {
            start(1)
            calls.clear()

            registry.shutdown()
            died(1)

            assertFailsWith<IllegalStateException> { start(2) }
            assertEquals(listOf("observer off"), calls)
            assertNull(registry.current)
        }

    @Test
    fun `a start that loses the race with shutdown releases its session and fails`() =
        runTest {
            launch { assertFailsWith<IllegalStateException> { start(1, takes = 1.seconds) } }
            runCurrent()
            registry.shutdown()
            calls.clear()

            advance(1.seconds)

            assertEquals(listOf("release"), calls)
            assertNull(registry.current)
        }
}
