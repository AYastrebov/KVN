package com.github.kvn.androidApp.vpn

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.github.kvn.diagnostics.StoreDiagnosticsLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The engine log on Android: reads and clears come from the shared
 * [StoreDiagnosticsLog] (bounded to 1 MiB by [AndroidLogFiles], but a
 * 256 KiB decode is still not main-thread work); sharing is the system
 * share sheet over a `FileProvider`.
 */
class AndroidDiagnosticsLog(
    private val context: Context,
) : StoreDiagnosticsLog(store = { AndroidLogFiles.store(context) }, dispatcher = Dispatchers.IO) {
    override suspend fun share() {
        val files = segments().map { File(it.toString()) }
        val uris =
            withContext(Dispatchers.IO) {
                files.map { file -> FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }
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
