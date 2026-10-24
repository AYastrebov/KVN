package com.github.kvn.desktopApp.tray

import co.touchlab.kermit.Logger
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

private val log = Logger.withTag("KVN/Desktop/Tray")

internal const val NOTIFICATIONS_NAME = "org.freedesktop.Notifications"
internal const val NOTIFICATIONS_PATH = "/org/freedesktop/Notifications"

/** The `.desktop` file jpackage installs, so the shell shows the app's icon and groups by app. */
internal const val DESKTOP_ENTRY = "kvn-KVN"
private const val APP_NAME = "KVN"

/** Let the server decide how long to show it. */
private const val SERVER_DEFAULT_TIMEOUT = -1

/** The server capability that says the body is parsed as markup rather than shown as given. */
private const val BODY_MARKUP = "body-markup"

/**
 * `org.freedesktop.Notifications`, the two methods of it this app calls. The
 * method names and parameter lists are the wire contract, hence the casing
 * and the length.
 */
@DBusInterfaceName(NOTIFICATIONS_NAME)
interface Notifications : DBusInterface {
    @Suppress("ktlint:standard:function-naming", "FunctionNaming")
    fun GetCapabilities(): List<String>

    @Suppress("ktlint:standard:function-naming", "FunctionNaming", "LongParameterList")
    fun Notify(
        appName: String,
        replacesId: UInt32,
        appIcon: String,
        summary: String,
        body: String,
        actions: List<String>,
        hints: Map<String, Variant<*>>,
        expireTimeout: Int,
    ): UInt32
}

/**
 * Notifications over the session bus. Independent of whether a tray exists,
 * which is what stock GNOME — no AppIndicator extension — gets.
 *
 * A failure is logged and swallowed: a notification must never take the app
 * down, and the state it would have described is on the icon anyway.
 */
class DbusNotifier(
    bus: SessionBus,
    private val desktopEntry: String = DESKTOP_ENTRY,
) : Notifier {
    private val service: Notifications =
        bus.connection.getRemoteObject(NOTIFICATIONS_NAME, NOTIFICATIONS_PATH, Notifications::class.java, false)

    /**
     * Whether the server parses the body as markup. A body carries a saved
     * server's name or an engine error, and on a markup server `<Office>`
     * is a tag that swallows the text; on a plain-text server the entities
     * would show literally instead. Asked once, on the first notification;
     * a server that cannot say is treated as plain text, which is the
     * behaviour before this question was asked.
     */
    private val bodyIsMarkup: Boolean by lazy {
        runCatching { BODY_MARKUP in service.GetCapabilities() }
            .onFailure { log.w(it) { "could not ask the notification server what it supports" } }
            .getOrDefault(false)
    }

    override fun notify(announcement: Announcement) {
        runCatching {
            service.Notify(
                APP_NAME,
                UInt32(0),
                "",
                announcement.title,
                if (bodyIsMarkup) escapeMarkup(announcement.body) else announcement.body,
                emptyList(),
                mapOf("desktop-entry" to Variant(desktopEntry)),
                SERVER_DEFAULT_TIMEOUT,
            )
        }.onFailure { log.w(it) { "notification not delivered: ${announcement.title}" } }
    }
}

/** The three characters markup gives a meaning to; the rest of the body is text either way. */
internal fun escapeMarkup(text: String): String =
    text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
