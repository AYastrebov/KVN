package com.github.kvn.session

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The link a held load gives, told apart from [VLESS] by its SNI. */
private const val LOADED = "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=loaded.example"

/**
 * A start whose target is read when it runs — the Android service's start
 * from the system, which reads the saved server — is a request like any
 * other: a start or a stop issued while it loads supersedes it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TunnelControllerLoadTest {
    private val engine = FakeEngine()
    private val log = RecordingLog()

    @Test
    fun aLoadedSessionStartsTheEngineWithItsLink() =
        runTest {
            val c = TunnelController(engine, log, backgroundScope)
            c.start { StartTarget.Session(LOADED, DnsChoice.Default) }
            assertEquals(VpnState.Connecting, c.state.value)

            awaitCondition { engine.starts == 1 }
            assertTrue("loaded.example" in assertNotNull(engine.lastPlan).yaml())
        }

    @Test
    fun aRefusedLoadEndsInItsErrorAndNeverReachesTheEngine() =
        runTest {
            val c = TunnelController(engine, log, backgroundScope)
            c.start { StartTarget.Refused(StartFailure.NO_SERVER) }
            runCurrent()

            val error = assertIs<VpnState.Error>(c.state.value)
            assertEquals(StartFailure.NO_SERVER, error.startFailure)
            assertEquals(StartFailure.NO_SERVER.message(), error.reason)
            assertEquals(0, engine.starts)
        }

    @Test
    fun aStartIssuedWhileTheLoadRunsIsTheSession() =
        runTest {
            val c = TunnelController(engine, log, backgroundScope)
            val held = CompletableDeferred<StartTarget>()
            c.start { held.await() }
            runCurrent()

            c.start(VLESS, DnsChoice.Default)
            awaitCondition { engine.starts == 1 }
            held.complete(StartTarget.Session(LOADED, DnsChoice.Default))
            runCurrent()

            assertEquals(1, engine.starts, "the superseded load must not reach the engine")
            assertTrue("loaded.example" !in assertNotNull(engine.lastPlan).yaml())
        }

    @Test
    fun aStopIssuedWhileTheLoadRunsIsNotOverwrittenByItsResult() =
        runTest {
            val c = TunnelController(engine, log, backgroundScope)
            val held = CompletableDeferred<StartTarget>()
            c.start { held.await() }
            runCurrent()

            c.stop()
            awaitCondition { c.state.value == VpnState.Disconnected }
            held.complete(StartTarget.Refused(StartFailure.NO_SERVER))
            runCurrent()

            assertEquals(VpnState.Disconnected, c.state.value)
            assertEquals(0, engine.starts)
        }

    @Test
    fun aLoadThatThrowsEndsInAnErrorRatherThanConnecting() =
        runTest {
            val c = TunnelController(engine, log, backgroundScope)
            c.start { error("storage unreadable") }
            runCurrent()

            val error = assertIs<VpnState.Error>(c.state.value)
            assertTrue("storage unreadable" in error.reason, error.reason)
            assertEquals(0, engine.starts)
        }
}
