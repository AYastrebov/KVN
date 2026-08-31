import Foundation
import NetworkExtension
import SharedUI
import ShoesTunnelHost

/// The app-process half of the tunnel, behind the Kotlin `IosVpnBridge`
/// created by `createIosVpnBridge()` (Swift Export factory function).
///
/// `ShoesTunnelManager` (from `ShoesTunnelHost`, which carries no engine
/// code) owns the NEVPNManager sequence — Apple TN3120:
/// `loadAllFromPreferences` → configure → `saveToPreferences` →
/// `loadFromPreferences` → `startVPNTunnel` — and the status stream. This
/// class keeps what is KVN's: the App Group files the extension and the
/// Kotlin side agree on (`config.yaml` in, `tunnel-error.txt` and
/// `traffic-stats.json` out) and the routing flags on the protocol object.
///
/// Main-actor bound, like the manager it wraps. The Kotlin bridge calls in
/// from Compose, which runs on the main thread on iOS; the closures assert
/// that rather than assume it.
@MainActor
final class VPNManagerBridge {

    private let appGroupID = "group.com.github.kvn"
    private let tunnel = ShoesTunnelManager(providerBundleIdentifier: "com.github.kvn.KVNTunnel")
    private var statusCallback: ((Int32) -> Void)?
    private var statusObservation: Task<Void, Never>?
    private var loading: Task<Void, Never>?

    /// The Kotlin bridge object passed to `MainViewController`.
    private(set) lazy var bridge: any vpn.IosVpnBridge = {
        vpn.createIosVpnBridge(
            writeConfig: { [weak self] yaml, dnsServers in
                MainActor.assumeIsolated { self?.writeConfig(yaml: yaml, dnsServers: dnsServers) }
            },
            startTunnel: { [weak self] in
                MainActor.assumeIsolated { self?.startTunnel() }
            },
            stopTunnel: { [weak self] in
                MainActor.assumeIsolated { self?.tunnel.stop() }
            },
            currentStatus: { [weak self] in
                MainActor.assumeIsolated { self?.currentStatus() ?? 1 }
            },
            onStatusChanged: { [weak self] callback in
                MainActor.assumeIsolated { self?.statusCallback = callback }
            },
            lastError: { [weak self] in
                MainActor.assumeIsolated { self?.lastError() }
            },
            currentTrafficStats: { [weak self] in
                MainActor.assumeIsolated { self?.readTrafficStats() }
            }
        )
    }()

    init() {
        loading = Task { [tunnel] in
            do {
                let manager = try await tunnel.load()
                manager.localizedDescription = "KVN"
                NSLog("[VPNBridge] Manager loaded")
            } catch {
                NSLog("[VPNBridge] loadAllFromPreferences error: \(error)")
            }
        }
        statusObservation = Task { [weak self, tunnel] in
            for await status in tunnel.statusUpdates {
                guard let self else { return }
                self.statusCallback?(Int32(status.rawValue))
            }
        }
    }

    // MARK: - Bridge methods

    private func writeConfig(yaml: String, dnsServers: String) {
        guard let containerURL else {
            NSLog("[VPNBridge] App Group container not found: \(appGroupID)")
            return
        }
        do {
            try yaml.write(to: containerURL.appendingPathComponent("config.yaml"), atomically: true, encoding: .utf8)
            // The comma-joined resolver IPs the extension advertises in its
            // NEDNSSettings — written beside the config so one connect writes
            // one consistent pair. The extension falls back to Cloudflare
            // when the file is missing (an app older than the extension).
            try dnsServers.write(
                to: containerURL.appendingPathComponent("dns-servers.txt"),
                atomically: true,
                encoding: .utf8
            )
        } catch {
            NSLog("[VPNBridge] Failed to write config: \(error)")
        }
    }

    private func startTunnel() {
        Task { [weak self] in
            guard let self else { return }
            await loading?.value
            do {
                try await tunnel.start { proto in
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
                }
                NSLog("[VPNBridge] startVPNTunnel requested")
            } catch {
                NSLog("[VPNBridge] start failed: \(error)")
            }
        }
    }

    private func currentStatus() -> Int32 {
        Int32(tunnel.status.rawValue)
    }

    private func lastError() -> String? {
        guard let containerURL else { return nil }
        return try? String(contentsOf: containerURL.appendingPathComponent("tunnel-error.txt"), encoding: .utf8)
    }

    private func readTrafficStats() -> vpn.TrafficStatsSnapshot? {
        guard let containerURL,
              let data = try? Data(contentsOf: containerURL.appendingPathComponent("traffic-stats.json")),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return nil }
        let up = (json["upload"] as? NSNumber)?.int64Value ?? 0
        let dn = (json["download"] as? NSNumber)?.int64Value ?? 0
        return vpn.TrafficStatsSnapshot(uploadBytes: up, downloadBytes: dn)
    }

    // MARK: - Private

    private var containerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID)
    }
}
