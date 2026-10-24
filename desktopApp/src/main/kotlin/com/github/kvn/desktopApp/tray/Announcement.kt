package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.VpnState

/** One desktop notification: a title and a body. */
data class Announcement(
    val title: String,
    val body: String,
)

/** Labels for [announcementFor], resolved by the caller for the reason [IndicatorStrings] gives. */
data class AnnouncementStrings(
    val connectedTitle: String,
    val connectedBody: (server: String) -> String,
    val disconnectedTitle: String,
    val disconnectedBody: String,
    val errorTitle: String,
    val adoptedTitle: String,
    val adoptedBody: (server: String) -> String,
)

private const val UNKNOWN_SERVER = "VPN"

/**
 * The notification for the step from [previous] to [current], or null when
 * the step is not worth one.
 *
 * Transitions, not states: a `Connected` replacing a `Connected` is the
 * counters ticking, and a `Disconnected` at startup is nothing happening.
 * A session this process brings up always passes through `Connecting`, so a
 * `Connected` that arrives from anything else — the first state seen, or the
 * controller's `Disconnected` before its adoption check answered — is one
 * the daemon was already running: adopted, not connected.
 */
fun announcementFor(
    previous: VpnState?,
    current: VpnState,
    serverLabel: String?,
    strings: AnnouncementStrings,
): Announcement? {
    val server = serverLabel ?: UNKNOWN_SERVER
    return when {
        current is VpnState.Connected && previous is VpnState.Connecting ->
            Announcement(strings.connectedTitle, strings.connectedBody(server))
        current is VpnState.Connected && previous !is VpnState.Connected ->
            Announcement(strings.adoptedTitle, strings.adoptedBody(server))
        // Disconnecting is a state the collector may never see: a StateFlow
        // conflates, and a fast stop replaces it with Disconnected before the
        // collector wakes. Connected → Disconnected is the same stop, observed late.
        current is VpnState.Disconnected && (previous is VpnState.Disconnecting || previous is VpnState.Connected) ->
            Announcement(strings.disconnectedTitle, strings.disconnectedBody)
        current is VpnState.Error && previous !is VpnState.Error ->
            Announcement(strings.errorTitle, current.reason)
        else -> null
    }
}
