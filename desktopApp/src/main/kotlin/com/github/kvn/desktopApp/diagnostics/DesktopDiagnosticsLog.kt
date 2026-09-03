package com.github.kvn.desktopApp.diagnostics

import com.github.kvn.diagnostics.DiagnosticsLog
import com.github.kvn.engine.LogFileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import java.awt.Desktop
import java.io.File

/**
 * Reads the log the controller (and, one day, the engine) writes under the
 * desktop config directory. There is no share sheet on desktop; "share"
 * reveals the directory in the file manager, which is what a user would do
 * with it next anyway.
 */
class DesktopDiagnosticsLog(
    private val store: LogFileStore,
    private val openDirectory: (Path) -> Unit = ::openInFileManager,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String = withContext(dispatcher) { store.tail(maxBytes) }

    override suspend fun clear() {
        withContext(dispatcher) { store.clear() }
    }

    override suspend fun share() {
        val dir = store.currentPath().parent ?: return
        withContext(dispatcher) { openDirectory(dir) }
    }
}

/**
 * Opens [dir] in the platform file manager. Silently does nothing on a
 * headless machine, or a Linux desktop with no registered file manager —
 * [Desktop.isDesktopSupported] and the `OPEN` action check both cover that,
 * and `Desktop.getDesktop().open` itself throws [java.io.IOException] when no
 * application is registered for the path, which is caught rather than
 * allowed to surface as a crash from a "reveal in file manager" click.
 */
private fun openInFileManager(dir: Path) {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (!desktop.isSupported(Desktop.Action.OPEN)) return
    runCatching { desktop.open(File(dir.toString())) }
}
