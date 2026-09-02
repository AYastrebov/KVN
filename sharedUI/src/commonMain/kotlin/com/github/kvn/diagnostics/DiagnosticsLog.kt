package com.github.kvn.diagnostics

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

    /** Empties the log. Safe while the engine is running. */
    suspend fun clear()

    /** Hands the log files to the platform share sheet. */
    suspend fun share()

    companion object {
        const val DEFAULT_TAIL_BYTES = 256 * 1024
    }
}

/** Used by previews and by desktop, which has no engine. */
object NoDiagnosticsLog : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String = ""

    override suspend fun clear() = Unit

    override suspend fun share() = Unit
}
