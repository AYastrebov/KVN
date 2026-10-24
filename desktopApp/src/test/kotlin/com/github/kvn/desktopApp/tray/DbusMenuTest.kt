package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.VpnState
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val BUS = "org.kvn.test.menu"

class DbusMenuTest {
    private lateinit var bus: PrivateBus
    private lateinit var server: SessionBus
    private lateinit var client: SessionBus
    private lateinit var menu: DbusMenu
    private val actions = CopyOnWriteArrayList<IndicatorAction>()

    private val disconnected = indicatorStateFor(VpnState.Disconnected, "srv", testStrings)
    private val connected = indicatorStateFor(VpnState.Connected(), "srv", testStrings)

    @BeforeTest
    fun export() {
        PrivateBus.assumeAvailable()
        bus = PrivateBus.start()
        server = SessionBus.forAddress(bus.address)
        server.connection.requestBusName(BUS)
        menu = DbusMenu({ actions += it }, server.connection::sendMessage)
        server.connection.exportObject(MENU_PATH, menu)
        menu.update(disconnected.menu)
        client = SessionBus.forAddress(bus.address)
    }

    @AfterTest
    fun tearDown() {
        if (::client.isInitialized) client.close()
        if (::server.isInitialized) server.close()
        if (::bus.isInitialized) bus.close()
    }

    private fun remote() = client.connection.getRemoteObject(BUS, MENU_PATH, DbusMenuInterface::class.java, false)

    private fun remoteProperties() = client.connection.getRemoteObject(BUS, MENU_PATH, Properties::class.java, false)

    /** A struct inside a received variant arrives as `Object[]` — which is also how a host sees it. */
    private fun rows(layout: DbusMenuInterface.Layout<UInt32, DbusMenuInterface.LayoutItem>): List<Array<*>> {
        val children = layout.layout.children
        return children.map { it.value as Array<*> }
    }

    private fun Array<*>.id() = this[0] as Int

    private fun Array<*>.property(name: String): Any? = ((this[1] as Map<*, *>)[name] as Variant<*>?)?.value

    @Test
    fun theLayoutIsTheFiveRowsUnderTheRoot() {
        val layout = remote().GetLayout(0, -1, emptyList())
        assertEquals(0, layout.layout.id)
        val display = layout.layout.properties.getValue("children-display")
        assertEquals("submenu", display.value)
        val rows = rows(layout)
        assertEquals(listOf(MENU_OPEN, MENU_CONNECT, MENU_DISCONNECT, MENU_SEPARATOR, MENU_QUIT), rows.map { it.id() })
        assertEquals(listOf("Open", "Connect", "Disconnect", null, "Quit"), rows.map { it.property("label") })
        assertEquals("separator", rows[3].property("type"))
        assertEquals(true, rows[1].property("enabled"))
        assertEquals(false, rows[2].property("enabled"))
    }

    @Test
    fun anUpdateBumpsTheRevisionAndSignalsBothWays() {
        val before = remote().GetLayout(0, -1, emptyList()).revision
        val layoutUpdated = CountDownLatch(1)
        val propertiesUpdated = CountDownLatch(1)
        client.connection.addSigHandler(
            DbusMenuInterface.LayoutUpdated::class.java,
            DBusSigHandler<DbusMenuInterface.LayoutUpdated> { layoutUpdated.countDown() },
        )
        client.connection.addSigHandler(
            DbusMenuInterface.ItemsPropertiesUpdated::class.java,
            DBusSigHandler<DbusMenuInterface.ItemsPropertiesUpdated> { propertiesUpdated.countDown() },
        )
        menu.update(connected.menu)
        assertTrue(layoutUpdated.await(2, TimeUnit.SECONDS), "no LayoutUpdated")
        assertTrue(propertiesUpdated.await(2, TimeUnit.SECONDS), "no ItemsPropertiesUpdated")
        val after = remote().GetLayout(0, -1, emptyList())
        assertTrue(after.revision.toLong() > before.toLong())
        val groups = remote().GetGroupProperties(listOf(MENU_CONNECT, MENU_DISCONNECT), listOf("enabled"))
        val enabled =
            groups.associate { group ->
                val flag = group.properties.getValue("enabled")
                group.id to flag.value
            }
        assertEquals(mapOf(MENU_CONNECT to false, MENU_DISCONNECT to true), enabled)
    }

    @Test
    fun aClickReachesTheAction() {
        remote().Event(MENU_CONNECT, "clicked", Variant(""), UInt32(0))
        remote().Event(MENU_QUIT, "hovered", Variant(""), UInt32(0))
        assertEquals(listOf(IndicatorAction.CONNECT), actions.toList())
    }

    @Test
    fun aboutToShowNeedsNoRefresh() {
        assertFalse(remote().AboutToShow(0))
    }

    @Test
    fun thePropertiesAreVersionThreeAndNormal() {
        val all = remoteProperties().GetAll(DBUSMENU_INTERFACE)
        assertEquals(UInt32(3), all.getValue("Version").value)
        assertEquals("normal", all.getValue("Status").value)
        assertEquals("ltr", all.getValue("TextDirection").value)
        assertEquals(emptyList<String>(), all.getValue("IconThemePath").value)
    }
}
