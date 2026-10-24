package com.github.kvn.desktopApp.tray

import co.touchlab.kermit.Logger
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusSigHandler

private val log = Logger.withTag("KVN/Desktop/Tray")

private const val SESSION_BUS_ENV = "DBUS_SESSION_BUS_ADDRESS"
private const val BUS_NAME = "org.freedesktop.DBus"
private const val BUS_PATH = "/org/freedesktop/DBus"

/**
 * One connection to the user's session bus, for the status indicator's Linux
 * half — the StatusNotifierItem and `org.freedesktop.Notifications`.
 *
 * [connectOrNull] is the capability probe the indicator's selection rests
 * on: null where there is no session bus to reach, which is every macOS and
 * Windows host and a bare TTY on Linux, so nothing here ever asks what OS
 * it is on. Connections are private (`withShared(false)`): dbus-java would
 * otherwise hand the same connection to anyone asking for the same address,
 * which is wrong for a client that owns a bus name of its own.
 */
class SessionBus private constructor(
    val connection: DBusConnection,
) : AutoCloseable {
    private val bus: DBus = connection.getRemoteObject(BUS_NAME, BUS_PATH, DBus::class.java, false)

    /** `NameHasOwner`; false rather than a throw when the bus cannot answer. */
    fun hasOwner(name: String): Boolean = runCatching { bus.NameHasOwner(name) }.getOrDefault(false)

    /**
     * Calls [handler] with the new owner — null when the name was dropped —
     * each time [name] changes hands. How the indicator notices a shell
     * restart and re-registers.
     */
    fun onNameOwnerChanged(
        name: String,
        handler: (newOwner: String?) -> Unit,
    ): AutoCloseable =
        connection.addSigHandler(
            DBus.NameOwnerChanged::class.java,
            DBusSigHandler<DBus.NameOwnerChanged> { signal ->
                if (signal.name == name) handler(signal.newOwner.takeIf { it.isNotEmpty() })
            },
        )

    override fun close() {
        connection.disconnect()
    }

    companion object {
        /** Null on a host without a session bus. Never throws. */
        fun connectOrNull(env: (String) -> String? = System::getenv): SessionBus? {
            if (env(SESSION_BUS_ENV).isNullOrBlank()) {
                log.i { "no $SESSION_BUS_ENV; the status indicator has no D-Bus half here" }
                return null
            }
            return runCatching { SessionBus(DBusConnectionBuilder.forSessionBus().withShared(false).build()) }
                .onFailure { log.w(it) { "the session bus did not answer; no D-Bus half for the status indicator" } }
                .getOrNull()
        }

        /** A bus at an explicit address — the tests' private daemon. */
        fun forAddress(address: String): SessionBus =
            SessionBus(DBusConnectionBuilder.forAddress(address).withShared(false).build())
    }
}
