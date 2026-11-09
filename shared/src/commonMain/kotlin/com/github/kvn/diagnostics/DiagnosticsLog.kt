package com.github.kvn.diagnostics

import com.github.kvn.engine.LogFileStore

/**
 * Read access to the engine log, plus the platform's share sheet.
 *
 * An interface rather than `expect`/`actual` for the same reason
 * `VpnController` is one: the implementations need platform objects
 * (a `Context`, a `UIViewController`) that the call site owns.
 */
interface DiagnosticsLog {
    /** The most recent [maxBytes] of the log, or "" when there is none yet. */
    suspend fun tail(maxBytes: Int = DEFAULT_TAIL_BYTES): String

    /**
     * The newest whole lines within the last [maxBytes] of the log: [tail]
     * without the half line a read cut by [maxBytes] starts with. Null when
     * the newest line alone is longer than [maxBytes]; "" when there is no log.
     */
    suspend fun lastLines(maxBytes: Int): String?

    /** Empties the log. Safe while the engine is running. */
    suspend fun clear()

    /** Hands the log files to the platform share sheet. */
    suspend fun share()

    companion object {
        /** One definition, in the store that does the reading. */
        const val DEFAULT_TAIL_BYTES = LogFileStore.DEFAULT_TAIL_BYTES
    }
}

/** Used by previews, and by any platform with no `DiagnosticsLog` of its own yet. */
object NoDiagnosticsLog : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String = ""

    override suspend fun lastLines(maxBytes: Int): String? = ""

    override suspend fun clear() = Unit

    override suspend fun share() = Unit
}
