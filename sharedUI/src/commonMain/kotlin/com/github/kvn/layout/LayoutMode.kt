package com.github.kvn.layout

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass

/** Whether the window is wide enough for the server list to sit beside the status pane. */
enum class WidthMode { Compact, Wide }

/** Whether the window is tall enough for the power button to sit above the status block. */
enum class HeightMode { Short, Regular }

/**
 * The two axes the screens lay out on. Derived from the window size class,
 * never from orientation, platform or device type: a tablet in portrait is
 * wide, a flip phone in landscape is a phone.
 */
data class LayoutMode(
    val width: WidthMode,
    val height: HeightMode,
)

/**
 * Material's medium breakpoints, collapsed to two values per axis: the app has
 * two layouts, not five. `Wide` is width >= 600 dp; `Short` is height < 480 dp.
 */
fun layoutModeFor(sizeClass: WindowSizeClass): LayoutMode =
    LayoutMode(
        width =
            if (sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)) {
                WidthMode.Wide
            } else {
                WidthMode.Compact
            },
        height =
            if (sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)) {
                HeightMode.Regular
            } else {
                HeightMode.Short
            },
    )

/** The current window's [LayoutMode]; recomposes when the window crosses a breakpoint. */
@Composable
fun rememberLayoutMode(): LayoutMode = layoutModeFor(currentWindowAdaptiveInfoV2().windowSizeClass)
