package com.github.kvn.desktopApp.daemon

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * `shoesd`'s own `DEFAULT_SOCKET_PATH` on macOS and Linux. It binds this
 * itself rather than taking a descriptor from systemd or launchd, so the path
 * is a constant on both sides and a mismatch is a connection failure, not a
 * fallback.
 *
 * `/var/run` rather than `/run`: it is a symlink to `/run` on every
 * distribution in scope, and this is the string the daemon uses.
 */
private const val UNIX_SOCKET_PATH = "/var/run/shoesd/shoesd.sock"

/**
 * Where a `%ProgramFiles%` that is unset or not a drive path falls back to.
 * The default on every Windows 11 installed to `C:`.
 */
private const val DEFAULT_PROGRAM_FILES = "C:\\Program Files"
private const val SHOESD_DIR = "shoesd"
private const val SOCKET_NAME = "shoesd.sock"

/** The macOS uninstaller, shipped beside `shoesd` in the app's resources. */
const val UNINSTALL_SCRIPT = "uninstall.sh"

private const val RESOURCES_PROPERTY = "compose.application.resources.dir"

/** Where the daemon's socket is, and where its binary rides. */
object DaemonPaths {
    private val osName = System.getProperty("os.name").orEmpty()

    val socket: Path = Paths.get(socketPathFor(osName, System::getenv))

    /**
     * The bundled `shoesd`, or null when running from a development build
     * where Compose sets no resources directory.
     *
     * Never executed from this path: `shoesd install` copies it somewhere
     * only an administrator can write first.
     */
    fun bundledBinary(): Path? = bundledResource(daemonBinaryNameFor(osName))

    /**
     * [name] in the app's resources directory, or null when Compose sets
     * none (a development build) or there is no regular file of that name.
     */
    fun bundledResource(name: String): Path? {
        val dir = System.getProperty(RESOURCES_PROPERTY) ?: return null
        return Paths.get(dir).resolve(name).takeIf { Files.isRegularFile(it) }
    }
}

/**
 * The daemon's socket path for [osName], as the daemon binds it.
 *
 * On Windows this is still an AF_UNIX socket, not a named pipe: Windows 10
 * 1803 and later support Unix sockets, and the JDK reaches them through
 * `DaemonChannel`'s NIO branch, so the protocol and the client are the ones
 * macOS and Linux use.
 *
 * It lives under `%ProgramFiles%` for the reason the Unix path lives under
 * `/var/run`: a standard user cannot create anything there. The usual home
 * for service state, `%ProgramData%`, lets any user create a subdirectory,
 * so one could pre-create `shoesd\` with a socket of their own before the
 * daemon is installed and receive every config — credentials included — KVN
 * sends it. A client-side ownership check was the alternative and does not
 * work: the JDK cannot look up a principal by SID, and the account names it
 * can look up are localised (`BUILTIN\Administratoren`). Placement is the
 * check that does not depend on the display language.
 *
 * `%ProgramFiles%` is read from the environment because Windows need not be
 * on `C:`; a value that is not a drive path falls back to the default rather
 * than rooting the socket somewhere relative. A user who sets it to their own
 * directory has only redirected their own client.
 *
 * Pure, and string-typed, so the Windows branch is testable on a Unix build
 * machine, where `Paths.get` would apply the host's separator rules to it.
 */
internal fun socketPathFor(
    osName: String,
    env: (String) -> String?,
): String =
    if (osName.startsWith("Windows")) {
        val programFiles =
            env("ProgramFiles")
                ?.trimEnd('\\', '/')
                ?.takeIf { WINDOWS_DRIVE_PATH.matches(it) }
                ?: DEFAULT_PROGRAM_FILES
        "$programFiles\\$SHOESD_DIR\\$SOCKET_NAME"
    } else {
        UNIX_SOCKET_PATH
    }

/** `shoesd.exe` on Windows, where the loader will not run a file without its extension. */
internal fun daemonBinaryNameFor(osName: String): String = if (osName.startsWith("Windows")) "shoesd.exe" else "shoesd"

/** `C:\…` — a drive-rooted path. Deliberately not a UNC path: the socket must be local. */
private val WINDOWS_DRIVE_PATH = Regex("^[A-Za-z]:\\\\.+")

/**
 * Whether `shoesd` exists for [osName] at all.
 *
 * One rule, read by both `selectEngine` and `shouldOfferInstall`, so the
 * engine choice and the install offer cannot disagree about which platforms
 * have a daemon — before this they each carried their own copy of the list.
 * An OS outside it stays on the simulated engine and is never offered an
 * install that has nothing to install.
 */
internal fun hasDaemon(osName: String): Boolean =
    osName.startsWith("Mac") || osName.startsWith("Linux") || osName.startsWith("Windows")
