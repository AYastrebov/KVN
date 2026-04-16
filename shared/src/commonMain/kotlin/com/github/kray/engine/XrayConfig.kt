package com.github.kray.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Metadata passed alongside the engine config.
 * Used by Android (shoes AAR), Desktop (xray-core subprocess), and iOS (written to App Group for extension).
 */
@Serializable
data class XrayConfig(
    @SerialName("datDir") val datDir: String,
    @SerialName("configPath") val configPath: String,
    @SerialName("maxMemory") val maxMemory: Long = 30L,
)

/**
 * Configuration for latency ping tests.
 */
@Serializable
data class PingConfig(
    @SerialName("datDir") val datDir: String,
    @SerialName("configPath") val configPath: String,
    @SerialName("timeout") val timeout: Int = 10,
    @SerialName("url") val url: String = "https://www.google.com/generate_204",
    @SerialName("proxy") val proxy: String = "",
)

/**
 * Engine response wrapper.
 */
@Serializable
data class XrayResponse(
    @SerialName("success") val success: Boolean,
    @SerialName("data") val data: String = "",
)
