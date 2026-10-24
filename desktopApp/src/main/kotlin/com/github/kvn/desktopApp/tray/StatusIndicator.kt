package com.github.kvn.desktopApp.tray

/**
 * Something on the desktop that shows an [IndicatorState]: a
 * StatusNotifierItem on Linux, Compose's `Tray()` elsewhere. Both render the
 * same value, which is what keeps the three platforms one feature.
 */
interface StatusIndicator : AutoCloseable {
    fun update(state: IndicatorState)
}
