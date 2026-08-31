package com.github.kvn.component

import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ConfigFormStateTest {
    @Test
    fun hysteria2SeedsAndRoundTripsPortHoppingAndInsecure() {
        // The loss happened in seeding: the state never read these fields, so
        // toInput() rebuilt the config without them.
        val config =
            Hysteria2Config(
                password = "p",
                host = "203.0.113.7",
                port = 20000,
                verify = false,
                portHopping = "20000-50000",
            )

        val state = ConfigFormState(FormProtocol.HYSTERIA2, config, "HY2")
        val reparsed = assertIs<Hysteria2Config>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("20000-50000", reparsed.portHopping)
        assertFalse(reparsed.verify)
    }
}
