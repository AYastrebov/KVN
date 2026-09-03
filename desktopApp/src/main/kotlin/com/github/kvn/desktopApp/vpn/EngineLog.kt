package com.github.kvn.desktopApp.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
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
) {
    /**
     * Never throws. [append] runs on the same collector that feeds engine
     * events into `DesktopVpnController.onEvent` — an unguarded write here
     * (disk full, a read-only home directory, the config directory removed
     * while running) would cancel that collect and deafen the controller to
     * every later event, including [com.github.kvn.desktopApp.vpn.EngineEvent.Died].
     * A logging call must never be able to break the state machine, so any
     * failure is swallowed and reported at warn level instead.
     */
    @OptIn(ExperimentalTime::class)
    fun append(line: String) {
        runCatching {
            SystemFileSystem.sink(store.currentPath(), append = true).buffered().use { sink ->
                sink.writeString("${Clock.System.now()} [kvn] $line\n")
            }
            store.rotateIfNeeded()
        }.onFailure { log.w(it) { "Failed to append to the engine log" } }
    }
}
