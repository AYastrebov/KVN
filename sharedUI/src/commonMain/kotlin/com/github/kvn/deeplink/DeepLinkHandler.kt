package com.github.kvn.deeplink

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Single in-memory channel for share-link deeplinks routed in from platform
 * entry points (Android Intent VIEW, iOS .onOpenURL). The Compose tree
 * observes [pending] and feeds it through `parseShareLink` to create configs.
 */
object DeepLinkHandler {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending

    fun submit(url: String) {
        _pending.value = url
    }

    // A newer intent can arrive before Compose replaces the old dialog
    internal fun consumeIfCurrent(url: String) {
        val _ = _pending.compareAndSet(url, null)
    }

    fun consume() {
        _pending.value = null
    }
}
