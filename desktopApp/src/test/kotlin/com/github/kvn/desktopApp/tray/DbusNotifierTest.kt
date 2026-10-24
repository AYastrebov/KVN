package com.github.kvn.desktopApp.tray

import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DbusNotifierTest {
    private lateinit var bus: PrivateBus
    private lateinit var server: SessionBus
    private lateinit var client: SessionBus

    /** What a shell's notification server sees, recorded. */
    private class RecordingNotifications : Notifications {
        data class Call(
            val appName: String,
            val replacesId: UInt32,
            val appIcon: String,
            val summary: String,
            val body: String,
            val actions: List<String>,
            val hints: Map<String, Variant<*>>,
            val expireTimeout: Int,
        )

        val calls = CopyOnWriteArrayList<Call>()

        /** What this server claims it can do; a markup-capable one parses the body. */
        @Volatile
        var capabilities: List<String> = listOf("body")

        override fun getObjectPath(): String = NOTIFICATIONS_PATH

        @Suppress("ktlint:standard:function-naming", "FunctionNaming")
        override fun GetCapabilities(): List<String> = capabilities

        @Suppress("ktlint:standard:function-naming", "FunctionNaming", "LongParameterList")
        override fun Notify(
            appName: String,
            replacesId: UInt32,
            appIcon: String,
            summary: String,
            body: String,
            actions: List<String>,
            hints: Map<String, Variant<*>>,
            expireTimeout: Int,
        ): UInt32 {
            calls += Call(appName, replacesId, appIcon, summary, body, actions, hints, expireTimeout)
            return UInt32(7)
        }
    }

    private val recorder = RecordingNotifications()

    @BeforeTest
    fun startBus() {
        PrivateBus.assumeAvailable()
        bus = PrivateBus.start()
        server = SessionBus.forAddress(bus.address)
        server.connection.requestBusName(NOTIFICATIONS_NAME)
        server.connection.exportObject(NOTIFICATIONS_PATH, recorder)
        client = SessionBus.forAddress(bus.address)
    }

    @AfterTest
    fun stopBus() {
        if (::client.isInitialized) client.close()
        if (::server.isInitialized) server.close()
        if (::bus.isInitialized) bus.close()
    }

    @Test
    fun aNotificationReachesTheServerWithTheAppsDesktopEntry() {
        DbusNotifier(client).notify(Announcement("Connected", "via srv"))
        val call = recorder.calls.single()
        assertEquals("KVN", call.appName)
        assertEquals(UInt32(0), call.replacesId)
        assertEquals("", call.appIcon)
        assertEquals("Connected", call.summary)
        assertEquals("via srv", call.body)
        assertEquals(emptyList(), call.actions)
        assertEquals("kvn-KVN", call.hints.getValue("desktop-entry").value)
        assertEquals(-1, call.expireTimeout)
    }

    @Test
    fun aMarkupServerGetsTheBodyEscapedAndAPlainOneGetsItAsIs() {
        val body = "via <Office> & co"
        recorder.capabilities = listOf("body", "body-markup")
        DbusNotifier(client).notify(Announcement("Connected", body))
        assertEquals("via &lt;Office&gt; &amp; co", recorder.calls.last().body)

        recorder.capabilities = listOf("body")
        DbusNotifier(client).notify(Announcement("Connected", body))
        assertEquals(body, recorder.calls.last().body)
    }

    @Test
    fun theWatcherProbeSeesAnOwnedNameAndNotAnUnownedOne() {
        assertEquals(true, client.hasOwner(NOTIFICATIONS_NAME))
        assertEquals(false, client.hasOwner("org.kde.StatusNotifierWatcher"))
    }

    @Test
    fun connectOrNullIsNullWithoutASessionBusAddress() {
        assertEquals(null, SessionBus.connectOrNull { null })
    }
}
