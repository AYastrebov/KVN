package com.github.kvn.net

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PublicIpInfo(
    val ip: String,
    val country: String? = null,
    val countryCode: String? = null,
    val flagEmoji: String? = null,
)

@Serializable
private data class IpWhoIsResponse(
    val ip: String = "",
    val success: Boolean = false,
    val country: String? = null,
    @SerialName("country_code") val countryCode: String? = null,
    val flag: IpWhoIsFlag? = null,
)

@Serializable
private data class IpWhoIsFlag(
    val emoji: String? = null,
)

/**
 * Resolves the device's currently-visible public IP and country.
 *
 * When the VPN is up the request flows through the tunnel, so the response
 * shows the proxy's exit IP / geolocation — that's the "did the tunnel
 * work?" sanity signal the main screen displays under the timer.
 *
 * Returns `null` on any error (timeout, parse failure, throttle). The caller
 * just hides the field; we never block the UI on this.
 */
object PublicIpInfoFetcher {
    private const val TIMEOUT_MS = 5_000L

    private val client by lazy {
        HttpClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            install(HttpTimeout) {
                requestTimeoutMillis = TIMEOUT_MS
                connectTimeoutMillis = TIMEOUT_MS
                socketTimeoutMillis = TIMEOUT_MS
            }
        }
    }

    suspend fun fetch(): PublicIpInfo? =
        runCatching {
            val r: IpWhoIsResponse = client.get("https://ipwho.is/").body()
            if (!r.success || r.ip.isBlank()) return@runCatching null
            PublicIpInfo(
                ip = r.ip,
                country = r.country,
                countryCode = r.countryCode,
                flagEmoji = r.flag?.emoji,
            )
        }.getOrNull()
}
