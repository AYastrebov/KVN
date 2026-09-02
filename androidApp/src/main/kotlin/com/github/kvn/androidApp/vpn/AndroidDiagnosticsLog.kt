package com.github.kvn.androidApp.vpn

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.github.kvn.diagnostics.DiagnosticsLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the engine log off the main thread. File sizes here are bounded to
 * 1 MiB by [AndroidLogFiles], but a 256 KiB decode is still not main-thread
 * work.
 */
class AndroidDiagnosticsLog(
    private val context: Context,
) : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String =
        withContext(Dispatchers.IO) { AndroidLogFiles.store(context).tail(maxBytes) }

    override suspend fun clear() = withContext(Dispatchers.IO) { AndroidLogFiles.clear(context) }

    override suspend fun share() {
        val uris =
            withContext(Dispatchers.IO) {
                AndroidLogFiles.shareableFiles(context).map { file ->
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }
            }
        if (uris.isEmpty()) return

        val send =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "text/plain"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        // Started from a non-Activity context: the chooser needs its own task.
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }
}
