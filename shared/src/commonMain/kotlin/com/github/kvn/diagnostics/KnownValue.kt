package com.github.kvn.diagnostics

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.DEFAULT_DOH_PATH
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.HomeNetwork
import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.decodeCustomDnsOrNull
import com.github.kvn.engine.outerServer
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.configOrNull

/** One value the saved configs hold, and what its placeholder calls it. */
internal class KnownValue(
    val text: String,
    val kind: Kind,
)

/**
 * A value shorter than this is not replaced by value: replacing "a" or "/"
 * wherever it stands would destroy the text. It survives unless a pattern
 * rule catches it.
 */
private const val MIN_KNOWN_LENGTH = 4

/**
 * Everything [saved] holds that a report must not show, longest first, so a
 * value that contains another is replaced before the other can cut it in two.
 *
 * A link is known as a whole even when it no longer parses. One text is one
 * value: a server name that is also an SNI is the server.
 */
internal fun knownValues(saved: ConfigSnapshot): List<KnownValue> {
    val fromConfigs =
        saved.configs.flatMap { config ->
            listOf(KnownValue(config.shareLink, Kind.LINK), KnownValue(config.shareLink.trim(), Kind.LINK)) +
                config.configOrNull()?.secrets().orEmpty()
        }
    return (fromConfigs + decodeCustomDnsOrNull(saved.customDns)?.secrets().orEmpty())
        .filter { it.text.length >= MIN_KNOWN_LENGTH }
        .distinctBy { it.text }
        .sortedByDescending { it.text.length }
}

/**
 * The values of this config that identify the server or the account.
 *
 * Exhaustive on purpose, with no `else`: a protocol added to [ServerConfig]
 * has to say here which of its fields are secret before it compiles, rather
 * than reach a public report unlisted.
 */
private fun ServerConfig.secrets(): List<KnownValue> {
    val ofType =
        when (this) {
            is VlessConfig -> vlessSecrets()
            is Hysteria2Config -> listOf(Kind.SECRET of password, Kind.SECRET of obfsPassword, Kind.SNI of sni)
            is ShadowsocksConfig -> listOf(Kind.SECRET of password)
            is NaiveProxyConfig -> listOf(Kind.USER of username, Kind.SECRET of password, Kind.SNI of sni)
            is WireGuardConfig ->
                listOf(privateKey, peerPublicKey, presharedKey, phobos?.key).map { Kind.SECRET of it } +
                    addresses(Kind.TUNNEL_ADDRESS, localAddresses)
            is AmneziaWgConfig ->
                // I1 to I5 are packets to imitate, and may spell out a hostname.
                listOf(privateKey, peerPublicKey, presharedKey, headerProtectionKey, i1, i2, i3, i4, i5)
                    .map { Kind.SECRET of it } + addresses(Kind.TUNNEL_ADDRESS, localAddresses)
            is SstpConfig ->
                listOf(
                    Kind.USER of username,
                    Kind.SECRET of password,
                    Kind.SNI of sni,
                    Kind.SECRET of camouflageSecret,
                ) +
                    certificatePins.map { Kind.SECRET of it } + homeNetworks.secrets()
            is OpenConnectConfig ->
                listOf(
                    Kind.USER of username,
                    Kind.SECRET of password,
                    Kind.GROUP of group,
                    Kind.PATH of path,
                    Kind.SNI of sni,
                    Kind.SECRET of camouflageSecret,
                ) + certificatePins.map { Kind.SECRET of it } + homeNetworks.secrets()
        }
    val reality = security as? ServerConfig.Security.Reality
    val ofReality = listOf(reality?.publicKey, reality?.shortId, reality?.mldsa65Verify).map { Kind.SECRET of it }
    val ofOuter = outerServer?.let { listOf(Kind.LINK of it.link) + it.config.secrets() }.orEmpty()
    return (listOf(Kind.SERVER of host) + ofReality + ofType + ofOuter).filterNotNull()
}

/**
 * The XHTTP path is often all that keeps a stranger out of the server, and a
 * header can be a password. So can a mask's settings; the JSON around them is
 * a secret as part of the link.
 */
private fun VlessConfig.vlessSecrets(): List<KnownValue?> {
    val headers = xhttp?.options?.headers.orEmpty()
    return listOf(
        Kind.UUID of uuid,
        Kind.SNI of sni,
        Kind.SECRET of encryption,
        Kind.PATH of xhttp?.path,
        Kind.SNI of xhttp?.host,
    ) + (headers.values + sudokuMasks.map { it.password }).map { Kind.SECRET of it }
}

/** The custom resolver: its address, its TLS name, and a path of its own, which can name an account. */
private fun DnsChoice.Custom.secrets(): List<KnownValue> =
    listOfNotNull(
        Kind.DNS of ip,
        Kind.DNS of tlsName,
        Kind.PATH of dohPath.takeIf { it != DEFAULT_DOH_PATH },
    )

private fun List<HomeNetwork>.secrets(): List<KnownValue> = addresses(Kind.HOME_NETWORK, map(HomeNetwork::toString))

/**
 * The address of each entry without its prefix length: a log line prints
 * `10.8.0.2/32` or `10.8.0.2`, and both are one value. The `/32` stays.
 */
private fun addresses(
    kind: Kind,
    cidrs: List<String>,
): List<KnownValue> = cidrs.map { KnownValue(it.substringBefore('/'), kind) }

private infix fun Kind.of(value: String?): KnownValue? = value?.let { KnownValue(it, this) }
