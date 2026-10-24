package com.github.kvn.engine

import kotlinx.coroutines.test.runTest
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * The daemon refuses an IPv6 address in `exclude`, so a host that resolves
 * to both families must yield the v4 one. `localhost` is the only name that
 * is dual-stack on every developer machine without a network round trip.
 */
class HostResolverTest {
    @Test
    fun prefersIpv4ForADualStackName() =
        runTest {
            val resolved = resolveHost("localhost")
            assertFalse(':' in resolved, "expected an IPv4 literal, got $resolved")
        }

    @Test
    fun passesAnIpv4LiteralThrough() =
        runTest {
            assertEquals("203.0.113.7", resolveHost("203.0.113.7"))
        }

    @Test
    fun returnsTheInputWhenResolutionFails() =
        runTest {
            val name = "no-such-host.invalid"
            assertEquals(name, resolveHost(name))
        }

    /** The strict form keeps the platform's reason and refuses a colon-ish non-address. */
    @Test
    fun theStrictFormThrowsTheLookupsOwnError() =
        runTest {
            assertFailsWith<UnknownHostException> { resolveProxyHost("no-such-host.invalid") }
            assertFailsWith<UnknownHostException> { resolveProxyHost("not:an:ip") }
            assertEquals("203.0.113.7", resolveProxyHost("203.0.113.7"))
            assertEquals("2001:db8::7", resolveProxyHost("2001:db8::7"))
        }
}
