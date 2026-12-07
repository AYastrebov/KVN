package com.github.kvn.engine

/**
 * The server a WireGuard tunnel's own packets travel through: the network
 * sees a connection to this one, and only this one sees the WireGuard server.
 *
 * Kept in the tunnel's `.conf` as [link], a whole share link, so the tunnel
 * stays one text with nothing to look up when it starts. A WireGuard client
 * that does not know the key refuses the file, rather than go to the server
 * directly.
 */
data class OuterServer(
    val link: String,
    val config: ServerConfig,
) {
    /** Hides [link] from logs and crash reports, which print data classes whole. */
    override fun toString(): String = "OuterServer(${config::class.simpleName})"

    companion object {
        /** The key in a `.conf`'s `[Peer]` section; its value is the link, percent-encoded. */
        const val CONF_KEY = "Through"

        /**
         * Reads a share link. Only a server that carries UDP will do, which a
         * WireGuard tunnel is made of: NaiveProxy carries none, Shadowsocks
         * only between shoes and shoes, and inside another VPN the packets
         * would not fit.
         */
        fun parse(link: String): OuterServer {
            val config = parseShareLink(link)
            require(config is VlessConfig || (config is Hysteria2Config && config.udpEnabled)) {
                "A tunnel can only go through a VLESS or Hysteria2 server"
            }
            return OuterServer(link, config)
        }
    }
}

/** The server this tunnel goes through; null for every other config. */
val ServerConfig.outerServer: OuterServer?
    get() =
        when (this) {
            is WireGuardConfig -> outer
            is AmneziaWgConfig -> outer
            else -> null
        }

/** The server this device connects to: the outer one, or the config itself. */
val ServerConfig.entry: ServerConfig get() = outerServer?.config ?: this

/** This tunnel, through [config] in place of the outer server it has. */
internal fun ServerConfig.withOuterConfig(config: ServerConfig): ServerConfig =
    when (this) {
        is WireGuardConfig -> copy(outer = outer?.copy(config = config))
        is AmneziaWgConfig -> copy(outer = outer?.copy(config = config))
        else -> this
    }
