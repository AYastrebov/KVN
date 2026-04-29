import XCTest

/// Tests shoes with a real VLESS server config.
///
/// These tests verify that shoes can parse and attempt to start a real
/// proxy configuration. Full end-to-end connectivity requires a TUN fd
/// (which needs a Network Extension on iOS or root on macOS), but we can
/// verify config parsing, runtime startup, and graceful failure.
final class ShoesConnectivityTests: XCTestCase {

    /// Real VLESS config derived from:
    /// vless://00000000-0000-4000-8000-000000000001@vpn.example.net:443?type=tcp&security=tls&fp=chrome&alpn=h3,h2,http/1.1&sni=vpn.example.net#Vless-kvn
    ///
    /// Notes:
    /// - `fingerprint: chrome` (uTLS) is not supported by shoes — omitted
    /// - `h3` dropped from ALPN (QUIC-only, we use TCP)
    /// - `vision: true` enables xtls-rprx-vision (zero-copy TLS optimization)
    /// - `$TUN_FD` placeholder replaced with a dummy fd for testing
    static let vlessConfig = """
    - device_fd: 999
      mtu: 1500
      tcp_enabled: true
      udp_enabled: true
      icmp_enabled: false
      rules:
        - masks:
            - "10.0.0.0/8"
            - "172.16.0.0/12"
            - "192.168.0.0/16"
            - "127.0.0.0/8"
            - "169.254.0.0/16"
            - "::1/128"
            - "fc00::/7"
          action: block
        - masks: "0.0.0.0/0"
          action: allow
          client_chain:
            address: "vpn.example.net:443"
            protocol:
              type: tls
              sni_hostname: "vpn.example.net"
              alpn_protocols:
                - "h2"
                - "http/1.1"
              vision: true
              protocol:
                type: vless
                user_id: "00000000-0000-4000-8000-000000000001"
                udp_enabled: true
    """

    override func setUp() {
        super.setUp()
        shoes_init("debug")
    }

    override func tearDown() {
        shoes_stop(1)
        Thread.sleep(forTimeInterval: 0.2)
        super.tearDown()
    }

    // MARK: - Config parsing

    func testRealVlessConfigIsAcceptedByShoes() {
        // shoes_start should accept the config (valid YAML + valid shoes schema)
        // and return a positive handle. The TUN fd (999) is fake, so the tunnel
        // will fail to read packets — but the config parsing itself succeeds.
        let handle = shoes_start(Self.vlessConfig, { _ in true }, { _, _ in })
        XCTAssertGreaterThan(handle, 0, "shoes should accept a valid VLESS config")

        // Give shoes a moment to attempt the TUN bind (which will fail with fd 999)
        Thread.sleep(forTimeInterval: 0.5)

        // Clean up
        shoes_stop(handle)
        Thread.sleep(forTimeInterval: 0.2)
    }

    func testConfigWithTunFdPlaceholderIsReplaced() {
        let template = Self.vlessConfig.replacingOccurrences(of: "device_fd: 999", with: "device_fd: $TUN_FD")
        let config = template.replacingOccurrences(of: "$TUN_FD", with: "42")
        XCTAssertTrue(config.contains("device_fd: 42"))
        XCTAssertFalse(config.contains("$TUN_FD"))
    }

    // MARK: - Config validation

    func testConfigContainsPrivateIpBlockRules() {
        let privateRanges = ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                             "127.0.0.0/8", "169.254.0.0/16", "::1/128", "fc00::/7"]
        for range in privateRanges {
            XCTAssertTrue(Self.vlessConfig.contains(range), "Missing private IP range: \(range)")
        }
    }

    func testConfigBlocksBeforeAllow() {
        let blockRange = Self.vlessConfig.range(of: "action: block")
        let allowRange = Self.vlessConfig.range(of: "action: allow")
        XCTAssertNotNil(blockRange)
        XCTAssertNotNil(allowRange)
        XCTAssertLessThan(blockRange!.lowerBound, allowRange!.lowerBound,
                          "block rules must come before allow (SSRF prevention)")
    }

    func testConfigHasNoLocalListeners() {
        XCTAssertFalse(Self.vlessConfig.contains("type: socks"))
        XCTAssertFalse(Self.vlessConfig.contains("type: http"))
        XCTAssertFalse(Self.vlessConfig.contains("127.0.0.1:"))
        XCTAssertFalse(Self.vlessConfig.contains("0.0.0.0:"))
    }

    func testConfigUsesCorrectServer() {
        XCTAssertTrue(Self.vlessConfig.contains("vpn.example.net:443"))
        XCTAssertTrue(Self.vlessConfig.contains("sni_hostname: \"vpn.example.net\""))
        XCTAssertTrue(Self.vlessConfig.contains("type: vless"))
        XCTAssertTrue(Self.vlessConfig.contains("00000000-0000-4000-8000-000000000001"))
    }

    func testConfigUsesVisionAndTls() {
        XCTAssertTrue(Self.vlessConfig.contains("type: tls"))
        XCTAssertTrue(Self.vlessConfig.contains("vision: true"))
    }
}
