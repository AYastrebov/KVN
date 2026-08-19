import NetworkExtension
import os.log

/// Weak reference to the active provider for C callback bridging.
/// C function pointers cannot capture context, so callbacks route through this global.
private weak var activeProvider: PacketTunnelProvider?

/// KVN Network Extension — routes all device traffic through a shoes VPN tunnel.
///
/// Lifecycle:
///   startTunnel → loadConfig → setTunnelNetworkSettings → get TUN fd → shoes_start
///   stopTunnel  → shoes_stop (async, non-blocking) → completionHandler
///   wake        → rebindTunnel (re-establish settings + restart shoes)
///   defaultPath change → rebindTunnel (handles Wi-Fi ↔ cellular transitions)
///
/// Error reporting: writes error messages to App Group `tunnel-error.txt` and
/// traffic stats to `traffic-stats.json` so the main app can read them.
///
/// Shoes C API is bridged via KVNTunnel-Bridging-Header.h → shoes.h
class PacketTunnelProvider: NEPacketTunnelProvider {

    private let log = OSLog(subsystem: "com.github.kvn.KVNTunnel", category: "Tunnel")
    private let appGroupID = "group.com.github.kvn"
    private var shoesHandle: Int = -1
    private var healthCheckTimer: DispatchSourceTimer?
    private var pathObservation: NSKeyValueObservation?
    private var configYaml: String?
    private var rebindWork: DispatchWorkItem?
    private var isRebinding = false

    // MARK: - Start

    override func startTunnel(
        options: [String: NSObject]?,
        completionHandler: @escaping (Error?) -> Void
    ) {
        os_log("startTunnel called", log: log, type: .info)

        // If shoes is already running (reassertion after sleep), stop it first
        stopShoesIfRunning()
        clearError()
        clearTrafficStats()

        // Timeout guard: iOS kills the extension if we don't call completionHandler
        // within ~60s. Use 14s deadline to surface the error ourselves.
        var completed = false
        let timeoutWork = DispatchWorkItem { [weak self] in
            guard let self, !completed else { return }
            completed = true
            os_log("startTunnel timed out", log: self.log, type: .error)
            self.writeError("Tunnel start timed out")
            completionHandler(Self.error(code: -10, "Tunnel start timed out"))
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 14, execute: timeoutWork)

        do {
            let yaml = try loadConfig()
            configYaml = yaml

            let settings = makeTunnelSettings()
            setTunnelNetworkSettings(settings) { [weak self] error in
                guard let self, !completed else { return }

                if let error {
                    completed = true
                    timeoutWork.cancel()
                    os_log("setTunnelNetworkSettings failed: %{public}@",
                           log: self.log, type: .error, error.localizedDescription)
                    self.writeError("Network settings failed: \(error.localizedDescription)")
                    completionHandler(error)
                    return
                }

                do {
                    try self.startShoes(yaml: yaml)
                    completed = true
                    timeoutWork.cancel()
                    self.startHealthCheck()
                    self.startPathMonitoring()
                    completionHandler(nil)
                } catch {
                    completed = true
                    timeoutWork.cancel()
                    os_log("shoes start failed: %{public}@",
                           log: self.log, type: .error, error.localizedDescription)
                    self.writeError(error.localizedDescription)
                    completionHandler(error)
                }
            }
        } catch {
            completed = true
            timeoutWork.cancel()
            os_log("startTunnel error: %{public}@", log: log, type: .error, error.localizedDescription)
            writeError(error.localizedDescription)
            completionHandler(error)
        }
    }

    // MARK: - Stop

    override func stopTunnel(
        with reason: NEProviderStopReason,
        completionHandler: @escaping () -> Void
    ) {
        os_log("stopTunnel: reason=%d", log: log, type: .info, reason.rawValue)

        stopHealthCheck()
        rebindWork?.cancel()
        rebindWork = nil
        pathObservation?.invalidate()
        pathObservation = nil

        // shoes_stop may block up to 5s; dispatch async and call handler immediately
        // so iOS doesn't kill us for exceeding the stop deadline.
        let handle = shoesHandle
        shoesHandle = -1
        if handle > 0 {
            DispatchQueue.global(qos: .userInitiated).async {
                shoes_stop(Int(handle))
            }
        }
        completionHandler()
    }

    // MARK: - Sleep / Wake

    override func sleep(completionHandler: @escaping () -> Void) {
        os_log("NE going to sleep", log: log, type: .info)
        completionHandler()
    }

    override func wake() {
        os_log("NE waking up", log: log, type: .info)
        notifyNetworkChanged()
        if !chainRebindsInPlace {
            scheduleRebind()
        }
    }

    // MARK: - Network path changes

