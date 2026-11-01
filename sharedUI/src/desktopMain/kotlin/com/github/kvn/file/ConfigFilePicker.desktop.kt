package com.github.kvn.file

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

private val log = Logger.withTag("KVN/ConfigFile")

/** WireGuard/AmneziaWG INI, Amnezia's JSON export and `vpn://` key file, a share link saved as text. */
private val CONFIG_EXTENSIONS = listOf("conf", "json", "vpn", "txt")

@Composable
actual fun rememberConfigFilePicker(onPicked: suspend (PickedFile) -> Unit): ConfigFilePicker? {
    val currentOnPicked by rememberUpdatedState(onPicked)
    val scope = rememberCoroutineScope()
    val reader = remember { DesktopConfigFileReader() }
    return remember(reader) {
        ConfigFilePicker {
            // The dialog is modal: showing it runs a nested event loop on the
            // AWT thread until it closes. Shown straight from this coroutine,
            // that loop ran inside Compose's FlushCoroutineDispatcher.flush,
            // which it re-entered, and every import ended in a
            // CoroutinesInternalError (a CompletedContinuation cast to a
            // DispatchedContinuation, then a ConcurrentModificationException in
            // flush). Dispatchers.Swing always dispatches, so the dialog runs
            // from an ordinary event of its own, with Compose's flush not on
            // the stack. Only the read moves off the AWT thread.
            scope.launch {
                val file = withContext(reader.dialogDispatcher) { reader.showDialog() }
                currentOnPicked(
                    if (file == null) {
                        PickedFile.Cancelled
                    } else {
                        withContext(reader.ioDispatcher) { reader.read(file) }
                    },
                )
            }
        }
    }
}

private class DesktopConfigFileReader(
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val dialogDispatcher: CoroutineDispatcher = Dispatchers.Swing,
) {
    /**
     * The native dialog: GTK on Linux, NSOpenPanel on macOS, the shell's on
     * Windows. Disposed whatever the outcome — closing only hides it, and each
     * import builds a new one.
     */
    fun showDialog(): File? {
        val dialog = FileDialog(null as Frame?, null, FileDialog.LOAD)
        try {
            // GTK and macOS apply the FilenameFilter; Windows ignores it and
            // reads the pattern in the file field instead.
            dialog.setFilenameFilter { _, name ->
                CONFIG_EXTENSIONS.any { name.endsWith(".$it", ignoreCase = true) }
            }
            dialog.file = CONFIG_EXTENSIONS.joinToString(";") { "*.$it" }
            dialog.isVisible = true
            return dialog.files.firstOrNull()
        } finally {
            dialog.dispose()
        }
    }

    fun read(file: File): PickedFile =
        runCatching {
            // Bounded by the read itself, not the file's length: the file may
            // grow between the two.
            val bytes = file.inputStream().use { it.readNBytes(MAX_CONFIG_FILE_BYTES + 1) }
            if (bytes.size > MAX_CONFIG_FILE_BYTES) return PickedFile.Unreadable
            PickedFile.Picked(configName(file.name), configText(bytes))
        }.getOrElse {
            log.w(it) { "Could not read the picked config file" }
            PickedFile.Unreadable
        }
}
