package com.github.kvn.androidApp.vpn

import android.content.Context
import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
import com.github.kvn.engine.LogRotationTicker
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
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

    @Volatile private var cached: LogFileStore? = null

    /**
     * One store per process. The directory never moves, so re-deriving the
     * path and re-running `mkdirs` on every read, clear and rotation check is
     * a syscall for a value that cannot change. [LogFileStore] holds only its
     * path and cap, so sharing one across the engine's callback thread and the
     * IO dispatcher is safe.
     */
    fun store(context: Context): LogFileStore =
        cached ?: synchronized(this) {
            cached ?: LogFileStore(
                Path(File(context.filesDir, "logs").apply { mkdirs() }.absolutePath),
            ).also { cached = it }
        }

    /** Points the engine at the log file. Call once per process. */
    fun attachEngine(context: Context) {
        val path = store(context).currentPath().toString()
        val rc = ShoesNative.setLogFile(path)
        if (rc != 0) log.w { "shoes setLogFile($path) returned $rc" }
    }

    /**
     * The shared ticker over this process's store. The re-point is the one
     * platform step: shoes holds the old handle until told otherwise.
     */
    private fun ticker(context: Context): LogRotationTicker =
        LogRotationTicker(store(context), repoint = { path ->
            val rc = ShoesNative.setLogFile(path.toString())
            log.i { "Rotated shoes log (setLogFile rc=$rc)" }
        })

    /** Caps the engine log for as long as [scope] lives — see [LogRotationTicker] for why a timer. */
    fun startRotation(
        scope: CoroutineScope,
        context: Context,
    ) {
        ticker(context).start(scope)
    }

    /** Rotates if the current segment has outgrown its cap, then re-points the engine at the fresh file. */
    fun rotateIfNeeded(context: Context) {
        ticker(context).rotateIfNeeded()
    }

    /** Files to hand to the share sheet, newest first. [LogFileStore.segments] already drops empty ones. */
    fun shareableFiles(context: Context): List<File> = store(context).segments().map { File(it.toString()) }

    /** No engine call: truncation leaves shoes' handle valid. See [LogFileStore.clear]. */
    fun clear(context: Context) = store(context).clear()
}
