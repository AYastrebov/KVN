package com.github.kvn.screen

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.kvn.component.statusPaneMinWidth
import com.github.kvn.layout.LayoutMode
import com.github.kvn.layout.WidthMode

/**
 * The server pane's width at wide widths. 420 dp is what its header needs to
 * fit the title beside four icon buttons, and what a row needs before the
 * server name wraps mid-word.
 */
private val WIDE_PANE_WIDTH = 420.dp

/** The narrowest pane still worth splitting the window for. */
private val WIDE_PANE_MIN_WIDTH = 280.dp

/**
 * Whether [contentWidth] — the window inside its insets — can host the two-pane
 * layout: the status pane's minimum at this height, plus a pane worth having.
 *
 * A wide window is not on its own enough. The short arrangement seats the
 * read-out *beside* the power button, so the status pane needs some 450 dp
 * there, and a small phone in landscape has nothing left over; those windows
 * keep the node bar and the sheet instead of a pane that starves the read-out.
 *
 * [fontScale] enters because the read-out's minimum is sp-sized content: a
 * landscape phone that splits comfortably at scale 1.0 has to give the split up
 * at 2.0, where the same column wraps the tunnel ping one glyph per line.
 */
internal fun fitsTwoPane(
    contentWidth: Dp,
    mode: LayoutMode,
    fontScale: Float,
): Boolean =
    mode.width == WidthMode.Wide &&
        contentWidth >= statusPaneMinWidth(mode.height, fontScale) + WIDE_PANE_MIN_WIDTH

/**
 * What the server pane takes out of [contentWidth]: its full width where there
 * is room, and otherwise whatever the status pane does not need.
 *
 * Component-relative rather than keyed off the window size class — a plain
 * fraction gave a 700 dp foldable a 350 dp pane, narrow enough to wrap server
 * names mid-word. Only meaningful where [fitsTwoPane] holds.
 */
internal fun serverPaneWidth(
    contentWidth: Dp,
    mode: LayoutMode,
    fontScale: Float,
): Dp = minOf(WIDE_PANE_WIDTH, contentWidth - statusPaneMinWidth(mode.height, fontScale))

/** The window insets' left and right, so a width check measures what a pane can actually use. */
@Composable
internal fun horizontalInsets(): Dp {
    val insets = WindowInsets.safeDrawing
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    return with(density) {
        (insets.getLeft(density, direction) + insets.getRight(density, direction)).toDp()
    }
}
