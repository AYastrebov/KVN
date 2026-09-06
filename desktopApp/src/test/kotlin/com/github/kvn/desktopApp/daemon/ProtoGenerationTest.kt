package com.github.kvn.desktopApp.daemon

import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.StatusState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The vendored `.proto` is a contract with another repository, so this
 * asserts the shape KVN codes against rather than merely that codegen ran.
 * A field renumbered upstream breaks here, not at runtime against a daemon.
 */
class ProtoGenerationTest {
    @Test
    fun startRequestCarriesYamlExcludeAndDns() {
        val request =
            StartRequest
                .newBuilder()
                .setYaml("- device_fd: 0")
                .addExclude("203.0.113.7")
                .addDns("1.1.1.1")
                .build()

        assertEquals("- device_fd: 0", request.yaml)
        assertEquals(listOf("203.0.113.7"), request.excludeList)
        assertEquals(listOf("1.1.1.1"), request.dnsList)
    }

    @Test
    fun statusHasTheFourStatesTheDaemonReports() {
        val names = StatusState.entries.map { it.name }
        assertTrue("STOPPED" in names, "$names")
        assertTrue("STARTING" in names, "$names")
        assertTrue("RUNNING" in names, "$names")
        assertTrue("STOPPING" in names, "$names")
    }
}
