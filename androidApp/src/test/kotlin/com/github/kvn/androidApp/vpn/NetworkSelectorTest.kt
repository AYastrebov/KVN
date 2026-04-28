package com.github.kvn.androidApp.vpn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NetworkSelectorTest {

    private class Recorder {
        var initial: String? = null
        val switches = mutableListOf<Pair<String?, String>>()
        var lostNoFallback = 0
    }

    private fun selector(rec: Recorder) = NetworkSelector<String>(
        onAdoptInitial = { rec.initial = it },
        onSwitch = { oldId, newId -> rec.switches += oldId to newId },
        onLost = { rec.lostNoFallback++ },
    )

    @Test
    fun `first onAvailable adopts as initial without scheduling a switch`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")
        assertEquals("wifi", rec.initial)
        assertEquals(emptyList<Pair<String?, String>>(), rec.switches)
        assertEquals("wifi", s.activeNetwork)
    }

    @Test
    fun `second onAvailable while a current exists is a backup, no switch`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")
        s.onAvailable("cell")
        assertEquals(emptyList<Pair<String?, String>>(), rec.switches)
        assertEquals("wifi", s.activeNetwork)  // unchanged
    }

    @Test
    fun `losing the current network with a backup switches to the backup`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")
        s.onAvailable("cell")
        s.onLost("wifi")
        assertEquals(listOf<Pair<String?, String>>("wifi" to "cell"), rec.switches)
        assertEquals("cell", s.activeNetwork)
    }

    @Test
    fun `losing the only network reports lost, then next onAvailable triggers switch`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")
        s.onLost("wifi")
        assertEquals(1, rec.lostNoFallback)
        assertNull(s.activeNetwork)

        s.onAvailable("cell")
        assertEquals(listOf<Pair<String?, String>>(null to "cell"), rec.switches)
        assertEquals("cell", s.activeNetwork)
    }

    @Test
    fun `first onLinkChanged is initial baseline second triggers switch`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")

        s.onLinkChanged("wifi")  // initial baseline — no switch
        assertEquals(emptyList<Pair<String?, String>>(), rec.switches)

        s.onLinkChanged("wifi")  // genuine change
        assertEquals(listOf<Pair<String?, String>>("wifi" to "wifi"), rec.switches)
    }

    @Test
    fun `onLost for a non-current network is a no-op`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")
        s.onAvailable("cell")  // backup
        s.onLost("cell")       // we weren't using it
        assertEquals(emptyList<Pair<String?, String>>(), rec.switches)
        assertEquals(0, rec.lostNoFallback)
        assertEquals("wifi", s.activeNetwork)
    }

    @Test
    fun `reset clears all state`() {
        val rec = Recorder()
        val s = selector(rec)
        s.onAvailable("wifi")
        s.onAvailable("cell")
        s.onLinkChanged("wifi")
        s.reset()
        assertNull(s.activeNetwork)

        // After reset, we should treat the next onAvailable as initial again.
        rec.initial = null
        s.onAvailable("cell")
        assertEquals("cell", rec.initial)
    }
}
