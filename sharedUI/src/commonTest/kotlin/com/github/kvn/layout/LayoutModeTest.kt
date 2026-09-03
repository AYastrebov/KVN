package com.github.kvn.layout

import androidx.window.core.layout.WindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals

class LayoutModeTest {
    private fun mode(
        widthDp: Int,
        heightDp: Int,
    ) = layoutModeFor(WindowSizeClass(minWidthDp = widthDp, minHeightDp = heightDp))

    @Test
    fun phonePortraitIsCompactRegular() {
        assertEquals(LayoutMode(WidthMode.Compact, HeightMode.Regular), mode(411, 923))
    }

    @Test
    fun phoneLandscapeIsWideShort() {
        assertEquals(LayoutMode(WidthMode.Wide, HeightMode.Short), mode(923, 411))
    }

    /**
     * The Pixel Fold's inner screen, 1840×2208 at 420 dpi. Both orientations,
     * because unlike a phone it does not change mode when turned — and the
     * portrait figure is the one the design documents.
     */
    @Test
    fun foldInnerScreenIsWideRegularInBothOrientations() {
        assertEquals(LayoutMode(WidthMode.Wide, HeightMode.Regular), mode(700, 841))
        assertEquals(LayoutMode(WidthMode.Wide, HeightMode.Regular), mode(841, 700))
    }

    @Test
    fun tinyWindowIsCompactShort() {
        assertEquals(LayoutMode(WidthMode.Compact, HeightMode.Short), mode(320, 400))
    }

    @Test
    fun widthBreakpointIsInclusiveAt600() {
        assertEquals(WidthMode.Compact, mode(599, 900).width)
        assertEquals(WidthMode.Wide, mode(600, 900).width)
    }

    @Test
    fun heightBreakpointIsInclusiveAt480() {
        assertEquals(HeightMode.Short, mode(900, 479).height)
        assertEquals(HeightMode.Regular, mode(900, 480).height)
    }
}
