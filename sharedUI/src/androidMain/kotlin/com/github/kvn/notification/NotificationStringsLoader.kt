package com.github.kvn.notification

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
)

/**
 * Preload all notification strings from Compose Multiplatform resources.
 * Must be called inside a coroutine (suspend function).
 *
 * Lives in sharedUI/androidMain because it needs access to the internal
 * `Res` class. The androidApp module calls this through the public API.
 */
suspend fun loadNotificationStrings(): NotificationStrings = NotificationStrings(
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
)
