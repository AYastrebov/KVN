package com.github.kvn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

/**
 * The first IPv4 answer, else the first answer of any family, else the host
 * itself — the same choice as the desktop actual. `getByName` alone returns
 * the AAAA record on a dual-stack network under RFC 6724, and a v6 proxy
 * address is the one the tunnel's exclusion route then has to carry for; v4
 * costs nothing. See `docs/known-issues-ipv6-leak.md`, "What fix 1 broke".
 */
@Suppress("InjectDispatcher")
internal actual suspend fun resolveHost(host: String): String =
    runCatching {
        // InetAddress.getAllByName is blocking — do it off the caller's thread.
        withContext(Dispatchers.Default) {
            val all = InetAddress.getAllByName(host)
            val chosen = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
            chosen?.hostAddress ?: host
        }
    }.getOrElse { host }
