package com.github.kvn.screen

import androidx.compose.ui.unit.dp
import com.github.kvn.component.statusPaneMinWidth
import com.github.kvn.layout.HeightMode
import com.github.kvn.layout.LayoutMode
import com.github.kvn.layout.WidthMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TwoPaneFitTest {
    private val wideRegular = LayoutMode(WidthMode.Wide, HeightMode.Regular)
    private val wideShort = LayoutMode(WidthMode.Wide, HeightMode.Short)

    @Test
    fun compactWindowNeverSplits() {
        assertFalse(fitsTwoPane(1000.dp, LayoutMode(WidthMode.Compact, HeightMode.Regular), 1f))
    }

    @Test
    fun tabletPortraitSplits() {
        assertTrue(fitsTwoPane(600.dp, wideRegular, 1f))
    }

    @Test
    fun largePhoneLandscapeSplits() {
        assertTrue(fitsTwoPane(900.dp, wideShort, 1f))
    }

    /**
     * The status pane's short arrangement wants some 470 dp on its own, so a
     * window this size has nothing left for a pane — it keeps the node bar and
     * the sheet rather than starving the read-out to zero width.
     */
    @Test
    fun smallPhoneLandscapeKeepsTheSheet() {
        assertFalse(fitsTwoPane(640.dp, wideShort, 1f))
    }

    @Test
    fun shortNeedsMoreWidthThanRegular() {
        assertTrue(fitsTwoPane(700.dp, wideRegular, 1f))
        assertFalse(fitsTwoPane(700.dp, wideShort, 1f))
    }

    @Test
    fun paneTakesItsFullWidthWhenThereIsRoom() {
        assertEquals(420.dp, serverPaneWidth(1000.dp, wideRegular, 1f))
    }

    @Test
    fun paneYieldsToTheStatusPaneWhenThereIsNot() {
        // 268 dp for the tall status pane, the rest to the list.
        assertEquals(332.dp, serverPaneWidth(600.dp, wideRegular, 1f))
        // 468 dp for the short one, which seats the read-out beside the button.
        assertEquals(332.dp, serverPaneWidth(800.dp, wideShort, 1f))
    }

    /**
     * Pinned because it is the point of the read-out's type: monospace with
     * character-padded numbers asked for 492 dp here and tabular figures ask
     * for 468, which together with the latency badge no longer reserving a flat
     * 80 dp is the difference between a server row that fits an address and one
     * that breaks it mid-word. A later change to the read-out's face would give
     * it back without saying so.
     */
    @Test
    fun theShortStatusPaneAsksForItsMeasuredMinimum() {
        assertEquals(468.dp, statusPaneMinWidth(HeightMode.Short, 1f))
        assertEquals(268.dp, statusPaneMinWidth(HeightMode.Regular, 1f))
    }

    /**
     * The read-out's content is sp-sized, so a landscape phone still has to
     * give the split up when the system font grows far enough. The window it
     * survives at got smaller with the narrower read-out: 890 dp keeps its two
     * panes at scale 2.0 now, where it could not before.
     */
    @Test
    fun aLargeSystemFontTakesTheSplitAway() {
        assertTrue(fitsTwoPane(890.dp, wideShort, 1f))
        assertTrue(fitsTwoPane(940.dp, wideShort, 2f))
        assertFalse(fitsTwoPane(890.dp, wideShort, 2f))
    }

    /** A shrunken system font is not a request for a narrower layout. */
    @Test
    fun aSmallSystemFontDoesNotShrinkTheMinimum() {
        assertEquals(statusPaneMinWidth(HeightMode.Short, 1f), statusPaneMinWidth(HeightMode.Short, 0.85f))
    }

    /** The tall arrangement stacks the read-out under the button, so its width does not move. */
    @Test
    fun theTallArrangementIsUnaffectedByFontScale() {
        assertEquals(statusPaneMinWidth(HeightMode.Regular, 1f), statusPaneMinWidth(HeightMode.Regular, 2f))
    }

    /** Whatever the split hands the panes, the read-out keeps its minimum. */
    @Test
    fun theStatusPaneNeverDropsBelowItsMinimum() {
        for (width in listOf(600.dp, 732.dp, 800.dp, 1280.dp)) {
            for (mode in listOf(wideRegular, wideShort)) {
                if (!fitsTwoPane(width, mode, 1f)) continue
                assertTrue(
                    width - serverPaneWidth(width, mode, 1f) >= statusPaneMinWidth(mode.height, 1f),
                    "status pane starved at $width in $mode",
                )
            }
        }
    }
}
