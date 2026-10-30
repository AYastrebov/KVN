package com.github.kvn.file

import androidx.compose.runtime.Composable

/**
 * Lets the user pick a config file through the platform's own file picker and
 * reads it as text. The text is imported like a pasted one, so any format the
 * share-link parser takes works: a WireGuard or AmneziaWG `.conf`, an Amnezia
 * JSON export, or a single share link saved in a text file.
 */
interface ConfigFilePicker {
    suspend fun pick(): PickedFile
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
 * *Import from file* for `null`.
 */
@Composable
expect fun rememberConfigFilePicker(): ConfigFilePicker?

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
