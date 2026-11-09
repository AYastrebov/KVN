package com.github.kvn.diagnostics

import com.github.kvn.engine.LogFileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path

/**
 * The reading half of [DiagnosticsLog] over a [LogFileStore], once for the
 * three platforms; each keeps only its [share], which is a share sheet, a
 * file-manager reveal or a `UIActivityViewController`.
 *
 * [store] is a function because iOS resolves its App Group container on
 * every call and may find none; the others return a fixed store. Reads
 * happen on [dispatcher] — a 256 KiB decode is not main-thread work.
 */
abstract class StoreDiagnosticsLog(
    private val store: () -> LogFileStore?,
    private val dispatcher: CoroutineDispatcher,
) : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String = withContext(dispatcher) { store()?.tail(maxBytes) ?: "" }

    override suspend fun lastLines(maxBytes: Int): String? =
        withContext(dispatcher) {
            val log = store()
            if (log == null) "" else log.lastLines(maxBytes)
        }

    override suspend fun clear() {
        withContext(dispatcher) { store()?.clear() }
    }

    /** The segments worth sharing, newest first — empty when there is no store or no log. */
    protected suspend fun segments(): List<Path> = withContext(dispatcher) { store()?.segments().orEmpty() }
}
