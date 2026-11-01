package com.github.kvn.androidApp.vpn

import android.content.Context
import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
import com.github.kvn.engine.LogRotationTicker
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

    /**
     * Appends [text] to the current segment: `O_APPEND`, like the engine's own
     * handle on the same file, so it lands whole after whatever shoes wrote last.
     */
    fun append(
        context: Context,
        text: String,
    ) {
        File(currentPath(context)).appendText(text)
    }

    /** Points the engine at the log file. Call once per process. */
    fun attachEngine(context: Context) {
        val path = currentPath(context)
        val rc = ShoesNative.setLogFile(path)
        if (rc != 0) log.w { "shoes setLogFile($path) returned $rc" }
    }

    private fun currentPath(context: Context): String = store(context).currentPath().toString()

    /**
     * The shared ticker over this process's store. The re-point is the one
     * platform step: shoes holds the old handle until told otherwise.
     */
    private fun ticker(context: Context): LogRotationTicker =
        LogRotationTicker(store(context), repoint = { path ->
            val rc = ShoesNative.setLogFile(path.toString())
            log.i { "Rotated shoes log (setLogFile rc=$rc)" }
        })

    /** Caps the engine log until the returned job is cancelled or [scope] ends — see [LogRotationTicker]. */
    fun startRotation(
        scope: CoroutineScope,
        context: Context,
    ): Job = ticker(context).start(scope)
}
