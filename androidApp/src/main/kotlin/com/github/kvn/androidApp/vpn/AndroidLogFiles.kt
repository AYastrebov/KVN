package com.github.kvn.androidApp.vpn

import android.content.Context
import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
import com.shoesproxy.ShoesNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
     * Caps the engine log for as long as [scope] lives.
     *
     * A timer rather than a hook on the engine's traffic callback: shoes
     * suppresses that callback when neither counter moved, so an idle tunnel
     * would never rotate — and an idle tunnel is the one writing fastest,
     * since a peer that never completes a handshake retries and logs while
     * moving no bytes. Sleeping is also its own clock, with no wall-clock
     * arithmetic for an NTP step to throw off.
     */
    fun startRotation(
        scope: CoroutineScope,
        context: Context,
    ) {
        scope.launch {
            while (true) {
                delay(ROTATION_CHECK_INTERVAL_MS)
                runCatching { rotateIfNeeded(context) }
                    .onFailure { log.w(it) { "Log rotation check failed" } }
            }
        }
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

    /** Files to hand to the share sheet, newest first. [LogFileStore.segments] already drops empty ones. */
    fun shareableFiles(context: Context): List<File> = store(context).segments().map { File(it.toString()) }

    /** No engine call: truncation leaves shoes' handle valid. See [LogFileStore.clear]. */
    fun clear(context: Context) = store(context).clear()

    private const val ROTATION_CHECK_INTERVAL_MS = 30_000L
}
