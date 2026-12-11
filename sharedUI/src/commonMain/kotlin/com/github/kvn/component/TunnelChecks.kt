package com.github.kvn.component

import androidx.compose.runtime.staticCompositionLocalOf
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.TunnelPing
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.net.PublicIpInfoFetcher

/**
 * Anycast resolver reached through the tunnel. The number is the round trip
 * the user actually experiences over the VPN, not the distance to the server.
 * UDP rather than a TCP connect: see [TunnelPing] for why connect() lies here.
 */
private const val PING_HOST = "1.1.1.1"
private const val PING_PORT = 53

/**
 * The two things the connected screen asks the network through the tunnel.
 * Behind an interface so that a render with made-up servers, such as the
 * README's screenshots, sends nothing and shows nobody's real address.
 */
internal interface TunnelChecks {
    /** Where the tunnel comes out, or null when the lookup failed. */
    suspend fun exitIp(): PublicIpInfo?

    /** One round trip through the tunnel. */
    suspend fun ping(): LatencyResult
}

internal object NetworkTunnelChecks : TunnelChecks {
    override suspend fun exitIp(): PublicIpInfo? = PublicIpInfoFetcher.fetch()

    override suspend fun ping(): LatencyResult = TunnelPing.probe(PING_HOST, PING_PORT)
}

internal val LocalTunnelChecks = staticCompositionLocalOf<TunnelChecks> { NetworkTunnelChecks }
