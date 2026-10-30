package com.github.kvn.file

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

private val log = Logger.withTag("KVN/ConfigFile")

@Composable
actual fun rememberConfigFilePicker(): ConfigFilePicker? = remember { DesktopConfigFilePicker() }

/** WireGuard/AmneziaWG INI, Amnezia's JSON export, a share link saved as text. */
private val CONFIG_EXTENSIONS = listOf("conf", "json", "txt")

private class DesktopConfigFilePicker(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ConfigFilePicker {
    override suspend fun pick(): PickedFile {
        // The native dialog: GTK on Linux, NSOpenPanel on macOS, the shell's on
        // Windows. Modal, so it runs on the UI thread Compose already uses.
        val dialog = FileDialog(null as Frame?, null, FileDialog.LOAD)
        // GTK and macOS apply the FilenameFilter; Windows ignores it and reads
        // the pattern in the file field instead.
        dialog.setFilenameFilter { _, name ->
            CONFIG_EXTENSIONS.any { name.endsWith(".$it", ignoreCase = true) }
        }
        dialog.file = CONFIG_EXTENSIONS.joinToString(";") { "*.$it" }
        dialog.isVisible = true
        val file = dialog.files.firstOrNull() ?: return PickedFile.Cancelled
        return withContext(ioDispatcher) { read(file) }
    }

    private fun read(file: File): PickedFile =
        runCatching {
            if (file.length() > MAX_CONFIG_FILE_BYTES) return PickedFile.Unreadable
            PickedFile.Picked(configName(file.name), configText(file.readBytes()))
        }.getOrElse {
            log.w(it) { "Could not read the picked config file" }
            PickedFile.Unreadable
        }
}
