package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.TunnelController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * When a session is in progress and when the service may end; what the
 * notification shows is [SessionHostNotificationTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionHostTest {
    @Test
    fun `a blank link ends as any failed start does and the service then ends`() =
        runTest {
            val f = HostFixture(this)

            assertTrue(f.deliver(user("")))
            runCurrent()

            assertIs<VpnState.Error>(f.service.shown)
            assertEquals(listOf("publish Error", "detach Error", "stopSelf 1"), f.service.calls.takeLast(3))
            assertTrue(f.service.stopped)
        }

    @Test
    fun `a terminal state followed in the same turn by the next server's start keeps the service`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            // The view model's server switch: it starts the next session the
            // moment it sees Disconnected, inside the publication.
            f.service.onPublish = { state ->
                if (state == VpnState.Disconnected) {
                    f.service.onPublish = {}
                    f.deliver(user(NEXT_LINK))
                }
            }
            val switched = f.service.calls.size

            f.disconnect()
            f.engine.emit(EngineEvent.Running)
            runCurrent()

            assertEquals(
                listOf(
                    "publish Disconnecting",
                    "post Disconnecting",
                    "publish Disconnected",
                    "publish Connecting",
                    "foreground Connecting",
                    "publish Connected",
                    "post Connected",
                ),
                f.service.calls.drop(switched),
            )
            assertFalse(f.service.stopped)
        }

    @Test
    fun `a stop with no session in progress ends the service at once`() =
        runTest {
            val f = HostFixture(this)

            assertFalse(f.deliver(StartKind.Stop))

            assertEquals(listOf("stopSelf 1"), f.service.calls)
        }

    @Test
    fun `a system start while a session runs is ignored`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            val connected = f.service.calls.size

            assertTrue(f.deliver(StartKind.System))
            runCurrent()

            assertEquals(emptyList(), f.service.calls.drop(connected))
            assertIs<VpnState.Connected>(f.service.shown)
        }

    @Test
    fun `a newer start already queued keeps the service alive`() =
        runTest {
            val f = HostFixture(this)
            f.connect()

            f.deliver(StartKind.Stop)
            // Android has handed out the next start's id — the view model's
            // next session, sent before the end ran — but not delivered it.
            f.service.newestStartId++
            runCurrent()

            assertEquals(listOf("publish Disconnected", "remove", "stopSelf 2 not taken"), f.service.calls.takeLast(3))
            assertFalse(f.service.stopped)

            val _ = f.host.start(f.service.newestStartId, user(NEXT_LINK))
            runCurrent()
            f.engine.emit(EngineEvent.Running)
            runCurrent()

            assertIs<VpnState.Connected>(f.service.shown)
            assertEquals(2, f.service.calls.count { it == "foreground Connecting" })
        }

    @Test
    fun `a system start connects what the loader finds`() =
        runTest {
            val f = HostFixture(this)

            assertTrue(f.deliver(StartKind.System))
            runCurrent()
            f.engine.emit(EngineEvent.Running)
            runCurrent()

            assertEquals(listOf("publish Connecting", "foreground Connecting"), f.service.calls.take(2))
            assertIs<VpnState.Connected>(f.service.shown)
        }

    @Test
    fun `the tile's start connects what the loader finds`() =
        runTest {
            val f = HostFixture(this)

            assertTrue(f.deliver(StartKind.Saved))
            runCurrent()
            f.engine.emit(EngineEvent.Running)
            runCurrent()

            assertIs<VpnState.Connected>(f.service.shown)
        }

    @Test
    fun `a refused foreground on a system start restores the previous state and answers not-sticky`() =
        runTest {
            val f = HostFixture(this)
            val earlier = VpnState.Error("an earlier instance's")
            f.service.shown = earlier
            f.service.refuseForeground = true

            assertFalse(f.deliver(StartKind.System))
            runCurrent()

            assertEquals(
                listOf("publish Connecting", "foreground refused", "publish Error", "stopSelf 1"),
                f.service.calls,
            )
            assertEquals(earlier, f.service.shown)
        }

    @Test
    fun `a revoke stops the session and the service then ends`() =
        runTest {
            val f = HostFixture(this)
            f.connect()

            f.host.stop()
            runCurrent()

            assertEquals(listOf("publish Disconnected", "remove", "stopSelf 1"), f.service.calls.takeLast(3))
            assertTrue(f.service.stopped)
        }

    @Test
    fun `a revoke with no session in progress ends the service at once`() =
        runTest {
            val f = HostFixture(this)
            f.deliver(user(""))
            runCurrent()
            val ended = f.service.calls.size

            f.host.stop()

            assertEquals(listOf("stopSelf 1"), f.service.calls.drop(ended))
        }

    @Test
    fun `onDestroy publishes Disconnected while a session is in progress`() =
        runTest {
            val f = HostFixture(this)
            f.connect()

            f.host.destroy(leaked = false)

            assertEquals("publish Disconnected", f.service.calls.last())
        }

    @Test
    fun `onDestroy publishes the unconfirmed-stop Error when the descriptor leaked`() =
        runTest {
            val f = HostFixture(this)
            f.connect()

            f.host.destroy(leaked = true)

            assertEquals(TunnelController.unconfirmedStopError(), f.service.shown)
        }

    @Test
    fun `onDestroy publishes nothing once the session has ended`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            f.disconnect()
            val ended = f.service.calls.size

            f.host.destroy(leaked = true)

            assertEquals(ended, f.service.calls.size)
        }

    @Test
    fun `onDestroy never publishes over an Error`() =
        runTest {
            val f = HostFixture(this)
            f.connect()
            // The one moment a session is still in progress over a published
            // Error: inside that Error's publication, before its end has run.
            var destroyed: List<String>? = null
            f.service.onPublish = { state ->
                if (state is VpnState.Error) {
                    f.service.onPublish = {}
                    val before = f.service.calls.size
                    f.host.destroy(leaked = false)
                    destroyed = f.service.calls.drop(before)
                }
            }
            f.engine.emit(EngineEvent.Died("boom"))
            runCurrent()

            assertEquals(emptyList(), destroyed)
        }
}
