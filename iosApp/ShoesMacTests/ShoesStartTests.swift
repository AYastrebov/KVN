import XCTest

/// Tests shoes_start / shoes_stop lifecycle on macOS.
/// These use the stub FFI (shoes on non-iOS/Android platforms),
/// so they test that start/stop don't crash — not actual VPN connectivity.
final class ShoesStartTests: XCTestCase {

    override func setUp() {
        super.setUp()
        shoes_init("debug")
    }

    override func tearDown() {
        if shoes_is_running() {
            shoes_stop(1)
        }
        super.tearDown()
    }

    func testStartWithInvalidConfigReturnsError() {
        // Empty config should fail gracefully, not crash
        let handle = shoes_start("", { _ in true })
        XCTAssertEqual(handle, -1, "Empty config should return -1")
        XCTAssertFalse(shoes_is_running())
    }

    func testStartWithMalformedYamlReturnsError() {
        let handle = shoes_start("not: [valid: yaml", { _ in true })
        XCTAssertEqual(handle, -1, "Malformed YAML should return -1")
        XCTAssertFalse(shoes_is_running())
    }

    func testStartWithValidConfigButNoTunFd() {
        // Valid YAML structure but no device_fd — should fail because
        // there's no TUN device to bind to on macOS without root.
        let config = """
        - address: "10.0.0.2"
          netmask: "255.255.255.0"
          mtu: 9000
          tcp_enabled: true
          udp_enabled: true
          rules:
            - masks: "0.0.0.0/0"
              action: allow
              client_chain:
                - protocol:
                    type: direct
        """
        let handle = shoes_start(config, { _ in true })
        // Without device_fd, the TUN server should fail to start
        // (no fd to read packets from). Expect -1 or a short-lived start.
        if handle > 0 {
            // If it somehow started (stub FFI?), stop it cleanly
            shoes_stop(handle)
        }
        // Main assertion: we didn't crash
        XCTAssertFalse(shoes_is_running())
    }
}
