package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.ResolverRefusal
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
    /** A refused IPv6 resolver in the user's language; null shows the controller's English. */
    val refusalBody: ((ResolverRefusal) -> String)? = null,
)

private const val UNKNOWN_SERVER = "VPN"

/**
 * The notification for the step from [previous] to [current], or null when
 * the step is not worth one.
 *
 * Transitions, not states: a `Connected` replacing a `Connected` is the
 * counters ticking, and a `Disconnected` at startup is nothing happening.
 * Whether a new `Connected` is a session this process started or one found
 * already running is [adopted], which the VPN controller states outright;
 * the states alone cannot say, because a conflated StateFlow may skip the
 * `Connecting` step a session of our own passes through.
 */
fun announcementFor(
    previous: VpnState?,
    current: VpnState,
    serverLabel: String?,
    strings: AnnouncementStrings,
    adopted: Boolean = false,
): Announcement? {
    val server = serverLabel ?: UNKNOWN_SERVER
    return when {
        current is VpnState.Connected && previous !is VpnState.Connected ->
            if (adopted) {
                Announcement(strings.adoptedTitle, strings.adoptedBody(server))
            } else {
                Announcement(strings.connectedTitle, strings.connectedBody(server))
            }
        // Disconnecting is a state the collector may never see: a StateFlow
        // conflates, and a fast stop replaces it with Disconnected before the
        // collector wakes. Connected → Disconnected is the same stop, observed late.
        current is VpnState.Disconnected && (previous is VpnState.Disconnecting || previous is VpnState.Connected) ->
            Announcement(strings.disconnectedTitle, strings.disconnectedBody)
        current is VpnState.Error && previous !is VpnState.Error ->
            Announcement(strings.errorTitle, current.refusal?.let { strings.refusalBody?.invoke(it) } ?: current.reason)
        else -> null
    }
}
