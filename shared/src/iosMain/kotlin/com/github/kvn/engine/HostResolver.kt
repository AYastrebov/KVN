package com.github.kvn.engine

internal actual suspend fun resolveHost(host: String): String {
    // Pass-through on iOS Native: Ktor's connect uses CFNetwork's resolver
    // which is generally fast and consistently cached, so per-probe DNS
    // jitter isn't the dominant cost on iOS the way it is on Android.
    // If profiling shows otherwise, swap in `getaddrinfo` via cinterop.
    return host
}
