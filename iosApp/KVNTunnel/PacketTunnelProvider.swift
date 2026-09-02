import Foundation
import NetworkExtension
import ShoesTunnel

/// KVN Network Extension — routes all device traffic through a shoes tunnel.
///
/// The lifecycle is `ShoesPacketTunnelProvider`'s, from the shoes repository:
/// the start timeout, `shoes_stop` awaited before `stopTunnel` completes, the
/// health check, path observation with the engine asked to rebind in place
/// first and a full rebind only when nothing did, and typed app messages
/// (`ShoesAppMessage`: version, status, stats, setLogLevel).
///
/// This class supplies only what is KVN's: where the config comes from, the
/// tunnel's addresses and DNS, and how errors and traffic reach the main app
/// — App Group files plus a Darwin notification, unchanged, so the Kotlin
/// side of the bridge did not move.
///
/// The YAML carries `device_fd: 0`; the provider hands the real descriptor to
/// `shoes_start_with_fd`, which overrides it. Nothing is patched into the
/// string.
// `@unchecked Sendable` is inherited and must be restated; the base class
// says why it holds (every stored property is main-actor isolated).
final class PacketTunnelProvider: ShoesPacketTunnelProvider, @unchecked Sendable {

    private let appGroupID = "group.com.github.kvn"

    // MARK: - Hooks

    override func loadConfiguration() async throws -> ShoesConfiguration {
        guard let container = containerURL else {
            throw ShoesError.startFailed("App Group container not found: \(appGroupID)")
        }
        // A fresh start owes the app a clean slate: a stale error would be
        // read as this session's, and stale counters as its traffic.
        remove("tunnel-error.txt")
        remove("traffic-stats.json")

        // Before the engine starts, so the start itself is in the file.
        // `shoes_set_log_file` needs no `shoes_init`; a failure only costs
        // the file, not the tunnel. The name must match LogFileStore's
        // CURRENT constant on the Kotlin side, which reads this file from
        // the app.
        try? ShoesEngine.shared.setLogFile(container.appendingPathComponent("shoes.log").path)

        let configURL = container.appendingPathComponent("config.yaml")
        guard FileManager.default.fileExists(atPath: configURL.path) else {
            throw ShoesError.startFailed("config.yaml not found — has the main app written it?")
        }
        return ShoesConfiguration(yaml: try String(contentsOf: configURL, encoding: .utf8))
    }

    override func makeNetworkSettings() -> NEPacketTunnelNetworkSettings {
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "10.0.0.1")

        let ipv4 = NEIPv4Settings(addresses: ["10.0.0.2"], subnetMasks: ["255.255.255.0"])
        ipv4.includedRoutes = [NEIPv4Route.default()]
        settings.ipv4Settings = ipv4

        // The system resolver goes into the tunnel; shoes answers it from the
        // DoH provider the config names (or forwards it, when none is set).
        // The app writes the selected provider's IPs beside the config;
        // Cloudflare is the fallback for a missing or empty file.
        settings.dnsSettings = NEDNSSettings(servers: dnsServers())
        settings.mtu = NSNumber(value: 9000)
        return settings
    }

    /// The resolver IPs the app selected, from `dns-servers.txt` — written by
    /// `VPNManagerBridge` with every config. Comma-joined IP literals; parsed
    /// defensively because the tunnel must come up even if the file is stale
    /// garbage from an interrupted write.
    private func dnsServers() -> [String] {
        let fallback = ["1.1.1.1", "1.0.0.1"]
        guard let container = containerURL,
              let text = try? String(
                  contentsOf: container.appendingPathComponent("dns-servers.txt"),
                  encoding: .utf8
              )
        else { return fallback }
        let servers = text
            .split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && $0.allSatisfy { c in c.isHexDigit || c == "." || c == ":" } }
        return servers.isEmpty ? fallback : servers
    }

    /// A failed start, a failed rebind, or an engine that stopped on its
    /// own. The provider has already logged it and, where it applies, called
    /// `cancelTunnelWithError`; this only carries the reason to the app.
    override func report(error: ShoesError) {
        write(error.localizedDescription, to: "tunnel-error.txt")
        postDarwinNotification("error")
    }

    override func report(upload: UInt64, download: UInt64) {
        rotateLogIfNeeded()
        write("{\"upload\":\(upload),\"download\":\(download)}", to: "traffic-stats.json")
    }

    // MARK: - Log rotation

    private var lastLogRotationCheck = Date.distantPast
    private static let logSegmentBytes: UInt64 = 1 << 20

    /// shoes appends without bound, so the host caps it. Rename-then-reopen:
    /// the engine's open handle follows the inode, so lines written between
    /// the two steps land in the previous segment rather than vanishing.
    private func rotateLogIfNeeded() {
        guard Date().timeIntervalSince(lastLogRotationCheck) > 30 else { return }
        lastLogRotationCheck = Date()

        guard let container = containerURL else { return }
        let current = container.appendingPathComponent("shoes.log")
        let previous = container.appendingPathComponent("shoes.log.1")
        let fm = FileManager.default

        guard let size = try? fm.attributesOfItem(atPath: current.path)[.size] as? UInt64,
              size > Self.logSegmentBytes else { return }

        try? fm.removeItem(at: previous)
        try? fm.moveItem(at: current, to: previous)
        try? ShoesEngine.shared.setLogFile(current.path)
    }

    // MARK: - App Group IPC

    private var containerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID)
    }

    private func write(_ text: String, to name: String) {
        guard let container = containerURL else { return }
        try? text.write(to: container.appendingPathComponent(name), atomically: true, encoding: .utf8)
    }

    private func remove(_ name: String) {
        guard let container = containerURL else { return }
        try? FileManager.default.removeItem(at: container.appendingPathComponent(name))
    }

    private func postDarwinNotification(_ name: String) {
        let cfName = "com.github.kvn.tunnel.\(name)" as CFString
        let center = CFNotificationCenterGetDarwinNotifyCenter()
        CFNotificationCenterPostNotification(center, CFNotificationName(cfName), nil, nil, true)
    }
}
