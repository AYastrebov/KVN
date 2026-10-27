package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.VpnState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal val testStrings =
    IndicatorStrings(
        open = "Open",
        connect = "Connect",
        disconnect = "Disconnect",
        quit = "Quit",
        uninstall = "Remove system helper",
        tooltipDisconnected = "not connected",
        tooltipConnecting = { "connecting to $it" },
        tooltipConnected = { "connected to $it" },
        tooltipError = "error",
    )

class IndicatorStateTest {
    private fun stateFor(
        state: VpnState,
        label: String? = "srv",
    ) = indicatorStateFor(state, label, testStrings)

    private fun IndicatorState.entry(id: Int) = menu.single { it.id == id }

    @Test
    fun theRemoveEntrySitsAboveQuitOnlyWhenTheHelperIsRemovable() {
        assertFalse(stateFor(VpnState.Disconnected).menu.any { it.id == MENU_UNINSTALL })
        val menu = indicatorStateFor(VpnState.Disconnected, "srv", testStrings, helperRemovable = true).menu
        assertEquals(listOf(MENU_UNINSTALL, MENU_QUIT), menu.takeLast(2).map { it.id })
        assertTrue(menu.single { it.id == MENU_UNINSTALL }.enabled)
    }

    /** The removal stops the tunnel itself; it does not start while another stop is still settling. */
    @Test
    fun theRemoveEntryWaitsOutAStopInFlight() {
        val removable = { state: VpnState -> indicatorStateFor(state, "srv", testStrings, helperRemovable = true) }
        assertFalse(removable(VpnState.Disconnecting).entry(MENU_UNINSTALL).enabled)
        assertTrue(removable(VpnState.Connected()).entry(MENU_UNINSTALL).enabled)
    }

    @Test
    fun disconnectedIsIdleActiveAndOffersConnect() {
        val s = stateFor(VpnState.Disconnected)
        assertEquals(IndicatorIcon.IDLE, s.icon)
        assertEquals(SniStatus.Active, s.status)
        assertEquals("not connected", s.tooltip)
        assertTrue(s.entry(MENU_CONNECT).enabled)
        assertFalse(s.entry(MENU_DISCONNECT).enabled)
    }

    @Test
    fun connectingOffersDisconnectOnly() {
        val s = stateFor(VpnState.Connecting)
        assertEquals(IndicatorIcon.CONNECTING, s.icon)
        assertEquals(SniStatus.Active, s.status)
        assertEquals("connecting to srv", s.tooltip)
        assertFalse(s.entry(MENU_CONNECT).enabled)
        assertTrue(s.entry(MENU_DISCONNECT).enabled)
    }

    @Test
    fun connectedIsTheFilledIconWithTheServerInTheTooltip() {
        val s = stateFor(VpnState.Connected(uploadBytes = 1, downloadBytes = 2))
        assertEquals(IndicatorIcon.CONNECTED, s.icon)
        assertEquals(SniStatus.Active, s.status)
        assertEquals("connected to srv", s.tooltip)
        assertTrue(s.entry(MENU_DISCONNECT).enabled)
    }

    @Test
    fun errorNeedsAttentionAndOffersConnectAgain() {
        val s = stateFor(VpnState.Error("boom"))
        assertEquals(IndicatorIcon.ERROR, s.icon)
        assertEquals(SniStatus.NeedsAttention, s.status)
        assertEquals("error", s.tooltip)
        assertTrue(s.entry(MENU_CONNECT).enabled)
        assertFalse(s.entry(MENU_DISCONNECT).enabled)
    }

    @Test
    fun disconnectingOffersNeither() {
        val s = stateFor(VpnState.Disconnecting)
        assertFalse(s.entry(MENU_CONNECT).enabled)
        assertFalse(s.entry(MENU_DISCONNECT).enabled)
    }

    @Test
    fun noStateIsPassive() {
        val every =
            listOf(
                VpnState.Disconnected,
                VpnState.Connecting,
                VpnState.Connected(),
                VpnState.Disconnecting,
                VpnState.Error("x"),
            )
        every.forEach { assertTrue(stateFor(it).status in setOf(SniStatus.Active, SniStatus.NeedsAttention), "$it") }
    }

    @Test
    fun menuIdsAreStableAcrossStatesAndNeverTheDbusmenuRoot() {
        val ids = stateFor(VpnState.Disconnected).menu.map { it.id }
        assertEquals(ids, stateFor(VpnState.Connected()).menu.map { it.id })
        assertEquals(listOf(MENU_OPEN, MENU_CONNECT, MENU_DISCONNECT, MENU_SEPARATOR, MENU_QUIT), ids)
        assertFalse(0 in ids)
        assertEquals(null, stateFor(VpnState.Disconnected).entry(MENU_SEPARATOR).action)
    }

    @Test
    fun aMissingServerLabelStillYieldsATooltip() {
        assertEquals("connected to VPN", stateFor(VpnState.Connected(), label = null).tooltip)
    }
}
