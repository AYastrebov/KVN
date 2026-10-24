package com.github.kvn.desktopApp.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
import com.github.kvn.session.SessionLog
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private val log = Logger.withTag("KVN/Desktop/EngineLog")

/**
 * Appends controller lines to the same file an engine would write, so the
 * Logs screen has something to show before there is an engine. Rotation is
 * the store's; this checks it after every line, which is cheap and keeps the
 * file bounded even though nothing else writes to it yet.
 */
class EngineLog(
    private val store: LogFileStore,
) : SessionLog {
    /**
     * Never throws. [append] runs on the same collector that feeds engine
     * events into `TunnelController.onEvent` — an unguarded write here
     * (disk full, a read-only home directory, the config directory removed
     * while running) would cancel that collect and deafen the controller to
     * every later event, including `EngineEvent.Died`. A logging call must
     * never be able to break the state machine, so any failure is swallowed
     * and reported at warn level instead.
     */
    @OptIn(ExperimentalTime::class)
    override fun append(line: String) {
        runCatching {
            SystemFileSystem.sink(store.currentPath(), append = true).buffered().use { sink ->
                sink.writeString("${Clock.System.now()} [kvn] $line\n")
            }
            // Order here is write, then rotate, then restrict. restrictToOwner
            // has to run after rotateIfNeeded(), not before: rotation creates
            // a fresh current segment with default permissions, so
            // restricting only the pre-rotation file would leave the new
            // segment — the one currentPath() now names — unrestricted. The
            // segment rotated away keeps whatever permissions it was given
            // while it was still current, so it needs no separate call.
            // There's a residual window between rotateIfNeeded() creating
            // that fresh segment and this restricting it, during which the
            // file briefly has default permissions; that's inherent without
            // an atomic create-with-mode, and is acceptable here because the
            // containing directory is already owner-only, which is what
            // actually keeps other local users out. Idempotent and cheap (a
            // chmod syscall), so re-asserting it on every line is simpler
            // than tracking whether this is a file's first write.
            store.rotateIfNeeded()
            restrictToOwner(store.currentPath(), isDirectory = false)
        }.onFailure { log.w(it) { "Failed to append to the engine log" } }
    }
}
