package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeNetworkTest {
    @Test
    fun theDefaultParses() = assertEquals("192.168.1.0/24", HomeNetwork.parse(HomeNetwork.DEFAULT).toString())

    @Test
    fun hostBitsAreCleared() = assertEquals("192.168.1.0/24", HomeNetwork.parse("192.168.1.1/24").toString())

    @Test
    fun aBareAddressIsASingleHost() = assertEquals("192.168.1.1/32", HomeNetwork.parse(" 192.168.1.1 ").toString())

    @Test
    fun eachPrivateRangeIsAccepted() {
        listOf("10.1.0.0/16", "172.20.5.0/24", "192.168.0.0/16", "172.31.255.255/32").forEach {
            assertEquals(it, HomeNetwork.parse(it).toString())
        }
    }

    @Test
    fun equalValuesAreEqual() {
        assertEquals(HomeNetwork.parse("192.168.1.0/24"), HomeNetwork.parse("192.168.1.77/24"))
        assertEquals(HomeNetwork.parse("192.168.1.0/24").hashCode(), HomeNetwork.parse("192.168.1.77/24").hashCode())
    }

    @Test
    fun refusals() {
        mapOf(
            "nonsense" to "must be an IPv4 subnet",
            "" to "must be an IPv4 subnet",
            "192.168.1.0/33" to "must be an IPv4 subnet",
            "192.168.1.0/" to "must be an IPv4 subnet",
            "192.168.1/24" to "must be an IPv4 subnet",
            "192.168.1.256/32" to "must be an IPv4 subnet",
            "+192.168.1.0/24" to "must be an IPv4 subnet",
            "192.168.1.0/+24" to "must be an IPv4 subnet",
            "fd00::/64" to "must be an IPv4 subnet",
            "8.8.8.0/24" to "must lie inside",
            "127.0.0.0/24" to "must lie inside",
            "169.254.0.0/16" to "must lie inside",
            "172.32.0.0/24" to "must lie inside",
            "192.168.0.0/15" to "must lie inside",
            "10.0.0.0/8" to "no wider than /16",
            "172.16.0.0/12" to "no wider than /16",
            "10.0.0.0/24" to "must not overlap 10.0.0.0/24",
            "10.0.0.128/25" to "must not overlap 10.0.0.0/24",
            "10.0.0.0/16" to "must not overlap 10.0.0.0/24",
            "10.0.0.2" to "must not overlap 10.0.0.0/24",
        ).forEach { (text, message) ->
            val error = assertFailsWith<IllegalArgumentException>(text) { HomeNetwork.parse(text) }
            assertContains(error.message.orEmpty(), message, message = text)
        }
    }

    @Test
    fun parseOrNullReturnsNullOnRefusal() {
        assertNull(HomeNetwork.parseOrNull("8.8.8.0/24"))
        assertEquals("10.9.0.0/16", HomeNetwork.parseOrNull("10.9.0.0/16").toString())
    }

    @Test
    fun carveOutReplacesOnlyTheContainingRange() {
        val out = HomeNetwork.parse("192.168.1.0/24").carveOut(listOf("10.0.0.0/8", "192.168.0.0/16", "fc00::/7"))
        assertEquals(
            listOf(
                "10.0.0.0/8",
                "192.168.0.0/24",
                "192.168.2.0/23",
                "192.168.4.0/22",
                "192.168.8.0/21",
                "192.168.16.0/20",
                "192.168.32.0/19",
                "192.168.64.0/18",
                "192.168.128.0/17",
                "fc00::/7",
            ),
            out,
        )
    }

    @Test
    fun carvingOutAWholeRangeRemovesIt() =
        assertEquals(
            listOf("10.0.0.0/8"),
            HomeNetwork.parse("192.168.0.0/16").carveOut(listOf("10.0.0.0/8", "192.168.0.0/16")),
        )

    @Test
    fun carvingOutTheLastSubnetOfARange() =
        assertEquals("192.168.0.0/17", HomeNetwork.parse("192.168.255.0/24").carveOut(listOf("192.168.0.0/16")).first())

    @Test
    fun aHomeNetworkInOneRangeLeavesTheOthersAlone() {
        val ranges = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "169.254.0.0/16")
        val out = HomeNetwork.parse("172.16.0.0/16").carveOut(ranges)
        assertEquals(listOf("10.0.0.0/8"), out.take(1))
        assertEquals(listOf("192.168.0.0/16", "127.0.0.0/8", "169.254.0.0/16"), out.takeLast(3))
        assertEquals(
            listOf("172.17.0.0/16", "172.18.0.0/15", "172.20.0.0/14", "172.24.0.0/13"),
            out.drop(1).dropLast(3),
        )
    }

    /**
     * Every other address in the parent range stays blocked and no address of
     * the home network does, with no two result ranges overlapping. Sampled
     * on every /24 boundary and its last address, plus the home network's own
     * edges, which is where an off-by-one would show.
     */
    @Test
    fun carveOutCoversEverythingElse() {
        listOf(
            "192.168.1.0/24" to "192.168.0.0/16",
            "172.20.5.0/24" to "172.16.0.0/12",
            "10.9.0.0/16" to "10.0.0.0/8",
            "192.168.7.42/32" to "192.168.0.0/16",
            "192.168.255.0/24" to "192.168.0.0/16",
        ).forEach { (homeText, parentText) ->
            val home = HomeNetwork.parse(homeText)
            val parent = Cidr.parse(parentText)
            val result = home.carveOut(listOf(parentText)).map(Cidr::parse)
            result.forEachIndexed { i, a ->
                result.drop(i + 1).forEach { b -> assertFalse(a.overlaps(b), "$homeText: $a overlaps $b") }
            }
            val samples =
                (0 until (parent.size / 256)).flatMap { block ->
                    val base = parent.network + block * 256
                    listOf(base, base + 255)
                } + listOf(home.network - 1, home.network, home.network + home.size - 1, home.network + home.size)
            samples.filter { parent.contains(it) }.forEach { address ->
                val inHome = address >= home.network && address < home.network + home.size
                val covered = result.any { it.contains(address) }
                assertTrue(covered != inHome, "$homeText: ${Cidr.format(address)} covered=$covered inHome=$inHome")
            }
        }
    }

    @Test
    fun refusalOfNamesTheRuleParseThrows() {
        mapOf(
            "nonsense" to HomeNetwork.Refusal.NOT_A_SUBNET,
            "8.8.8.0/24" to HomeNetwork.Refusal.NOT_PRIVATE,
            "172.16.0.0/12" to HomeNetwork.Refusal.TOO_WIDE,
            "10.0.0.0/24" to HomeNetwork.Refusal.TUNNEL_OVERLAP,
        ).forEach { (text, refusal) ->
            assertEquals(refusal, HomeNetwork.refusalOf(text), text)
            val error = assertFailsWith<IllegalArgumentException>(text) { HomeNetwork.parse(text) }
            assertEquals(refusal.message, error.message, text)
        }
        assertNull(HomeNetwork.refusalOf("192.168.2.0/24"))
    }
}
