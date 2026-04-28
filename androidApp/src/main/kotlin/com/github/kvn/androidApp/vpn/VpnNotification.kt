package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.VpnState

/**
 * Pure-function state → notification body text. Extracted from [VpnNotification.build]
 * so it stays unit-testable on plain JVM (no Android `Context` required).
 */
internal fun notificationText(state: VpnState, tag: String?): String = when (state) {
    VpnState.Connecting    -> "Connecting…"
    VpnState.Connected     -> if (tag.isNullOrBlank()) "Connected" else "Connected to $tag"
    VpnState.Disconnecting -> "Disconnecting…"
    VpnState.Disconnected  -> "Disconnected"
    is VpnState.Error      -> "Error: ${state.reason}"
}
