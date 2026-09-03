package com.github.kvn.engine

/**
 * Refuses a Hysteria2 config that combines port hopping with a hostname.
 *
 * shoes refuses that combination at config load — the peer address is fixed
 * for the connection's life, so a hostname has nowhere to re-resolve to.
 * Android never hits it because KVNVpnService resolves before generating the
 * config; iOS and desktop pass the share link's host through unchanged, so
 * the refusal would otherwise reach the user as a tunnel that failed to
 * start with the reason buried in the engine's error file.
 *
 * Raising it here names the cause at the point the user pressed Connect. The
 * real fix is to resolve on those paths too, the way Android does.
 */
fun requirePortHoppingHasLiteralIp(config: ServerConfig) {
    val hopping = (config as? Hysteria2Config)?.portHopping ?: return
    require(isIpLiteral(config.host)) {
        "Port hopping ($hopping) needs a literal IP, but this server is configured as " +
            "\"${config.host}\". This client does not resolve it first — use the server's IP address."
    }
}
