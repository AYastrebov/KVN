package com.github.kvn.file

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.coroutines.resume

private val log = Logger.withTag("KVN/ConfigFile")

/**
 * `.conf` has no registered MIME type, so a narrower filter would grey the file
 * out in some pickers; the WireGuard app asks for everything too.
 */
private val ANY_FILE = arrayOf("*/*")

@Composable
actual fun rememberConfigFilePicker(): ConfigFilePicker? {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val picker = remember(resolver) { AndroidConfigFilePicker(resolver) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            picker.onResult(uri)
        }
    picker.openPicker = { launcher.launch(ANY_FILE) }
    return picker
}

private class AndroidConfigFilePicker(
    private val resolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ConfigFilePicker {
    /** Shows the system picker; set on every composition, since the launcher is re-registered with it. */
    var openPicker: () -> Unit = {}
    private var pending: CancellableContinuation<Uri?>? = null

    fun onResult(uri: Uri?) {
        pending?.resume(uri)
        pending = null
    }

    override suspend fun pick(): PickedFile {
        val uri =
            suspendCancellableCoroutine<Uri?> { cont ->
                pending?.cancel()
                pending = cont
                openPicker()
            } ?: return PickedFile.Cancelled
        return withContext(ioDispatcher) { read(uri) }
    }

    private fun read(uri: Uri): PickedFile =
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
