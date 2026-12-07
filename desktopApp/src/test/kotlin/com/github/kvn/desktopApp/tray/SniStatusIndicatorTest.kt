package com.github.kvn.desktopApp.tray

import com.github.kvn.engine.VpnState
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.UInt32
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SniStatusIndicatorTest {
    private lateinit var bus: PrivateBus
    private lateinit var host: SessionBus
    private lateinit var client: SessionBus
    private lateinit var indicator: SniStatusIndicator
    private val actions = CopyOnWriteArrayList<IndicatorAction>()

    /** The shell's side of the protocol, recording who registers. */
    private class FakeWatcher : StatusNotifierWatcher {
        val registered = CopyOnWriteArrayList<String>()

        @Volatile
        var latch = CountDownLatch(1)

        /** How many registrations to refuse first — a watcher whose name is up before its object is. */
        @Volatile
        var refusals = 0

        override fun getObjectPath(): String = WATCHER_PATH

        @Suppress("ktlint:standard:function-naming", "FunctionNaming")
        override fun RegisterStatusNotifierItem(service: String) {
            if (refusals > 0) {
                refusals -= 1
                throw DBusExecutionException("not ready")
            }
            registered += service
            latch.countDown()
        }
    }

    private val watcher = FakeWatcher()

    @BeforeTest
    fun startHostAndItem() {
        PrivateBus.assumeAvailable()
        registerComposeGraphics()
        bus = PrivateBus.start()
        host = SessionBus.forAddress(bus.address)
        host.connection.requestBusName(WATCHER_NAME)
        host.connection.exportObject(WATCHER_PATH, watcher)
        client = SessionBus.forAddress(bus.address)
        val initial = indicatorStateFor(VpnState.Disconnected, "srv", testStrings)
        indicator = SniStatusIndicator(client, initial) { actions += it }
        assertTrue(watcher.latch.await(2, TimeUnit.SECONDS), "the item never registered")
    }

    @AfterTest
    fun tearDown() {
        if (::indicator.isInitialized) indicator.close()
        if (::client.isInitialized) client.close()
        if (::host.isInitialized) host.close()
        if (::bus.isInitialized) bus.close()
    }

    private fun itemProperties(): Properties =
        host.connection.getRemoteObject(indicator.busName, SNI_PATH, Properties::class.java, false)

    private fun item(): StatusNotifierItem =
        host.connection.getRemoteObject(indicator.busName, SNI_PATH, StatusNotifierItem::class.java, false)

    @Test
    fun registersUnderItsOwnBusNameAndAnswersGetAll() {
        assertTrue(Regex("""org\.kde\.StatusNotifierItem-\d+-1""").matches(watcher.registered.single()))
        val all = itemProperties().GetAll(SNI_INTERFACE)
        assertEquals("ApplicationStatus", all.getValue("Category").value)
        assertEquals("kvn", all.getValue("Id").value)
        assertEquals("KVN", all.getValue("Title").value)
        assertEquals("Active", all.getValue("Status").value)
        assertEquals(true, all.getValue("ItemIsMenu").value)
        // `u` in the spec: Plasma reads it as such, and an `i` is a type mismatch it may drop the item over.
        assertEquals(UInt32(0), all.getValue("WindowId").value)
        assertEquals(MENU_PATH, (all.getValue("Menu").value as DBusPath).path)
        // Structs inside a received variant arrive as Object[] — as a host sees them.
        val pixmaps = (all.getValue("IconPixmap").value as List<*>).map { it as Array<*> }
        assertEquals(listOf(22, 24, 32, 48), pixmaps.map { it[0] })
        // A byte array inside a received struct arrives as a List<Byte>.
        pixmaps.forEach { assertEquals((it[0] as Int) * (it[1] as Int) * 4, (it[2] as List<*>).size) }
        val tooltip = all.getValue("ToolTip").value as Array<*>
        assertEquals("not connected", tooltip[2])
    }

    @Test
    fun theMenuIsReachableBesideTheItem() {
        val menu = host.connection.getRemoteObject(indicator.busName, MENU_PATH, DbusMenuInterface::class.java, false)
        val layout = menu.GetLayout(0, -1, emptyList()).layout
        assertEquals(5, layout.children.size)
    }

    @Test
    fun anUpdateSignalsTheNewStatusIconAndTooltip() {
        val status = CountDownLatch(1)
        val icon = CountDownLatch(1)
        val tooltip = CountDownLatch(1)
        host.connection.addSigHandler(
            StatusNotifierItem.NewStatus::class.java,
            DBusSigHandler<StatusNotifierItem.NewStatus> { status.countDown() },
        )
        host.connection.addSigHandler(
            StatusNotifierItem.NewIcon::class.java,
            DBusSigHandler<StatusNotifierItem.NewIcon> { icon.countDown() },
        )
        host.connection.addSigHandler(
            StatusNotifierItem.NewToolTip::class.java,
            DBusSigHandler<StatusNotifierItem.NewToolTip> { tooltip.countDown() },
        )
        indicator.update(indicatorStateFor(VpnState.Error("boom"), "srv", testStrings))
        assertTrue(status.await(2, TimeUnit.SECONDS), "no NewStatus")
        assertTrue(icon.await(2, TimeUnit.SECONDS), "no NewIcon")
        assertTrue(tooltip.await(2, TimeUnit.SECONDS), "no NewToolTip")
        val reported =
            itemProperties()
                .GetAll(SNI_INTERFACE)
                .getValue("Status")
        assertEquals("NeedsAttention", reported.value)
    }

    @Test
    fun activateOpensTheWindow() {
        item().Activate(0, 0)
        assertEquals(listOf(IndicatorAction.OPEN), actions.toList())
    }

    /**
     * A shell that owns the watcher name before its object answers refuses
     * the first registration. The item must try again rather than give up on
     * that owner, and must not call itself available on a refusal — closing
     * the window then would hide it with no icon to bring it back.
     */
    @Test
    fun aRefusedRegistrationIsRetriedAndAvailableFollowsTheSuccess() {
        watcher.refusals = 1
        watcher.latch = CountDownLatch(1)
        host.connection.releaseBusName(WATCHER_NAME)
        assertTrue(awaitAvailability(false), "the item still thinks a watcher is there")
        host.connection.requestBusName(WATCHER_NAME)
        assertTrue(watcher.latch.await(5, TimeUnit.SECONDS), "no registration after the refusal")
        assertEquals(0, watcher.refusals, "the refusal was never met")
        assertEquals(2, watcher.registered.size, "exactly one retry should have landed")
        assertTrue(awaitAvailability(true), "available must follow the successful retry")
    }

    @Test
    fun aWatcherThatComesBackGetsASecondRegistration() {
        assertTrue(indicator.available)
        watcher.latch = CountDownLatch(1)
        host.connection.releaseBusName(WATCHER_NAME)
        assertTrue(awaitAvailability(false), "the item still thinks a watcher is there")
        host.connection.requestBusName(WATCHER_NAME)
        assertTrue(watcher.latch.await(2, TimeUnit.SECONDS), "no re-registration after the watcher changed owner")
        assertEquals(2, watcher.registered.size)
        assertTrue(awaitAvailability(true), "the item never noticed the watcher was back")
    }

    /** NameOwnerChanged arrives on the bus thread, so a change is polled for, briefly. */
    private fun awaitAvailability(expected: Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (indicator.available != expected && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
        return indicator.available == expected
    }

    private companion object {
        const val POLL_MS = 20L
    }
}
