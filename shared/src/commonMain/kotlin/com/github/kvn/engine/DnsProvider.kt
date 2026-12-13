package com.github.kvn.engine

/**
 * Encrypted DNS providers for shoes' internal hostname resolution.
 *
 * When shoes needs to resolve the proxy server's hostname (e.g. `srv.example.com`),
 * it uses this DNS provider instead of the system resolver. This prevents the
 * proxy hostname from leaking over plaintext UDP:53 to the local ISP.
 *
 * App DNS queries (from other apps on the device) are unaffected — they travel
 * through the TUN as UDP:53 and get routed through the proxy chain. The
 * exception is [System] on an SSTP or OpenConnect server, which answers with
 * the server's own DNS ([usesServerDns]).
 */
enum class DnsProvider(
    /** Display name for UI. */
    val label: String,
    /** DNS-over-HTTPS URL for shoes config. Empty for [System]. */
    val dohUrl: String,
    /** IP address for platform DNS advertisement (Android addDnsServer, iOS NEDNSSettings). */
    val ip: String,
    /** Secondary IP for iOS (two DNS servers). Empty if none. */
    val secondaryIp: String,
) {
    Cloudflare(
        label = "Cloudflare",
        dohUrl = "https://1.1.1.1/dns-query",
        ip = "1.1.1.1",
        secondaryIp = "1.0.0.1",
    ),
    Google(
        label = "Google",
        dohUrl = "https://8.8.8.8/dns-query",
        ip = "8.8.8.8",
        secondaryIp = "8.8.4.4",
    ),
    Quad9(
        label = "Quad9",
        dohUrl = "https://9.9.9.9:5053/dns-query",
        ip = "9.9.9.9",
        secondaryIp = "149.112.112.112",
    ),

    /** Use the system resolver (no encrypted DNS for shoes' own resolution). */
    System(
        label = "System",
        dohUrl = "",
        ip = "1.1.1.1",
        secondaryIp = "1.0.0.1",
    ),
}