    private func startPathMonitoring() {
        pathObservation?.invalidate()
        pathObservation = observe(\.defaultPath, options: [.new, .old]) { [weak self] _, change in
            guard let self else { return }
            let newStatus = change.newValue??.status
            os_log("defaultPath changed: status=%{public}@",
                   log: self.log, type: .info, String(describing: newStatus))
            // Tell shoes first, unconditionally. It rebinds a UDP tunnel's
            // endpoint socket in place — the only recovery for a socket bound
            // to an address that no longer exists, which goes silent rather
            // than reporting an error. Cheap, safe from any thread, no I/O on
            // the caller.
            self.notifyNetworkChanged()
            if newStatus == .satisfied && !self.chainRebindsInPlace {
                self.scheduleRebind()
            }
        }
    }

    private func notifyNetworkChanged() {
        let rebound = shoes_network_changed()
        if rebound > 0 {
            os_log("shoes rebound %{public}d endpoint(s)", log: log, type: .info, Int(rebound))
        }
    }

    /// True while the active chain is a UDP tunnel (WireGuard / AmneziaWG),
    /// whose endpoint socket `shoes_network_changed()` rebinds in place. For
    /// those a full rebind is strictly worse: same recovery, but it also drops
    /// the tunnel settings and restarts the engine.
    private var chainRebindsInPlace: Bool {
        guard let yaml = configYaml else { return false }
        return yaml.contains("type: amneziawg") || yaml.contains("type: wireguard")
    }

