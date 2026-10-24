package com.github.kvn.desktopApp.tray

import kotlin.test.Test
import kotlin.test.assertEquals

class IndicatorKindTest {
    @Test
    fun aWatcherWinsEvenWhereAwtWouldWork() {
        assertEquals(IndicatorKind.SNI, selectIndicatorKind(sniWatcherPresent = true, awtTraySupported = true))
        assertEquals(IndicatorKind.SNI, selectIndicatorKind(sniWatcherPresent = true, awtTraySupported = false))
    }

    @Test
    fun awtIsTheFallbackAndNoneIsHonest() {
        assertEquals(IndicatorKind.AWT, selectIndicatorKind(sniWatcherPresent = false, awtTraySupported = true))
        assertEquals(IndicatorKind.NONE, selectIndicatorKind(sniWatcherPresent = false, awtTraySupported = false))
    }
}
