package com.github.kvn.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The persisted name that selects the custom slot, alongside the preset enum names. */
const val DNS_CHOICE_CUSTOM_NAME: String = "Custom"

private const val DEFAULT_DNS_PORT = 53
private const val DEFAULT_DOT_PORT = 853
private const val DEFAULT_DOH_PORT = 443

/** Transport of the one user-defined resolver. Labels are protocol names — untranslated. */
enum class CustomDnsType(
    val label: String,
    val defaultPort: Int,
) {
    PLAIN("Plain", DEFAULT_DNS_PORT),
    DOT("DoT", DEFAULT_DOT_PORT),
    DOH("DoH", DEFAULT_DOH_PORT),
}

/**
 * What the DNS dropdown selects: one of the preset providers, or the single
 * user-defined resolver.
 *
 * The custom entry must be an IP literal: shoes rejects a hostname DNS URL
 * without `bootstrap_url` at config load in TUN mode — the leak guard, since
 * that resolution would use the system resolver, the exact thing the block
 * exists to avoid. The form enforces it; this type just carries the values.
 */
sealed interface DnsChoice {
    data class Preset(
        val provider: DnsProvider,
    ) : DnsChoice

    @Serializable
    data class Custom(
        val type: CustomDnsType,
        /** IP literal, v4 or v6 (unbracketed). */
        val ip: String,
        /** null → the type's default (53 / 853 / 443). */
        val port: Int? = null,
        /** DoT/DoH TLS SNI (`server_name`); null → the cert must match the IP. */
        val tlsName: String? = null,
        /** DoH request path. */
        val dohPath: String = "/dns-query",
    ) : DnsChoice

    companion object {
        val Default: DnsChoice = Preset(DnsProvider.System)
    }
}

/**
 * The shoes `dns:` server URL for this custom resolver. The port is always
 * written — the type's default when unset — so the emitted URL never depends
 * on shoes' scheme-default behaviour.
 */
fun DnsChoice.Custom.shoesDnsUrl(): String {
    val host = if (':' in ip) "[$ip]" else ip
    val boundPort = port ?: type.defaultPort
    return when (type) {
        CustomDnsType.PLAIN -> "udp://$host:$boundPort"
        CustomDnsType.DOT -> "tls://$host:$boundPort"
        CustomDnsType.DOH -> "https://$host:$boundPort$dohPath"
    }
}

/**
 * The resolver IPs the platform advertises into the tunnel (Android
 * `addDnsServer`, iOS `dns-servers.txt`). Device apps send plain :53 queries
 * to these; the encrypted transport covers shoes' own lookups only.
 */
fun DnsChoice.advertisedIps(): List<String> =
    when (this) {
        is DnsChoice.Preset -> listOf(provider.ip, provider.secondaryIp).filter { it.isNotBlank() }
        is DnsChoice.Custom -> listOf(ip)
    }

private val dnsJson = Json { ignoreUnknownKeys = true }

/** JSON for the settings snapshot and the Android intent extra. */
fun DnsChoice.Custom.encodeToJson(): String = dnsJson.encodeToString(DnsChoice.Custom.serializer(), this)

/** Null for null, blank, or unparseable input — callers fall back to System. */
fun decodeCustomDnsOrNull(json: String?): DnsChoice.Custom? {
    if (json.isNullOrBlank()) return null
    return runCatching { dnsJson.decodeFromString(DnsChoice.Custom.serializer(), json) }.getOrNull()
}
