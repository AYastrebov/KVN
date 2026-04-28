import XCTest

/// Tests for shoes YAML config generation.
/// Pure Swift — no shoes library or network needed.
final class ConfigYamlTests: XCTestCase {

    // MARK: - TUN fd injection

    func testTunFdPlaceholderIsReplaced() {
        let template = """
            - device_fd: $TUN_FD
              address: "10.0.0.2"
            """
        let result = template.replacingOccurrences(of: "$TUN_FD", with: "42")
        XCTAssertTrue(result.contains("device_fd: 42"))
        XCTAssertFalse(result.contains("$TUN_FD"))
    }

    func testMinimalVlessConfig() {
        let config = makeVlessConfig(
            serverAddress: "example.com",
            port: 443,
            uuid: "12345678-1234-1234-1234-123456789abc",
            tunFd: 5
        )

        XCTAssertTrue(config.contains("device_fd: 5"), "Config must contain TUN fd")
        XCTAssertTrue(config.contains("example.com"), "Config must contain server address")
        XCTAssertTrue(config.contains("443"), "Config must contain port")
        XCTAssertTrue(config.contains("12345678-1234-1234-1234-123456789abc"), "Config must contain UUID")
        XCTAssertTrue(config.contains("type: vless"), "Config must specify VLESS protocol")
    }

    func testPrivateIpDenyRulesPresent() {
        let config = makeVlessConfig(
            serverAddress: "example.com",
            port: 443,
            uuid: "00000000-0000-0000-0000-000000000000",
            tunFd: 1
        )

        // SSRF prevention — all private IP ranges must be denied
        let privateRanges = ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                             "127.0.0.0/8", "169.254.0.0/16", "::1/128", "fc00::/7"]
        for range in privateRanges {
            XCTAssertTrue(config.contains(range), "Config must deny private range \(range)")
        }
    }

    func testDenyActionBeforeAllowAction() {
        let config = makeVlessConfig(
            serverAddress: "example.com",
            port: 443,
            uuid: "00000000-0000-0000-0000-000000000000",
            tunFd: 1
        )

        let denyRange = config.range(of: "action: block")
        let allowRange = config.range(of: "action: allow")
        XCTAssertNotNil(denyRange, "Config must have a deny rule")
        XCTAssertNotNil(allowRange, "Config must have an allow rule")

        if let deny = denyRange, let allow = allowRange {
            XCTAssertLessThan(deny.lowerBound, allow.lowerBound,
                              "deny rules must come before the allow rule (security requirement)")
        }
    }

    func testNoLocalListeners() {
        let config = makeVlessConfig(
            serverAddress: "example.com",
            port: 443,
            uuid: "00000000-0000-0000-0000-000000000000",
            tunFd: 1
        )

        // KVN's core security guarantee: no local SOCKS/HTTP proxy listeners
        XCTAssertFalse(config.contains("127.0.0.1:"), "Config must not open any local listeners")
        XCTAssertFalse(config.contains("0.0.0.0:"),   "Config must not bind to any local port")
        XCTAssertFalse(config.contains("type: socks"), "Config must not include SOCKS inbound")
        XCTAssertFalse(config.contains("type: http"),  "Config must not include HTTP inbound")
    }

    // MARK: - Helpers

    /// Minimal shoes YAML config for a VLESS connection over TLS.
    /// Mirrors ShoesConfigGenerator that will live in the shared KMP module.
    private func makeVlessConfig(serverAddress: String, port: Int, uuid: String, tunFd: Int) -> String {
        """
        - device_fd: \(tunFd)
          address: "10.0.0.2"
          netmask: "255.255.255.0"
          mtu: 9000
          tcp_enabled: true
          udp_enabled: true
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
                - address: "\(serverAddress):\(port)"
                  protocol:
                    type: tls
                    sni_hostname: "\(serverAddress)"
                    protocol:
                      type: vless
                      user_id: "\(uuid)"
                      udp_enabled: true
                      vision: true
        """
    }
}
