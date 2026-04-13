package com.github.kray.engine

import co.touchlab.kermit.Logger
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * High-level Kotlin API over [XrayEngine].
 *
 * Encodes/decodes the base64 JSON that libXray expects,
 * so callers work with typed Kotlin objects instead of raw strings.
 */
public object KrayEngine {

    private val log = Logger.withTag("KrayEngine")
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Start the VPN engine.
     * @param datDir directory containing geoip.dat / geosite.dat
     * @param configPath path to the xray JSON config file
     * @param maxMemory memory limit in MB (relevant on iOS)
     */
    @OptIn(ExperimentalEncodingApi::class)
    public fun start(datDir: String, configPath: String, maxMemory: Long = 30L): XrayResponse {
        val config = XrayConfig(datDir = datDir, configPath = configPath, maxMemory = maxMemory)
        val input = Base64.encode(json.encodeToString(XrayConfig.serializer(), config).encodeToByteArray())
        log.d { "Starting Xray engine..." }
        val raw = XrayEngine.run(input)
        return decodeResponse(raw)
    }

    /**
     * Stop the VPN engine.
     */
    public fun stop(): XrayResponse {
        log.d { "Stopping Xray engine..." }
        val raw = XrayEngine.stop()
        return decodeResponse(raw)
    }

    /**
     * Set the TUN file descriptor before calling [start].
     */
    public fun setTunFd(fd: Long) {
        log.d { "Setting TUN fd=$fd" }
        XrayEngine.setTunFd(fd)
    }

    /**
     * Ping a server and return latency.
     */
    @OptIn(ExperimentalEncodingApi::class)
    public fun ping(datDir: String, configPath: String, timeout: Int = 10): XrayResponse {
        val config = PingConfig(datDir = datDir, configPath = configPath, timeout = timeout)
        val input = Base64.encode(json.encodeToString(PingConfig.serializer(), config).encodeToByteArray())
        val raw = XrayEngine.ping(input)
        return decodeResponse(raw)
    }

    /**
     * Get the Xray-core version.
     */
    public fun version(): String = XrayEngine.version()

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeResponse(base64Response: String): XrayResponse {
        return try {
            val decoded = Base64.decode(base64Response).decodeToString()
            json.decodeFromString(XrayResponse.serializer(), decoded)
        } catch (e: Exception) {
            log.e(e) { "Failed to decode response" }
            XrayResponse(success = false, data = e.message ?: "decode error")
        }
    }
}
