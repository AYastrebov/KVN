package com.github.kvn.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Shape as a language rather than one radius everywhere.
 *
 * Three ranks, and the gap between them is the point: chips and badges are
 * nearly crisp, rows and fields are gently rounded, and the things that behave
 * like surfaces — the server pane, the bottom sheet, dialogs — are soft enough
 * to read as panels floating over the screen. A single radius on all three
 * flattens that distinction, which is most of why default Material looks
 * machine-assembled.
 */
internal val AppShapes =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(14.dp),
        large = RoundedCornerShape(22.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )
