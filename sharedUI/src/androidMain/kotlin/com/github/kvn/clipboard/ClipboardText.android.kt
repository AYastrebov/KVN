package com.github.kvn.clipboard

import androidx.compose.ui.platform.Clipboard

internal actual suspend fun Clipboard.readPlainText(): String? {
    val clipData = getClipEntry()?.clipData ?: return null
    if (clipData.itemCount == 0) return null
    return clipData.getItemAt(0).text?.toString()
}
