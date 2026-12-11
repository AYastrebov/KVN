package com.github.kvn.androidApp.tile

import android.app.StatusBarManager
import com.github.kvn.engine.VpnState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TileOfferTest {
    @Test
    fun `the tile is offered at the first connect`() =
        assertTrue(shouldOfferTile(VpnState.Connected(), offered = false))

    @Test
    fun `the tile is offered once`() = assertFalse(shouldOfferTile(VpnState.Connected(), offered = true))

    @Test
    fun `the tile is not offered before a connect`() {
        for (state in listOf(VpnState.Disconnected, VpnState.Connecting, VpnState.Disconnecting, VpnState.Error("x"))) {
            assertFalse(shouldOfferTile(state, offered = false), "$state")
        }
    }

    @Test
    fun `an answer or a dismissal settles the offer`() {
        assertTrue(tileOfferSettled(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED))
        assertTrue(tileOfferSettled(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED))
        assertTrue(tileOfferSettled(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED))
        assertTrue(tileOfferSettled(DIALOG_DISMISSED))
    }

    @Test
    fun `an error leaves the offer for the next connect`() {
        assertFalse(tileOfferSettled(StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND))
        assertFalse(tileOfferSettled(StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS))
    }

    private companion object {
        /** `StatusBarManager.TILE_ADD_REQUEST_RESULT_DIALOG_DISMISSED`, hidden from apps. */
        const val DIALOG_DISMISSED = 3
    }
}
