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

    /** Existing segments, newest first. */
    fun segments(): List<Path> = listOf(currentPath(), previousPath()).filter { SystemFileSystem.exists(it) }

    /**
     * Rotates when the current segment has outgrown [segmentBytes], replacing
     * any previous segment. Returns whether a rotation happened.
     *
     * Rename rather than copy: shoes' open handle follows the inode, so the
     * few lines written between the rename and the caller's re-open land in
     * the previous segment instead of being lost.
     */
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
     */
    fun tail(maxBytes: Int = DEFAULT_TAIL_BYTES): String {
        val path = currentPath()
        val text =
            if (SystemFileSystem.exists(path)) {
                SystemFileSystem.source(path).buffered().use { it.readString() }
            } else {
                ""
            }
        return if (text.length <= maxBytes) text else text.substring(text.length - maxBytes)
    }

    companion object {
        const val CURRENT = "shoes.log"
        const val PREVIOUS = "shoes.log.1"
        const val DEFAULT_SEGMENT_BYTES = 1L shl 20
        const val DEFAULT_TAIL_BYTES = 256 * 1024
    }
}
