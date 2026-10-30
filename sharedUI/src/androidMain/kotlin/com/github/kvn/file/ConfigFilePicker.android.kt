package com.github.kvn.file

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

private val log = Logger.withTag("KVN/ConfigFile")

/**
 * `.conf` has no registered MIME type, so a narrower filter would grey the file
 * out in some pickers; the WireGuard app asks for everything too.
 */
private val ANY_FILE = arrayOf("*/*")

@Composable
actual fun rememberConfigFilePicker(onPicked: suspend (PickedFile) -> Unit): ConfigFilePicker? {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val reader = remember(resolver) { ConfigFileReader(resolver) }
    val currentOnPicked by rememberUpdatedState(onPicked)
    val scope = rememberCoroutineScope()
    // The registry keys the launcher by its saveable position, so a result
    // that comes back after the activity was recreated lands here too.
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            scope.launch {
                currentOnPicked(
                    if (uri == null) {
                        PickedFile.Cancelled
                    } else {
                        withContext(reader.ioDispatcher) { reader.read(uri) }
                    },
                )
            }
        }
    return remember(launcher) { ConfigFilePicker { launcher.launch(ANY_FILE) } }
}

private class ConfigFileReader(
    private val resolver: ContentResolver,
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun read(uri: Uri): PickedFile =
        runCatching {
            val bytes =
                resolver.openInputStream(uri)?.use { it.readAtMost(MAX_CONFIG_FILE_BYTES + 1) }
                    ?: return PickedFile.Unreadable
            if (bytes.size > MAX_CONFIG_FILE_BYTES) return PickedFile.Unreadable
            PickedFile.Picked(configName(displayName(uri)), configText(bytes))
        }.getOrElse {
            log.w(it) { "Could not read the picked config file" }
            PickedFile.Unreadable
        }

    private fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}

private const val READ_CHUNK_BYTES = 8 * 1024

/** Up to [limit] bytes; `InputStream.readNBytes(int)` only arrived in API 33. */
private fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(READ_CHUNK_BYTES)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
