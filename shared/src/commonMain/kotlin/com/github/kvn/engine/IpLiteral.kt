package com.github.kvn.engine

/** Dotted-quad octet count and the value range of one. */
private const val IPV4_OCTETS = 4
private const val MAX_OCTET = 255
private val OCTET_RANGE = 0..MAX_OCTET
private const val MAX_OCTET_DIGITS = 3

/**
 * True when [host] is an IP literal rather than a name needing resolution.
 *
 * Deliberately loose on IPv6 — anything containing a colon is one, since a
 * hostname cannot. The IPv4 side is exact, because `1.2.3` and `999.1.1.1` are
 * both plausible typos that would otherwise be treated as addresses.
 *
 * Exists for Hysteria2 port hopping, which shoes accepts only with a literal
 * address. See [Hysteria2Config.portHopping].
 */
fun isIpLiteral(host: String): Boolean {
    if (':' in host) return true
    val octets = host.split('.')
    return octets.size == IPV4_OCTETS && octets.all { it.toIntOrNull() in OCTET_RANGE }
}

/** IPv6 group count and the max hex digits within a single group. */
private const val IPV6_GROUP_COUNT = 8
private const val IPV6_GROUP_MAX_HEX_DIGITS = 4

/** An IPv6 literal needs at least this many colons, whether spelled out or via `::`. */
private const val IPV6_MIN_COLONS = 2

private val HEX_DIGITS = ('0'..'9') + ('a'..'f') + ('A'..'F')

/**
 * True when [host] is a strict IPv4 dotted-quad or IPv6 literal — unlike
 * [isIpLiteral], which treats any colon-bearing string as an IPv6 address.
 *
 * This is the gate for user-entered DNS resolver addresses: a free-text
 * field that must reject `host:port` pastes and hostnames outright rather
 * than let them half-apply and fail opaquely at connect. [isIpLiteral]
 * itself is left untouched — its looseness is load-bearing for Hysteria2
 * port-hopping authorities.
 */
fun isStrictIpLiteral(host: String): Boolean = isStrictIpv4(host) || isStrictIpv6(host)

private fun isStrictIpv4(host: String): Boolean {
    val octets = host.split('.')
    return octets.size == IPV4_OCTETS && octets.all(::isStrictOctet)
}

/**
 * Digits only, without the sign [String.toIntOrNull] takes and without a
 * leading zero: `007` is octal to some parsers and refused by Rust's, which
 * is what shoes reads it with.
 */
private fun isStrictOctet(octet: String): Boolean =
    octet.length in 1..MAX_OCTET_DIGITS &&
        octet.all { it in '0'..'9' } &&
        (octet.length == 1 || octet[0] != '0') &&
        octet.toInt() in OCTET_RANGE

private fun isStrictIpv6(host: String): Boolean {
    val hasIpv6Charset = ':' in host && host.all { it in HEX_DIGITS || it == ':' || it == '.' }
    val hasEnoughColons = host.count { it == ':' } >= IPV6_MIN_COLONS
    val sections = host.split("::")
    val groups = if (sections.size <= 2) ipv6Groups(sections) else null
    // A dotted tail ends the address: `1.2.3.4::` has it as the last spelled
    // group, but the `::` after it stands for more groups.
    val dottedEndsAddress = '.' !in host || '.' in host.substringAfterLast(':')
    return hasIpv6Charset &&
        dottedEndsAddress &&
        hasEnoughColons &&
        groups != null &&
        groups.all { isValidIpv6Group(it) } &&
        hasValidIpv6GroupCount(groups, compressed = sections.size == 2)
}

/**
 * `::` stands for at least one zero group, so a compressed address spells out
 * at most 7 of the 8 groups; without it all 8 must be present. A dotted
 * v4-mapped tail is one section but two 16-bit groups, and must come last.
 */
private fun hasValidIpv6GroupCount(
    groups: List<String>,
    compressed: Boolean,
): Boolean {
    val dotted = groups.count { '.' in it }
    val dottedIsLast = dotted == 0 || (dotted == 1 && '.' in groups.last())
    val effective = groups.size + dotted
    val countFits =
        if (compressed) effective < IPV6_GROUP_COUNT else effective == IPV6_GROUP_COUNT
    return dottedIsLast && countFits
}

/** Splits the head/tail either side of an optional `::` into address groups, or null if malformed. */
private fun ipv6Groups(sections: List<String>): List<String>? {
    val head = sections[0]
    val tail = sections.getOrElse(1) { "" }
    val headGroups = if (head.isEmpty()) emptyList() else head.split(":")
    val tailGroups = if (tail.isEmpty()) emptyList() else tail.split(":")
    if (headGroups.any { it.isEmpty() } || tailGroups.any { it.isEmpty() }) return null
    return headGroups + tailGroups
}

private fun isValidIpv6Group(group: String): Boolean =
    if ('.' in group) {
        isStrictIpv4(group)
    } else {
        group.isNotEmpty() && group.length <= IPV6_GROUP_MAX_HEX_DIGITS && group.all { it in HEX_DIGITS }
    }
