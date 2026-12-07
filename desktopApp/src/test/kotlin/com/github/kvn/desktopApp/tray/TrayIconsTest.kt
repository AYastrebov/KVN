package com.github.kvn.desktopApp.tray

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrayIconsTest {
    private val size = 22

    @BeforeTest
    fun registerGraphics() = registerComposeGraphics()

    private fun alphaAt(
        bytes: ByteArray,
        x: Int,
        y: Int,
    ): Int = bytes[(y * size + x) * 4].toInt() and 0xFF

    @Test
    fun aPixmapHasFourBytesPerPixel() {
        IndicatorIcon.entries.forEach { assertEquals(size * size * 4, TrayIcons.argb(it, size).size, "$it") }
    }

    @Test
    fun theFourKindsAreDistinct() {
        val all = IndicatorIcon.entries.map { TrayIcons.argb(it, size) }
        for (a in all.indices) {
            for (b in a + 1 until all.size) {
                val pair = "${IndicatorIcon.entries[a]} looks like ${IndicatorIcon.entries[b]}"
                assertFalse(all[a].contentEquals(all[b]), pair)
            }
        }
    }

    @Test
    fun connectedIsFilledAndIdleIsAnOutline() {
        val centre = size / 2
        assertEquals(0xFF, alphaAt(TrayIcons.argb(IndicatorIcon.CONNECTED, size), centre, centre))
        assertEquals(0, alphaAt(TrayIcons.argb(IndicatorIcon.IDLE, size), centre, centre))
    }

    @Test
    fun theAlphaByteComesFirst() {
        // Network byte order ARGB: an opaque pixel's first byte is 0xFF and the
        // shield grey follows as R, G, B.
        val bytes = TrayIcons.argb(IndicatorIcon.CONNECTED, size)
        val x = (size * 0.2f).toInt() // inside the fill, away from the glyph
        val y = (size * 0.2f).toInt()
        val offset = (y * size + x) * 4
        assertEquals(0xFF, bytes[offset].toInt() and 0xFF)
        assertEquals(0x8A, bytes[offset + 1].toInt() and 0xFF)
        assertEquals(0x8A, bytes[offset + 2].toInt() and 0xFF)
        assertEquals(0x8E, bytes[offset + 3].toInt() and 0xFF)
    }

    @Test
    fun aPainterExistsForEveryKind() {
        IndicatorIcon.entries.forEach { assertTrue(TrayIcons.painter(it).intrinsicSize.width > 0f) }
    }
}
