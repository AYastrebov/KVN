import Foundation
import NetworkExtension
import SharedUI

/// Manages the NEVPNManager and creates a Kotlin-compatible bridge
/// via `createIosVpnBridge()` (Swift Export factory function).
///
/// Handles the full Apple-recommended sequence:
///   loadAllFromPreferences → configure → saveToPreferences → loadFromPreferences → startVPNTunnel
class VPNManagerBridge {

    private let appGroupID = "group.com.github.kvn"
    private let bundleID   = "com.github.kvn.KVNTunnel"
    private var statusCallback: ((Int32) -> Void)?
    private var manager: NETunnelProviderManager?
    private var statusObserver: NSObjectProtocol?
    private var isLoading = true

    /// The Kotlin bridge object passed to `MainViewController`.
    /// Created via the Swift Export factory function.
    private(set) lazy var bridge: any vpn.IosVpnBridge = {
        vpn.createIosVpnBridge(
            writeConfig: { [weak self] yaml in self?.writeConfig(yaml: yaml) },
            startTunnel: { [weak self] in self?.startTunnel() },
            stopTunnel:  { [weak self] in self?.stopTunnel() },
            currentStatus: { [weak self] in self?.currentStatus() ?? 1 },
            onStatusChanged: { [weak self] callback in self?.onStatusChanged(callback: callback) },
            lastError: { [weak self] in self?.lastError() },
            currentTrafficStats: { [weak self] in self?.readTrafficStats() }
        )
    }()

    init() {
        loadManager()
    }

    deinit {
        if let obs = statusObserver {
            NotificationCenter.default.removeObserver(obs)
        }
    }

    // MARK: - Bridge methods

    private func writeConfig(yaml: String) {
        guard let containerURL = FileManager.default.containerURL(
            forSecurityApplicationGroupIdentifier: appGroupID
        ) else {
            NSLog("[VPNBridge] App Group container not found: \(appGroupID)")
            return
        }
        let configURL = containerURL.appendingPathComponent("config.yaml")
        do {
            try yaml.write(to: configURL, atomically: true, encoding: .utf8)
        } catch {
            NSLog("[VPNBridge] Failed to write config: \(error)")
        }
    }

    private func startTunnel() {
        if isLoading {
            NSLog("[VPNBridge] Manager still loading, deferring startTunnel")
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
                self?.startTunnel()
            }
            return
        }
        guard let mgr = manager else {
            NSLog("[VPNBridge] No manager available, loading...")
            loadManager { [weak self] in
                self?.startTunnel()
            }
            return
        }

        mgr.loadFromPreferences { [weak self] error in
            guard let self else { return }
            if let error {
                NSLog("[VPNBridge] loadFromPreferences error: \(error)")
                return
            }
            self.configureAndStart(mgr)
        }
    }

    private func stopTunnel() {
        manager?.connection.stopVPNTunnel()
    }

    private func currentStatus() -> Int32 {
        return Int32(manager?.connection.status.rawValue ?? 1)
    }

    private func onStatusChanged(callback: @escaping (Int32) -> Void) {
        self.statusCallback = callback
    }

    private func lastError() -> String? {
        guard let container = FileManager.default.containerURL(
            forSecurityApplicationGroupIdentifier: appGroupID
        ) else { return nil }
        let errorURL = container.appendingPathComponent("tunnel-error.txt")
        return try? String(contentsOf: errorURL, encoding: .utf8)
    }

    private func readTrafficStats() -> vpn.TrafficStatsSnapshot? {
        guard let container = FileManager.default.containerURL(
            forSecurityApplicationGroupIdentifier: appGroupID
        ) else { return nil }
        let url = container.appendingPathComponent("traffic-stats.json")
        guard let data = try? Data(contentsOf: url),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return nil }
        let up = (json["upload"] as? NSNumber)?.int64Value ?? 0
        let dn = (json["download"] as? NSNumber)?.int64Value ?? 0
        return vpn.TrafficStatsSnapshot(uploadBytes: up, downloadBytes: dn)
    }

    // MARK: - Private

    private func loadManager(completion: (() -> Void)? = nil) {
        isLoading = true
        NETunnelProviderManager.loadAllFromPreferences { [weak self] managers, error in
            guard let self else { return }
            if let error {
                NSLog("[VPNBridge] loadAllFromPreferences error: \(error)")
            }
            let existing = managers?.first { mgr in
                (mgr.protocolConfiguration as? NETunnelProviderProtocol)?
                    .providerBundleIdentifier == self.bundleID
            }
            self.manager = existing ?? NETunnelProviderManager()
            self.isLoading = false
            self.observeStatus()
            NSLog("[VPNBridge] Manager loaded (existing=\(existing != nil))")
            completion?()
        }
    }

    private func observeStatus() {
        if let obs = statusObserver {
            NotificationCenter.default.removeObserver(obs)
        }
        statusObserver = NotificationCenter.default.addObserver(
            forName: .NEVPNStatusDidChange,
            object: manager?.connection,
            queue: .main
        ) { [weak self] _ in
            guard let self else { return }
            let rawValue = self.manager?.connection.status.rawValue ?? 1
            self.statusCallback?(Int32(rawValue))
        }
    }

    private func configureAndStart(_ mgr: NETunnelProviderManager) {
        let proto = NETunnelProviderProtocol()
        proto.providerBundleIdentifier = bundleID
        proto.serverAddress = "KVN"
        proto.disconnectOnSleep = false

        // Route all traffic through the tunnel (Apple-recommended for full VPN).
        // excludeLocalNetworks: let AirPlay/AirDrop/CarPlay bypass the tunnel.
        // excludeAPNs: let push notifications work reliably without VPN.
        // excludeCellularServices: let Wi-Fi Calling, MMS, SMS bypass the tunnel.
        proto.includeAllNetworks = true
        proto.excludeLocalNetworks = true
        proto.excludeAPNs = true
        proto.excludeCellularServices = true

        mgr.protocolConfiguration = proto
        mgr.localizedDescription = "KVN"
        mgr.isEnabled = true

        mgr.saveToPreferences { error in
            if let error {
                NSLog("[VPNBridge] saveToPreferences error: \(error)")
                return
            }
            mgr.loadFromPreferences { error in
                if let error {
                    NSLog("[VPNBridge] post-save loadFromPreferences error: \(error)")
                    return
                }
                do {
                    try (mgr.connection as? NETunnelProviderSession)?.startVPNTunnel()
                    NSLog("[VPNBridge] startVPNTunnel requested")
                } catch {
                    NSLog("[VPNBridge] startVPNTunnel failed: \(error)")
                }
            }
        }
    }
}
