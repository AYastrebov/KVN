package com.github.kvn.engine

/**
 * Why the chosen DNS cannot be used with a tunnel: an IPv6 resolver where
 * IPv6 is not carried. Structured rather than a sentence, because the
 * sentence belongs to the presentation layer — the app ships four
 * languages, and every surface that shows it (the screen, the Android
 * notification, the desktop tray) formats it from its own string bundle.
 * [message] is the English form for logs and for a surface without one.
 */
data class ResolverRefusal(
    /** The IPv6 resolver that was chosen. */
    val resolver: String,
    val reason: Reason,
) {
    enum class Reason {
        /** The platform's routes drop IPv6 for this session (the desktop daemon without the capability, iOS). */
        PLATFORM_DROPS_IPV6,

        /**
         * The server is not known to carry IPv6: a WireGuard or AmneziaWG
         * profile with no v6 address or allowed range, SSTP, OpenConnect, or
         * a proxy (`ServerConfig.supportsIpv6`).
         */
        PEER_HAS_NO_IPV6,
    }

    fun message(): String =
        when (reason) {
            Reason.PLATFORM_DROPS_IPV6 ->
                "This tunnel does not carry IPv6 here, so an IPv6 DNS server ($resolver) would be " +
                    "unreachable through it. Choose an IPv4 resolver in Settings."
            Reason.PEER_HAS_NO_IPV6 ->
                "This tunnel has no IPv6 address, so an IPv6 DNS server ($resolver) would be unreachable " +
                    "through it. Choose an IPv4 resolver in Settings."
        }
}
