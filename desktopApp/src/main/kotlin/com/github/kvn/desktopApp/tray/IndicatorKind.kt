package com.github.kvn.desktopApp.tray

/** Which renderer the host gets, decided once at startup. */
enum class IndicatorKind { SNI, AWT, NONE }

/**
 * By capability, never by `os.name` — the same rule `DaemonChannel` follows
 * for transports, and what keeps `selectEngine` the only OS-name branch.
 *
 * SNI first: on Plasma both would work, and the AWT icon would appear a
 * second time through `xembedsniproxy`. `sniWatcherPresent` is false
 * wherever there is no session bus to ask, which is how macOS and Windows
 * land on AWT without being named.
 */
fun selectIndicatorKind(
    sniWatcherPresent: Boolean,
    awtTraySupported: Boolean,
): IndicatorKind =
    when {
        sniWatcherPresent -> IndicatorKind.SNI
        awtTraySupported -> IndicatorKind.AWT
        else -> IndicatorKind.NONE
    }
