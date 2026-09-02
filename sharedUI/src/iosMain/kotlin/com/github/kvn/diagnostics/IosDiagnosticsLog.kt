package com.github.kvn.diagnostics

import com.github.kvn.engine.LogFileStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.popoverPresentationController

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

    override suspend fun tail(maxBytes: Int): String =
        withContext(Dispatchers.Default) { store()?.tail(maxBytes) ?: "" }

    override suspend fun clear() {
        withContext(Dispatchers.Default) { store()?.clear() }
    }

    override suspend fun share() {
        val files = withContext(Dispatchers.Default) { store()?.segments().orEmpty() }
        if (files.isEmpty()) return
        val urls = files.map { NSURL.fileURLWithPath(it.toString()) }
        val root = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return
        val controller = UIActivityViewController(activityItems = urls, applicationActivities = null)

        // On the iPad idiom UIKit turns this into a popover and throws at
        // presentation time unless it is told where to point. There is no
        // sensible anchor here — the caller is a full-width button — so it
        // gets the middle of the screen and no arrow.
        controller.popoverPresentationController?.let { popover ->
            popover.sourceView = root.view
            val centre = root.view.bounds.useContents { CGRectMake(size.width / 2, size.height / 2, 0.0, 0.0) }
            popover.sourceRect = centre
            popover.permittedArrowDirections = 0uL
        }
        root.presentViewController(controller, animated = true, completion = null)
    }

    companion object {
        const val APP_GROUP_ID = "group.com.github.kvn"
    }
}
