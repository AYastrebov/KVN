package com.github.kvn.diagnostics

import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.isStrictIpLiteral

/** One kind of value the redactor recognises by its shape. */
internal class PatternRule(
    private val regex: Regex,
    /** What of a match to hide, or null to leave it as it is. */
    private val find: (text: String, match: MatchResult) -> Found?,
) {
    fun findIn(text: String): Sequence<Found> = regex.findAll(text).mapNotNull { find(text, it) }
}

/** A 16-byte key in base64, without its padding. */
private const val MIN_BASE64_LENGTH = 22

/** A REALITY short ID is at most 16 hex digits, and an error message quotes it. */
private const val MIN_QUOTED_HEX_LENGTH = 8
private const val MIN_HEX_LENGTH = 16

private const val IPV6_MIN_COLONS = 2

/**
 * Labels of letters, digits, `-` and `_`, then a last label of letters or a
 * punycode one. A number with a unit, `812.4ms`, ends in neither. Letters of
 * any script, since a name can be written in its own.
 */
private val HOSTNAME =
    Regex("""(?:[\p{L}\p{N}_](?:[\p{L}\p{N}_-]{0,61}[\p{L}\p{N}_])?\.)+(?:xn--[A-Za-z0-9-]{1,59}|\p{L}{2,63})""")

private const val SOURCE_EXTENSIONS = "rs|kt|kts|java|swift|cc|cpp|go"

/**
 * What a file name in a path ends in. `.rs` and `.so` are also top-level
 * domains, so the name counts as a file only as a component of a path.
 */
private val FILE_EXTENSIONS =
    SOURCE_EXTENSIONS.split('|') + setOf("log", "txt", "yaml", "yml", "toml", "json", "conf", "sock")

/**
 * What follows a run of path characters that is part of a source location:
 * the rest of the path, then `.rs:630`. A panic names its place this way,
 * and a path of 22 characters is otherwise a key.
 */
private val REST_OF_SOURCE_LOCATION = Regex("""[A-Za-z0-9+/_.-]*\.(?:$SOURCE_EXTENSIONS):\d""")

/**
 * Addresses that are the same on every install, and that a failure is hard
 * to read without: loopback and the unspecified address, the tunnel's own
 * (`ShoesConfigGenerator`, Android's `TunInterface`, the iOS tunnel
 * settings), and the built-in DNS presets.
 */
private val KEPT_ADDRESSES: Set<String> =
    setOf("0.0.0.0", "::", "::1", "10.0.0.1", "10.0.0.2", "255.255.255.0", "fd00::2") +
        DnsProvider.entries.flatMap { listOf(it.ip, it.secondaryIp) }

private fun isKept(address: String): Boolean = address.lowercase() in KEPT_ADDRESSES || address.startsWith("127.")

private fun hostname(
    text: String,
    match: MatchResult,
): Found? = Found(match.range, Kind.HOST).takeUnless { text.isFileName(match) }

/** `src/tun/mod.rs`, but not the authority of `https://example.rs`. */
private fun String.isFileName(match: MatchResult): Boolean {
    val start = match.range.first
    val before = getOrNull(start - 1)
    val inPath = (before == '/' && getOrNull(start - 2) != '/') || before == '\\'
    return inPath && match.value.substringAfterLast('.').lowercase() in FILE_EXTENSIONS
}

/**
 * An IPv6 address in a run of hex digits, colons and dots. A time and a
 * Rust path are such runs too, so the run has to parse as an address.
 *
 * shoes prints a destination as `address:port` without brackets. A last
 * group of digits behind what is already a whole address is that port: it
 * stays readable, and the address is one value whatever the port. In its
 * own brackets or before a prefix length the run is the address alone. An
 * address written bare that ends in a group of digits is read the same way
 * and shows that last group; nothing in the text tells the two apart.
 *
 * An address the port was read off is never one of the kept ones:
 * `fd00::2:1234` may be the tunnel's own with a port, or another address
 * that begins like it.
 */
