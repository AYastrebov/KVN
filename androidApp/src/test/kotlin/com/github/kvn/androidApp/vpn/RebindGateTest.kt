package com.github.kvn.androidApp.vpn

import kotlin.test.Test
import kotlin.test.assertEquals

class RebindGateTest {
    private var rebinds = 0
    private val gate = RebindGate<String, String> { rebinds++ }

    /** Wi-Fi and cellular were there just before registering, as Android will replay them. */
    private fun registerOnWifiAndCell() = gate.reset(mapOf("wifi" to "wifi-v1", "cell" to "cell-v1"))

    /** What Android replays on registration: available, then link properties, for each network. */
    private fun replay() {
        gate.onAvailable("wifi")
        gate.onLinkChanged("wifi", "wifi-v1")
        gate.onAvailable("cell")
        gate.onLinkChanged("cell", "cell-v1")
    }

    @Test
    fun `the registration replay never rebinds`() {
        registerOnWifiAndCell()
        replay()
        gate.settle()
        assertEquals(0, rebinds)
    }

    /**
     * The selector took cellular, announced first, while shoes' socket
     * follows the system default, Wi-Fi. A change on Wi-Fi's link properties
     * means nothing to the selector, yet it is a real change: owed.
     */
    @Test
    fun `changed link properties on a backup network are owed`() {
        registerOnWifiAndCell()
        replay()
        gate.onLinkChanged("wifi", "wifi-v2")
        assertEquals(0, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
    }

    /** Its link properties may only arrive after the window: the announcement alone is owed. */
    @Test
    fun `a network the snapshot did not have is owed`() {
        registerOnWifiAndCell()
        replay()
        gate.onAvailable("ethernet")
        gate.settle()
        assertEquals(1, rebinds)
    }

    @Test
    fun `a lost network is owed`() {
        registerOnWifiAndCell()
        replay()
        gate.onLost("wifi")
        assertEquals(0, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
    }

    /**
     * Wi-Fi was there when the snapshot was taken, before the endpoint came
     * up, and was gone by registration: the replay announces only cellular,
     * and nothing reports the loss. A snapshot network not announced is owed.
     */
    @Test
    fun `a network lost before registration is owed`() {
        registerOnWifiAndCell()
        gate.onAvailable("cell")
        gate.onLinkChanged("cell", "cell-v1")
        assertEquals(0, rebinds)
        gate.settle()
        assertEquals(1, rebinds)
    }

    /** Lost after registration, so announced and then reported: owed once, not twice. */
    @Test
    fun `a network lost after registration is owed once`() {
        registerOnWifiAndCell()
        replay()
        gate.onLost("wifi")
        gate.settle()
        assertEquals(1, rebinds)
    }

    @Test
    fun `changes in the window are paid once when it closes`() {
        registerOnWifiAndCell()
        gate.onLinkChanged("wifi", "wifi-v2")
        gate.onLost("cell")
        gate.onAvailable("ethernet")
        gate.settle()
        assertEquals(1, rebinds)
        gate.settle()
        assertEquals(1, rebinds, "settling twice pays nothing twice")
    }

    @Test
    fun `after the window every callback rebinds`() {
        registerOnWifiAndCell()
        replay()
        gate.settle()
        replay()
        gate.onLost("cell")
        assertEquals(5, rebinds, "even a callback that repeats the snapshot")
    }

    @Test
    fun `a new registration holds the replay back again`() {
        registerOnWifiAndCell()
        replay()
        gate.settle()
        gate.onAvailable("wifi")
        assertEquals(1, rebinds)
        registerOnWifiAndCell()
        replay()
        gate.settle()
        assertEquals(1, rebinds)
    }

    /** A snapshot that could not be read leaves nothing to match: the replay rebinds once. */
    @Test
    fun `with no snapshot the replay is paid once`() {
        gate.reset(emptyMap())
        replay()
        gate.settle()
        assertEquals(1, rebinds)
    }
}
