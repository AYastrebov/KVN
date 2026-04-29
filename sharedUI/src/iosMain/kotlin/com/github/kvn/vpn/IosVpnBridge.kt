package com.github.kvn.vpn

/**
 * Bridge that the iOS main app implements to control the VPN tunnel.
 *
 * With Swift Export, Swift cannot directly implement Kotlin interfaces
 * (no reverse inheritance). Instead, this interface is implemented by
 * [IosVpnBridgeImpl] which wraps Swift-provided closures.
 *
 * See [createIosVpnBridge] for the factory function called from Swift.
 */
interface IosVpnBridge {
    fun writeConfig(yaml: String)
    fun startTunnel()
    fun stopTunnel()

    /**
     * Current tunnel status as NEVPNStatus.rawValue:
     * 0 = invalid, 1 = disconnected, 2 = connecting,
     * 3 = connected, 4 = reasserting, 5 = disconnecting
     */
    fun currentStatus(): Int
    fun onStatusChanged(callback: (Int) -> Unit)
    fun lastError(): String?
}

/**
 * Concrete bridge backed by Swift closures.
 * Created via [createIosVpnBridge] from Swift.
 */
class IosVpnBridgeImpl(
    private val doWriteConfig: (String) -> Unit,
    private val doStartTunnel: () -> Unit,
    private val doStopTunnel: () -> Unit,
    private val doCurrentStatus: () -> Int,
    private val doOnStatusChanged: ((Int) -> Unit) -> Unit,
    private val doLastError: () -> String?,
) : IosVpnBridge {
    override fun writeConfig(yaml: String) = doWriteConfig(yaml)
    override fun startTunnel() = doStartTunnel()
    override fun stopTunnel() = doStopTunnel()
    override fun currentStatus(): Int = doCurrentStatus()
    override fun onStatusChanged(callback: (Int) -> Unit) = doOnStatusChanged(callback)
    override fun lastError(): String? = doLastError()
}

/**
 * Factory function callable from Swift to create an [IosVpnBridge].
 *
 * Usage from Swift:
 * ```swift
 * let bridge = createIosVpnBridge(
 *     writeConfig: { yaml in ... },
 *     startTunnel: { ... },
 *     stopTunnel: { ... },
 *     currentStatus: { return Int32(status.rawValue) },
 *     onStatusChanged: { callback in ... },
 *     lastError: { return errorString }
 * )
 * ```
 */
fun createIosVpnBridge(
    writeConfig: (String) -> Unit,
    startTunnel: () -> Unit,
    stopTunnel: () -> Unit,
    currentStatus: () -> Int,
    onStatusChanged: ((Int) -> Unit) -> Unit,
    lastError: () -> String?,
): IosVpnBridgeImpl = IosVpnBridgeImpl(
    doWriteConfig = writeConfig,
    doStartTunnel = startTunnel,
    doStopTunnel = stopTunnel,
    doCurrentStatus = currentStatus,
    doOnStatusChanged = onStatusChanged,
    doLastError = lastError,
)
