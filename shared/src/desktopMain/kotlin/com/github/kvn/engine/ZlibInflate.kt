package com.github.kvn.engine

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal actual fun inflateZlib(
    data: ByteArray,
    maxSize: Int,
): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(data)
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(INFLATE_CHUNK_BYTES)
        while (!inflater.finished()) {
            val n =
                try {
                    inflater.inflate(chunk)
                } catch (e: DataFormatException) {
                    throw IllegalArgumentException("Corrupt zlib data", e)
                }
            require(n > 0 || !inflater.needsInput()) { "Truncated zlib data" }
            require(!inflater.needsDictionary()) { "Corrupt zlib data" }
            require(out.size() + n <= maxSize) { "Inflates past $maxSize bytes" }
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    } finally {
        inflater.end()
    }
}

private const val INFLATE_CHUNK_BYTES = 8 * 1024
