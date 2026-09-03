package com.github.kvn.clipboard

import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

internal actual suspend fun Clipboard.readPlainText(): String? {
    val clipData = getClipEntry()?.clipData ?: return null
    if (clipData.itemCount == 0) return null
    return clipData.getItemAt(0).text?.toString()
}

internal actual suspend fun Clipboard.writePlainText(text: String) {
    setClipEntry(ClipEntry(ClipData.newPlainText(null, text)))
}
