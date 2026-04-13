package com.github.kray.engine

/**
 * Platform-agnostic interface to the Xray VPN engine (backed by libXray).
 *
 * Each platform provides an [actual] implementation that delegates
 * to the native libXray binary (AAR on Android, XCFramework on iOS).
 */
public expect object XrayEngine {

    /**
     * Start the Xray engine with the given JSON config.
     * @param config base64-encoded JSON matching libXray's RunXray input.
     * @return base64-encoded JSON response.
     */
    public fun run(config: String): String

    /**
     * Stop the running Xray instance.
     * @return base64-encoded JSON response.
     */
    public fun stop(): String

    /**
     * Set the TUN file descriptor (must be called before [run]).
     * On iOS this comes from NEPacketTunnelProvider; on Android from VpnService.
     */
    public fun setTunFd(fd: Long)

    /**
     * Measure latency to a server.
     * @param config base64-encoded JSON matching libXray's Ping input.
     * @return base64-encoded JSON response with delay in ms.
     */
    public fun ping(config: String): String

    /**
     * Get the bundled Xray-core version string.
     */
    public fun version(): String
}
