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
    val layout: XhttpLayout = XhttpLayout(),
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
                layout = XhttpLayout.parse(json),
            )
        }
    }
}

/**
 * Where XHTTP requests carry the session ID, the sequence number, the padding
 * and the uploaded data, and the method of uploads: Xray's options, which a
 * server can require. Null is Xray's default, and so is a value that means
 * the same; the names are shoes', Xray's in snake case.
 */
data class XhttpLayout(
    /** Padding by the `padding*` options below instead of `x_padding` in a Referer URL. */
    val paddingObfsMode: Boolean = false,
    val paddingKey: String? = null,
    val paddingHeader: String? = null,
    val paddingPlacement: String? = null,
    val paddingMethod: String? = null,
    val uplinkHttpMethod: String? = null,
    val sessionIdPlacement: String? = null,
    val sessionIdKey: String? = null,
    val sessionIdTable: String? = null,
    val sessionIdLength: String? = null,
    val seqPlacement: String? = null,
    val seqKey: String? = null,
    val uplinkDataPlacement: String? = null,
    val uplinkDataKey: String? = null,
    val uplinkChunkSize: String? = null,
) {
    /** The shoes fields, in order, as YAML scalars: text, or the flag. */
    fun fields(): List<Pair<String, Any>> {
        val text =
            listOf(
                "x_padding_key" to paddingKey,
                "x_padding_header" to paddingHeader,
                "x_padding_placement" to paddingPlacement,
                "x_padding_method" to paddingMethod,
                "uplink_http_method" to uplinkHttpMethod,
                "session_id_placement" to sessionIdPlacement,
                "session_id_key" to sessionIdKey,
                "session_id_table" to sessionIdTable,
                "session_id_length" to sessionIdLength,
                "seq_placement" to seqPlacement,
                "seq_key" to seqKey,
                "uplink_data_placement" to uplinkDataPlacement,
                "uplink_data_key" to uplinkDataKey,
                "uplink_chunk_size" to uplinkChunkSize,
            ).mapNotNull { (key, value) -> value?.let { key to it } }
        return listOfNotNull(("x_padding_obfs_mode" to true).takeIf { paddingObfsMode }) + text
    }

    companion object {
        /**
         * Xray's values are taken as they are, but for the method, which it
         * upper-cases; one it does not know is refused by the option's name.
         * A key is kept only where its option is in use.
         */
        fun parse(json: JsonObject): XhttpLayout {
            val obfs = (json["xPaddingObfsMode"] as? JsonPrimitive)?.booleanOrNull == true
            val session = json.choice("sessionIDPlacement", PLACEMENTS)
            val seq = json.choice("seqPlacement", PLACEMENTS)
            val data = json.choice("uplinkDataPlacement", DATA_PLACEMENTS)
            val table = json.text("sessionIDTable")
            return XhttpLayout(
                paddingObfsMode = obfs,
                paddingKey = json.text("xPaddingKey").takeIf { obfs },
                paddingHeader = json.text("xPaddingHeader").takeIf { obfs },
                paddingPlacement = json.choice("xPaddingPlacement", PADDING_PLACEMENTS).takeIf { obfs },
                paddingMethod = json.choice("xPaddingMethod", PADDING_METHODS).takeIf { obfs },
                uplinkHttpMethod = json.method(),
                sessionIdPlacement = session,
                sessionIdKey = json.text("sessionIDKey").takeIf { session != null },
                sessionIdTable = table,
                sessionIdLength = json.range("sessionIDLength").takeIf { table != null },
                seqPlacement = seq,
                seqKey = json.text("seqKey").takeIf { seq != null },
                uplinkDataPlacement = data,
                uplinkDataKey = json.text("uplinkDataKey").takeIf { data != null },
                uplinkChunkSize = json.range("uplinkChunkSize").takeIf { data != null },
            )
        }
    }
}

/** Each option's values; the first is Xray's default, so it is left out. */
private val PLACEMENTS = listOf("path", "query", "header", "cookie")
private val PADDING_PLACEMENTS = listOf("queryInHeader", "header", "query", "cookie")
private val PADDING_METHODS = listOf("repeat-x", "tokenish")

/** `body` sends what `auto` does. */
private val DATA_PLACEMENTS = listOf("auto", "body", "header", "cookie")

/** The value of [key] if it is one of [values], null for the default or none. */
private fun JsonObject.choice(
    key: String,
    values: List<String>,
): String? {
    val value = text(key) ?: return null
    require(value in values) { "Unsupported XHTTP option: $key" }
    return value.takeUnless { it == values.first() || (values === DATA_PLACEMENTS && it == "body") }
}

private val METHOD = Regex("[A-Za-z]+")

private fun JsonObject.method(): String? {
    val method = text("uplinkHTTPMethod")?.uppercase() ?: return null
    require(METHOD.matches(method) && method != "CONNECT") { "Unsupported XHTTP option: uplinkHTTPMethod" }
    return method.takeUnless { it == "POST" }
}

/** Nonempty text under [key]; other JSON there is refused by the key's name. */
private fun JsonObject.text(key: String): String? {
    val value = get(key)
    if (value == null || value is JsonNull) return null
    require(value is JsonPrimitive && value.isString) { "XHTTP $key is not text" }
    return value.content.ifEmpty { null }
}

/**
 * The options that change the wire format and that shoes lacks, and the
 * values of each that leave it as shoes speaks it.
 */
private val WIRE_DEFAULTS =
    mapOf(
        "downloadSettings" to emptySet(),
        // sessionIDPlacement's name until Xray 26.
        "sessionPlacement" to setOf("path"),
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
