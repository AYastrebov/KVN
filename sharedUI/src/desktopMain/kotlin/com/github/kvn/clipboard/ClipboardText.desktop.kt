package com.github.kvn.clipboard

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.asAwtTransferable
import co.touchlab.kermit.Logger
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

private val log = Logger.withTag("KVN/Clipboard")

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.readPlainText(): String? {
    // getClipEntry() is the call most likely to throw: Compose's desktop
    // implementation is `systemClipboard?.getContents(null)`, and AWT's
    // Clipboard.getContents throws IllegalStateException("cannot open
    // system clipboard") when another process holds the clipboard lock —
    // routine on Windows with clipboard-syncing tools and on X11. It must
    // be inside the same runCatching as the transfer below: getTransferData
    // declares IOException (the data can vanish from the requested flavor
    // between the isDataFlavorSupported check and the read, if another app
    // replaces the clipboard concurrently) and can also throw unchecked —
    // either way, "nothing readable" is exactly what the null return
    // already means to callers, so fold it in rather than let it escape
    // into the composition.
    return runCatching {
        val transferable = getClipEntry()?.asAwtTransferable ?: return@runCatching null
        transferable
            .takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }
            ?.getTransferData(DataFlavor.stringFlavor) as? String
    }.onFailure { log.w(it) { "readPlainText() failed" } }.getOrNull()
}

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.writePlainText(text: String) {
    // Same AWT clipboard flakiness as readPlainText(), on the write side —
    // setClipEntry has no return value to signal failure with, so log and
    // move on rather than crash the "copy diagnostics" button's caller.
    runCatching { setClipEntry(ClipEntry(StringSelection(text))) }
        .onFailure { log.w(it) { "writePlainText() failed" } }
}
