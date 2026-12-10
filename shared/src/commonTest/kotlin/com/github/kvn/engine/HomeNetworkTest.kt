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

    @Test
    fun aListIsReadOffCommasAndBlankIsNone() {
        assertEquals(
            listOf("192.168.1.0/24", "10.9.0.0/16"),
            HomeNetwork.parseList(" 192.168.1.7/24 , 10.9.0.0/16 ").map(HomeNetwork::toString),
        )
        assertEquals(emptyList(), HomeNetwork.parseList(""))
        assertEquals(emptyList(), HomeNetwork.parseList(" , "))
        assertEquals(listOf("172.20.5.0/24"), HomeNetwork.parseList("172.20.5.0/24").map(HomeNetwork::toString))
    }

    @Test
    fun aListOfMoreThanTheMostIsRefused() {
        val four = (1..HomeNetwork.MAX).joinToString(",") { "192.168.$it.0/24" }
        assertEquals(HomeNetwork.MAX, HomeNetwork.parseList(four).size)
        val error = assertFailsWith<IllegalArgumentException> { HomeNetwork.parseList("$four,192.168.99.0/24") }
        assertEquals(HomeNetwork.Refusal.TOO_MANY.message, error.message)
    }

    @Test
    fun overlappingNetworksAreRefusedWhicheverComesFirst() {
        listOf(
            "192.168.0.0/16,192.168.1.0/24",
            "192.168.1.0/24,192.168.0.0/16",
            "10.9.0.0/16,192.168.1.0/24,10.9.200.0/24",
            "192.168.1.0/24,192.168.1.77/24",
            "192.168.1.5,192.168.1.0/24",
        ).forEach { text ->
            val error = assertFailsWith<IllegalArgumentException>(text) { HomeNetwork.parseList(text) }
            assertEquals(HomeNetwork.Refusal.OVERLAP.message, error.message, text)
        }
    }

    @Test
    fun anEntryOfAListIsRefusedAsAloneWouldBe() {
        val error = assertFailsWith<IllegalArgumentException> { HomeNetwork.parseList("192.168.1.0/24,8.8.8.0/24") }
        assertEquals(HomeNetwork.Refusal.NOT_PRIVATE.message, error.message)
    }

    /**
     * Several networks carved out of the whole private block list, in either
     * order: what is left covers every sampled private address but theirs,
     * with no two entries overlapping. Two of them share 192.168.0.0/16.
     */
    @Test
    fun carvingOutSeveralCoversEverythingElseInEitherOrder() {
        val blockList = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")
        val homes = HomeNetwork.parseList("192.168.1.0/24,192.168.200.0/22,172.20.5.0/24,10.9.0.0/16")
        listOf(homes, homes.reversed()).forEach { order ->
            val result = order.carveOut(blockList).map(Cidr::parse)
            result.forEachIndexed { i, a ->
                result.drop(i + 1).forEach { b -> assertFalse(a.overlaps(b), "$a overlaps $b") }
            }
            val ranges = blockList.map(Cidr::parse)
            val samples =
                ranges.flatMap { range ->
                    (0 until minOf(range.size / 256, 4096L)).flatMap { block ->
                        val base = range.network + block * 256
                        listOf(base, base + 255)
                    }
                } + homes.flatMap { listOf(it.network - 1, it.network, it.network + it.size - 1, it.network + it.size) }
            samples.filter { address -> ranges.any { it.contains(address) } }.forEach { address ->
                val inHome = homes.any { address >= it.network && address < it.network + it.size }
                val covered = result.any { it.contains(address) }
                assertTrue(covered != inHome, "${Cidr.format(address)} covered=$covered inHome=$inHome")
            }
        }
        assertEquals(homes.carveOut(blockList).sorted(), homes.reversed().carveOut(blockList).sorted())
    }

    @Test
    fun noNetworksLeaveTheListAsItIs() {
        val blockList = listOf("10.0.0.0/8", "fc00::/7", "192.168.0.0/16")
        assertEquals(blockList, emptyList<HomeNetwork>().carveOut(blockList))
    }
}
