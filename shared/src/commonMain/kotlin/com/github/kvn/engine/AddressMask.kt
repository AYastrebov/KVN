package com.github.kvn.engine

/** One masked segment. Fixed width, so the mask leaks nothing about length. */
private const val SEGMENT = "•••"

/** Ports are masked wider so a masked `host:port` still reads as an endpoint. */
private const val PORT_SEGMENT = "•••••"

/**
 * Replaces every meaningful part of a host or `host:port` with [SEGMENT],
 * keeping only the separators so the result still reads as an address.
 *
 *     203.0.113.48         → •••.•••.•••.•••
 *     203.0.113.48:51820   → •••.•••.•••.•••:•••••
 *     vpn.example.com:443  → •••.•••.•••:•••••
 *
 * Segments are a fixed width rather than the length of what they replace: a
 * mask that tracked length would still disclose the address's shape, and for
 * a short host that narrows the candidates considerably.
 *
 * IPv6 is masked whole — its colons are part of the address, so splitting a
 * trailing `:port` off it is ambiguous without brackets, and guessing wrong
 * would leak a segment.
 */
fun maskAddress(address: String): String {
    val trimmed = address.trim()
    return when {
        trimmed.isEmpty() -> trimmed
        trimmed.startsWith("[") -> maskBracketedIpv6(trimmed)
        // Bare IPv6 — more than one colon and no brackets, so a trailing
        // `:group` cannot be told apart from the address's own final group.
        trimmed.count { it == ':' } > 1 -> SEGMENT
        else -> maskHostAndPort(trimmed)
    }
}

/** `[::1]` / `[::1]:443` — the brackets make the port unambiguous. */
private fun maskBracketedIpv6(value: String): String {
    val close = value.indexOf(']')
    val hasPort = close != -1 && value.length > close + 1 && value[close + 1] == ':'
    return when {
        close == -1 -> SEGMENT
        hasPort -> "[$SEGMENT]:$PORT_SEGMENT"
        else -> "[$SEGMENT]"
    }
}

/** IPv4 or hostname, with an optional `:port`. */
private fun maskHostAndPort(value: String): String {
    val colon = value.lastIndexOf(':')
    val host = if (colon == -1) value else value.substring(0, colon)
    val port = if (colon == -1) null else value.substring(colon + 1)
    val maskedHost = host.split('.').joinToString(".") { SEGMENT }
    // Only treat a trailing group as a port when it actually looks like one;
    // otherwise it is part of the host and must not be given away as numeric.
    return when {
        port == null -> maskedHost
        port.isNotEmpty() && port.all { it.isDigit() } -> "$maskedHost:$PORT_SEGMENT"
        else -> "$maskedHost:$SEGMENT"
    }
}
