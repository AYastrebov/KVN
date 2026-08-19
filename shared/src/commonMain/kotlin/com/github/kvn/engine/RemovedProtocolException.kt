package com.github.kvn.engine

/**
 * Thrown for a share link whose protocol KVN used to support and deliberately
 * dropped, as opposed to one it never understood.
 *
 * Saved configs are persisted as the raw share link, so a stored `vmess://`
 * outlives the code that read it. Distinguishing the two cases is what lets
 * the UI say why an entry stopped working instead of showing a server that
 * silently refuses to connect.
 */
class RemovedProtocolException(
    val scheme: String,
    message: String,
) : IllegalArgumentException(message)
