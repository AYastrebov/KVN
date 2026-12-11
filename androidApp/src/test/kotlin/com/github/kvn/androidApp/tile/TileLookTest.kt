package com.github.kvn.androidApp.tile

import android.service.quicksettings.Tile
import com.github.kvn.engine.VpnState
import com.github.kvn.notification.NotificationStrings
import kotlin.test.Test
import kotlin.test.assertEquals

class TileLookTest {
    private val strings =
        NotificationStrings(
            connecting = "connecting",
            connected = "connected",
            disconnecting = "disconnecting",
            appName = "",
            error = "error",
            establishing = "",
            tearingDown = "",
            disconnected = "disconnected",
            disconnect = "",
            channelName = "",
            channelDescription = "",
        )

    @Test
    fun `the tile is on from the start of a connect`() {
        assertEquals(TileLook(Tile.STATE_ACTIVE, "connecting"), tileLook(VpnState.Connecting, strings))
        assertEquals(TileLook(Tile.STATE_ACTIVE, "connected"), tileLook(VpnState.Connected(), strings))
    }

    @Test
    fun `the tile is off when disconnected and after an error`() {
        assertEquals(TileLook(Tile.STATE_INACTIVE, "disconnected"), tileLook(VpnState.Disconnected, strings))
        assertEquals(TileLook(Tile.STATE_INACTIVE, "error"), tileLook(VpnState.Error("boom"), strings))
    }

    @Test
    fun `the tile can't be tapped while disconnecting`() {
        assertEquals(TileLook(Tile.STATE_UNAVAILABLE, "disconnecting"), tileLook(VpnState.Disconnecting, strings))
        assertEquals(TileTap.NOTHING, tileTap(VpnState.Disconnecting, locked = false))
    }

    @Test
    fun `no subtitle until the strings are loaded`() =
        assertEquals(TileLook(Tile.STATE_ACTIVE, null), tileLook(VpnState.Connected(), strings = null))

    @Test
    fun `a tap connects when nothing runs and the lock screen doesn't matter`() {
        for (locked in listOf(false, true)) {
            assertEquals(TileTap.CONNECT, tileTap(VpnState.Disconnected, locked))
            assertEquals(TileTap.CONNECT, tileTap(VpnState.Error("boom"), locked))
        }
    }

    @Test
    fun `a tap disconnects a session and cancels a connect`() {
        assertEquals(TileTap.DISCONNECT, tileTap(VpnState.Connected(), locked = false))
        assertEquals(TileTap.DISCONNECT, tileTap(VpnState.Connecting, locked = false))
    }

    @Test
    fun `disconnecting over the lock screen asks for an unlock`() {
        assertEquals(TileTap.UNLOCK_TO_DISCONNECT, tileTap(VpnState.Connected(), locked = true))
        assertEquals(TileTap.UNLOCK_TO_DISCONNECT, tileTap(VpnState.Connecting, locked = true))
    }
}
