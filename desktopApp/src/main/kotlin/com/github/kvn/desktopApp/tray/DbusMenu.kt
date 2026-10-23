// The method names are the com.canonical.dbusmenu wire contract.
@file:Suppress("ktlint:standard:function-naming", "FunctionNaming")

package com.github.kvn.desktopApp.tray

import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

internal const val DBUSMENU_INTERFACE = "com.canonical.dbusmenu"
internal const val MENU_PATH = "/MenuBar"

/** The dbusmenu root; never a row of ours (see [MenuEntry]). */
private const val ROOT_ID = 0
private const val DBUSMENU_VERSION = 3L
private const val EVENT_CLICKED = "clicked"

/**
 * `com.canonical.dbusmenu` version 3, the part both tray hosts drive. GNOME's
 * extension and Plasma's libdbusmenu-qt open the menu through this interface
 * and never through `ContextMenu`, so there is no tray menu without it.
 */
@DBusInterfaceName(DBUSMENU_INTERFACE)
interface DbusMenuInterface : DBusInterface {
    /** `(ia{sv}av)`: one row and its children, each child a variant of the same struct. */
    class LayoutItem(
        @field:Position(0) val id: Int,
        @field:Position(1) val properties: Map<String, Variant<*>>,
        @field:Position(2) val children: List<Variant<*>>,
    ) : Struct()

    /**
     * `GetLayout`'s two results: `u(ia{sv}av)`. Generic because dbus-java reads
     * a multi-value return's signature from the method's parameterised return
     * type, and refuses a `Tuple` subclass with concrete fields as
     * "non-exportable".
     */
    class Layout<R, L>(
        @field:Position(0) val revision: R,
        @field:Position(1) val layout: L,
    ) : Tuple()

    /** `(ia{sv})`. */
    class ItemProperties(
        @field:Position(0) val id: Int,
        @field:Position(1) val properties: Map<String, Variant<*>>,
    ) : Struct()

    /** `(ias)`. */
    class RemovedProperties(
        @field:Position(0) val id: Int,
        @field:Position(1) val names: List<String>,
    ) : Struct()

    fun GetLayout(
        parentId: Int,
        recursionDepth: Int,
        propertyNames: List<String>,
    ): Layout<UInt32, LayoutItem>

    fun GetGroupProperties(
        ids: List<Int>,
        propertyNames: List<String>,
    ): List<ItemProperties>

    fun GetProperty(
        id: Int,
        name: String,
    ): Variant<*>

    fun Event(
        id: Int,
        eventId: String,
        data: Variant<*>,
        timestamp: UInt32,
    )

    fun AboutToShow(id: Int): Boolean

    class LayoutUpdated(
        path: String,
        revision: UInt32,
        parent: Int,
    ) : DBusSignal(path, revision, parent)

    class ItemsPropertiesUpdated(
        path: String,
        updated: List<ItemProperties>,
        removed: List<RemovedProperties>,
    ) : DBusSignal(path, updated, removed)
}

/**
 * The tray menu as a dbusmenu object at [MENU_PATH]. [update] replaces the
 * rows and tells the host twice — `LayoutUpdated` for GNOME's extension,
 * `ItemsPropertiesUpdated` for libdbusmenu-qt, which refreshes `enabled` from
 * the second — so neither host keeps a stale row.
 *
 * `Properties` is implemented by hand rather than through dbus-java's
 * annotations: Plasma drops an item whose `GetAll` carries one wrong
 * signature, so every value here states its own.
 *
 * [send] is the connection's `sendMessage`, taken as a function so the menu
 * never holds the connection and a test can export it on a bus of its own.
 */
@Suppress("TooManyFunctions") // the wire interface plus Properties; nothing here is optional
class DbusMenu(
    private val onAction: (IndicatorAction) -> Unit,
    private val send: (DBusSignal) -> Unit,
) : DbusMenuInterface,
    Properties {
    @Volatile
    private var entries: List<MenuEntry> = emptyList()

    @Volatile
    private var revision: Long = 1

    override fun getObjectPath(): String = MENU_PATH

    fun update(newEntries: List<MenuEntry>) {
        entries = newEntries
        revision += 1
        send(DbusMenuInterface.LayoutUpdated(MENU_PATH, UInt32(revision), ROOT_ID))
        val updated = newEntries.map { DbusMenuInterface.ItemProperties(it.id, it.properties()) }
        send(DbusMenuInterface.ItemsPropertiesUpdated(MENU_PATH, updated, emptyList()))
    }

    override fun GetLayout(
        parentId: Int,
        recursionDepth: Int,
        propertyNames: List<String>,
    ): DbusMenuInterface.Layout<UInt32, DbusMenuInterface.LayoutItem> {
        val wanted = propertyNames.toSet()
        val rows = entries.map { Variant(DbusMenuInterface.LayoutItem(it.id, it.properties(wanted), emptyList())) }
        val item =
            if (parentId == ROOT_ID) {
                DbusMenuInterface.LayoutItem(ROOT_ID, mapOf("children-display" to Variant("submenu")), rows)
            } else {
                val row = entries.firstOrNull { it.id == parentId }
                DbusMenuInterface.LayoutItem(parentId, row?.properties(wanted).orEmpty(), emptyList())
            }
        return DbusMenuInterface.Layout(UInt32(revision), item)
    }

    override fun GetGroupProperties(
        ids: List<Int>,
        propertyNames: List<String>,
    ): List<DbusMenuInterface.ItemProperties> {
        val wanted = propertyNames.toSet()
        return entries.filter { it.id in ids }.map { DbusMenuInterface.ItemProperties(it.id, it.properties(wanted)) }
    }

    override fun GetProperty(
        id: Int,
        name: String,
    ): Variant<*> = entries.firstOrNull { it.id == id }?.properties()?.get(name) ?: Variant("")

    override fun Event(
        id: Int,
        eventId: String,
        data: Variant<*>,
        timestamp: UInt32,
    ) {
        if (eventId != EVENT_CLICKED) return
        entries.firstOrNull { it.id == id }?.action?.let(onAction)
    }

    override fun AboutToShow(id: Int): Boolean = false

    override fun <A : Any?> Get(
        interfaceName: String,
        propertyName: String,
    ): A {
        @Suppress("UNCHECKED_CAST")
        return (menuProperties()[propertyName] ?: Variant("")) as A
    }

    override fun <A : Any?> Set(
        interfaceName: String,
        propertyName: String,
        value: A,
    ) = Unit

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> = menuProperties()

    private fun menuProperties(): Map<String, Variant<*>> =
        mapOf(
            "Version" to Variant(UInt32(DBUSMENU_VERSION)),
            "Status" to Variant("normal"),
            "TextDirection" to Variant("ltr"),
            "IconThemePath" to Variant(emptyList<String>(), "as"),
        )

    private fun MenuEntry.properties(wanted: Set<String> = emptySet()): Map<String, Variant<*>> {
        val all =
            if (action == null) {
                mapOf("type" to Variant("separator"), "visible" to Variant(true))
            } else {
                mapOf("label" to Variant(label), "enabled" to Variant(enabled), "visible" to Variant(true))
            }
        return if (wanted.isEmpty()) all else all.filterKeys { it in wanted }
    }
}
