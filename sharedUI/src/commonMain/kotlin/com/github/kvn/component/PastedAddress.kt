package com.github.kvn.component

/**
 * The pieces of a whole server address pasted into the Server address field:
 * `https://9413.example.keenetic.pro:443/path?secret` as a Keenetic router
 * or ocserv shows it, where the form wants the host, the port, the path and
 * the camouflage secret in fields of their own.
 */
internal data class PastedAddress(
    val host: String,
    val port: Int?,
    val path: String?,
    val secret: String?,
)

private const val MAX_PORT = 65535

/**
 * Splits [text] when it is a whole address rather than a host being typed:
 * it has a scheme or a `?`. Anything else is null, so the field keeps what
 * the user typed — splitting on a `/` or `:` alone would move half-typed
 * text into the path or port field mid-word.
 */
internal fun splitPastedAddress(text: String): PastedAddress? {
    val trimmed = text.trim()
    val rest = trimmed.substringAfter("://").substringBefore('#')
    val beforeQuery = rest.substringBefore('?')
    val authority = beforeQuery.substringBefore('/')
    return splitAuthority(authority)
        ?.takeIf { "://" in trimmed || '?' in trimmed }
        ?.let { (host, port) ->
            PastedAddress(
                host = host,
                port = port,
                path = beforeQuery.substring(authority.length).takeIf { it.isNotEmpty() && it != "/" },
                secret = rest.substringAfter('?', "").takeIf { it.isNotEmpty() },
            )
        }
}

/** `host`, `host:port`, `[v6]` or `[v6]:port`; null when there is no host or the port is not one. */
private fun splitAuthority(authority: String): Pair<String, Int?>? {
    val bracketEnd = authority.indexOf(']')
    val (host, portText) =
        when {
            authority.startsWith("[") && bracketEnd > 0 -> {
                val afterBracket = authority.substring(bracketEnd + 1).removePrefix(":")
                authority.substring(1, bracketEnd) to afterBracket.ifEmpty { null }
            }
            authority.startsWith("[") -> "" to null
            authority.count { it == ':' } == 1 -> authority.substringBefore(':') to authority.substringAfter(':')
            // A bare IPv6 literal, or no port at all.
            else -> authority to null
        }
    val port = portText?.toIntOrNull()?.takeIf { it in 1..MAX_PORT }
    val portOk = portText == null || port != null
    return (host to port).takeIf { host.isNotBlank() && portOk }
}

/**
 * How many characters [after] has that [before] did not, once the text the
 * two share at the start and the end is set aside: the length of what was
 * typed or pasted, also when it replaced a selection. One key adds one; a
 * paste over a longer selection still inserts its whole length.
 */
internal fun insertedLength(
    before: String,
    after: String,
): Int {
    val prefix = before.commonPrefixWith(after).length
    val suffix =
        before
            .substring(prefix)
            .commonSuffixWith(after.substring(prefix))
            .length
    return after.length - prefix - suffix
}
