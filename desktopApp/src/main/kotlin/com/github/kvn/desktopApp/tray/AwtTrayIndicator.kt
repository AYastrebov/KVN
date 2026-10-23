package com.github.kvn.desktopApp.tray

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.TrayState

/**
 * The second renderer of an [IndicatorState]: Compose's `Tray()`, which is
 * AWT's tray underneath — an `NSStatusItem` on macOS, the notification area
 * on Windows, and on Linux the XEmbed tray Plasma still bridges. The menu
 * is the same list of rows the StatusNotifierItem serves; the icon action
 * (double click on Windows, right click on macOS) opens the window.
 */
@Composable
fun ApplicationScope.AwtTrayIndicator(
    state: IndicatorState,
    trayState: TrayState,
    onAction: (IndicatorAction) -> Unit,
) {
    Tray(
        state = trayState,
        icon = TrayIcons.painter(state.icon),
        tooltip = state.tooltip,
        onAction = { onAction(IndicatorAction.OPEN) },
        menu = {
            state.menu.forEach { entry ->
                val action = entry.action
                if (action == null) {
                    Separator()
                } else {
                    Item(entry.label, enabled = entry.enabled, onClick = { onAction(action) })
                }
            }
        },
    )
}

/**
 * Notifications through the AWT tray. macOS shows them only from a packaged
 * app, so a `:desktopApp:run` sees none there; Windows shows them as toasts.
 */
class TrayNotifier(
    private val trayState: TrayState,
) : Notifier {
    override fun notify(announcement: Announcement) {
        trayState.sendNotification(Notification(announcement.title, announcement.body, Notification.Type.Info))
    }
}
