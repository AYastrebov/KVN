// The method names are the org.kde.StatusNotifierItem wire contract.
@file:Suppress("ktlint:standard:function-naming", "FunctionNaming")

package com.github.kvn.desktopApp.tray

import co.touchlab.kermit.Logger
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val log = Logger.withTag("KVN/Desktop/Tray")

/**
 * A watcher that owns its name but has not exported `/StatusNotifierWatcher`
 * yet — a shell mid-start — refuses the first registration. Retried with
 * doubling pauses from this base: 200 ms, 400, … six attempts, about six
 * seconds, which covers a restarting plasmashell or extension.
 */
private const val REGISTER_RETRY_BASE_MS = 200L
private const val REGISTER_ATTEMPTS = 6

internal const val SNI_INTERFACE = "org.kde.StatusNotifierItem"
internal const val SNI_PATH = "/StatusNotifierItem"
internal const val WATCHER_NAME = "org.kde.StatusNotifierWatcher"
internal const val WATCHER_PATH = "/StatusNotifierWatcher"

/** Plasma's tray size at scale 1 first, then GNOME's and the HiDPI pair. */
private const val PLASMA_TRAY_PX = 22
private const val GNOME_TRAY_PX = 24
private const val HIDPI_SMALL_PX = 32
private const val HIDPI_LARGE_PX = 48
private val PIXMAP_SIZES = listOf(PLASMA_TRAY_PX, GNOME_TRAY_PX, HIDPI_SMALL_PX, HIDPI_LARGE_PX)

@DBusInterfaceName(SNI_INTERFACE)
interface StatusNotifierItem : DBusInterface {
    /** `(iiay)`: ARGB32 in network byte order. */
    class Pixmap(
        @field:Position(0) val width: Int,
        @field:Position(1) val height: Int,
        @field:Position(2) val data: ByteArray,
    ) : Struct()

    /** `(sa(iiay)ss)`. */
    @Suppress("MagicNumber") // the positions are the wire order
    class ToolTip(
        @field:Position(0) val iconName: String,
        @field:Position(1) val iconPixmap: List<Pixmap>,
        @field:Position(2) val title: String,
        @field:Position(3) val description: String,
    ) : Struct()

    fun ContextMenu(
        x: Int,
        y: Int,
    )

    fun Activate(
        x: Int,
        y: Int,
    )

    fun SecondaryActivate(
        x: Int,
        y: Int,
    )

    fun Scroll(
        delta: Int,
        orientation: String,
    )

    class NewIcon(
        path: String,
    ) : DBusSignal(path)

    class NewToolTip(
        path: String,
    ) : DBusSignal(path)

    class NewStatus(
        path: String,
        status: String,
    ) : DBusSignal(path, status)
}

@DBusInterfaceName(WATCHER_NAME)
interface StatusNotifierWatcher : DBusInterface {
    fun RegisterStatusNotifierItem(service: String)
}

/**
 * The Linux tray icon: a StatusNotifierItem at [SNI_PATH] with a [DbusMenu]
 * at [MENU_PATH], on a bus name of this process's own, registered with the
 * watcher — and registered again whenever the watcher's name changes owner,
 * which is what a shell restart looks like from here.
 *
 * `ItemIsMenu` is true, so Plasma and GNOME's extension both open the menu on
 * a left click; `Activate` still opens the window for a host that calls it.
 * `Status` is never `Passive` — see [SniStatus].
 *
 * Pixmaps rather than an icon name, so nothing has to be installed into an
 * icon theme; four sizes, rendered once per icon kind.
 */
