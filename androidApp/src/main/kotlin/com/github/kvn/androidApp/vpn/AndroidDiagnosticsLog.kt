package com.github.kvn.androidApp.vpn

import android.content.Context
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

    override suspend fun share() = Unit // wired in Task 5
}
