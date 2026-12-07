package com.github.kvn.viewmodel

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.RemovedProtocolException
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.decodeDnsChoice
import com.github.kvn.engine.maskAddress
import com.github.kvn.engine.outerServer
import com.github.kvn.engine.parseShareLink
import kotlinx.serialization.Serializable

/**
 * UI-side persistable wrapper around a proxy share link.
 *
 * The share link is the canonical source of truth — the same string the user
 * pasted or scanned. Storing the URL avoids requiring `@Serializable` on the
 * shared engine models, at the cost that a link for a protocol KVN has since
 * dropped outlives the code that read it — see [configOrNull].
 */
@Serializable
data class SavedConfig(
    val id: String,
    val displayName: String,
    val shareLink: String,
)

/** Parse the share link into a typed [ServerConfig], or null if malformed. */
fun SavedConfig.configOrNull(): ServerConfig? = runCatching { parseShareLink(shareLink) }.getOrNull()

/**
 * Why this saved config no longer parses, when the cause is a protocol KVN
 * dropped rather than a malformed link — null in every other case.
 *
 * Without this a stored `vmess://` entry would keep appearing in the list and
 * simply refuse to connect, with nothing on screen explaining it.
 */
fun SavedConfig.removedProtocolReason(): String? =
    runCatching { parseShareLink(shareLink) }
        .exceptionOrNull()
        .let { it as? RemovedProtocolException }
        ?.message

/**
 * Human-readable protocol name for the node bar — null when the link doesn't
 * parse, including the removed protocols, so the caller simply omits the line.
 *
 * A qualifier is appended only where it is parsed fact. VLESS carries its
 * security as a typed field, so `· REALITY` / `· TLS` is exact; Shadowsocks
 * names the 2022 edition off the cipher string. AmneziaWG deliberately gets no
 * generation number: `RandomTrailers` and `DisableCookies` default to off and
 * are written by omission, so a 3.1 config with them off is byte-identical to a
 * 3.0 one and any version shown would be a guess.
 */
fun SavedConfig.protocolLabel(): String? =
    configOrNull()?.let { config ->
        listOfNotNull(config.outerServer?.config, config).joinToString(" → ", transform = ::protocolLabel)
    }

private fun protocolLabel(config: ServerConfig): String =
    when (config) {
        is VlessConfig -> vlessLabel(config)
        is ShadowsocksConfig ->
            if (config.method.startsWith("2022-")) "Shadowsocks 2022" else "Shadowsocks"
        is AmneziaWgConfig -> "AmneziaWG"
        is WireGuardConfig -> if (config.phobos != null) "WireGuard · Phobos" else "WireGuard"
        is Hysteria2Config -> "Hysteria2"
        is NaiveProxyConfig -> "NaiveProxy"
        is SstpConfig -> "SSTP"
        is OpenConnectConfig -> "OpenConnect"
        // Deliberately exhaustive rather than `else -> null`: a protocol added
        // to ServerConfig should fail to compile here, not ship unlabelled.
    }

private fun vlessLabel(config: VlessConfig): String =
    listOfNotNull(
        "VLESS",
        "XHTTP".takeIf { config.xhttp != null },
        when (config.security) {
            is ServerConfig.Security.Reality -> "REALITY"
            ServerConfig.Security.Tls -> "TLS"
            ServerConfig.Security.None -> null
        },
    ).joinToString(" · ")

/**
 * Two configs point at the same server when their credentials + host + port match.
 * For VLESS, includes the UUID, so two accounts on one server stay distinct.
 * Falls back to trimmed-URL equality if the URL doesn't parse.
 */
fun SavedConfig.isSameServerAs(other: SavedConfig): Boolean {
    val a = configOrNull()
    val b = other.configOrNull()
    if (a == null || b == null) return shareLink.trim() == other.shareLink.trim()
    // Two protocols on one endpoint are two servers: a Keenetic router
    // answers SSTP and OpenConnect on the same :443, and VLESS and
    // Hysteria2 often share a port, one over TCP and one over UDP.
    val sameProtocol = a::class == b::class
    val sameEndpoint = a.host.equals(b.host, ignoreCase = true) && a.port == b.port
    val accountA = a.account()
    val accountB = b.account()
    val sameAccount = accountA == null || accountB == null || accountA == accountB
    return sameProtocol && sameEndpoint && sameAccount
}

/**
 * What tells two profiles on one endpoint apart, where that is normal: VLESS
 * accounts by UUID, and OpenConnect profiles by account, group and path —
 * one gateway commonly serves several groups, each a different tunnel.
 */
private fun ServerConfig.account(): Any? =
    when (this) {
        is VlessConfig -> uuid
        is OpenConnectConfig -> Triple(username, group, path)
        else -> null
    }

/**
 * Single-blob persistable form of the saved server list plus current selection.
 * Stored under one KSafe key as a JSON blob — see [com.github.kvn.storage.ConfigStore].
 */
@Serializable
data class ConfigSnapshot(
    val configs: List<SavedConfig> = emptyList(),
    val selectedId: String? = null,
    val dnsProvider: String = "System",
    /**
     * JSON of [com.github.kvn.engine.DnsChoice.Custom] when [dnsProvider] is
     * `"Custom"`; null otherwise. Old snapshots deserialize with null.
     */
    val customDns: String? = null,
    val sortByLatency: Boolean = false,
    /**
     * Mask every server address shown in the UI. Defaults to off so an existing
     * install's screen doesn't silently change; the toggle lives in the server
     * sheet's header and in Settings.
     */
    val hideAddresses: Boolean = false,
    /**
     * Name of the stored [com.github.kvn.theme.ThemeMode]. A string rather than
     * the enum so a snapshot written by a build that knows a mode this one does
     * not still deserializes — it falls back to following the system.
     */
    val themeMode: String? = null,
    /**
     * Measure each server's TCP connect time while disconnected. Defaults to on,
     * which is what every install has done until now; turning it off stops the
     * app opening a socket to every saved server on launch.
     */
    val probeLatency: Boolean = true,
)

/**
 * The address shown for this config, masked when [hide] is set.
 *
 * Also covers [SavedConfig.displayName], but only when the user never renamed
 * the entry — an imported config is named `host:port` by default, so leaving
 * the name alone would defeat the whole setting, while masking a name the user
 * actually chose ("Webdock") would destroy the list for no privacy gain.
 */
fun SavedConfig.displayNameMasked(hide: Boolean): String =
    if (hide && displayName == configOrNull()?.let { "${it.host}:${it.port}" }) {
        maskAddress(displayName)
    } else {
        displayName
    }

/**
 * The persisted DNS selection as a [DnsChoice]. One decoder for the two
 * readers — the view model at load and the desktop status indicator's
 * Connect — so they cannot drift. Anything unparseable is [DnsChoice.Default].
 */
fun ConfigSnapshot.dnsChoice(): DnsChoice = decodeDnsChoice(dnsProvider, customDns)

/** The selected config, else the first, else null — the view model's rule at load. */
fun ConfigSnapshot.selectedConfig(): SavedConfig? = configs.firstOrNull { it.id == selectedId } ?: configs.firstOrNull()
