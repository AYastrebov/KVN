package com.github.kvn.file

import androidx.compose.runtime.Composable

/**
 * Lets the user pick a config file through the platform's own file picker and
 * reads it as text. The text is imported like a pasted one, so any format the
 * share-link parser takes works: a WireGuard or AmneziaWG `.conf`, an Amnezia
 * JSON export, or a single share link saved in a text file.
 *
 * [pick] only opens the picker; the result arrives through the callback given
 * to [rememberConfigFilePicker]. A callback rather than a suspending call,
 * because Android may recreate the activity while its picker is open: the
 * result is then delivered to the re-registered callback, where a coroutine
 * waiting in the old activity would be gone.
 */
fun interface ConfigFilePicker {
    fun pick()
}

sealed interface PickedFile {
    /** The user closed the picker without choosing. */
    data object Cancelled : PickedFile

    /** The file could not be read, or is larger than [MAX_CONFIG_FILE_BYTES]. */
    data object Unreadable : PickedFile

    /**
     * [name] is the file name without its extension, for the server's name when
     * the config carries none; `null` where the platform does not say.
     */
    data class Picked(
        val name: String?,
        val text: String,
    ) : PickedFile
}

/**
 * Returns the platform's picker, or `null` where there is none; the UI hides
 * *Import from file* for `null`. [onPicked] gets every outcome, a cancelled
 * pick included.
 */
@Composable
expect fun rememberConfigFilePicker(onPicked: suspend (PickedFile) -> Unit): ConfigFilePicker?

/**
 * A config is a few hundred bytes; an AmneziaWG one with signature packets a
 * few kilobytes. Anything past this was picked by mistake.
 */
internal const val MAX_CONFIG_FILE_BYTES = 64 * 1024

/** Decodes [bytes] as UTF-8, without the byte-order mark some editors write. */
internal fun configText(bytes: ByteArray): String = bytes.decodeToString().removePrefix("﻿")

/** `wg0.conf` → `wg0`; a name that is only an extension stays as it is. */
internal fun configName(fileName: String?): String? =
    fileName
        ?.substringBeforeLast('.')
        ?.ifBlank { fileName }
        ?.takeIf { it.isNotBlank() }

/**
 * A share link's scheme where a link starts: at the start of the text or after
 * whitespace. A URL inside a link (`#https://…` as its name, a query value) is
 * part of that link, not another one.
 */
private val SHARE_LINK_START = Regex("""(?:^|\s)[A-Za-z][A-Za-z0-9+.-]*://""")

/** A `[Peer]` section header on a line of its own. */
private val PEER_SECTION = Regex("""^\s*\[Peer]\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

/**
 * Whether [text] holds more than one server: several share links, or an INI
 * config with several `[Peer]` sections. The single-server parser would take
 * the first link and fold the rest into its name (`#` starts a link's name),
 * so such a file is refused rather than half imported. (A JSON export with
 * several peers is refused by its parser.)
 */
internal fun holdsSeveralServers(text: String): Boolean {
    val trimmed = text.trim()
    return when {
        trimmed.startsWith("{") -> false
        trimmed.startsWith("[") || trimmed.startsWith("#") -> PEER_SECTION.findAll(trimmed).count() > 1
        else -> SHARE_LINK_START.findAll(trimmed).count() > 1
    }
}
