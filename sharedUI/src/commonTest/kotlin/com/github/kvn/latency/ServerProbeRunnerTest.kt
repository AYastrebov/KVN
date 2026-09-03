package com.github.kvn.latency

import com.github.kvn.engine.LatencyResult
import com.github.kvn.viewmodel.SavedConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ServerProbeRunnerTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun cfg(
        id: String,
        host: String = "h-$id",
        port: Int = 443,
    ) = SavedConfig(
        id = id,
        displayName = id,
        shareLink = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@$host:$port#$id",
    )

    /** AmneziaWG — UDP, so it must never reach the probe. */
    private fun udpCfg(id: String) =
        SavedConfig(
            id = id,
            displayName = id,
            shareLink =
                """
                [Interface]
                PrivateKey = QFNOSI83RD9luNkZwr0ASqUbPtEDK6av42bgUrUZ+l0=
                Address = 10.13.14.2/32
                Jc = 6
                Jmin = 76
                Jmax = 236
                [Peer]
                PublicKey = GLi3Az9hKTEm2GT4Jlktzy3t0nB6Abb4Svf9JlxS4Q4=
                Endpoint = example.com:51820
                AllowedIPs = 0.0.0.0/0
                """.trimIndent(),
        )

    // A TCP connect to a UDP endpoint always times out, which reported a
    // perfectly healthy tunnel as unreachable and sank it to the bottom of the
    // latency sort. Declining to probe is NotMeasured, never Dead.
    @Test
    fun `udp transports are never probed and stay unmeasured`() =
        runTest {
            val probed = mutableListOf<String>()
            val runner =
                ServerProbeRunner(
                    scope = this,
                    probeFn = { host, _, _ ->
                        probed += host
                        LatencyResult.Healthy(10)
                    },
                )

            runner.runProbeRound(listOf(cfg("tcp", host = "tcp.example"), udpCfg("udp")))

            val results = runner.results.first { it["tcp"] is LatencyResult.Healthy }
            assertEquals(listOf("tcp.example"), probed, "only the TCP config may be probed")
            assertEquals(LatencyResult.NotMeasured, results["udp"] ?: LatencyResult.NotMeasured)
        }

    @Test
    fun `runProbeRound seeds Measuring then resolves to Healthy`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val runner =
                ServerProbeRunner(
                    scope = backgroundScope,
                    probeFn = { _, _, _ ->
                        gate.await()
                        LatencyResult.Healthy(42L)
                    },
                )
            val a = cfg("a")
            runner.runProbeRound(listOf(a))
            assertEquals(LatencyResult.Measuring, runner.results.value["a"])
            gate.complete(Unit)
            val healthy = runner.results.first { it["a"] is LatencyResult.Healthy }
            assertEquals(LatencyResult.Healthy(42L), healthy["a"])
            assertNotNull(runner.lastRoundCompletedAt.value)
        }

    @Test
    fun `cancel-and-restart drops the in-flight round`() =
        runTest {
            val firstGate = CompletableDeferred<Unit>()
            val firstStarted = CompletableDeferred<Unit>()
            var firstCalls = 0
            var secondCalls = 0
            val runner =
                ServerProbeRunner(
                    scope = backgroundScope,
                    probeFn = { host, _, _ ->
                        if (host == "h-first") {
                            firstCalls++
                            firstStarted.complete(Unit)
                            firstGate.await()
                            error("should have been cancelled")
                        } else {
                            secondCalls++
                            LatencyResult.Healthy(7L)
                        }
                    },
                )
            runner.runProbeRound(listOf(cfg("first", host = "h-first")))
            firstStarted.await()
            runner.runProbeRound(listOf(cfg("second", host = "h-second")))
            val byId = runner.results.first { it["second"] is LatencyResult.Healthy }
            assertEquals(LatencyResult.Healthy(7L), byId["second"])
            assertEquals(1, firstCalls)
            assertEquals(1, secondCalls)
        }

    @Test
    fun `invalid url surfaces as Dead without invoking probe`() =
        runTest {
            var probeCalls = 0
            val runner =
                ServerProbeRunner(
                    scope = backgroundScope,
                    probeFn = { _, _, _ ->
                        probeCalls++
                        LatencyResult.Healthy(1L)
                    },
                )
            val bad = SavedConfig(id = "bad", displayName = "bad", shareLink = "not-a-vless-url")
            runner.runProbeRound(listOf(bad))
            val res = runner.results.first { it["bad"] is LatencyResult.Dead }
            assertEquals("invalid url", (res["bad"] as LatencyResult.Dead).reason)
            assertEquals(0, probeCalls)
        }

    /**
     * What "turn latency measuring off" means to someone looking at the list:
     * stop asking, and drop what was already answered. Cancelling alone would
     * leave the last round's values on the rows looking live, and a row still
     * mid-probe stuck on its spinner.
     */
    @Test
    fun `stopAndClear cancels the round in flight and forgets its results`() =
        runTest {
            val started = CompletableDeferred<Unit>()
            var probeCalls = 0
            val runner =
                ServerProbeRunner(
                    scope = backgroundScope,
                    probeFn = { _, _, _ ->
                        probeCalls++
                        started.complete(Unit)
                        awaitCancellation()
                    },
                )
            runner.runProbeRound(listOf(cfg("a"), cfg("b")))
            started.await()
            assertTrue(runner.results.value.isNotEmpty(), "precondition: rows are marked Measuring")

            runner.stopAndClear()

            assertTrue(runner.results.value.isEmpty(), "results must not outlive the setting")
            val callsAtStop = probeCalls
            runner.runProbeRound(emptyList())
            assertEquals(callsAtStop, probeCalls, "the cancelled round must not resume")
        }

    /**
     * An empty round still stamps the completion time, which the disconnect
     * trigger reads as "measured recently" for 30 s. Pinned because the
     * ViewModel's trigger 3 relies on never calling it with an empty list.
     */
    @Test
    fun `an empty round still marks the freshness window`() =
        runTest {
            val runner = ServerProbeRunner(scope = backgroundScope, probeFn = { _, _, _ -> LatencyResult.Healthy(1L) })
            assertEquals(null, runner.lastRoundCompletedAt.value)

            runner.runProbeRound(emptyList())

            assertTrue(runner.lastRoundCompletedAt.value != null)
        }
}
