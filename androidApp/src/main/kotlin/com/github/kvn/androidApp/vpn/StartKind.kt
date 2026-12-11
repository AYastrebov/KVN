package com.github.kvn.androidApp.vpn

import com.github.kvn.engine.StartFailure
import com.github.kvn.engine.decodeDnsChoice
import com.github.kvn.session.StartTarget
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.dnsChoice
import com.github.kvn.viewmodel.selectedConfig

/** What an `onStartCommand` asks of [KVNVpnService]. */
sealed interface StartKind {
    /** The app's Connect, with what to connect to. */
    data class User(
        val session: StartTarget.Session,
    ) : StartKind

    /**
     * The Quick Settings tile's Connect: the saved server, found the way a
     * system start finds it, because the tile has no link to send.
     */
    data object Saved : StartKind

    /** The app's Disconnect: the in-app button, the notification's action or the tile. */
    data object Stop : StartKind

    /**
     * A start Android made without the app: the always-on VPN, at boot or
     * whenever it decides to, with the action `android.net.VpnService`, and
     * the restart of a sticky service whose process died, with no intent at
     * all. Android's VPN guide gives neither a mark of its own; it says to
     * flag the app's starts and take the rest as the system's. Android
     * seldom makes the restart (`docs/architecture/android.md`).
     */
    data object System : StartKind
}

/**
 * The kind of a start from its intent's parts, plain values so that it
 * tests without Android: the app's flagged START, START_SAVED or STOP is the app's, and
 * anything else — an unflagged intent whatever its action, or none — is
 * the system's.
 */
fun startKind(
    action: String?,
    fromApp: Boolean,
    link: String?,
    dnsProvider: String?,
    dnsCustom: String?,
): StartKind =
    when {
        !fromApp -> StartKind.System
        action == KVNVpnService.ACTION_START ->
            StartKind.User(StartTarget.Session(link.orEmpty(), decodeDnsChoice(dnsProvider, dnsCustom)))
        action == KVNVpnService.ACTION_START_SAVED -> StartKind.Saved
        action == KVNVpnService.ACTION_STOP -> StartKind.Stop
        else -> StartKind.System
    }

/**
 * What a system start or the tile connects to: the selected server, else the first,
 * with the saved DNS choice — the same readers the view model and the
 * desktop tray use — or [StartFailure.NO_SERVER] when there is none.
 */
fun ConfigSnapshot.systemStartTarget(): StartTarget =
    selectedConfig()?.let { StartTarget.Session(it.shareLink, dnsChoice()) }
        ?: StartTarget.Refused(StartFailure.NO_SERVER)
