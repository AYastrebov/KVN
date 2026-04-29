import Foundation
import NetworkExtension
import SharedUI

/// Swift implementation of the Kotlin `IosVpnBridge` protocol.
///
/// Bridges NEVPNManager to the KMP SharedUI framework. The Kotlin
/// `IosVpnController` calls this to write configs and control the tunnel.
///
/// Handles the full Apple-recommended sequence:
///   loadAllFromPreferences → configure → saveToPreferences → loadFromPreferences → startVPNTunnel
///
/// This class is injected into `MainKt.MainViewController(vpnBridge:)`.
class VPNManagerBridge: IosVpnBridge {

    private let appGroupID = "group.com.github.kvn"
    private let bundleID   = "com.github.kvn.KVNTunnel"
    private var statusCallback: ((KotlinInt) -> Void)?
    private var manager: NETunnelProviderManager?
    private var statusObserver: NSObjectProtocol?
    private var isLoading = true

    init() {
        loadManager()
    }

    deinit {
        if let obs = statusObserver {
            NotificationCenter.default.removeObserver(obs)
        }
    }

    // MARK: - IosVpnBridge

    func writeConfig(yaml: String) {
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

    func startTunnel() {
        // If manager hasn't loaded yet, queue the start for when it does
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

        // Apple TN3120: loadFromPreferences → configure → save → load → start
        mgr.loadFromPreferences { [weak self] error in
            guard let self else { return }
            if let error {
                NSLog("[VPNBridge] loadFromPreferences error: \(error)")
                return
            }
            self.configureAndStart(mgr)
        }
    }

    func stopTunnel() {
        manager?.connection.stopVPNTunnel()
    }

    func currentStatus() -> Int32 {
        return Int32(manager?.connection.status.rawValue ?? 1)
    }

    func onStatusChanged(callback: @escaping (KotlinInt) -> Void) {
        self.statusCallback = callback
    }

    /// Read the last tunnel error written by the NE to the App Group.
    func lastError() -> String? {
        guard let container = FileManager.default.containerURL(
            forSecurityApplicationGroupIdentifier: appGroupID
        ) else { return nil }
        let errorURL = container.appendingPathComponent("tunnel-error.txt")
        return try? String(contentsOf: errorURL, encoding: .utf8)
    }

    // MARK: - Private

    private func loadManager(completion: (() -> Void)? = nil) {
        isLoading = true
        NETunnelProviderManager.loadAllFromPreferences { [weak self] managers, error in
            guard let self else { return }
            if let error {
                NSLog("[VPNBridge] loadAllFromPreferences error: \(error)")
            }
            // Find existing KVN config or create new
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
        // Remove old observer
        if let obs = statusObserver {
            NotificationCenter.default.removeObserver(obs)
        }
        // Filter notifications to this specific connection
        statusObserver = NotificationCenter.default.addObserver(
            forName: .NEVPNStatusDidChange,
            object: manager?.connection,
            queue: .main
        ) { [weak self] _ in
            guard let self else { return }
            let rawValue = self.manager?.connection.status.rawValue ?? 1
            self.statusCallback?(KotlinInt(integerLiteral: Int(rawValue)))
        }
    }

    private func configureAndStart(_ mgr: NETunnelProviderManager) {
        let proto = NETunnelProviderProtocol()
        proto.providerBundleIdentifier = bundleID
        proto.serverAddress = "KVN"
        proto.disconnectOnSleep = false
        mgr.protocolConfiguration = proto
        mgr.localizedDescription = "KVN"
        mgr.isEnabled = true

        mgr.saveToPreferences { [weak self] error in
            if let error {
                NSLog("[VPNBridge] saveToPreferences error: \(error)")
                return
            }
            // Apple TN3120: must load again after save before starting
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
