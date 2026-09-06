package com.github.kvn.desktopApp.daemon

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * `shoesd`'s own `DEFAULT_SOCKET_PATH`. It binds this itself rather than
 * taking a descriptor from systemd or launchd, so the path is a constant on
 * both sides and a mismatch is a connection failure, not a fallback.
 *
 * `/var/run` rather than `/run`: it is a symlink to `/run` on every
 * distribution in scope, and this is the string the daemon uses.
 */
private const val SOCKET_PATH = "/var/run/shoesd/shoesd.sock"
private const val RESOURCES_PROPERTY = "compose.application.resources.dir"
private const val BINARY_NAME = "shoesd"

/** Where the daemon's socket is, and where its binary rides. */
object DaemonPaths {
    val socket: Path = Paths.get(SOCKET_PATH)

    /**
     * The bundled `shoesd`, or null when running from a development build
     * where Compose sets no resources directory.
     *
     * Never executed from this path: `shoesd install` copies it somewhere
     * root-owned first.
     */
    fun bundledBinary(): Path? {
        val dir = System.getProperty(RESOURCES_PROPERTY) ?: return null
        val binary = Paths.get(dir).resolve(BINARY_NAME)
        return binary.takeIf { Files.isRegularFile(it) }
    }
}
