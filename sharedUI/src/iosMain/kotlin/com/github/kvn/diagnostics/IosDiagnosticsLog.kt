package com.github.kvn.diagnostics

import com.github.kvn.engine.LogFileStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication

/**
 * The extension writes `shoes.log` into the App Group; the app reads it from
 * the same container. No bridge closure is needed — the container is
 * reachable from Kotlin/Native directly.
 *
 * Rotation is deliberately absent here. `shoes_set_log_file` rebinds within
 * the calling process, and the engine lives in the network extension, so the
 * app can read and clear but cannot rotate on its behalf; the extension does
 * that itself.
 */
@OptIn(ExperimentalForeignApi::class)
class IosDiagnosticsLog(
    private val appGroupId: String = APP_GROUP_ID,
) : DiagnosticsLog {
    private fun containerPath(): String? =
        NSFileManager.defaultManager
            .containerURLForSecurityApplicationGroupIdentifier(appGroupId)
            ?.path

    private fun store(): LogFileStore? = containerPath()?.let { LogFileStore(Path(it)) }

    override suspend fun tail(maxBytes: Int): String = store()?.tail(maxBytes) ?: ""

    override suspend fun clear() {
        store()?.clear()
    }

    override suspend fun share() {
        val files = store()?.segments().orEmpty()
        if (files.isEmpty()) return
        val urls = files.map { NSURL.fileURLWithPath(it.toString()) }
        val controller = UIActivityViewController(activityItems = urls, applicationActivities = null)
        UIApplication.sharedApplication.keyWindow
            ?.rootViewController
            ?.presentViewController(controller, animated = true, completion = null)
    }

    companion object {
        const val APP_GROUP_ID = "group.com.github.kvn"
    }
}
