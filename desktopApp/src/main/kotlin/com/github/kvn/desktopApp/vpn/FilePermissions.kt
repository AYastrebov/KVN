package com.github.kvn.desktopApp.vpn

import co.touchlab.kermit.Logger
import kotlinx.io.files.Path
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.Paths as NioPaths

private val log = Logger.withTag("KVN/Desktop/Permissions")

private const val OWNER_ONLY_DIRECTORY = "rwx------"
private const val OWNER_ONLY_FILE = "rw-------"

/**
 * Best-effort tightening of [path] to owner-only access — no group or world
 * read/write/execute. `config.yaml`, `dns-servers.txt` and the engine log
 * hold the server address and its credentials (VLESS UUID,
 * Hysteria2/Shadowsocks password, ...), and Android's `filesDir` and the iOS
 * App Group are private by construction; this is desktop's equivalent for a
 * shared machine.
 *
 * Windows has no POSIX permission view — `Files.setPosixFilePermissions`
 * throws [UnsupportedOperationException] there, which is caught and logged
 * rather than allowed to break startup or a write. NTFS ACLs are a separate
 * mechanism this does not attempt to set; a per-user AppData folder is
 * already restricted to that user by Windows' own defaults.
 *
 * Idempotent, so calling it again on a file or directory that already
 * exists (an app restart, a later write to the same `config.yaml`) is safe
 * and simply re-asserts the same permissions.
 */
internal fun restrictToOwner(
    path: Path,
    isDirectory: Boolean,
) {
    val permissions = PosixFilePermissions.fromString(if (isDirectory) OWNER_ONLY_DIRECTORY else OWNER_ONLY_FILE)
    runCatching {
        Files.setPosixFilePermissions(NioPaths.get(path.toString()), permissions)
    }.onFailure { failure ->
        if (failure is UnsupportedOperationException) {
            log.d { "POSIX permissions unavailable (Windows?) — leaving $path at its default ACLs" }
        } else {
            log.w(failure) { "Failed to restrict permissions on $path" }
        }
    }
}
