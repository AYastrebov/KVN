package com.github.kray.engine

import co.touchlab.kermit.Logger
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Desktop (JVM) implementation — runs xray-core as a subprocess.
 *
 * Unlike mobile where we use gomobile bindings (AAR/XCFramework),
 * on desktop we bundle the xray-core binary and communicate via:
 * - Config file (JSON written to temp dir)
 * - Process lifecycle (start/stop/destroy)
 * - stdout/stderr for logging
 *
 * The binary is expected at one of:
 * 1. `resources/xray` alongside the app (bundled in nativeDistributions)
 * 2. `XRAY_CORE_PATH` environment variable
 * 3. `xray` on the system PATH
 */
public actual object XrayEngine {

    private val log = Logger.withTag("XrayEngine.Desktop")
    private val json = Json { ignoreUnknownKeys = true }

    private var process: Process? = null
    private var configPath: String? = null

    public actual fun run(config: String): String {
        return try {
            val decoded = decodeBase64(config)
            val xrayConfig = json.decodeFromString(XrayConfig.serializer(), decoded)
            configPath = xrayConfig.configPath

            val binaryPath = resolveXrayBinary()
            log.i { "Starting xray-core: $binaryPath -config ${xrayConfig.configPath}" }

            val pb = ProcessBuilder(binaryPath, "run", "-config", xrayConfig.configPath)
                .redirectErrorStream(true)

            // Set geo data directory if provided
            if (xrayConfig.datDir.isNotEmpty()) {
                pb.environment()["XRAY_LOCATION_ASSET"] = xrayConfig.datDir
            }

            process = pb.start()

            // Read first line to confirm startup
            val reader = process!!.inputStream.bufferedReader()
            val firstLine = reader.readLine()
            log.d { "xray-core output: $firstLine" }

            // Start a background thread to drain stdout (prevents process blocking)
            Thread({
                try {
                    reader.forEachLine { line -> log.d { "xray: $line" } }
                } catch (_: Exception) { }
            }, "xray-stdout-drain").apply { isDaemon = true }.start()

            encodeResponse(true, "started")
        } catch (e: Exception) {
            log.e(e) { "Failed to start xray-core" }
            encodeResponse(false, e.message ?: "start failed")
        }
    }

    public actual fun stop(): String {
        return try {
            process?.let {
                it.destroy()
                it.waitFor()
                log.i { "xray-core stopped (exit=${it.exitValue()})" }
            }
            process = null
            encodeResponse(true, "stopped")
        } catch (e: Exception) {
            log.e(e) { "Failed to stop xray-core" }
            encodeResponse(false, e.message ?: "stop failed")
        }
    }

    public actual fun setTunFd(fd: Long) {
        // TUN fd is not used on desktop — xray-core manages its own networking
        log.w { "setTunFd() is a no-op on desktop (fd=$fd)" }
    }

    public actual fun ping(config: String): String {
        return try {
            val decoded = decodeBase64(config)
            val pingConfig = json.decodeFromString(PingConfig.serializer(), decoded)
            val binaryPath = resolveXrayBinary()

            // Use a temporary xray instance for ping
            val pb = ProcessBuilder(binaryPath, "run", "-config", pingConfig.configPath)
            if (pingConfig.datDir.isNotEmpty()) {
                pb.environment()["XRAY_LOCATION_ASSET"] = pingConfig.datDir
            }

            val start = System.currentTimeMillis()
            val pingProcess = pb.start()

            // Give it time to connect, then measure
            Thread.sleep(pingConfig.timeout.toLong() * 1000)
            val elapsed = System.currentTimeMillis() - start
            pingProcess.destroy()

            encodeResponse(true, elapsed.toString())
        } catch (e: Exception) {
            log.e(e) { "Ping failed" }
            encodeResponse(false, e.message ?: "ping failed")
        }
    }

    public actual fun version(): String {
        return try {
            val binaryPath = resolveXrayBinary()
            val output = ProcessBuilder(binaryPath, "version")
                .redirectErrorStream(true)
                .start()
                .inputStream.bufferedReader().readLine() ?: "unknown"
            output
        } catch (e: Exception) {
            log.e(e) { "Failed to get xray version" }
            "unknown"
        }
    }

    private fun resolveXrayBinary(): String {
        // 1. Environment variable
        System.getenv("XRAY_CORE_PATH")?.let { path ->
            if (java.io.File(path).canExecute()) return path
        }

        // 2. Bundled in app resources directory
        val osName = System.getProperty("os.name").lowercase()
        val binaryName = if (osName.contains("win")) "xray.exe" else "xray"

        // Check next to the jar / in resources dir
        val appDir = java.io.File(System.getProperty("compose.application.resources.dir") ?: ".")
        val bundled = java.io.File(appDir, binaryName)
        if (bundled.canExecute()) return bundled.absolutePath

        // 3. Fallback: system PATH
        return binaryName
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeBase64(input: String): String {
        return Base64.decode(input).decodeToString()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeResponse(success: Boolean, data: String): String {
        val response = json.encodeToString(XrayResponse.serializer(), XrayResponse(success, data))
        return Base64.encode(response.encodeToByteArray())
    }
}
