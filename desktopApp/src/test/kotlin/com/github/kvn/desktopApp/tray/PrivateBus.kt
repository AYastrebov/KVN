package com.github.kvn.desktopApp.tray

import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteRecursively

/**
 * A `dbus-daemon` of the test's own, so the D-Bus half can be exercised
 * against fake services without touching the developer's session.
 *
 * Given a path address on purpose: a bare `--session` daemon listens on an
 * abstract socket, and the JDK's AF_UNIX channel — dbus-java's transport
 * here — cannot open those. The real session bus on every distribution in
 * scope is a path (`/run/user/<uid>/bus`), so this is the realistic shape.
 */
internal class PrivateBus private constructor(
    private val process: Process,
    private val dir: java.nio.file.Path,
    val address: String,
) : AutoCloseable {
    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    override fun close() {
        process.destroy()
        if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        dir.deleteRecursively()
    }

    companion object {
        fun assumeAvailable() {
            assumeTrue("dbus-daemon is not on PATH; skipping the D-Bus tests", onPath("dbus-daemon"))
        }

        private fun onPath(program: String): Boolean =
            System
                .getenv("PATH")
                .orEmpty()
                .split(File.pathSeparator)
                .any { File(it, program).canExecute() }

        fun start(): PrivateBus {
            val dir = Files.createTempDirectory("kvn-bus")
            val socket = dir.resolve("bus")
            val process =
                ProcessBuilder("dbus-daemon", "--session", "--nofork", "--print-address", "--address=unix:path=$socket")
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .start()
            val address = process.inputStream.bufferedReader().readLine() ?: error("dbus-daemon printed no address")
            return PrivateBus(process, dir, address.trim())
        }
    }
}
