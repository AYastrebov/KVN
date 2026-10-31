package com.github.kvn.engine

/**
 * Inflates a zlib stream (RFC 1950: the two-byte header, deflate data and the
 * Adler-32 trailer), as Qt's `qCompress` writes it after its own length
 * prefix.
 *
 * Stops at [maxSize] bytes of output: the input is whatever someone pasted or
 * scanned, and a few kilobytes of deflate can expand to gigabytes. Throws
 * [IllegalArgumentException] for a corrupt or truncated stream, or one that
 * would inflate past [maxSize].
 */
internal expect fun inflateZlib(
    data: ByteArray,
    maxSize: Int,
): ByteArray
