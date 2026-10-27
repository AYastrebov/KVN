package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.VpnState

/** What the icon shows. Four shapes, told apart without colour — see `TrayIcons`. */
enum class IndicatorIcon { IDLE, CONNECTING, CONNECTED, ERROR }

/**
 * The StatusNotifierItem `Status`. Deliberately without `Passive`: Plasma
 * moves Passive items into the tray's overflow popup, and a disconnected VPN
 * with no visible icon is the gap the indicator exists to close. GNOME's
 * extension ignores the field, so Active everywhere costs nothing there.
 */
enum class SniStatus { Active, NeedsAttention }

enum class IndicatorAction { OPEN, CONNECT, DISCONNECT, UNINSTALL, QUIT }

/**
 * One menu row. [action] null is a separator. Ids are stable across states —
 * dbusmenu clients cache rows by id and only re-read the properties that
 * changed — and never 0, which is the dbusmenu root.
 */
data class MenuEntry(
    val id: Int,
    val label: String,
    val enabled: Boolean,
    val action: IndicatorAction?,
)

/** Everything a renderer needs; nothing in it knows about `VpnState`. */
data class IndicatorState(
    val icon: IndicatorIcon,
    val tooltip: String,
    val status: SniStatus,
    val menu: List<MenuEntry>,
)

/**
 * Labels, resolved by the caller. `Res.string` lookups suspend and want the
 * resource environment; keeping them out of here is what keeps
 * [indicatorStateFor] a pure function.
 */
data class IndicatorStrings(
    val open: String,
    val connect: String,
    val disconnect: String,
    val quit: String,
    /** Removing the system helper; see [IndicatorController]. */
    val uninstall: String,
    val tooltipDisconnected: String,
    val tooltipConnecting: (server: String) -> String,
    val tooltipConnected: (server: String) -> String,
    val tooltipError: String,
)

/** Stable dbusmenu ids. */
internal const val MENU_OPEN = 1
internal const val MENU_CONNECT = 2
internal const val MENU_DISCONNECT = 3
internal const val MENU_SEPARATOR = 4
internal const val MENU_QUIT = 5
internal const val MENU_UNINSTALL = 6

/** What the tooltip names when a session has no known server — the word is the same in all four locales. */
private const val UNKNOWN_SERVER = "VPN"

/**
 * [helperRemovable]: the app runs on the real daemon and has a bundled
 * `shoesd` to run `uninstall` with. Otherwise there is nothing to offer —
 * a development run, or the simulation after a missing or refused install.
 */
fun indicatorStateFor(
    state: VpnState,
    serverLabel: String?,
    strings: IndicatorStrings,
    helperRemovable: Boolean = false,
): IndicatorState {
    val server = serverLabel ?: UNKNOWN_SERVER
    val icon =
        when (state) {
            VpnState.Disconnected, VpnState.Disconnecting -> IndicatorIcon.IDLE
            VpnState.Connecting -> IndicatorIcon.CONNECTING
            is VpnState.Connected -> IndicatorIcon.CONNECTED
            is VpnState.Error -> IndicatorIcon.ERROR
        }
    val tooltip =
        when (state) {
            VpnState.Disconnected, VpnState.Disconnecting -> strings.tooltipDisconnected
            VpnState.Connecting -> strings.tooltipConnecting(server)
            is VpnState.Connected -> strings.tooltipConnected(server)
            is VpnState.Error -> strings.tooltipError
        }
    val canConnect = state is VpnState.Disconnected || state is VpnState.Error
    val canDisconnect = state is VpnState.Connecting || state is VpnState.Connected
    return IndicatorState(
        icon = icon,
        tooltip = tooltip,
        status = if (state is VpnState.Error) SniStatus.NeedsAttention else SniStatus.Active,
        menu =
            listOf(
                MenuEntry(MENU_OPEN, strings.open, enabled = true, action = IndicatorAction.OPEN),
                MenuEntry(MENU_CONNECT, strings.connect, enabled = canConnect, action = IndicatorAction.CONNECT),
                MenuEntry(
                    MENU_DISCONNECT,
                    strings.disconnect,
                    enabled = canDisconnect,
                    action = IndicatorAction.DISCONNECT,
                ),
                MenuEntry(MENU_SEPARATOR, "", enabled = false, action = null),
            ) +
                listOfNotNull(
                    // Not while a stop is still settling: the removal stops
                    // the tunnel itself, and two stops in flight are one too many.
                    MenuEntry(
                        MENU_UNINSTALL,
                        strings.uninstall,
                        enabled = state !is VpnState.Disconnecting,
                        action = IndicatorAction.UNINSTALL,
                    ).takeIf { helperRemovable },
                    MenuEntry(MENU_QUIT, strings.quit, enabled = true, action = IndicatorAction.QUIT),
                ),
    )
}
