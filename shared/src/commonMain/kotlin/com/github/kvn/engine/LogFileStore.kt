package com.github.kvn.engine

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/**
 * Bounds the log file shoes writes but never caps.
 *
 * shoes opens the path with `create(true).append(true)` and holds the handle
 * for the life of the process (`src/ffi/common.rs:103`), so the host owns
 * retention. Two segments are kept, giving between [segmentBytes] and twice
 * that of history.
 *
 * Nothing here calls the engine. Rotation leaves a zero-length file at
 * [currentPath] and the *caller* re-points shoes at it, because
 * `shoes_set_log_file` only rebinds within the calling process — on iOS that
 * is the network extension, not the app.
 */
class LogFileStore(
    private val dir: Path,
    private val segmentBytes: Long = DEFAULT_SEGMENT_BYTES,
) {
    /** The file shoes appends to. */
    fun currentPath(): Path = Path(dir, CURRENT)

    private fun previousPath(): Path = Path(dir, PREVIOUS)

    private fun sizeOf(path: Path): Long = SystemFileSystem.metadataOrNull(path)?.size ?: 0L

    /**
     * Segments worth reading, newest first.
     *
     * Empty ones are excluded rather than merely missing ones: both
     * [rotateIfNeeded] and [clear] leave a zero-length current segment
     * behind, and attaching that to an export gives whoever receives it an
     * empty file to puzzle over.
     */
    fun segments(): List<Path> = listOf(currentPath(), previousPath()).filter { sizeOf(it) > 0L }

    /**
     * Rotates when the current segment has outgrown [segmentBytes], replacing
     * any previous segment. Returns whether a rotation happened.
     *
     * Rename rather than copy: shoes' open handle follows the inode, so the
     * few lines written between the rename and the caller's re-open land in
     * the previous segment instead of being lost.
     */
    @IgnorableReturnValue
    fun rotateIfNeeded(): Boolean {
        if (sizeOf(currentPath()) <= segmentBytes) return false
        SystemFileSystem.delete(previousPath(), mustExist = false)
        SystemFileSystem.atomicMove(currentPath(), previousPath())
        SystemFileSystem.sink(currentPath(), append = false).buffered().close()
        return true
    }

    /**
     * Empties the log. Truncates rather than unlinks: `O_APPEND` seeks to
     * end-of-file per write, so after a truncate the engine's existing handle
     * simply resumes at offset zero. Deleting instead would leave shoes
     * writing to a dead inode, silently.
     */
    fun clear() {
        SystemFileSystem.delete(previousPath(), mustExist = false)
        SystemFileSystem.sink(currentPath(), append = false).buffered().close()
    }

    /**
     * The last [maxBytes] of the current segment, decoded as UTF-8. Reads the
     * newest segment only — the viewer shows recent lines, while export ships
     * whole files.
     *
     * Seeks rather than reads-then-slices: the caller polls this every couple
     * of seconds, and the segment runs to [segmentBytes] between rotations, so
     * decoding the whole file to keep its last quarter is work paid over and
     * over. The bound is bytes, as the name says; a slice by string length
     * would return twice the bytes asked for on a log full of two-byte
     * characters.
     *
     * A seek can land mid-sequence, which costs at most one replacement
     * character at the very start of the returned text.
     */
    fun tail(maxBytes: Int = DEFAULT_TAIL_BYTES): String = readEnd(maxBytes).text

    /**
     * The newest whole lines within the last [maxBytes] of the current
     * segment: [tail], except that a read cut by [maxBytes] starts at its
     * first whole line. For a reader that must not take half a line, and
     * maybe half a value in it, for a whole one.
     *
     * Null when the newest line alone is longer than [maxBytes], so that no
     * whole line is there to give; "" only for an empty log.
     */
    fun lastLines(maxBytes: Int): String? {
        val end = readEnd(maxBytes)
        return if (end.cut) end.text.substringAfter('\n', missingDelimiterValue = "").ifBlank { null } else end.text
    }

    /** The end of the current segment, and whether the read left out what came before it. */
    private class End(
        val text: String,
        val cut: Boolean,
    )

    private fun readEnd(maxBytes: Int): End {
        val path = currentPath()
        val size = sizeOf(path)
        val nothing = End(text = "", cut = false)
        if (size == 0L) return nothing
        // The engine may rotate this file between the size read and the open.
        // A viewer that loses that race shows nothing for one tick, rather
        // than taking the app down with it.
        return runCatching {
            SystemFileSystem.source(path).buffered().use { source ->
                val skipped = (size - maxBytes).coerceAtLeast(0L)
                source.skip(skipped)
                End(source.readString(), cut = skipped > 0)
            }
        }.getOrDefault(nothing)
    }

    companion object {
        const val CURRENT = "shoes.log"
        const val PREVIOUS = "shoes.log.1"
        const val DEFAULT_SEGMENT_BYTES = 1L shl 20
        const val DEFAULT_TAIL_BYTES = 256 * 1024
    }
}
