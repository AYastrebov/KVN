package com.github.kvn.androidApp.vpn

import kotlin.test.Test
import kotlin.test.assertEquals

class RebindGateTest {
    private var rebinds = 0
    private val gate = RebindGate<String, String> { rebinds++ }

    /** Wi-Fi and cellular were there just before registering, as Android will replay them. */
    private fun registerOnWifiAndCell() =
        gate.reset(mapOf("wifi" to Seen("wifi-v1", validated = true), "cell" to Seen("cell-v1", validated = true)))

    /** What Android replays on registration: available, capabilities, link properties, for each network. */
    private fun replay() {
        gate.onAvailable("wifi")
        gate.onValidation("wifi", isValidated = true)
        gate.onLinkChanged("wifi", "wifi-v1")
        gate.onAvailable("cell")
        gate.onValidation("cell", isValidated = true)
        gate.onLinkChanged("cell", "cell-v1")
    }

    @Test
    fun `the registration replay never rebinds`() {
        registerOnWifiAndCell()
        replay()
        gate.settle(gate.window())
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
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    /**
     * Wi-Fi lost validation between the snapshot and registration, so the
     * system default moved to cellular, the socket with it, while both
     * networks and their link properties stayed as they were: owed.
     */
    @Test
    fun `a network that lost validation before the replay is owed`() {
        registerOnWifiAndCell()
        gate.onAvailable("wifi")
        gate.onValidation("wifi", isValidated = false)
        gate.onLinkChanged("wifi", "wifi-v1")
        gate.onAvailable("cell")
        gate.onValidation("cell", isValidated = true)
        gate.onLinkChanged("cell", "cell-v1")
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    @Test
    fun `a network validated since the snapshot is owed`() {
        gate.reset(mapOf("wifi" to Seen("wifi-v1", validated = false)))
        gate.onAvailable("wifi")
        gate.onValidation("wifi", isValidated = true)
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    /** Validation was never a rebind outside the window, and still is not. */
    @Test
    fun `after the window a validation change passes unseen`() {
        registerOnWifiAndCell()
        replay()
        gate.settle(gate.window())
        gate.onValidation("wifi", isValidated = false)
        assertEquals(0, rebinds)
    }

    /** Its link properties may only arrive after the window: the announcement alone is owed. */
    @Test
    fun `a network the snapshot did not have is owed`() {
        registerOnWifiAndCell()
        replay()
        gate.onAvailable("ethernet")
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    @Test
    fun `a lost network is owed`() {
        registerOnWifiAndCell()
        replay()
        gate.onLost("wifi")
        assertEquals(0, rebinds)
        gate.settle(gate.window())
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
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    /** Lost after registration, so announced and then reported: owed once, not twice. */
    @Test
    fun `a network lost after registration is owed once`() {
        registerOnWifiAndCell()
        replay()
        gate.onLost("wifi")
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    @Test
    fun `changes in the window are paid once when it closes`() {
        registerOnWifiAndCell()
        gate.onLinkChanged("wifi", "wifi-v2")
        gate.onLost("cell")
        gate.onAvailable("ethernet")
        gate.settle(gate.window())
        assertEquals(1, rebinds)
        gate.settle(gate.window())
        assertEquals(1, rebinds, "settling twice pays nothing twice")
    }

    @Test
    fun `after the window every callback rebinds`() {
        registerOnWifiAndCell()
        replay()
        gate.settle(gate.window())
        replay()
        gate.onLost("cell")
        assertEquals(5, rebinds, "even a callback that repeats the snapshot, validation aside")
    }

    @Test
    fun `a new registration holds the replay back again`() {
        registerOnWifiAndCell()
        replay()
        gate.settle(gate.window())
        gate.onAvailable("wifi")
        assertEquals(1, rebinds)
        registerOnWifiAndCell()
        replay()
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }

    /**
     * The previous session's timer, past its delay when stop() cancelled it,
     * settles after the next session's reset: that window stays open, and
     * the new replay is still held back.
     */
    @Test
    fun `a stale timer cannot close the next window`() {
        registerOnWifiAndCell()
        val stale = gate.window()
        registerOnWifiAndCell()
        gate.settle(stale)
        replay()
        assertEquals(0, rebinds)
        gate.settle(gate.window())
        assertEquals(0, rebinds)
    }

    /** A snapshot that could not be read leaves nothing to match: the replay rebinds once. */
    @Test
    fun `with no snapshot the replay is paid once`() {
        gate.reset(emptyMap())
        replay()
        gate.settle(gate.window())
        assertEquals(1, rebinds)
    }
}
