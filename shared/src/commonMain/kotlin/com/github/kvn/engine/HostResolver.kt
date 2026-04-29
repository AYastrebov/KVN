package com.github.kvn.engine

/**
 * Resolve [host] to an IP literal. Called by [LatencyProbe] before timing the
 * TCP connect, so DNS variance doesn't pollute the measurement.
 *
 * Returns the original [host] if resolution failed or isn't supported on the
 * platform — Ktor's connect will then fall back to its own resolver and the
 * probe will surface DNS errors as `Dead` from the `connect` call.
 */
internal expect suspend fun resolveHost(host: String): String