    /// Debounce rapid path changes (e.g. entering/leaving a building) to avoid
    /// concurrent rebind attempts. Coalesces calls within 0.5s.
    private func scheduleRebind() {
        rebindWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            self?.rebindTunnel()
        }
        rebindWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5, execute: work)
    }

    /// Re-establish the tunnel after a network change or wake.
    /// Sets `reasserting = true` so iOS shows "reasserting" instead of "disconnected".
    private func rebindTunnel() {
        guard let yaml = configYaml else {
            os_log("rebindTunnel: no config cached, skipping", log: log, type: .error)
            return
        }
        guard !isRebinding else {
            os_log("rebindTunnel: already in progress, skipping", log: log, type: .info)
            return
        }
        isRebinding = true

        reasserting = true
        stopShoesIfRunning()

        // Nil-out settings then re-apply to force iOS to re-evaluate the default path
        setTunnelNetworkSettings(nil) { [weak self] _ in
            guard let self else { return }
            let settings = self.makeTunnelSettings()
            self.setTunnelNetworkSettings(settings) { error in
                defer {
                    self.reasserting = false
                    self.isRebinding = false
                }
                if let error {
                    os_log("rebind setTunnelNetworkSettings failed: %{public}@",
                           log: self.log, type: .error, error.localizedDescription)
                    self.writeError("Reconnect failed: \(error.localizedDescription)")
                    self.cancelTunnelWithError(error)
                    return
                }
                do {
                    try self.startShoes(yaml: yaml)
                    os_log("rebind succeeded", log: self.log, type: .info)
                } catch {
                    os_log("rebind shoes_start failed: %{public}@",
                           log: self.log, type: .error, error.localizedDescription)
                    self.writeError("Reconnect failed: \(error.localizedDescription)")
                    self.cancelTunnelWithError(Self.error(code: -6, error.localizedDescription))
                }
            }
        }
    }

    // MARK: - Health check

    private func startHealthCheck() {
        stopHealthCheck()
        let timer = DispatchSource.makeTimerSource(queue: .global(qos: .utility))
        timer.schedule(deadline: .now() + 10, repeating: 30)
        timer.setEventHandler { [weak self] in
            guard let self else { return }
            if self.shoesHandle > 0 && !shoes_is_running() {
                os_log("shoes stopped unexpectedly", log: self.log, type: .error)
                let errorMsg = self.readLastError() ?? "Tunnel engine stopped unexpectedly"
                self.writeError(errorMsg)
                self.cancelTunnelWithError(Self.error(code: -5, errorMsg))
            }
        }
        timer.resume()
        healthCheckTimer = timer
    }

    private func stopHealthCheck() {
        healthCheckTimer?.cancel()
        healthCheckTimer = nil
    }

    // MARK: - App messages

    override func handleAppMessage(_ messageData: Data, completionHandler: ((Data?) -> Void)?) {
        let command = String(data: messageData, encoding: .utf8) ?? ""
        let response: String
        switch command {
        case "ping":    response = "pong"
        case "version": response = String(cString: shoes_get_version())
        case "status":  response = shoes_is_running() ? "running" : "stopped"
        case let cmd where cmd.hasPrefix("loglevel:"):
            // shoes reads the level passed to shoes_init only the first time,
            // so this is what makes "turn on debug logging and reproduce"
            // possible without the user killing the app. Release builds are
            // compiled with release_max_level_info, so anything past "info"
            // only bites in a build that keeps the lower levels.
            let level = String(cmd.dropFirst("loglevel:".count))
            response = shoes_set_log_level(level) == 0 ? "ok" : "unrecognised level: \(level)"
        default:        response = "unknown command: \(command)"
        }
        completionHandler?(response.data(using: .utf8))
    }

    // MARK: - Shoes engine

    /// Initialize shoes (once) and start with the given YAML config.
    /// Extracts the TUN fd from packetFlow and injects it into the config.
    private func startShoes(yaml: String) throws {
        shoes_init("info")
        setupLogFile()

        guard let tunFd = packetFlow.value(forKeyPath: "socket.fileDescriptor") as? Int32,
              tunFd > 0 else {
            throw Self.error(code: -1, "Failed to get TUN fd from packetFlow")
        }
        os_log("TUN fd: %d", log: log, type: .debug, tunFd)

        let config = yaml.replacingOccurrences(of: "__TUN_FD__", with: "\(tunFd)")

        activeProvider = self
        let noopProtect: ProtectSocketCallback = { _ in true }
        let trafficCb: ShoesTrafficCallback = { upload, download in
            activeProvider?.writeTrafficStats(upload: upload, download: download)
        }
        let handle = shoes_start(config, noopProtect, trafficCb)
        if handle <= 0 {
            let errorMsg = readLastError() ?? "shoes_start returned \(handle)"
            throw Self.error(code: -2, errorMsg)
        }

        shoesHandle = Int(handle)
        os_log("shoes started, handle=%d, version=%{public}@", log: log, type: .info,
               shoesHandle, String(cString: shoes_get_version()))
    }

    private func stopShoesIfRunning() {
        if shoesHandle > 0 {
            shoes_stop(Int(shoesHandle))
            shoesHandle = -1
        }
    }

    /// Read the last error from shoes Rust engine.
    private func readLastError() -> String? {
        guard let ptr = shoes_get_last_error() else { return nil }
        let msg = String(cString: ptr)
        shoes_free_string(ptr)
        return msg.isEmpty ? nil : msg
    }

    // MARK: - App Group IPC

    private var containerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID)
    }

    private func loadConfig() throws -> String {
        guard let container = containerURL else {
            throw Self.error(code: -3, "App Group container not found: \(appGroupID)")
        }
        let configURL = container.appendingPathComponent("config.yaml")
        guard FileManager.default.fileExists(atPath: configURL.path) else {
            throw Self.error(code: -4, "config.yaml not found — has the main app written it?")
        }
        return try String(contentsOf: configURL, encoding: .utf8)
    }

    private func setupLogFile() {
        if let container = containerURL {
            let logPath = container.appendingPathComponent("shoes-tunnel.log").path
            shoes_set_log_file(logPath)
        }
    }

    /// Write error to App Group so the main app can read it.
    private func writeError(_ message: String) {
        guard let container = containerURL else { return }
        let errorURL = container.appendingPathComponent("tunnel-error.txt")
        try? message.write(to: errorURL, atomically: true, encoding: .utf8)
        postDarwinNotification("error")
    }

    private func clearError() {
        guard let container = containerURL else { return }
        let errorURL = container.appendingPathComponent("tunnel-error.txt")
        try? FileManager.default.removeItem(at: errorURL)
    }

    private func clearTrafficStats() {
        guard let container = containerURL else { return }
        let statsURL = container.appendingPathComponent("traffic-stats.json")
        try? FileManager.default.removeItem(at: statsURL)
    }

    /// Write traffic stats to App Group for the main app to read.
    private func writeTrafficStats(upload: UInt64, download: UInt64) {
        guard let container = containerURL else { return }
        let statsURL = container.appendingPathComponent("traffic-stats.json")
        let json = "{\"upload\":\(upload),\"download\":\(download)}"
        try? json.write(to: statsURL, atomically: true, encoding: .utf8)
    }

    private func postDarwinNotification(_ name: String) {
        let cfName = "com.github.kvn.tunnel.\(name)" as CFString
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        CFNotificationCenterPostNotification(center, CFNotificationName(cfName), nil, nil, true)
    }

    // MARK: - Tunnel settings

    private func makeTunnelSettings() -> NEPacketTunnelNetworkSettings {
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "10.0.0.1")

        let ipv4 = NEIPv4Settings(addresses: ["10.0.0.2"], subnetMasks: ["255.255.255.0"])
        ipv4.includedRoutes = [NEIPv4Route.default()]
        settings.ipv4Settings = ipv4

        settings.dnsSettings = NEDNSSettings(servers: ["1.1.1.1", "1.0.0.1"])
        settings.mtu = NSNumber(value: 9000)
        return settings
    }

    // MARK: - Helpers

    private static func error(code: Int, _ message: String) -> NSError {
        NSError(domain: "KVNTunnel", code: code,
                userInfo: [NSLocalizedDescriptionKey: message])
    }
}
