package com.github.kvn.component

import com.github.kvn.engine.HomeNetwork
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.homeNetworks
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
        assertEquals(listOf(HomeNetwork.DEFAULT), state.homeNetworks.toList())
    }

    @Test
    fun switchingOnKeepsATypedValue() {
        val state = state(FormProtocol.SSTP)
        state.homeNetworks[0] = "10.9.0.0/16"
        state.switchHomeNetwork(true)
        assertEquals(listOf("10.9.0.0/16"), state.homeNetworks.toList())
    }

    @Test
    fun theLinkCarriesHomeWhenOn() {
        both.forEach { protocol ->
            val state = state(protocol)
            state.switchHomeNetwork(true)
            val input = state.toInput()
            assertTrue(input.isComplete(), "$protocol")
            assertEquals(
                "192.168.1.0/24",
                parseShareLink(input.toShareLink()).homeNetworks.joinToString(","),
                "$protocol",
            )
        }
    }

    @Test
    fun theLinkWritesTheNormalisedSubnet() {
        val state = state(FormProtocol.OPENCONNECT)
        state.switchHomeNetwork(true)
        state.homeNetworks[0] = "192.168.7.42/24"
        assertTrue("home=192.168.7.0%2F24" in state.toInput().toShareLink(), state.toInput().toShareLink())
    }

    @Test
    fun theLinkHasNoHomeWhenOff() {
        both.forEach { protocol ->
            val state = state(protocol)
            state.switchHomeNetwork(true)
            state.switchHomeNetwork(false)
            assertEquals(
                listOf(HomeNetwork.DEFAULT),
                state.homeNetworks.toList(),
                "the field keeps its value for the switch back",
            )
            val link = state.toInput().toShareLink()
            assertFalse("home=" in link, link)
            assertEquals(emptyList(), parseShareLink(link).homeNetworks)
        }
    }

    @Test
    fun aBadHomeNetworkIsMarkedAndHoldsSave() {
        val sstp = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        sstp.homeNetworks[0] = "8.8.8.0/24"
        assertTrue(SstpField.HOME_NETWORK in sstp.toInput().sstpInvalidFields())
        assertFalse(sstp.toInput().isComplete())

        val openConnect = state(FormProtocol.OPENCONNECT).apply { switchHomeNetwork(true) }
        openConnect.homeNetworks[0] = "10.0.0.0/24"
        assertTrue(OpenConnectField.HOME_NETWORK in openConnect.toInput().openConnectInvalidFields())
        assertFalse(openConnect.toInput().isComplete())
    }

    @Test
    fun onButBlankHoldsSaveWithoutMarkingTheField() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        state.homeNetworks[0] = " "
        assertFalse(SstpField.HOME_NETWORK in state.toInput().sstpInvalidFields())
        assertFalse(state.toInput().isComplete())
    }

    @Test
    fun aBadValueLeftWhileOffDoesNotHoldSave() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        state.homeNetworks[0] = "8.8.8.0/24"
        state.switchHomeNetwork(false)
        assertTrue(state.toInput().sstpInvalidFields().isEmpty())
        assertTrue(state.toInput().isComplete())
    }

    @Test
    fun editingAServerWithAHomeNetworkShowsItOn() {
        val home = HomeNetwork.parse("172.20.5.0/24")
        listOf(
            FormProtocol.SSTP to SstpConfig("u", "p", "vpn.example.org", homeNetworks = listOf(home)),
            FormProtocol.OPENCONNECT to OpenConnectConfig("u", "p", "vpn.example.org", homeNetworks = listOf(home)),
        ).forEach { (protocol, config) ->
            val state = ConfigFormState(protocol, config, "Home")
            assertTrue(state.homeNetworkOn, "$protocol")
            assertEquals(listOf("172.20.5.0/24"), state.homeNetworks.toList(), "$protocol")
        }
        assertFalse(ConfigFormState(FormProtocol.SSTP, SstpConfig("u", "p", "vpn.example.org"), "x").homeNetworkOn)
    }

    @Test
    fun pastingAKeeneticAddressKeepsTheHomeNetwork() {
        both.forEach { protocol ->
            val state = state(protocol)
            state.switchHomeNetwork(true)
            state.homeNetworks[0] = "192.168.7.0/24"
            state.updateAddress("https://1234.name.keenetic.pro/?abc")
            assertTrue(state.homeNetworkOn, "$protocol")
            assertEquals(listOf("192.168.7.0/24"), state.homeNetworks.toList(), "$protocol")
            assertEquals("1234.name.keenetic.pro", state.address, "$protocol")
        }
    }

    /** The field says which rule a value breaks, so a red field is never left unexplained. */
    @Test
    fun theFieldNamesTheRuleARefusedValueBreaks() {
        val state = state(FormProtocol.OPENCONNECT).apply { switchHomeNetwork(true) }
        state.homeNetworks[0] = "10.0.0.0/24"
        assertEquals(HomeNetwork.Refusal.TUNNEL_OVERLAP, state.toInput().homeNetworkRefusals().single())
        state.homeNetworks[0] = "172.16.0.0/12"
        assertEquals(HomeNetwork.Refusal.TOO_WIDE, state.toInput().homeNetworkRefusals().single())
        state.homeNetworks[0] = "192.168.7.0/24"
        assertNull(state.toInput().homeNetworkRefusals().single())
        state.homeNetworks[0] = "10.0.0.0/24"
        state.switchHomeNetwork(false)
        assertNull(state.toInput().homeNetworkRefusals().single(), "nothing is refused while the switch is off")
    }

    @Test
    fun severalSubnetsGoIntoOneHomeParameter() {
        both.forEach { protocol ->
            val state = state(protocol).apply { switchHomeNetwork(true) }
            state.addHomeNetwork()
            state.homeNetworks[1] = "10.9.4.1/16"
            val input = state.toInput()
            assertTrue(input.isComplete(), "$protocol")
            val link = input.toShareLink()
            assertTrue("home=192.168.1.0%2F24,10.9.0.0%2F16" in link, link)
            assertEquals("192.168.1.0/24,10.9.0.0/16", parseShareLink(link).homeNetworks.joinToString(","), "$protocol")
        }
    }

    @Test
    fun noMoreThanTheMostCanBeAdded() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        repeat(HomeNetwork.MAX + 2) { state.addHomeNetwork() }
        assertEquals(HomeNetwork.MAX, state.homeNetworks.size)
        assertFalse(state.canAddHomeNetwork)
    }

    @Test
    fun theLastFieldCannotBeRemoved() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        state.addHomeNetwork()
        state.homeNetworks[1] = "10.9.0.0/16"
        state.removeHomeNetwork(0)
        assertEquals(listOf("10.9.0.0/16"), state.homeNetworks.toList())
        state.removeHomeNetwork(0)
        assertEquals(listOf("10.9.0.0/16"), state.homeNetworks.toList())
    }

    /** The later of two overlapping fields is the one marked, with the overlap as its reason. */
    @Test
    fun anOverlappingFieldIsMarkedAndHoldsSave() {
        val state = state(FormProtocol.OPENCONNECT).apply { switchHomeNetwork(true) }
        state.addHomeNetwork()
        state.homeNetworks[1] = "192.168.1.128/25"
        assertEquals(listOf(null, HomeNetwork.Refusal.OVERLAP), state.toInput().homeNetworkRefusals())
        assertTrue(OpenConnectField.HOME_NETWORK in state.toInput().openConnectInvalidFields())
        assertFalse(state.toInput().isComplete())
        assertFalse("home=" in state.toInput().toShareLink())
    }

    @Test
    fun anEmptyAddedFieldHoldsSaveWithoutMarking() {
        val state = state(FormProtocol.SSTP).apply { switchHomeNetwork(true) }
        state.addHomeNetwork()
        assertEquals(listOf(null, null), state.toInput().homeNetworkRefusals())
        assertFalse(state.toInput().isComplete())
    }

    @Test
    fun editingAServerWithSeveralShowsEach() {
        val homes = HomeNetwork.parseList("192.168.1.0/24,10.9.0.0/16")
        val state =
            ConfigFormState(FormProtocol.SSTP, SstpConfig("u", "p", "vpn.example.org", homeNetworks = homes), "x")
        assertTrue(state.homeNetworkOn)
        assertEquals(listOf("192.168.1.0/24", "10.9.0.0/16"), state.homeNetworks.toList())
    }
}
