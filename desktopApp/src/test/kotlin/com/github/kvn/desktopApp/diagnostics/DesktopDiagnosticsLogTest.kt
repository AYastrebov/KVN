package com.github.kvn.desktopApp.diagnostics

import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.engine.LogFileStore
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopDiagnosticsLogTest {
    private val root =
        Path(SystemTemporaryDirectory, "kvn-diag-${Random.nextInt()}")
            .also { SystemFileSystem.createDirectories(it) }
    private val store = LogFileStore(root)

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(root).forEach { SystemFileSystem.delete(it, mustExist = false) }
        SystemFileSystem.delete(root, mustExist = false)
    }

    @Test
    fun tailReturnsWhatWasAppended() =
        runTest {
            EngineLog(store).append("hello")
            val diagnostics = DesktopDiagnosticsLog(store, openDirectory = {})
            assertTrue("hello" in diagnostics.tail())
        }

    @Test
    fun clearEmptiesTheLog() =
        runTest {
            EngineLog(store).append("hello")
            val diagnostics = DesktopDiagnosticsLog(store, openDirectory = {})
            diagnostics.clear()
            assertEquals("", diagnostics.tail())
        }

    @Test
    fun shareOpensTheLogDirectory() =
        runTest {
            var opened: Path? = null
            DesktopDiagnosticsLog(store, openDirectory = { opened = it }).share()
            assertEquals(root, opened)
        }
}
