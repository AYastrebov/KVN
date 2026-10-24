package com.github.kvn.engine

/**
 * No resolver on iOS Native yet: Ktor's connect uses CFNetwork's resolver,
 * which is fast and consistently cached, so the probe never needed one, and
 * the Network Extension resolves the proxy for itself. `resolveHost` reads
 * this as "pass the name through"; `resolveProxyHost` must not be called
 * here until a `getaddrinfo` actual exists.
 */
internal actual suspend fun lookupHost(host: String): List<String> =
    throw UnsupportedOperationException("host resolution is not implemented on iOS")
