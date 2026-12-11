package com.github.kvn.androidApp.tile

import android.service.quicksettings.Tile
import com.github.kvn.engine.VpnState
import com.github.kvn.notification.NotificationStrings

/** What the tile shows: one of [Tile]'s states, and the line under its label (API 29+). */
internal data class TileLook(
    val state: Int,
    val subtitle: String?,
)

/**
 * Connecting is already on, as the system's own tiles show it, so a tap
 * cancels it. Disconnecting can't be tapped: the service ignores a start
 * until the session has ended. Without [strings] the subtitle is null, and
 * Android writes its own On or Off there.
 */
internal fun tileLook(
    state: VpnState,
    strings: NotificationStrings?,
): TileLook =
    when (state) {
        VpnState.Connecting -> TileLook(Tile.STATE_ACTIVE, strings?.connecting)
        is VpnState.Connected -> TileLook(Tile.STATE_ACTIVE, strings?.connected)
        VpnState.Disconnecting -> TileLook(Tile.STATE_UNAVAILABLE, strings?.disconnecting)
        VpnState.Disconnected -> TileLook(Tile.STATE_INACTIVE, strings?.disconnected)
        is VpnState.Error -> TileLook(Tile.STATE_INACTIVE, strings?.error)
    }

/** What a tap on the tile does. */
internal enum class TileTap {
    CONNECT,
    DISCONNECT,

    /** Disconnect, once the user has unlocked the device. */
    UNLOCK_TO_DISCONNECT,
    NOTHING,
}

/**
 * Connecting works over the lock screen; disconnecting doesn't, or anyone
 * holding the phone could put its traffic back on the open network.
 */
internal fun tileTap(
    state: VpnState,
    locked: Boolean,
): TileTap =
    when (state) {
        VpnState.Connecting, is VpnState.Connected ->
            if (locked) TileTap.UNLOCK_TO_DISCONNECT else TileTap.DISCONNECT
        VpnState.Disconnecting -> TileTap.NOTHING
        VpnState.Disconnected, is VpnState.Error -> TileTap.CONNECT
    }
