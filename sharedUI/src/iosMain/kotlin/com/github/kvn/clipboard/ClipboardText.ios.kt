package com.github.kvn.clipboard

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.readPlainText(): String? = getClipEntry()?.getPlainText()

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.writePlainText(text: String) {
    setClipEntry(ClipEntry.withPlainText(text))
}
