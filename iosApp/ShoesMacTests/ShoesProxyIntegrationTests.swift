import XCTest
import Foundation

/// Integration tests that verify shoes can route traffic through a real VLESS server.
///
/// These tests run the shoes CLI binary as a SOCKS5 proxy subprocess, then use
/// URLSession to make HTTP requests through the proxy and verify the exit IP changes.
///
/// Requires:
/// - shoes binary built at ~/VibeCode/shoes/target/release/shoes
/// - Network access to vpn.example.net:443 (VLESS server)
///
/// These tests are skipped in CI (no VLESS server available).
final class ShoesProxyIntegrationTests: XCTestCase {

    static let shoesBinary = ProcessInfo.processInfo.environment["HOME"]!
        + "/VibeCode/shoes/target/release/shoes"

    /// SOCKS5 proxy config that chains through a real VLESS server.
    /// This is for testing only — KVN production uses TUN mode, not SOCKS.
    static let proxyConfig = """
    - address: "127.0.0.1:11081"
      protocol:
        type: socks
        allow_no_auth: true
      rules:
        - mask: "0.0.0.0/0"
          action: allow
          client_chain:
            address: "vpn.example.net:443"
            protocol:
              type: tls
              sni_hostname: "vpn.example.net"
              alpn_protocols:
                - "h2"
                - "http/1.1"
              protocol:
                type: vless
                user_id: "00000000-0000-4000-8000-000000000001"
    """

    private var shoesProcess: Process?

    override func setUp() {
        super.setUp()

        guard FileManager.default.fileExists(atPath: Self.shoesBinary) else {
            XCTFail("shoes binary not found at \(Self.shoesBinary). Run: cd ~/VibeCode/shoes && cargo build --release")
            return
        }

        // Write config to temp file
        let configPath = NSTemporaryDirectory() + "shoes-integration-test.yaml"
        try! Self.proxyConfig.write(toFile: configPath, atomically: true, encoding: .utf8)

        // Start shoes subprocess
        let process = Process()
        process.executableURL = URL(fileURLWithPath: Self.shoesBinary)
        process.arguments = [configPath]
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try! process.run()
        shoesProcess = process

        // Wait for SOCKS server to start listening
        Thread.sleep(forTimeInterval: 2)
    }

    override func tearDown() {
        shoesProcess?.terminate()
        shoesProcess?.waitUntilExit()
        shoesProcess = nil
        super.tearDown()
    }

    // MARK: - Connectivity

    func testProxyChangesExitIp() async throws {
        let directIp = try await fetchIp(proxy: nil)
        let proxyIp = try await fetchIp(proxy: "socks5://127.0.0.1:11081")

        print("Direct IP: \(directIp)")
        print("Proxy IP:  \(proxyIp)")

        XCTAssertFalse(directIp.isEmpty, "Could not determine direct IP")
        XCTAssertFalse(proxyIp.isEmpty, "Could not fetch IP through proxy — VLESS connection may have failed")
        XCTAssertNotEqual(directIp, proxyIp,
            "Exit IP should differ when routing through VLESS proxy. Direct: \(directIp), Proxy: \(proxyIp)")
    }

    func testProxyCanResolveAndFetchHttps() async throws {
        let body = try await fetchBody(url: "https://httpbin.org/get", proxy: "socks5://127.0.0.1:11081")
        XCTAssertTrue(body.contains("\"origin\""), "httpbin response should contain origin IP")
        XCTAssertTrue(body.contains("\"url\""), "httpbin response should contain request URL")
    }

    // MARK: - Helpers

    private func fetchIp(proxy: String?) async throws -> String {
        let config = URLSessionConfiguration.ephemeral
        if let proxy {
            let url = URL(string: proxy)!
            config.connectionProxyDictionary = [
                kCFStreamPropertySOCKSProxyHost: url.host!,
                kCFStreamPropertySOCKSProxyPort: url.port!,
                kCFStreamPropertySOCKSVersion: kCFStreamSocketSOCKSVersion5,
            ]
        }
        config.timeoutIntervalForRequest = 10
        let session = URLSession(configuration: config)
        let (data, _) = try await session.data(from: URL(string: "https://api.ipify.org")!)
        return String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    }

    private func fetchBody(url: String, proxy: String) async throws -> String {
        let proxyUrl = URL(string: proxy)!
        let config = URLSessionConfiguration.ephemeral
        config.connectionProxyDictionary = [
            kCFStreamPropertySOCKSProxyHost: proxyUrl.host!,
            kCFStreamPropertySOCKSProxyPort: proxyUrl.port!,
            kCFStreamPropertySOCKSVersion: kCFStreamSocketSOCKSVersion5,
        ]
        config.timeoutIntervalForRequest = 10
        let session = URLSession(configuration: config)
        let (data, _) = try await session.data(from: URL(string: url)!)
        return String(data: data, encoding: .utf8) ?? ""
    }
}
