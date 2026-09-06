package com.github.kvn.engine

/**
 * [resolveHost] for callers outside this module.
 *
 * A wrapper rather than making `resolveHost` public: it is an `expect`/`actual`
 * pair whose other actuals are internal on purpose, and widening one platform's
 * visibility would make the declarations disagree. Desktop needs it because the
 * privileged daemon takes a literal address, which no other platform's
 * controller has to supply.
 */
suspend fun resolveHostForDesktop(host: String): String = resolveHost(host)
