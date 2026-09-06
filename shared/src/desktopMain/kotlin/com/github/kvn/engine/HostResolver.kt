package com.github.kvn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Resolves [host], preferring IPv4.
 *
 * The preference is not cosmetic. The desktop daemon rejects `::/1` and
 * `8000::/1` for the life of a session and refuses an IPv6 address in
 * `exclude`, so a AAAA answer here would produce a tunnel whose own proxy
 * address is unroutable. `getByName` returns whatever the system resolver
 * ranks first, which on a dual-stack host is usually the v6 address.
 *
 * Falls back to [host] unchanged on failure, so a literal or an
 * already-resolved address passes through and a lookup failure surfaces
 * later, where there is a user-visible error to attach it to.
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
