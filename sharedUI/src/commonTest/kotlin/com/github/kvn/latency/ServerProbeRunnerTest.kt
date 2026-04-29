package com.github.kvn.latency

import com.github.kvn.engine.LatencyResult
import com.github.kvn.viewmodel.SavedConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
