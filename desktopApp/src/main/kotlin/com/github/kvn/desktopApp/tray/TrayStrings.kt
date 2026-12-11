package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.ResolverRefusal
import com.github.kvn.engine.StartFailure
import com.github.kvn.vpn.resource
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.helper_outdated
import kvn.sharedui.generated.resources.notify_adopted_body
import kvn.sharedui.generated.resources.notify_adopted_title
import kvn.sharedui.generated.resources.notify_connected_body
import kvn.sharedui.generated.resources.notify_connected_title
import kvn.sharedui.generated.resources.notify_disconnected_body
import kvn.sharedui.generated.resources.notify_disconnected_title
import kvn.sharedui.generated.resources.notify_error_title
import kvn.sharedui.generated.resources.quit_body_connected
import kvn.sharedui.generated.resources.quit_body_uncertain
import kvn.sharedui.generated.resources.quit_cancel
import kvn.sharedui.generated.resources.quit_disconnect_and_quit
import kvn.sharedui.generated.resources.quit_keep_tunnel
import kvn.sharedui.generated.resources.quit_title
import kvn.sharedui.generated.resources.resolver_refused_peer
import kvn.sharedui.generated.resources.resolver_refused_platform
import kvn.sharedui.generated.resources.tray_connect
import kvn.sharedui.generated.resources.tray_disconnect
import kvn.sharedui.generated.resources.tray_open
import kvn.sharedui.generated.resources.tray_quit
import kvn.sharedui.generated.resources.tray_tooltip_connected
import kvn.sharedui.generated.resources.tray_tooltip_connecting
import kvn.sharedui.generated.resources.tray_tooltip_disconnected
import kvn.sharedui.generated.resources.tray_tooltip_error
import kvn.sharedui.generated.resources.tray_uninstall
import kvn.sharedui.generated.resources.uninstall_body
import kvn.sharedui.generated.resources.uninstall_body_no_helper
import kvn.sharedui.generated.resources.uninstall_confirm
import kvn.sharedui.generated.resources.uninstall_data_failed
import kvn.sharedui.generated.resources.uninstall_disconnect_first
import kvn.sharedui.generated.resources.uninstall_done
import kvn.sharedui.generated.resources.uninstall_failed
import kvn.sharedui.generated.resources.uninstall_keep_data
import kvn.sharedui.generated.resources.uninstall_routes_warning
import kvn.sharedui.generated.resources.uninstall_title
import kvn.sharedui.generated.resources.uninstall_trash_manually
import kvn.sharedui.generated.resources.uninstall_trash_manually_no_helper
import org.jetbrains.compose.resources.getString

/** The indicator's words, resolved once at startup from the shared four-locale resources. */
class TrayStrings(
    val indicator: IndicatorStrings,
    val announcements: AnnouncementStrings,
    val quit: QuitStrings,
    val uninstall: UninstallStrings,
)

/**
 * Loads every string the indicator shows. The ones with a `%1$s` are kept
 * as patterns and formatted when the server name is known, which keeps
 * [indicatorStateFor] and [announcementFor] free of suspending calls.
 */
@Suppress("RedundantSuspendModifier") // false positive: getString suspends; the rule does not credit it
internal suspend fun loadTrayStrings(): TrayStrings {
    val connecting = getString(Res.string.tray_tooltip_connecting)
    val connected = getString(Res.string.tray_tooltip_connected)
    val connectedBody = getString(Res.string.notify_connected_body)
    val adoptedBody = getString(Res.string.notify_adopted_body)
    val refusedPlatform = getString(Res.string.resolver_refused_platform)
    val refusedPeer = getString(Res.string.resolver_refused_peer)
    val helperOutdated = getString(Res.string.helper_outdated)
    val startFailures = StartFailure.entries.associateWith { getString(it.resource()) }
    return TrayStrings(
        indicator =
            IndicatorStrings(
                open = getString(Res.string.tray_open),
                connect = getString(Res.string.tray_connect),
                disconnect = getString(Res.string.tray_disconnect),
                quit = getString(Res.string.tray_quit),
                uninstall = getString(Res.string.tray_uninstall),
                tooltipDisconnected = getString(Res.string.tray_tooltip_disconnected),
                tooltipConnecting = { connecting.format(it) },
                tooltipConnected = { connected.format(it) },
                tooltipError = getString(Res.string.tray_tooltip_error),
            ),
        announcements =
            AnnouncementStrings(
                connectedTitle = getString(Res.string.notify_connected_title),
                connectedBody = { connectedBody.format(it) },
                disconnectedTitle = getString(Res.string.notify_disconnected_title),
                disconnectedBody = getString(Res.string.notify_disconnected_body),
                errorTitle = getString(Res.string.notify_error_title),
                adoptedTitle = getString(Res.string.notify_adopted_title),
                adoptedBody = { adoptedBody.format(it) },
                refusalBody = { refusal ->
                    when (refusal.reason) {
                        ResolverRefusal.Reason.PLATFORM_DROPS_IPV6 -> refusedPlatform
                        ResolverRefusal.Reason.PEER_HAS_NO_IPV6 -> refusedPeer
                    }.format(refusal.resolver)
                },
                startFailureBody = startFailures::getValue,
                outdatedHelperBody = { helperOutdated.format(it.engineVersion, it.minimum) },
            ),
        quit =
            QuitStrings(
                title = getString(Res.string.quit_title),
                body = getString(Res.string.quit_body_connected),
                bodyUncertain = getString(Res.string.quit_body_uncertain),
                disconnectAndQuit = getString(Res.string.quit_disconnect_and_quit),
                keepTunnel = getString(Res.string.quit_keep_tunnel),
                cancel = getString(Res.string.quit_cancel),
            ),
        uninstall = loadUninstallStrings(),
    )
}

@Suppress("RedundantSuspendModifier") // false positive: getString suspends; the rule does not credit it
private suspend fun loadUninstallStrings() =
    UninstallStrings(
        title = getString(Res.string.uninstall_title),
        body = getString(Res.string.uninstall_body),
        bodyNoHelper = getString(Res.string.uninstall_body_no_helper),
        disconnectFirst = getString(Res.string.uninstall_disconnect_first),
        keepData = getString(Res.string.uninstall_keep_data),
        confirm = getString(Res.string.uninstall_confirm),
        cancel = getString(Res.string.quit_cancel),
        done = getString(Res.string.uninstall_done),
        trashManually = getString(Res.string.uninstall_trash_manually),
        trashManuallyNoHelper = getString(Res.string.uninstall_trash_manually_no_helper),
        failed = getString(Res.string.uninstall_failed),
        dataFailed = getString(Res.string.uninstall_data_failed),
        routesWarning = getString(Res.string.uninstall_routes_warning),
    )
