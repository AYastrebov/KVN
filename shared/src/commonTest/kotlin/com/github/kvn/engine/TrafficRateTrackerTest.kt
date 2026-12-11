package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class TrafficRateTrackerTest {
    private var clock = 0L
    private val tracker = TrafficRateTracker(now = { clock })

    @Test
    fun `the first sample has no rate and the second has the delta per second`() {
        assertEquals(TrafficRates(0L, 0L), tracker.update(1_000L, 2_000L))
        clock = 1_000L
        assertEquals(TrafficRates(500L, 3_000L), tracker.update(1_500L, 5_000L))
    }

    @Test
    fun `a counter that went backwards reads as zero not negative`() {
        val _ = tracker.update(5_000L, 5_000L)
        clock = 1_000L
        assertEquals(TrafficRates(0L, 0L), tracker.update(100L, 100L))
    }

    @Test
    fun `reset forgets the previous samples`() {
        val _ = tracker.update(1_000L, 1_000L)
        clock = 1_000L
        tracker.reset()
        assertEquals(TrafficRates(0L, 0L), tracker.update(9_000L, 9_000L))
    }
}
