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
        assertFalse(fitsTwoPane(1000.dp, LayoutMode(WidthMode.Compact, HeightMode.Regular)))
    }

    @Test
    fun tabletPortraitSplits() {
        assertTrue(fitsTwoPane(600.dp, wideRegular))
    }

    @Test
    fun largePhoneLandscapeSplits() {
        assertTrue(fitsTwoPane(900.dp, wideShort))
    }

    /**
     * The status pane's short arrangement wants some 450 dp on its own, so a
     * window this size has nothing left for a pane — it keeps the node bar and
     * the sheet rather than starving the read-out to zero width.
     */
    @Test
    fun smallPhoneLandscapeKeepsTheSheet() {
        assertFalse(fitsTwoPane(640.dp, wideShort))
    }

    @Test
    fun shortNeedsMoreWidthThanRegular() {
        assertTrue(fitsTwoPane(700.dp, wideRegular))
        assertFalse(fitsTwoPane(700.dp, wideShort))
    }

    @Test
    fun paneTakesItsFullWidthWhenThereIsRoom() {
        assertEquals(420.dp, serverPaneWidth(1000.dp, wideRegular))
    }

    @Test
    fun paneYieldsToTheStatusPaneWhenThereIsNot() {
        // 268 dp for the tall status pane, the rest to the list.
        assertEquals(332.dp, serverPaneWidth(600.dp, wideRegular))
        // 452 dp for the short one, which seats the read-out beside the button.
        assertEquals(348.dp, serverPaneWidth(800.dp, wideShort))
    }

    /** Whatever the split hands the panes, the read-out keeps its minimum. */
    @Test
    fun theStatusPaneNeverDropsBelowItsMinimum() {
        for (width in listOf(600.dp, 732.dp, 800.dp, 1280.dp)) {
            for (mode in listOf(wideRegular, wideShort)) {
                if (!fitsTwoPane(width, mode)) continue
                assertTrue(
                    width - serverPaneWidth(width, mode) >= statusPaneMinWidth(mode.height),
                    "status pane starved at $width in $mode",
                )
            }
        }
    }
}
