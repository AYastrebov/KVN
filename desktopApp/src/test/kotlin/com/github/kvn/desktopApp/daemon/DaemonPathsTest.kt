package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DaemonPathsTest {
    @Test
    fun theSocketIsWhereTheDaemonBindsIt() {
        // Matches shoesd's DEFAULT_SOCKET_PATH exactly. The socket is inside a
        // directory the daemon creates 0750 root:group, which is what closes
        // the window between the socket appearing and its mode being set — so
        // the directory is part of the path, not decoration.
        assertEquals("/var/run/shoesd/shoesd.sock", DaemonPaths.socket.toString())
    }

    @Test
    fun theBundledBinaryIsNamedShoesd() {
        // Null off a packaged run; the name is what matters when it is not.
        val binary = DaemonPaths.bundledBinary()
        if (binary != null) assertTrue(binary.endsWith("shoesd"), "$binary")
    }
}
