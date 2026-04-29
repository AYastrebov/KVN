import XCTest

/// Tests shoes_start / shoes_stop lifecycle on macOS.
/// shoes_start spawns an async runtime and returns a handle immediately (1 = success).
/// Config errors happen asynchronously — the runtime shuts itself down.
/// These tests verify that start/stop don't crash and the state machine is consistent.
final class ShoesStartTests: XCTestCase {

    override func setUp() {
        super.setUp()
        shoes_init("debug")
    }

    override func tearDown() {
        shoes_stop(1)
        // Give the runtime time to shut down
        Thread.sleep(forTimeInterval: 0.1)
        super.tearDown()
    }

    func testStartWithInvalidConfigDoesNotCrash() {
        // shoes_start spawns a runtime and returns 1 even for bad configs.
        // The config error happens asynchronously; the runtime stops itself.
        let handle = shoes_start("", { _ in true }, { _, _ in })
        XCTAssertGreaterThan(handle, 0, "shoes_start returns a handle even for bad configs (async error)")
        shoes_stop(handle)
        Thread.sleep(forTimeInterval: 0.2)
        XCTAssertFalse(shoes_is_running())
    }

    func testStartWithMalformedYamlDoesNotCrash() {
        let handle = shoes_start("not: [valid: yaml", { _ in true }, { _, _ in })
        XCTAssertGreaterThan(handle, 0)
        shoes_stop(handle)
        Thread.sleep(forTimeInterval: 0.2)
        XCTAssertFalse(shoes_is_running())
    }

    func testStartWithValidConfigButNoTunFd() {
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
        let handle = shoes_start(config, { _ in true }, { _, _ in })
        // Without device_fd, the TUN server fails async — no crash.
        if handle > 0 { shoes_stop(handle) }
        Thread.sleep(forTimeInterval: 0.2)
        XCTAssertFalse(shoes_is_running())
    }
}
