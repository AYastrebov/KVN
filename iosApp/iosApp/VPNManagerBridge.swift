import Foundation
import NetworkExtension
import SharedUI

/// Swift implementation of the Kotlin `IosVpnBridge` protocol.
///
/// Bridges NEVPNManager to the KMP SharedUI framework. The Kotlin
/// `IosVpnController` calls this to write configs and control the tunnel.
///
/// This class is injected into `MainKt.MainViewController(vpnBridge:)`.
class VPNManagerBridge: IosVpnBridge {

    private let appGroupID = "group.com.github.kvn.iosApp"
    private let bundleID   = "com.github.kvn.iosApp.KVNTunnel"
    private var statusCallback: ((KotlinInt) -> Void)?
    private var manager: NETunnelProviderManager?

    init() {
        // Load existing VPN configuration (if any)
        NETunnelProviderManager.loadAllFromPreferences { [weak self] managers, _ in
            self?.manager = managers?.first ?? NETunnelProviderManager()
        }

        // Observe VPN status changes
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(vpnStatusDidChange),
            name: .NEVPNStatusDidChange,
            object: nil
        )
    }

    // MARK: - IosVpnBridge

    func writeConfig(yaml: String) {
        guard let containerURL = FileManager.default.containerURL(
            forSecurityApplicationGroupIdentifier: appGroupID
        ) else {
            NSLog("VPNManagerBridge: App Group container not found: \(appGroupID)")
            return
        }
        let configURL = containerURL.appendingPathComponent("config.yaml")
        do {
            try yaml.write(to: configURL, atomically: true, encoding: .utf8)
            NSLog("VPNManagerBridge: Config written to \(configURL.path)")
        } catch {
            NSLog("VPNManagerBridge: Failed to write config: \(error)")
        }
    }

    func startTunnel() {
        guard let mgr = manager else {
            NSLog("VPNManagerBridge: Manager not loaded yet")
            return
        }
        mgr.loadFromPreferences { [weak self] error in
            if let error { NSLog("VPNManagerBridge: loadFromPreferences error: \(error)"); return }
            self?.configureAndStart(mgr)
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

    // MARK: - Private

    private func configureAndStart(_ mgr: NETunnelProviderManager) {
        let proto = NETunnelProviderProtocol()
        proto.providerBundleIdentifier = bundleID
        proto.serverAddress = "KVN"
        mgr.protocolConfiguration = proto
        mgr.localizedDescription = "KVN"
        mgr.isEnabled = true

        mgr.saveToPreferences { [weak self] error in
            if let error { NSLog("VPNManagerBridge: saveToPreferences error: \(error)"); return }
            do {
                try (mgr.connection as? NETunnelProviderSession)?.startVPNTunnel()
                NSLog("VPNManagerBridge: startVPNTunnel requested")
            } catch {
                NSLog("VPNManagerBridge: startVPNTunnel failed: \(error)")
            }
        }
    }

    @objc private func vpnStatusDidChange(_ notification: Notification) {
        let rawValue = manager?.connection.status.rawValue ?? 1
        statusCallback?(KotlinInt(integerLiteral: Int(rawValue)))
    }
}
