package com.github.kvn.layout

import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Widest a form or reading column gets before it is centred rather than stretched. */
val ContentMaxWidth = 640.dp

/** Caps a column's width at [ContentMaxWidth]; the parent centres what is left. */
fun Modifier.contentWidth(): Modifier = widthIn(max = ContentMaxWidth)
