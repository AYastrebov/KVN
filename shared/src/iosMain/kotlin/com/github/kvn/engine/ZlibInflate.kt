@file:OptIn(ExperimentalForeignApi::class)

package com.github.kvn.engine

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit_
import platform.zlib.z_stream

internal actual fun inflateZlib(
    data: ByteArray,
    maxSize: Int,
): ByteArray {
    // An empty array cannot be pinned for an address; it is no zlib stream either.
    require(data.isNotEmpty()) { "Truncated zlib data" }
    val out = ArrayList<ByteArray>()
    var total = 0
    memScoped {
        val stream = alloc<z_stream>()
        // inflateInit_ reads these three before anything else: null selects
        // zlib's own allocator, and garbage would be called as one.
        stream.zalloc = null
        stream.zfree = null
        stream.opaque = null
        require(inflateInit_(stream.ptr, ZLIB_VERSION, sizeOf<z_stream>().toInt()) == Z_OK) {
            "zlib could not start"
        }
        try {
            data.usePinned { input ->
                stream.next_in = input.addressOf(0).reinterpret<UByteVar>()
                stream.avail_in = data.size.toUInt()
                val chunk = ByteArray(INFLATE_CHUNK_BYTES)
                var status = Z_OK
                while (status != Z_STREAM_END) {
                    chunk.usePinned { buffer ->
                        stream.next_out = buffer.addressOf(0).reinterpret<UByteVar>()
                        stream.avail_out = chunk.size.toUInt()
                        status = inflate(stream.ptr, Z_NO_FLUSH)
                    }
                    // Z_BUF_ERROR with input left to read cannot happen here, as
                    // every pass gives a whole empty chunk: it means the input ran out.
                    require(status == Z_OK || status == Z_STREAM_END) {
                        if (status == Z_BUF_ERROR) "Truncated zlib data" else "Corrupt zlib data"
                    }
                    val n = chunk.size - stream.avail_out.toInt()
                    require(total + n <= maxSize) { "Inflates past $maxSize bytes" }
                    out += chunk.copyOf(n)
                    total += n
                }
            }
        } finally {
            inflateEnd(stream.ptr)
        }
    }
    val result = ByteArray(total)
    var offset = 0
    for (part in out) {
        part.copyInto(result, offset)
        offset += part.size
    }
    return result
}

private const val INFLATE_CHUNK_BYTES = 8 * 1024
