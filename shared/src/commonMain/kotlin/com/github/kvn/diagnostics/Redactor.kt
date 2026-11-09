package com.github.kvn.diagnostics

import com.github.kvn.viewmodel.ConfigSnapshot

/**
 * Turns text into text safe to post in public: every value of the [saved]
 * configs is replaced, then everything that reads as an address, a hostname
 * or a key. What that guarantees and what it cannot is in
 * `docs/problem-report.md`.
 *
 * A placeholder names the kind of what it replaced and is numbered in order
 * of first appearance, so one value reads as one placeholder through one
 * [redact] call. Numbers mean nothing across two calls.
 */
class Redactor(
    saved: ConfigSnapshot,
) {
    private val known: List<KnownValue> = knownValues(saved)

    fun redact(text: String): String {
        var pieces: List<Piece> = listOf(Piece.Plain(text))
        // Most saved values are not in a given text at all. One look at the
        // whole text spares each of them a pass over every piece.
        known
            .filter { text.contains(it.text, it.kind.ignoreCase) }
            .forEach { value -> pieces = pieces.hiding { it.occurrencesOf(value) } }
        PATTERN_RULES.forEach { rule -> pieces = pieces.hiding { rule.findIn(it) } }
        return render(pieces)
    }
}

/**
 * What a placeholder says about the value it replaced.
 *
 * [ignoreCase]: the value reads the same in any case, like a hostname.
 * [wholeToken]: the value is a name or an address, and counts only where it
 * stands alone. Inside a longer name it is a different name, which the
 * pattern rules take whole.
 */
internal enum class Kind(
    val label: String,
    val ignoreCase: Boolean = false,
    val wholeToken: Boolean = false,
    val numbered: Boolean = true,
) {
    LINK("link"),
    SERVER("server", ignoreCase = true, wholeToken = true),
    SNI("sni", ignoreCase = true, wholeToken = true),
    UUID("uuid", ignoreCase = true),
    USER("user"),
    SECRET("secret"),
    PATH("path"),
    GROUP("group"),
    HOME_NETWORK("net", wholeToken = true),
    TUNNEL_ADDRESS("addr", ignoreCase = true, wholeToken = true),
    DNS("dns", ignoreCase = true, wholeToken = true),

    // What only a pattern rule finds.
    HOST("host", ignoreCase = true),
    IP("ip", ignoreCase = true),
    HOME_DIRECTORY("home", numbered = false),
}

/** A stretch of a text to replace. The value is the text in [range]. */
internal class Found(
    val range: IntRange,
    val kind: Kind,
)

/** The text between two replaced values, or a value on its way to a placeholder. */
private sealed interface Piece {
    class Plain(
        val text: String,
    ) : Piece

    /** [key] is the value as one placeholder stands for it: a hostname in lower case. */
    class Hidden(
        val kind: Kind,
        val key: String,
    ) : Piece
}

/** These pieces with what [find] finds in each plain one hidden. A hidden piece is never searched again. */
private inline fun List<Piece>.hiding(find: (String) -> Sequence<Found>): List<Piece> =
    flatMap { piece -> if (piece is Piece.Plain) piece.split(find(piece.text)) else listOf(piece) }

/** This piece cut at what was [found] in it, which must come in text order and must not overlap. */
private fun Piece.Plain.split(found: Sequence<Found>): List<Piece> {
    val pieces = mutableListOf<Piece>()
    var copied = 0
    found.forEach {
        if (it.range.first > copied) pieces += Piece.Plain(text.substring(copied, it.range.first))
        val value = text.substring(it.range)
        pieces += Piece.Hidden(it.kind, if (it.kind.ignoreCase) value.lowercase() else value)
        copied = it.range.last + 1
    }
    if (pieces.isEmpty()) return listOf(this)
    if (copied < text.length) pieces += Piece.Plain(text.substring(copied))
    return pieces
}

private fun String.occurrencesOf(value: KnownValue): Sequence<Found> =
    generateSequence(nextOf(value, from = 0)) { nextOf(value, from = it + value.text.length) }
        .map { Found(it until it + value.text.length, value.kind) }

/** Where [value] next stands at or after [from], or null. */
private fun String.nextOf(
    value: KnownValue,
    from: Int,
): Int? {
    val kind = value.kind
    var start = indexOf(value.text, from, kind.ignoreCase)
    while (start >= 0 && kind.wholeToken && !isWholeName(start until start + value.text.length)) {
        start = indexOf(value.text, start + 1, kind.ignoreCase)
    }
    return start.takeIf { it >= 0 }
}

/** A name or an address goes on over `-` and `.`, and over a dot when another label follows it. */
private fun String.isWholeName(range: IntRange): Boolean =
    isWholeToken(range, before = "-.", after = "-") { it.isLetterOrDigit() || it == '-' || it == '_' }

/**
 * Whether the text in [range] is a token of its own rather than a cut from a
 * longer one: no letter, digit or `_` touches it, nor any of [before] in
 * front of it or of [after] behind it. A dot behind it ends a sentence or a
 * fully qualified name, unless [continuesAfterDot] says of the character
 * after that dot that the token goes on.
 */
internal fun String.isWholeToken(
    range: IntRange,
    before: String = "",
    after: String = before,
    continuesAfterDot: (Char) -> Boolean = { false },
): Boolean {
    val previous = getOrNull(range.first - 1)
    val next = getOrNull(range.last + 1)
    val joinsBefore = previous != null && (previous.isLetterOrDigit() || previous == '_' || previous in before)
    val joinsAfter = next != null && (next.isLetterOrDigit() || next == '_' || next in after)
    val goesOnAfterDot = next == '.' && getOrNull(range.last + 2)?.let(continuesAfterDot) == true
    return !joinsBefore && !joinsAfter && !goesOnAfterDot
}

private fun render(pieces: List<Piece>): String {
    val numbers = mutableMapOf<Kind, MutableMap<String, Int>>()
    return buildString {
        pieces.forEach { piece ->
            when (piece) {
                is Piece.Plain -> append(piece.text)
                is Piece.Hidden -> {
                    append('<').append(piece.kind.label)
                    if (piece.kind.numbered) {
                        val ofKind = numbers.getOrPut(piece.kind) { mutableMapOf() }
                        append('-').append(ofKind.getOrPut(piece.key) { ofKind.size + 1 })
                    }
                    append('>')
                }
            }
        }
    }
}
