package com.github.kvn.vpn

/**
 * One snapshot of cumulative traffic counters from the Network Extension's
 * shoes engine, read by the main app via the App Group container.
 */
data class TrafficStatsSnapshot(
    val uploadBytes: Long,
    val downloadBytes: Long,
)

/**
 * Bridge that the iOS main app uses to control the VPN tunnel.
 *
 * With Swift Export, Swift cannot directly implement Kotlin interfaces.
 * Instead, call [createIosVpnBridge] from Swift to create an instance
 * backed by Swift closures.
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

    /**
     * Latest cumulative-byte snapshot from the NE, or `null` if no file has
     * been written yet (e.g. just after connect, before the first shoes tick).
     */
    fun currentTrafficStats(): TrafficStatsSnapshot?
}

/** Implementation backed by Swift closures. Use [createIosVpnBridge] to create. */
@Suppress("LongParameterList") // 7 closures mirror the IosVpnBridge interface
class IosVpnBridgeImpl internal constructor(
    private val doWriteConfig: (String) -> Unit,
    private val doStartTunnel: () -> Unit,
    private val doStopTunnel: () -> Unit,
    private val doCurrentStatus: () -> Int,
    private val doOnStatusChanged: ((Int) -> Unit) -> Unit,
    private val doLastError: () -> String?,
    private val doCurrentTrafficStats: () -> TrafficStatsSnapshot?,
) : IosVpnBridge {
    override fun writeConfig(yaml: String) = doWriteConfig(yaml)

    override fun startTunnel() = doStartTunnel()

    override fun stopTunnel() = doStopTunnel()

    override fun currentStatus(): Int = doCurrentStatus()

    override fun onStatusChanged(callback: (Int) -> Unit) = doOnStatusChanged(callback)

    override fun lastError(): String? = doLastError()

    override fun currentTrafficStats(): TrafficStatsSnapshot? = doCurrentTrafficStats()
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
 *     lastError: { return errorString },
 *     currentTrafficStats: { return readTrafficStats() }
 * )
 * ```
 */
@Suppress("LongParameterList") // 7 closures mirror the IosVpnBridge interface
fun createIosVpnBridge(
    writeConfig: (String) -> Unit,
    startTunnel: () -> Unit,
    stopTunnel: () -> Unit,
    currentStatus: () -> Int,
    onStatusChanged: ((Int) -> Unit) -> Unit,
    lastError: () -> String?,
    currentTrafficStats: () -> TrafficStatsSnapshot?,
): IosVpnBridge =
    IosVpnBridgeImpl(
        doWriteConfig = writeConfig,
        doStartTunnel = startTunnel,
        doStopTunnel = stopTunnel,
        doCurrentStatus = currentStatus,
        doOnStatusChanged = onStatusChanged,
        doLastError = lastError,
        doCurrentTrafficStats = currentTrafficStats,
    )
