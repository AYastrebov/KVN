package com.github.kvn.androidApp.vpn

import kotlin.test.Test
import kotlin.test.assertEquals

class RebindGateTest {
    private var rebinds = 0
    private val gate = RebindGate { rebinds++ }

    /**
     * The sequence Android replays on registration, run through the real
     * selector: available and link properties for the active network, then a
     * backup. None of it may reach shoes.
     */
    @Test
    fun `the registration replay never rebinds`() {
        val selector =
            NetworkSelector<String>(
                onAdoptInitial = {},
                onSwitch = { _, _ -> gate.onRealChange() },
                onLost = {},
            )
        listOf<() -> Unit>(
            { selector.onAvailable("wifi") },
            { selector.onLinkChanged("wifi") },
            { selector.onAvailable("cell") },
            { selector.onLinkChanged("cell") },
        ).forEach { event ->
            gate.onCallback()
            event()
        }
        gate.settle()
        assertEquals(0, rebinds)
    }

    @Test
    fun `a real change during the window is paid once when it closes`() {
        gate.onCallback()
        gate.onRealChange()
        gate.onCallback()
        gate.onRealChange()
        assertEquals(0, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
        gate.settle()
        assertEquals(1, rebinds, "settling twice pays nothing twice")
    }

    @Test
    fun `after the window every callback rebinds`() {
        gate.settle()
        repeat(3) { gate.onCallback() }
        gate.onRealChange()
        assertEquals(3, rebinds, "a real change is no extra rebind once callbacks pass")
    }

    @Test
    fun `a new registration holds the replay back again`() {
        gate.settle()
        gate.onCallback()
        gate.reset()
        gate.onCallback()
        gate.onCallback()
        assertEquals(1, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
    }
}
