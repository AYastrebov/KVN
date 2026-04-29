package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class TrafficRatesTest {
    @Test
    fun `1500 bytes over 1s gives 1500 B per s`() {
        val prev = TrafficSample(bytes = 0L, timeMillis = 0L)
        val curr = TrafficSample(bytes = 1500L, timeMillis = 1_000L)
        assertEquals(1500L, computeRates(prev, curr).uploadBytesPerSec)
    }

    @Test
    fun `zero elapsed clamps to 1ms denominator`() {
        val prev = TrafficSample(bytes = 0L, timeMillis = 1_000L)
        val curr = TrafficSample(bytes = 100L, timeMillis = 1_000L)
        assertEquals(100_000L, computeRates(prev, curr).uploadBytesPerSec)
    }

    @Test
    fun `negative delta from reset returns zero`() {
        val prev = TrafficSample(bytes = 1_000L, timeMillis = 0L)
        val curr = TrafficSample(bytes = 100L, timeMillis = 1_000L)
        assertEquals(0L, computeRates(prev, curr).uploadBytesPerSec)
    }

    @Test
    fun `large value does not overflow`() {
        val prev = TrafficSample(bytes = 0L, timeMillis = 0L)
        val curr = TrafficSample(bytes = 4_000_000_000L, timeMillis = 1_000L)
        assertEquals(4_000_000_000L, computeRates(prev, curr).uploadBytesPerSec)
    }

    @Test
    fun `sub-second elapsed scales proportionally`() {
        val prev = TrafficSample(bytes = 0L, timeMillis = 0L)
        val curr = TrafficSample(bytes = 200L, timeMillis = 200L)
        assertEquals(1_000L, computeRates(prev, curr).uploadBytesPerSec)
    }

    @Test
    fun `negative elapsed clamps to 1ms`() {
        val prev = TrafficSample(bytes = 0L, timeMillis = 1_000L)
        val curr = TrafficSample(bytes = 100L, timeMillis = 500L)
        assertEquals(100_000L, computeRates(prev, curr).uploadBytesPerSec)
    }
}
