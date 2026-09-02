package com.github.kvn.androidApp.vpn

import android.content.Context
import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
import com.shoesproxy.ShoesNative
import kotlinx.io.files.Path
import java.io.File

/**
 * Where the engine's log lives on Android, and who bounds it.
 *
 * The VpnService runs in the app process, so one `setLogFile` at process
 * start covers both. Without this the engine logs only to logcat, which
 * rotates away under load — the reason this feature exists.
 */
object AndroidLogFiles {
    private val log = Logger.withTag("KVN")

    private fun dir(context: Context): File = File(context.filesDir, "logs").apply { mkdirs() }

    fun store(context: Context): LogFileStore = LogFileStore(Path(dir(context).absolutePath))

    /** Points the engine at the log file. Call once per process. */
    fun attachEngine(context: Context) {
        val path = store(context).currentPath().toString()
        val rc = ShoesNative.setLogFile(path)
        if (rc != 0) log.w { "shoes setLogFile($path) returned $rc" }
    }

    /**
     * Rotates if the current segment has outgrown its cap, then re-points the
     * engine at the fresh file. The re-point must happen here: shoes holds the
     * old handle until told otherwise.
     */
    fun rotateIfNeeded(context: Context) {
        val store = store(context)
        if (!store.rotateIfNeeded()) return
        val rc = ShoesNative.setLogFile(store.currentPath().toString())
        log.i { "Rotated shoes log (setLogFile rc=$rc)" }
    }

    /** Files to hand to the share sheet, newest first. */
    fun shareableFiles(context: Context): List<File> =
        store(context).segments().map { File(it.toString()) }.filter { it.length() > 0L }

    /** No engine call: truncation leaves shoes' handle valid. See [LogFileStore.clear]. */
    fun clear(context: Context) = store(context).clear()
}