@Suppress("TooManyFunctions") // the wire interface plus Properties; nothing here is optional
class SniStatusIndicator(
    private val bus: SessionBus,
    initial: IndicatorState,
    private val onAction: (IndicatorAction) -> Unit,
) : StatusIndicator,
    StatusNotifierItem,
    Properties {
    private val connection = bus.connection
    private val menu = DbusMenu(onAction, connection::sendMessage)
    private val pixmaps = HashMap<IndicatorIcon, List<StatusNotifierItem.Pixmap>>()
    private val watcherSubscription: AutoCloseable

    /** Runs the registration retries; one daemon thread, idle except after a refusal. */
    private val retries =
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "kvn-sni-register").apply { isDaemon = true }
        }

    /**
     * Bumped on every owner change and on close. A retry carries the round
     * it was scheduled in and does nothing if the round has moved on: the
     * owner it was trying to reach is gone, and the new one has its own.
     */
    private val registrationRound = AtomicInteger(0)

    @Volatile
    private var pendingRetry: ScheduledFuture<*>? = null

    @Volatile
    private var state: IndicatorState = initial

    /**
     * Whether a watcher is showing the item: true only once a registration
     * succeeded, false again from the moment the watcher's name loses its
     * owner. Not "a watcher exists" — one that refused the registration
     * shows nothing, and the window must not hide into a tray that is not
     * there.
     */
    @Volatile
    var available: Boolean = false
        private set

    /** `org.kde.StatusNotifierItem-<pid>-1`, the form the specification asks for. */
    val busName: String = "$SNI_INTERFACE-${ProcessHandle.current().pid()}-1"

    init {
        connection.exportObject(SNI_PATH, this)
        connection.exportObject(MENU_PATH, menu)
        connection.requestBusName(busName)
        menu.update(initial.menu)
        watcherSubscription =
            bus.onNameOwnerChanged(WATCHER_NAME) { owner ->
                if (owner != null) {
                    startRegistering()
                } else {
                    cancelRegistering()
                    available = false
                    log.w { "the StatusNotifierWatcher went away; no tray icon until it returns" }
                }
            }
        startRegistering()
    }

    /** A new owner, a new round: a retry aimed at the previous one is void, and the first attempt is made now. */
    private fun startRegistering() {
        cancelRegistering()
        attemptRegistration(round = registrationRound.get(), attempt = 1)
    }

    private fun cancelRegistering() {
        registrationRound.incrementAndGet()
        pendingRetry?.cancel(false)
        pendingRetry = null
    }

    private fun attemptRegistration(
        round: Int,
        attempt: Int,
    ) {
        if (round != registrationRound.get()) return
        if (register()) {
            if (round == registrationRound.get()) available = true
        } else if (attempt < REGISTER_ATTEMPTS) {
            val pause = REGISTER_RETRY_BASE_MS shl (attempt - 1)
            pendingRetry = retries.schedule({ attemptRegistration(round, attempt + 1) }, pause, TimeUnit.MILLISECONDS)
        } else {
            log.w { "the watcher refused $REGISTER_ATTEMPTS registrations; no tray icon until it changes owner" }
        }
    }

    private fun register(): Boolean =
        runCatching {
            connection
                .getRemoteObject(WATCHER_NAME, WATCHER_PATH, StatusNotifierWatcher::class.java, false)
                .RegisterStatusNotifierItem(busName)
        }.onFailure { log.w(it) { "could not register with the StatusNotifierWatcher; retrying" } }
            .isSuccess

    override fun getObjectPath(): String = SNI_PATH

    override fun update(state: IndicatorState) {
        val previous = this.state
        this.state = state
        menu.update(state.menu)
        if (state.icon != previous.icon) {
            connection.sendMessage(StatusNotifierItem.NewIcon(SNI_PATH))
        }
        if (state.status != previous.status) {
            connection.sendMessage(StatusNotifierItem.NewStatus(SNI_PATH, state.status.name))
        }
        if (state.tooltip != previous.tooltip) {
            connection.sendMessage(StatusNotifierItem.NewToolTip(SNI_PATH))
        }
    }

    override fun close() {
        cancelRegistering()
        retries.shutdownNow()
        watcherSubscription.close()
        val _ = runCatching { connection.releaseBusName(busName) }
    }

    override fun ContextMenu(
        x: Int,
        y: Int,
    ) = Unit

    override fun Activate(
        x: Int,
        y: Int,
    ) = onAction(IndicatorAction.OPEN)

    override fun SecondaryActivate(
        x: Int,
        y: Int,
    ) = Unit

    override fun Scroll(
        delta: Int,
        orientation: String,
    ) = Unit

    override fun <A : Any?> Get(
        interfaceName: String,
        propertyName: String,
    ): A {
        @Suppress("UNCHECKED_CAST")
        return (itemProperties()[propertyName] ?: Variant("")) as A
    }

    override fun <A : Any?> Set(
        interfaceName: String,
        propertyName: String,
        value: A,
    ) = Unit

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> = itemProperties()

    /** Every value with its signature stated — a wrong one makes Plasma drop the item silently. */
    private fun itemProperties(): Map<String, Variant<*>> {
        val current = state
        val icon = pixmaps.getOrPut(current.icon) { render(current.icon) }
        return mapOf(
            "Category" to Variant("ApplicationStatus"),
            "Id" to Variant("kvn"),
            "Title" to Variant("KVN"),
            "Status" to Variant(current.status.name),
            // `u` on the wire; an `i` here is the kind of wrong type Plasma drops an item over.
            "WindowId" to Variant(UInt32(0)),
            "IconName" to Variant(""),
            "IconPixmap" to Variant(icon, PIXMAP_SIGNATURE),
            "OverlayIconName" to Variant(""),
            "OverlayIconPixmap" to Variant(emptyList<StatusNotifierItem.Pixmap>(), PIXMAP_SIGNATURE),
            "AttentionIconName" to Variant(""),
            "AttentionIconPixmap" to Variant(emptyList<StatusNotifierItem.Pixmap>(), PIXMAP_SIGNATURE),
            "AttentionMovieName" to Variant(""),
            "ToolTip" to Variant(StatusNotifierItem.ToolTip("", emptyList(), current.tooltip, ""), TOOLTIP_SIGNATURE),
            "ItemIsMenu" to Variant(true),
            "Menu" to Variant(DBusPath(MENU_PATH)),
        )
    }

    private fun render(icon: IndicatorIcon): List<StatusNotifierItem.Pixmap> =
        PIXMAP_SIZES.map { StatusNotifierItem.Pixmap(it, it, TrayIcons.argb(icon, it)) }

    private companion object {
        const val PIXMAP_SIGNATURE = "a(iiay)"
        const val TOOLTIP_SIGNATURE = "(sa(iiay)ss)"
    }
}
