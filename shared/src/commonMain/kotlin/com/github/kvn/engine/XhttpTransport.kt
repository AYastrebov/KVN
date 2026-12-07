package com.github.kvn.engine

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Xray's XHTTP transport: the proxy stream as ordinary HTTP requests, which a
 * CDN or a reverse proxy passes on.
 *
 * [extra] is the link's `extra`: JSON holding everything but the path, the
 * host and the mode, kept as it came. The part of it shoes has a setting for
 * is [options].
 */
data class XhttpTransport(
    val path: String = "",
    /** The HTTP `Host`. Null lets the engine use the SNI, or the address when there is none. */
    val host: String? = null,
    val mode: Mode = Mode.AUTO,
    val extra: String? = null,
) {
    val options: XhttpOptions = XhttpOptions.parse(extra)

    /** How the upload is sent. [AUTO] is packet-up, and stream-one under REALITY. */
    enum class Mode(
        val wireName: String,
    ) {
        AUTO("auto"),
        PACKET_UP("packet-up"),
        STREAM_UP("stream-up"),
        STREAM_ONE("stream-one"),
        ;

        companion object {
            /** The mode a link names; none is [AUTO]. */
            fun of(name: String?): Mode =
                if (name.isNullOrBlank()) {
                    AUTO
                } else {
                    entries.firstOrNull { it.wireName == name.lowercase() }
                        ?: throw IllegalArgumentException("Unsupported XHTTP mode: $name")
                }
        }
    }
}

/** What shoes' XHTTP client can be told beyond the path, the host and the mode; null leaves its default, Xray's. */
data class XhttpOptions(
    val headers: Map<String, String> = emptyMap(),
    val paddingBytes: String? = null,
    val maxEachPostBytes: String? = null,
    val minPostsIntervalMs: String? = null,
    val noGrpcHeader: Boolean = false,
) {
    companion object {
        /**
         * Reads a link's `extra`.
         *
         * An option that changes what goes over the wire and that shoes lacks
         * is refused by name: the tunnel would come up and carry nothing. One
         * that only tunes Xray's own client or server (`xmux`,
         * `scMaxBufferedPosts`, …) is passed over, and so is one Xray ignores
         * unless another is set (`xPaddingKey` without `xPaddingObfsMode`).
         */
        fun parse(extra: String?): XhttpOptions {
            if (extra.isNullOrBlank()) return XhttpOptions()
            val json = jsonObjectOrNull(extra) ?: throw IllegalArgumentException("XHTTP extra is not a JSON object")
            WIRE_DEFAULTS.forEach { (key, defaults) ->
                require(json[key].isUnsetOr(defaults)) { "Unsupported XHTTP option: $key" }
            }
            return XhttpOptions(
                headers = json.headers(),
                paddingBytes = json.range("xPaddingBytes"),
                maxEachPostBytes = json.range("scMaxEachPostBytes"),
                minPostsIntervalMs = json.range("scMinPostsIntervalMs"),
                noGrpcHeader = (json["noGRPCHeader"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }
    }
}

/** The options that change the wire format, and the values of each that leave it as shoes speaks it. */
private val WIRE_DEFAULTS =
    mapOf(
        "downloadSettings" to emptySet(),
        "xPaddingObfsMode" to setOf("false"),
        "uplinkHTTPMethod" to setOf("post"),
        "sessionIDPlacement" to setOf("path"),
        // Their names until Xray 26.
        "sessionPlacement" to setOf("path"),
        "seqPlacement" to setOf("path"),
        "uplinkDataPlacement" to setOf("auto", "body"),
        "sessionIDTable" to emptySet(),
    )

private fun JsonElement?.isUnsetOr(defaults: Set<String>): Boolean =
    when (this) {
        null, JsonNull -> true
        is JsonPrimitive -> content.isEmpty() || content.lowercase() in defaults
        is JsonObject -> isEmpty()
        else -> false
    }

private fun JsonObject.headers(): Map<String, String> {
    val headers = get("headers")
    if (headers == null || headers is JsonNull) return emptyMap()
    require(headers is JsonObject) { "XHTTP headers are not a JSON object" }
    return headers.mapValues { (name, value) ->
        require(!name.equals("host", ignoreCase = true)) { "XHTTP headers cannot hold Host" }
        (value as? JsonPrimitive)?.contentOrNull
            ?: throw IllegalArgumentException("XHTTP header $name is not text")
    }
}

private val RANGE = Regex("""(\d+)(?:-(\d+))?""")

/**
 * The range under [key] as shoes takes it, `100` or `100-1000`; Xray writes
 * one as a number or as that text, and reads zero as its own default.
 */
private fun JsonObject.range(key: String): String? {
    val value = get(key)
    if (value == null || value is JsonNull) return null
    val text = (value as? JsonPrimitive)?.content?.trim().orEmpty()
    val (from, to) =
        RANGE.matchEntire(text)?.destructured
            ?: throw IllegalArgumentException("XHTTP $key is not a number or a range")
    return text.takeUnless { from.isZero() && to.isZero() }
}

private fun String.isZero(): Boolean = all { it == '0' }
