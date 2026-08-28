package com.github.kvn.component

import com.github.kvn.engine.LatencyResult
import kotlin.test.Test
import kotlin.test.assertEquals

class PingLineTest {
    @Test
    fun healthyShowsMilliseconds() {
        assertEquals("⌁    38 ms", formatPingLine(LatencyResult.Healthy(38)))
    }

    @Test
    fun unmeasuredStatesShowPlaceholders() {
        assertEquals("⌁     … ms", formatPingLine(LatencyResult.Measuring))
        assertEquals("⌁     … ms", formatPingLine(LatencyResult.NotMeasured))
        assertEquals("⌁     — ms", formatPingLine(LatencyResult.Dead("timeout")))
    }

    @Test
    fun widthIsStableAcrossValues() {
        val widths = listOf(1L, 38L, 999L, 12345L).map { formatPingLine(LatencyResult.Healthy(it)).length }.toSet()
        assertEquals(1, widths.size, "line width must not change as the value changes: $widths")
    }
}
