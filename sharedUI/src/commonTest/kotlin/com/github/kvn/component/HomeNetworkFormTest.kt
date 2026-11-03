package com.github.kvn.component

import com.github.kvn.engine.HomeNetwork
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.homeNetwork
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Made-up hosts and accounts; the home network values are documentation-style private subnets. */
class HomeNetworkFormTest {
    private fun state(protocol: FormProtocol): ConfigFormState =
        ConfigFormState(protocol, null, "Home").apply {
            address = "vpn.example.org"
            username = "user"
            password = "pw"
        }

    private val both = listOf(FormProtocol.SSTP, FormProtocol.OPENCONNECT)

    @Test
    fun switchingOnFillsTheDefault() {
        val state = state(FormProtocol.SSTP)
        state.switchHomeNetwork(true)
        assertTrue(state.homeNetworkOn)
        assertEquals(HomeNetwork.DEFAULT, state.homeNetwork)
    }

    @Test
    fun switchingOnKeepsATypedValue() {
        val state = state(FormProtocol.SSTP)
        state.homeNetwork = "10.9.0.0/16"
        state.switchHomeNetwork(true)
        assertEquals("10.9.0.0/16", state.homeNetwork)
    }

    @Test
    fun theLinkCarriesHomeWhenOn() {
        both.forEach { protocol ->
            val state = state(protocol)
            state.switchHomeNetwork(true)
            val input = state.toInput()
            assertTrue(input.isComplete(), "$protocol")
            assertEquals("192.168.1.0/24", parseShareLink(input.toShareLink()).homeNetwork.toString(), "$protocol")
        }
    }

    @Test
    fun theLinkWritesTheNormalisedSubnet() {
        val state = state(FormProtocol.OPENCONNECT)
        state.switchHomeNetwork(true)
        state.homeNetwork = "192.168.7.42/24"
        assertTrue("home=192.168.7.0%2F24" in state.toInput().toShareLink(), state.toInput().toShareLink())
    }

    @Test
    fun theLinkHasNoHomeWhenOff() {
        both.forEach { protocol ->
            val state = state(protocol)
            state.switchHomeNetwork(true)
            state.switchHomeNetwork(false)
            assertEquals(HomeNetwork.DEFAULT, state.homeNetwork, "the field keeps its value for the switch back")
            val link = state.toInput().toShareLink()
            assertFalse("home=" in link, link)
            assertNull(parseShareLink(link).homeNetwork)
        }
    }

    @Test
    fun aBadHomeNetworkIsMarkedAndHoldsSave() {
        val sstp = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        sstp.homeNetwork = "8.8.8.0/24"
        assertTrue(SstpField.HOME_NETWORK in sstp.toInput().sstpInvalidFields())
        assertFalse(sstp.toInput().isComplete())

        val openConnect = state(FormProtocol.OPENCONNECT).apply { switchHomeNetwork(true) }
        openConnect.homeNetwork = "10.0.0.0/24"
        assertTrue(OpenConnectField.HOME_NETWORK in openConnect.toInput().openConnectInvalidFields())
        assertFalse(openConnect.toInput().isComplete())
    }

    @Test
    fun onButBlankHoldsSaveWithoutMarkingTheField() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        state.homeNetwork = " "
        assertFalse(SstpField.HOME_NETWORK in state.toInput().sstpInvalidFields())
        assertFalse(state.toInput().isComplete())
    }

    @Test
    fun aBadValueLeftWhileOffDoesNotHoldSave() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        state.homeNetwork = "8.8.8.0/24"
        state.switchHomeNetwork(false)
        assertTrue(state.toInput().sstpInvalidFields().isEmpty())
        assertTrue(state.toInput().isComplete())
    }

    @Test
    fun editingAServerWithAHomeNetworkShowsItOn() {
        val home = HomeNetwork.parse("172.20.5.0/24")
        listOf(
            FormProtocol.SSTP to SstpConfig("u", "p", "vpn.example.org", homeNetwork = home),
            FormProtocol.OPENCONNECT to OpenConnectConfig("u", "p", "vpn.example.org", homeNetwork = home),
        ).forEach { (protocol, config) ->
            val state = ConfigFormState(protocol, config, "Home")
            assertTrue(state.homeNetworkOn, "$protocol")
            assertEquals("172.20.5.0/24", state.homeNetwork, "$protocol")
        }
        assertFalse(ConfigFormState(FormProtocol.SSTP, SstpConfig("u", "p", "vpn.example.org"), "x").homeNetworkOn)
    }

    @Test
    fun pastingAKeeneticAddressKeepsTheHomeNetwork() {
        both.forEach { protocol ->
            val state = state(protocol)
            state.switchHomeNetwork(true)
            state.homeNetwork = "192.168.7.0/24"
            state.updateAddress("https://1234.name.keenetic.pro/?abc")
            assertTrue(state.homeNetworkOn, "$protocol")
            assertEquals("192.168.7.0/24", state.homeNetwork, "$protocol")
            assertEquals("1234.name.keenetic.pro", state.address, "$protocol")
        }
    }

    /** The field says which rule a value breaks, so a red field is never left unexplained. */
    @Test
    fun theFieldNamesTheRuleARefusedValueBreaks() {
        val state = state(FormProtocol.OPENCONNECT).apply { switchHomeNetwork(true) }
        state.homeNetwork = "10.0.0.0/24"
        assertEquals(HomeNetwork.Refusal.TUNNEL_OVERLAP, state.toInput().homeNetworkRefusal())
        state.homeNetwork = "172.16.0.0/12"
        assertEquals(HomeNetwork.Refusal.TOO_WIDE, state.toInput().homeNetworkRefusal())
        state.homeNetwork = "192.168.7.0/24"
        assertNull(state.toInput().homeNetworkRefusal())
        state.homeNetwork = "10.0.0.0/24"
        state.switchHomeNetwork(false)
        assertNull(state.toInput().homeNetworkRefusal(), "nothing is refused while the switch is off")
    }
}
