import Foundation
import NetworkExtension
import os.log

/// Controls the KVNTunnel Network Extension from the main app.
///
/// Responsibilities:
/// - Write the shoes YAML config to the App Group container
/// - Start / stop the VPN tunnel via NEVPNManager
/// - Observe connection status and expose it as a Combine publisher
///
/// Usage:
/// ```swift
/// let vpn = VPNManager.shared
/// try await vpn.writeConfig(yaml: configYaml)
/// try await vpn.start()
/// ```
@MainActor
final class VPNManager: ObservableObject {

    static let shared = VPNManager()

    @Published private(set) var status: NEVPNStatus = .disconnected

    private let log = OSLog(subsystem: "com.github.kvn.iosApp", category: "VPNManager")
    private let manager = NETunnelProviderManager()

    private let appGroupID = "group.com.github.kvn.iosApp"
    private let bundleID   = "com.github.kvn.iosApp.KVNTunnel"

    private init() {
        // Observe VPN status changes from the system
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(vpnStatusChanged),
            name: .NEVPNStatusDidChange,
            object: nil
        )
    }

    // MARK: - Config

    /// Writes the shoes YAML config to the App Group container.
    /// Call this before start(). The config should contain `$TUN_FD` as a placeholder —
    /// the extension replaces it with the actual TUN fd at tunnel startup.
    func writeConfig(yaml: String) throws {
        guard let containerURL = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID) else {
            throw VPNError.appGroupUnavailable(appGroupID)
        }
        let url = containerURL.appendingPathComponent("config.yaml")
        try yaml.write(to: url, atomically: true, encoding: .utf8)
        os_log("Config written to %{public}@", log: log, type: .debug, url.path)
    }

    // MARK: - Start / Stop

    /// Loads preferences, configures the tunnel, and starts the VPN.
    func start() async throws {
        try await manager.loadFromPreferences()
        configureManager()
        try await manager.saveToPreferences()
        try (manager.connection as! NETunnelProviderSession).startTunnel()
        os_log("VPN start requested", log: log, type: .info)
    }

    /// Stops the VPN tunnel.
    func stop() {
        manager.connection.stopVPNTunnel()
        os_log("VPN stop requested", log: log, type: .info)
    }

    // MARK: - Messages to the extension

    /// Sends a message to the extension and returns the response.
    func send(_ message: String) async throws -> String {
        let session = manager.connection as! NETunnelProviderSession
        let data = try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Data, Error>) in
            do {
                try session.sendProviderMessage(message.data(using: .utf8)!) { responseData in
                    if let data = responseData {
                        cont.resume(returning: data)
                    } else {
                        cont.resume(throwing: VPNError.noResponse)
                    }
                }
            } catch {
                cont.resume(throwing: error)
            }
        }
        return String(data: data, encoding: .utf8) ?? ""
    }

    // MARK: - Private

    private func configureManager() {
        let proto = NETunnelProviderProtocol()
        proto.providerBundleIdentifier = bundleID
        proto.serverAddress            = "KVN"  // shown in Settings → VPN
        manager.protocolConfiguration  = proto
        manager.localizedDescription   = "KVN"
        manager.isEnabled              = true
    }

    @objc private func vpnStatusChanged() {
        let newStatus = manager.connection.status
        os_log("VPN status: %d", log: log, type: .debug, newStatus.rawValue)
        DispatchQueue.main.async { self.status = newStatus }
    }
}

// MARK: - Errors

enum VPNError: LocalizedError {
    case appGroupUnavailable(String)
    case noResponse

    var errorDescription: String? {
        switch self {
        case .appGroupUnavailable(let id): return "App Group '\(id)' is not accessible. Check entitlements."
        case .noResponse:                  return "No response from the VPN extension."
        }
    }
}
