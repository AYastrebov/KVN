package com.github.kvn.engine

/*
 * The client_chain protocol of a VLESS server in shoes' YAML. A connection is
 * layers, each holding the next under `protocol:`, from the wire inwards:
 * Sudoku masks, TLS or REALITY, XHTTP, VLESS.
 */

internal fun StringBuilder.appendVlessChain(
    config: VlessConfig,
    indent: String,
) {
    var at = indent

    fun layer(append: (String) -> Unit) {
        append(at)
        appendLine("${at}protocol:")
        at += "  "
    }

    // The link lists masks from the proxy outwards; here the outermost comes first.
    config.sudokuMasks.asReversed().forEach { mask -> layer { appendSudokuLayer(mask, it) } }
    when (val security = config.security) {
        ServerConfig.Security.None -> Unit
        // QUIC brings its own TLS: see quic_settings in ShoesConfigGenerator.
        ServerConfig.Security.Tls -> if (!config.usesHttp3) layer { appendTlsLayer(config, it) }
        is ServerConfig.Security.Reality -> layer { appendRealityLayer(security, config, it) }
    }
    config.xhttp?.let { xhttp -> layer { appendXhttpLayer(xhttp, it) } }
    appendVlessProtocol(config, at)
}

/** Vision belongs to the TLS around VLESS, except when VLESS encrypts for itself: then to VLESS. */
private val VlessConfig.outerVision: Boolean get() = vision && encryption == null

private fun StringBuilder.appendTlsLayer(
    config: VlessConfig,
    indent: String,
) {
    appendLine("${indent}type: tls")
    config.sni.ifSet { appendLine("${indent}sni_hostname: ${yamlString(it)}") }
    appendLine("${indent}verify: true")
    // Left out, shoes runs XHTTP over HTTP/2, as Xray does for any other list.
    if (config.xhttp != null && config.alpn?.trim() == "http/1.1") {
        appendLine("${indent}alpn_protocols: [\"http/1.1\"]")
    }
    if (config.outerVision) appendLine("${indent}vision: true")
}

private fun StringBuilder.appendRealityLayer(
    reality: ServerConfig.Security.Reality,
    config: VlessConfig,
    indent: String,
) {
    appendLine("${indent}type: reality")
    appendLine("${indent}public_key: ${yamlString(reality.publicKey)}")
    appendLine("${indent}short_id: ${yamlString(reality.shortId)}")
    reality.mldsa65Verify?.let { appendLine("${indent}mldsa65_verify: ${yamlString(it)}") }
    config.sni.ifSet { appendLine("${indent}sni_hostname: ${yamlString(it)}") }
    if (config.outerVision) appendLine("${indent}vision: true")
}

/**
 * Two of shoes' limits are replaced.
 *
 * Its HTTP/2 client may hold 64 MiB of downloads an app has not read yet, on
 * each of three connections; an iOS Network Extension is killed near 50 MiB.
 * 8 MiB is shoes' own figure for a server, and 1 MiB for each download lets
 * eight stall, such as paused videos, before they hold up the rest.
 *
 * Its HTTP/1.1 client opens at most 64 connections and refuses the next
 * stream. Upload and download each take one, so that is 32 streams, which a
 * whole device needs more of.
 */
private fun StringBuilder.appendXhttpLayer(
    xhttp: XhttpTransport,
    indent: String,
) {
    appendLine("${indent}type: xhttp")
    xhttp.path.ifSet { appendLine("${indent}path: ${yamlString(it)}") }
    xhttp.host.ifSet { appendLine("${indent}host: ${yamlString(it)}") }
    if (xhttp.mode != XhttpTransport.Mode.AUTO) appendLine("${indent}mode: ${xhttp.mode.wireName}")
    val options = xhttp.options
    options.paddingBytes?.let { appendLine("${indent}x_padding_bytes: ${yamlString(it)}") }
    options.maxEachPostBytes?.let { appendLine("${indent}sc_max_each_post_bytes: ${yamlString(it)}") }
    options.minPostsIntervalMs?.let { appendLine("${indent}sc_min_posts_interval_ms: ${yamlString(it)}") }
    if (options.noGrpcHeader) appendLine("${indent}no_grpc_header: true")
    options.layout.fields().forEach { (key, value) ->
        appendLine("$indent$key: ${if (value is String) yamlString(value) else value}")
    }
    if (options.headers.isNotEmpty()) {
        appendLine("${indent}headers:")
        options.headers.forEach { (name, value) -> appendLine("$indent  ${yamlString(name)}: ${yamlString(value)}") }
    }
    appendLine("${indent}limits:")
    appendLine("$indent  h2_stream_window_bytes: $H2_STREAM_WINDOW")
    appendLine("$indent  h2_connection_window_bytes: $H2_CONNECTION_WINDOW")
    appendLine("${indent}pool:")
    appendLine("$indent  max_h1_connections: $MAX_H1_CONNECTIONS")
}

private fun StringBuilder.appendSudokuLayer(
    mask: SudokuMask,
    indent: String,
) {
    appendLine("${indent}type: sudoku_mask")
    appendLine("${indent}password: ${yamlString(mask.password)}")
    mask.ascii.ifSet { appendLine("${indent}ascii: ${yamlString(it)}") }
    mask.customTable.ifSet { appendLine("${indent}custom_table: ${yamlString(it)}") }
    if (mask.customTables.isNotEmpty()) {
        appendLine("${indent}custom_tables: [${mask.customTables.joinToString { yamlString(it) }}]")
    }
    if (mask.paddingMin > 0) appendLine("${indent}padding_min: ${mask.paddingMin}")
    if (mask.paddingMax > 0) appendLine("${indent}padding_max: ${mask.paddingMax}")
}

private fun StringBuilder.appendVlessProtocol(
    config: VlessConfig,
    indent: String,
) {
    appendLine("${indent}type: vless")
    appendLine("${indent}user_id: ${yamlString(config.uuid)}")
    config.encryption?.let {
        appendLine("${indent}encryption: ${yamlString(it)}")
        if (config.vision) appendLine("${indent}vision: true")
    }
    appendLine("${indent}udp_enabled: true")
}

private const val H2_STREAM_WINDOW = 1 shl 20
private const val H2_CONNECTION_WINDOW = 8 shl 20
private const val MAX_H1_CONNECTIONS = 256
