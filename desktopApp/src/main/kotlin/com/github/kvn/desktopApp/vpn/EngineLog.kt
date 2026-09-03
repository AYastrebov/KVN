package com.github.kvn.desktopApp.vpn

import com.github.kvn.engine.LogFileStore
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Appends controller lines to the same file an engine would write, so the
 * Logs screen has something to show before there is an engine. Rotation is
 * the store's; this checks it after every line, which is cheap and keeps the
 * file bounded even though nothing else writes to it yet.
 */
class EngineLog(
    private val store: LogFileStore,
) {
    @OptIn(ExperimentalTime::class)
    fun append(line: String) {
        SystemFileSystem.sink(store.currentPath(), append = true).buffered().use { sink ->
            sink.writeString("${Clock.System.now()} [kvn] $line\n")
        }
        store.rotateIfNeeded()
    }
}
