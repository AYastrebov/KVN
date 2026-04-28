package com.github.kvn.androidApp.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches the device's currently-visible public IP via api.ipify.org.
 *
 * When the VPN is connected, the request flows through the TUN → shoes →
 * upstream proxy, so the response shows the proxy's exit IP. When the VPN is
 * down, the request goes through the device's normal network and shows the
 * ISP IP. That before/after contrast is the "did the tunnel work?" sanity
 * check the debug panel relies on.
 *
 * 3-second connect/read timeout; returns `null` on any failure rather than
 * throwing — the UI never blocks on this.
 */
object PublicIpFetcher {

    private const val URL_STR = "https://api.ipify.org"
    private const val TIMEOUT_MS = 3_000

    suspend fun fetch(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(URL_STR).openConnection() as HttpURLConnection
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            try {
                conn.inputStream.bufferedReader().use { it.readText().trim() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }
}
