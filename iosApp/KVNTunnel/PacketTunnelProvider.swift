import NetworkExtension
import os.log

/// KVN Network Extension — routes all device traffic through a shoes VPN tunnel.
///
/// Flow:
/// 1. Read YAML config written by the main app to the App Group container
/// 2. Configure tunnel network settings (IP, DNS, routes) via Apple's NEPacketTunnelNetworkSettings
/// 3. Get the TUN file descriptor from the OS via packetFlow
/// 4. Inject the fd into the YAML config and start shoes
/// 5. On stop: call shoes_stop()
///
/// Shoes C API is bridged via KVNTunnel-Bridging-Header.h → shoes.h
class PacketTunnelProvider: NEPacketTunnelProvider {

    private let log = OSLog(subsystem: "com.github.kvn.KVNTunnel", category: "PacketTunnelProvider")
    private var shoesHandle: Int = -1

    // MARK: - Start

    override func startTunnel(options: [String: NSObject]?, completionHandler: @escaping (Error?) -> Void) {
        os_log("startTunnel called", log: log, type: .info)

        do {
            // 1. Load YAML config from App Group shared container
            let configYaml = try loadConfig()

            // 2. Configure tunnel network settings (Apple API — must happen before getting TUN fd)
            let settings = makeTunnelSettings()
            setTunnelNetworkSettings(settings) { [weak self] error in
                guard let self else { return }

                if let error {
                    os_log("setTunnelNetworkSettings failed: %{public}@", log: self.log, type: .error, error.localizedDescription)
                    completionHandler(error)
                    return
                }

                // 3. Get TUN fd from the OS
                guard let tunFd = self.packetFlow.value(forKeyPath: "socket.fileDescriptor") as? Int32, tunFd > 0 else {
                    os_log("Failed to get TUN fd from packetFlow", log: self.log, type: .error)
                    completionHandler(NSError(domain: "KVNTunnel", code: -1, userInfo: [NSLocalizedDescriptionKey: "Failed to get TUN fd"]))
                    return
                }
                os_log("TUN fd: %d", log: self.log, type: .debug, tunFd)

                // 4. Initialize shoes and start the tunnel
                shoes_init("info")
                self.setupLogFile()

                // Inject the TUN fd into the config template
                let config = configYaml.replacingOccurrences(of: "$TUN_FD", with: "\(tunFd)")

                // On iOS the NE process sockets are automatically excluded from the tunnel —
                // no explicit socket protection needed, the callback is a safe no-op.
                let noopProtect: ProtectSocketCallback = { _ in true }
                // Traffic stats callback — logs periodically; main app can query via IPC.
                let trafficCallback: ShoesTrafficCallback = { upload, download in
                    // Logging only; the NE can't update UI directly.
                    if upload > 0 || download > 0 {
                        os_log("Traffic: up=%llu down=%llu", type: .debug, upload, download)
                    }
                }
                let handle = shoes_start(config, noopProtect, trafficCallback)
                if handle <= 0 {
                    os_log("shoes_start failed (handle=%d)", log: self.log, type: .error, handle)
                    completionHandler(NSError(domain: "KVNTunnel", code: -2, userInfo: [NSLocalizedDescriptionKey: "shoes_start failed"]))
                    return
                }

                self.shoesHandle = Int(handle)
                os_log("shoes started, handle=%d, version=%{public}@", log: self.log, type: .info,
                       self.shoesHandle, String(cString: shoes_get_version()))
                completionHandler(nil)
            }
        } catch {
            os_log("startTunnel error: %{public}@", log: log, type: .error, error.localizedDescription)
            completionHandler(error)
        }
    }

    // MARK: - Stop

    override func stopTunnel(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        os_log("stopTunnel: reason=%d", log: log, type: .info, reason.rawValue)
        if shoesHandle > 0 {
            shoes_stop(shoesHandle)
            shoesHandle = -1
        }
        completionHandler()
    }

    // MARK: - App messages (ping/status queries from the main app)

    override func handleAppMessage(_ messageData: Data, completionHandler: ((Data?) -> Void)?) {
        let command = String(data: messageData, encoding: .utf8) ?? ""
        let response: String
        switch command {
        case "ping":    response = "pong"
        case "version": response = String(cString: shoes_get_version())
        case "status":  response = shoes_is_running() ? "running" : "stopped"
        default:        response = "unknown command: \(command)"
        }
        completionHandler?(response.data(using: .utf8))
    }

    // MARK: - Helpers

    /// Reads the YAML config written by the main app to the App Group shared container.
    /// The config contains a `$TUN_FD` placeholder that gets replaced with the actual fd.
    private func loadConfig() throws -> String {
        let appGroupID = "group.com.github.kvn.iosApp"
        guard let containerURL = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID) else {
            throw NSError(domain: "KVNTunnel", code: -3, userInfo: [NSLocalizedDescriptionKey: "App Group container not found: \(appGroupID)"])
        }
        let configURL = containerURL.appendingPathComponent("config.yaml")
        guard FileManager.default.fileExists(atPath: configURL.path) else {
            throw NSError(domain: "KVNTunnel", code: -4, userInfo: [NSLocalizedDescriptionKey: "config.yaml not found in App Group — has the main app written it?"])
        }
        return try String(contentsOf: configURL, encoding: .utf8)
    }

    /// Writes shoes logs to the App Group container so the main app can read them.
    private func setupLogFile() {
        if let containerURL = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.github.kvn.iosApp") {
            let logPath = containerURL.appendingPathComponent("shoes-tunnel.log").path
            shoes_set_log_file(logPath)
        }
    }

    /// Configures the virtual TUN interface: IP address, DNS, and default route.
    private func makeTunnelSettings() -> NEPacketTunnelNetworkSettings {
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "10.0.0.1")

        let ipv4 = NEIPv4Settings(addresses: ["10.0.0.2"], subnetMasks: ["255.255.255.0"])
        ipv4.includedRoutes = [NEIPv4Route.default()]
        settings.ipv4Settings = ipv4

        settings.dnsSettings = NEDNSSettings(servers: ["1.1.1.1", "1.0.0.1"])
        settings.mtu = NSNumber(value: 9000)
        return settings
    }
}
