package com.github.kvn.latency

import com.github.kvn.engine.LatencyResult
import com.github.kvn.viewmodel.SavedConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class LatencySortTest {
    private fun cfg(id: String) = SavedConfig(id = id, displayName = id, shareLink = "vless://x@h:1#$id")

    @Test
    fun `healthy sorted ascending by ms`() {
        val a = cfg("a")
        val b = cfg("b")
        val c = cfg("c")
        val results =
            mapOf(
                "a" to LatencyResult.Healthy(300L),
                "b" to LatencyResult.Healthy(50L),
                "c" to LatencyResult.Healthy(150L),
            )
        assertEquals(listOf(b, c, a), listOf(a, b, c).sortedByLatency(results))
    }

    @Test
    fun `healthy first then measuring then not measured then dead`() {
        val h = cfg("h")
        val m = cfg("m")
        val n = cfg("n")
        val d = cfg("d")
        val results =
            mapOf(
                "h" to LatencyResult.Healthy(200L),
                "m" to LatencyResult.Measuring,
                "n" to LatencyResult.NotMeasured,
                "d" to LatencyResult.Dead("timeout"),
            )
        assertEquals(listOf(h, m, n, d), listOf(d, n, m, h).sortedByLatency(results))
    }

    @Test
    fun `missing entry treated as not-measured`() {
        val a = cfg("a")
        val b = cfg("b")
        val results = mapOf("a" to LatencyResult.Healthy(100L))
        assertEquals(listOf(a, b), listOf(a, b).sortedByLatency(results))
    }

    @Test
    fun `manual order preserved within bucket`() {
        val a = cfg("a")
        val b = cfg("b")
        val results =
            mapOf(
                "a" to LatencyResult.Dead("x"),
                "b" to LatencyResult.Dead("y"),
            )
        assertEquals(listOf(a, b), listOf(a, b).sortedByLatency(results))
    }

    @Test
    fun `empty list returns empty`() {
        assertEquals(emptyList(), emptyList<SavedConfig>().sortedByLatency(emptyMap()))
    }
}
