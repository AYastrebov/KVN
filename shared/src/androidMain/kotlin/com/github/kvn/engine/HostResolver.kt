package com.github.kvn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress

@Suppress("InjectDispatcher")
internal actual suspend fun resolveHost(host: String): String =
    runCatching {
        // InetAddress.getByName is blocking — do it on Default (off-Main).
        // Already inside Default in the typical caller, but explicit is safer.
        withContext(Dispatchers.Default) {
            InetAddress.getByName(host).hostAddress ?: host
        }
    }.getOrElse { host }
