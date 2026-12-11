package com.github.kvn.screenshots

import com.github.kvn.component.TunnelChecks
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.VpnState
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/*
 * Everything the screenshots show. Names under example.com and addresses from
 * the documentation ranges (RFC 5737) only: nothing here is anybody's server.
 */

private const val UUID = "11111111-2222-4333-8444-555555555555"
private const val REALITY = "security=reality&pbk=a3ZuLWRlbW8tcmVhbGl0eS1wdWJsaWMta2V5LTAwMDE&sid=0123abcd"

private val WIREGUARD =
    """
    [Interface]
    PrivateKey = a3ZuLXRlc3Qtb25seS1wcml2YXRlLWtleS0wMDAwMDE=
    Address = 10.8.0.2/32
    Jc = 4
    Jmin = 40
    Jmax = 70
    S1 = 30
    S2 = 40
    H1 = 5
    H2 = 6
    H3 = 7
    H4 = 8

    [Peer]
    PublicKey = a3ZuLXRlc3Qtb25seS1wZWVyLXB1YmxpYy1rZXktMDE=
    AllowedIPs = 0.0.0.0/0
    Endpoint = awg.example.com:51820
    """.trimIndent()

internal val demoServers =
    listOf(
        SavedConfig(
            id = "ams",
            displayName = "Amsterdam",
            shareLink =
                "vless://$UUID@ams.example.com:443?type=tcp&flow=xtls-rprx-vision&$REALITY" +
                    "&sni=www.example.org&fp=chrome#Amsterdam",
        ),
        SavedConfig(
            id = "fra",
            displayName = "Frankfurt",
            shareLink =
                "vless://$UUID@fra.example.com:443?type=xhttp&path=%2Fassets&mode=auto&$REALITY" +
                    "&sni=www.example.org&fp=chrome#Frankfurt",
        ),
        SavedConfig("hel", "Helsinki", WIREGUARD),
        SavedConfig("osl", "Oslo", "hysteria2://secret@osl.example.com:443?sni=osl.example.com#Oslo"),
        SavedConfig("sgp", "Singapore", "naive+https://user:secret@sgp.example.com:443#Singapore"),
        SavedConfig(
            id = "home",
            displayName = "Home router",
            shareLink = "openconnect://me:secret@home.example.com:443?home=192.168.1.0%2F24#Home%20router",
        ),
    )

private val demoLatency =
    mapOf(
        "ams.example.com" to 24L,
        "fra.example.com" to 31L,
        "sgp.example.com" to 182L,
        "home.example.com" to 18L,
    )

/** Stands in for the socket the server list opens to each server. */
internal fun demoProbe(host: String): LatencyResult =
    demoLatency[host]?.let { LatencyResult.Healthy(it) } ?: LatencyResult.NotMeasured

internal object DemoChecks : TunnelChecks {
    override suspend fun exitIp() =
        PublicIpInfo(ip = "203.0.113.48", country = "Netherlands", countryCode = "NL", flagEmoji = "🇳🇱")

    override suspend fun ping(): LatencyResult = LatencyResult.Healthy(26)
}

internal class DemoConfigStore(
    private val snapshot: ConfigSnapshot,
) : ConfigStore {
    override suspend fun load() = snapshot

    override suspend fun loadOrThrow() = snapshot

    override suspend fun save(snapshot: ConfigSnapshot) = Unit
}

internal class DemoVpnController(
    initial: VpnState,
) : VpnController {
    override val state = MutableStateFlow(initial)
    override val warnings: Flow<VpnWarning> = emptyFlow()

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) = Unit

    override fun stop() = Unit
}
