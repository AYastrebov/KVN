package com.github.kvn.notification

import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.StartFailure
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.app_name
import kvn.sharedui.generated.resources.connected
import kvn.sharedui.generated.resources.connecting
import kvn.sharedui.generated.resources.disconnected
import kvn.sharedui.generated.resources.disconnecting
import kvn.sharedui.generated.resources.error
import kvn.sharedui.generated.resources.notification_channel_description
import kvn.sharedui.generated.resources.notification_channel_name
import kvn.sharedui.generated.resources.notification_disconnect
import kvn.sharedui.generated.resources.notification_establishing
import kvn.sharedui.generated.resources.notification_tearing_down
import kvn.sharedui.generated.resources.resolver_refused_peer
import kvn.sharedui.generated.resources.resolver_refused_platform
import kvn.sharedui.generated.resources.start_failure_no_server
import kvn.sharedui.generated.resources.start_failure_no_vpn_consent
import org.jetbrains.compose.resources.getString

/**
 * Localized string bundle for Android VPN notifications.
 * Preloaded once via [loadNotificationStrings] at service start.
 */
data class NotificationStrings(
    val connecting: String,
    val connected: String,
    val disconnecting: String,
    val appName: String,
    val error: String,
    val establishing: String,
    val tearingDown: String,
    val disconnected: String,
    val disconnect: String,
    val channelName: String,
    val channelDescription: String,
    /** `%1$s` patterns for a refused IPv6 resolver, by reason; null falls back to the controller's English. */
    val refusedPlatform: String? = null,
    val refusedPeer: String? = null,
    /** A system start's failures, by kind; null falls back to the service's English. */
    val noServer: String? = null,
    val noVpnConsent: String? = null,
) {
    /** The refusal in the user's language, or null when this bundle has no pattern for it. */
    fun refusal(refusal: ResolverRefusal): String? {
        val pattern =
            when (refusal.reason) {
                ResolverRefusal.Reason.PLATFORM_DROPS_IPV6 -> refusedPlatform
                ResolverRefusal.Reason.PEER_HAS_NO_IPV6 -> refusedPeer
            }
        return pattern?.format(refusal.resolver)
    }

    /** The start failure in the user's language, or null when this bundle has no text for it. */
    fun startFailure(failure: StartFailure): String? =
        when (failure) {
            StartFailure.NO_SERVER -> noServer
            StartFailure.NO_VPN_CONSENT -> noVpnConsent
            // None of these reaches the Android service
            StartFailure.VPN_CONSENT_DENIED, StartFailure.NO_HELPER, StartFailure.HELPER_LOST -> null
        }
}

/**
 * Preload all notification strings from Compose Multiplatform resources.
 * Must be called inside a coroutine (suspend function).
 *
 * Lives in sharedUI/androidMain because it needs access to the internal
 * `Res` class. The androidApp module calls this through the public API.
 */
suspend fun loadNotificationStrings(): NotificationStrings =
    NotificationStrings(
        connecting = getString(Res.string.connecting),
        connected = getString(Res.string.connected),
        disconnecting = getString(Res.string.disconnecting),
        appName = getString(Res.string.app_name),
        error = getString(Res.string.error),
        establishing = getString(Res.string.notification_establishing),
        tearingDown = getString(Res.string.notification_tearing_down),
        disconnected = getString(Res.string.disconnected),
        disconnect = getString(Res.string.notification_disconnect),
        channelName = getString(Res.string.notification_channel_name),
        channelDescription = getString(Res.string.notification_channel_description),
        refusedPlatform = getString(Res.string.resolver_refused_platform),
        refusedPeer = getString(Res.string.resolver_refused_peer),
        noServer = getString(Res.string.start_failure_no_server),
        noVpnConsent = getString(Res.string.start_failure_no_vpn_consent),
    )