private fun ipv6(
    text: String,
    match: MatchResult,
): Found? {
    // A colon or a dot after the address belongs to the sentence.
    val run = match.value.trimEnd('.').let { if (it.endsWith("::")) it else it.trimEnd(':') }
    val start = match.range.first
    val mayBeAddress = run.count { it == ':' } >= IPV6_MIN_COLONS && text.isWholeToken(match.range)
    val address = if (mayBeAddress) addressIn(run, alone = text.holdsAddressAlone(start, start + run.length)) else null
    return address?.let { Found(start until start + it.length, Kind.IP) }
}

/** The address at the start of [run] to hide: all of it, or what is in front of a port. Null when there is none. */
private fun addressIn(
    run: String,
    alone: Boolean,
): String? {
    val beforePort = run.substringBeforeLast(':')
    val endsInPort = run.substringAfterLast(':').isPort() && ':' in beforePort && isStrictIpLiteral(beforePort)
    return when {
        isStrictIpLiteral(run) && (alone || !endsInPort) -> run.takeUnless(::isKept)
        endsInPort -> beforePort
        else -> null
    }
}

/**
 * Whether `[start, end)` stands in its own brackets or in front of a prefix
 * length. The bracket that closes a list is not the address's own.
 */
private fun String.holdsAddressAlone(
    start: Int,
    end: Int,
): Boolean = getOrNull(end) == '/' || (getOrNull(start - 1) == '[' && getOrNull(end) == ']')

private fun String.isPort(): Boolean = isNotEmpty() && all { it in '0'..'9' }

private fun ipv4(
    text: String,
    match: MatchResult,
): Found? {
    // Four numbers out of five are a version, not an address. A dot that ends the sentence is fine.
    val alone = text.isWholeToken(match.range, before = ".", after = "", continuesAfterDot = Char::isDigit)
    return Found(match.range, Kind.IP).takeIf { alone && !isKept(match.value) }
}

private fun hex(
    text: String,
    match: MatchResult,
): Found? {
    val quoted = text.getOrNull(match.range.first - 1).isQuote() && text.getOrNull(match.range.last + 1).isQuote()
    val longEnough = match.value.length >= MIN_HEX_LENGTH || quoted
    return Found(match.range, Kind.SECRET).takeIf { longEnough && text.isWholeToken(match.range) }
}

private fun Char?.isQuote(): Boolean = this == '\'' || this == '"'

/**
 * What the redactor replaces without knowing it, in the order applied: a
 * rule sees only the text the rules before it left.
 *
 * Where a rule cannot tell, it removes: a file name that reads as a hostname
 * may become a placeholder, an address must never stay.
 */
internal val PATTERN_RULES: List<PatternRule> =
    listOf(
        // First, so a user name with a dot in it is not taken for a hostname.
        PatternRule(Regex("""(?:/Users/|/home/)[^/\s:'"<>]+|[A-Za-z]:\\Users\\[^\\/:*?"<>|\r\n]+""")) { _, match ->
            Found(match.range, Kind.HOME_DIRECTORY)
        },
        // Before the key rules, which would take a mixed-case UUID for base64.
        PatternRule(Regex("[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}")) { text, match ->
            Found(match.range, Kind.UUID).takeIf { text.isWholeToken(match.range) }
        },
        PatternRule(HOSTNAME, ::hostname),
        PatternRule(Regex("[0-9A-Fa-f:.]{2,}"), ::ipv6),
        PatternRule(Regex("""\d{1,3}(?:\.\d{1,3}){3}"""), ::ipv4),
        // A certificate fingerprint as a viewer shows it, or a hardware address.
        PatternRule(Regex("(?:[0-9A-Fa-f]{2}:){5,}[0-9A-Fa-f]{2}")) { text, match ->
            Found(match.range, Kind.SECRET).takeIf { text.isWholeToken(match.range, before = ":") }
        },
        // Any run this long, because a key need not look random: a long identifier
        // goes with it. Before hex: a hex run cut out of a longer key would leave the rest of it.
        PatternRule(Regex("[A-Za-z0-9+/_-]{$MIN_BASE64_LENGTH,}={0,2}")) { text, match ->
            Found(match.range, Kind.SECRET).takeUnless { REST_OF_SOURCE_LOCATION.matchesAt(text, match.range.last + 1) }
        },
        PatternRule(Regex("[0-9A-Fa-f]{$MIN_QUOTED_HEX_LENGTH,}"), ::hex),
    )
