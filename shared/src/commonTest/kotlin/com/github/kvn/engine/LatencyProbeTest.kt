package com.github.kvn.engine

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertTrue

class LatencyProbeTest {
    @Test
    fun `unreachable port returns Dead`() =
        runTest {
            // Port 1 on localhost is essentially never bound. Tight 1 s timeout
            // keeps the test fast even if the OS takes a moment to refuse.
            val result = LatencyProbe.probe(host = "127.0.0.1", port = 1, timeoutMs = 1_000L)
            assertTrue(
                result is LatencyResult.Dead,
                "expected Dead for unreachable port, got $result",
            )
        }
}
