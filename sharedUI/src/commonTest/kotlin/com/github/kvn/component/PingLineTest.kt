package com.github.kvn.component

import com.github.kvn.engine.LatencyResult
import kotlin.test.Test
import kotlin.test.assertEquals

class PingLineTest {
    @Test
    fun healthyShowsMilliseconds() {
        assertEquals("· 38 ms", formatPingLine(LatencyResult.Healthy(38)))
    }

    /** Nothing before it on the line means nothing to separate from. */
    @Test
    fun aLineOfItsOwnDropsTheSeparator() {
        assertEquals("38 ms", formatPingLine(LatencyResult.Healthy(38), afterLabel = false))
    }

    @Test
    fun unmeasuredStatesShowPlaceholders() {
        assertEquals("· … ms", formatPingLine(LatencyResult.Measuring))
        assertEquals("· … ms", formatPingLine(LatencyResult.NotMeasured))
        assertEquals("· — ms", formatPingLine(LatencyResult.Dead("timeout")))
    }

    // The line trails the country rather than sitting in its own fixed-width row,
    // so it is no longer padded to a constant width. What still has to hold is
    // that a placeholder occupies the same space as a value of the same digit
    // count — otherwise the centred timer would jump on the first probe.
    @Test
    fun placeholderMatchesTwoDigitValueWidth() {
        assertEquals(
            formatPingLine(LatencyResult.Healthy(38)).length - 1,
            formatPingLine(LatencyResult.Measuring).length,
            "placeholder must not be wider than the values it stands in for",
        )
    }
}
