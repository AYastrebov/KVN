import XCTest

/// Tests the shoes static library C API directly.
/// These run on the iOS Simulator (arm64) — no Network Extension or TUN device required.
final class ShoesLibraryTests: XCTestCase {

    // MARK: - Lifecycle

    override func setUp() {
        super.setUp()
        // Reset state before each test. shoes_init is idempotent after first call,
        // but we call it here to ensure the library is initialized.
        shoes_init("debug")
    }

    // MARK: - Initialization

    func testInitReturnsSuccess() {
        let result = shoes_init("info")
        // 0 = success; subsequent calls are no-ops and also return 0
        XCTAssertEqual(result, 0, "shoes_init should return 0")
    }

    func testInitAcceptsAllLogLevels() {
        for level in ["error", "warn", "info", "debug", "trace"] {
            let result = shoes_init(level)
            XCTAssertEqual(result, 0, "shoes_init('\(level)') should return 0")
        }
    }

    // MARK: - Version

    func testVersionIsNonEmpty() {
        let versionPtr = shoes_get_version()
        XCTAssertNotNil(versionPtr, "shoes_get_version should not return nil")
        let version = String(cString: versionPtr!)
        XCTAssertFalse(version.isEmpty, "Version string should not be empty")
        print("shoes version: \(version)")
    }

    func testVersionFollowsSemver() {
        let version = String(cString: shoes_get_version())
        // Expect format like "0.2.8"
        let parts = version.split(separator: ".")
        XCTAssertGreaterThanOrEqual(parts.count, 2, "Version should have at least major.minor: \(version)")
    }

    // MARK: - Running state

    func testNotRunningInitially() {
        // After init but before start, shoes should not be running
        XCTAssertFalse(shoes_is_running(), "shoes should not be running before shoes_start()")
    }

    func testStopWhenNotRunningIsNoop() {
        // shoes_stop with -1 (never started) should not crash
        shoes_stop(-1)
        XCTAssertFalse(shoes_is_running())
    }

    // MARK: - Log file

    func testSetLogFileWithValidPath() {
        let tmpPath = NSTemporaryDirectory() + "shoes-test.log"
        let result = shoes_set_log_file(tmpPath)
        XCTAssertEqual(result, 0, "shoes_set_log_file should succeed with a writable path")
        // Clean up
        try? FileManager.default.removeItem(atPath: tmpPath)
    }

    func testSetLogFileWithNullIsHandled() {
        let result = shoes_set_log_file(nil)
        XCTAssertEqual(result, -1, "shoes_set_log_file(nil) should return -1")
    }
}
