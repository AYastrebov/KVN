package com.github.kvn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress

/** `getAllByName` on the IO dispatcher: a lookup blocks, and can block for seconds. */
@Suppress("InjectDispatcher")
internal actual suspend fun lookupHost(host: String): List<String> =
    withContext(Dispatchers.IO) { InetAddress.getAllByName(host).map { it.hostAddress } }
