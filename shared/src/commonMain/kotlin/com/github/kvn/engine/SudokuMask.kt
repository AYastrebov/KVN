package com.github.kvn.engine

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One Sudoku mask of Xray's FinalMask: the bytes of the TCP connection, TLS
 * included, rewritten so that they do not look like what they are. Obfuscation
 * only; the security inside it stays. Both ends must hold the same settings,
 * and a difference is never reported.
 */
data class SudokuMask(
    val password: String = "",
    /** Blank is shoes' default, `prefer_entropy`, which is Xray's. */
    val ascii: String = "",
    val customTable: String = "",
    val customTables: List<String> = emptyList(),
    val paddingMin: Long = 0,
    val paddingMax: Long = 0,
)

/**
 * The Sudoku masks of a link's `fm`, in its order.
 *
 * Any other mask of a kind that applies to this connection is refused by name,
 * as the server will not understand us without it. The exception is
 * `fragment`, which cuts up the client's own packets and needs nothing of the
 * server; shoes does not do it, and the connection works without.
 */
fun parseFinalMask(
    json: String?,
    overUdp: Boolean,
): List<SudokuMask> {
    if (json.isNullOrBlank()) return emptyList()
    val mask = jsonObjectOrNull(json) ?: throw IllegalArgumentException("FinalMask is not a JSON object")
    val masks = if (overUdp) mask.masks("udp") else mask.masks("tcp").filter { it.text("type") != "fragment" }
    return masks.map {
        if (overUdp || it.text("type") != "sudoku") refuse(it)
        (it["settings"] as? JsonObject).toSudokuMask()
    }
}

private fun refuse(mask: JsonObject): Nothing =
    throw IllegalArgumentException("Unsupported FinalMask: ${mask.text("type")}")

private fun JsonObject.masks(key: String): List<JsonObject> =
    when (val list = get(key)) {
        null, JsonNull -> emptyList()
        is JsonArray -> list.map { it as? JsonObject ?: malformed() }
        else -> malformed()
    }

private fun malformed(): Nothing = throw IllegalArgumentException("FinalMask is malformed")

/** Xray reads each setting under its own name and under an older snake_case one. */
private fun JsonObject?.toSudokuMask(): SudokuMask =
    if (this == null) {
        SudokuMask()
    } else {
        SudokuMask(
            password = text("password").orEmpty(),
            ascii = text("ascii").orEmpty(),
            customTable = text("customTable", "custom_table").orEmpty(),
            customTables = (get("customTables") ?: get("custom_tables")).strings(),
            paddingMin = number("paddingMin", "padding_min"),
            paddingMax = number("paddingMax", "padding_max"),
        )
    }

private fun JsonElement?.strings(): List<String> =
    (this as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.contentOrNull ?: malformed() }

private fun JsonObject.text(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { (get(it) as? JsonPrimitive)?.contentOrNull }

private fun JsonObject.number(vararg keys: String): Long =
    text(*keys)?.let { it.toUIntOrNull()?.toLong() ?: malformed() } ?: 0

/** [text] as a JSON object, or null. The parser's own message quotes the text, which holds secrets. */
internal fun jsonObjectOrNull(text: String): JsonObject? =
    try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }
