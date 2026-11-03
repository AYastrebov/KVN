package com.github.kvn.desktopApp.tray

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.menu_help
import kvn.sharedui.generated.resources.tray_uninstall
import org.jetbrains.compose.resources.stringResource

/**
 * The window's menu bar: Help, then Uninstall KVN…, when [offered].
 *
 * A Help menu, because the macOS application menu takes no custom items
 * through any public JVM API. The tray covers a hidden window.
 */
@Composable
internal fun FrameWindowScope.HelpMenu(
    offered: Boolean,
    onUninstall: () -> Unit,
) {
    if (!offered) return
    MenuBar {
        Menu(stringResource(Res.string.menu_help)) {
            Item(stringResource(Res.string.tray_uninstall), onClick = onUninstall)
        }
    }
}
