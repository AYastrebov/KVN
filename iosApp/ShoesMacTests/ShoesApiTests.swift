import XCTest

/// Tests the shoes C API on macOS. Verifies the static library loads,
/// initializes, and reports state correctly.
final class ShoesApiTests: XCTestCase {

    override func setUp() {
        super.setUp()
        shoes_init("debug")
    }

    func testInitReturnsSuccess() {
        XCTAssertEqual(shoes_init("info"), 0)
    }

    func testVersionIsNonEmpty() {
        let version = String(cString: shoes_get_version())
        XCTAssertFalse(version.isEmpty)
        print("shoes version: \(version)")
    }

    func testVersionIsSemver() {
        let version = String(cString: shoes_get_version())
        let parts = version.split(separator: ".")
        XCTAssertGreaterThanOrEqual(parts.count, 2, "Expected semver: \(version)")
    }

    func testNotRunningBeforeStart() {
        XCTAssertFalse(shoes_is_running())
    }

    func testStopWithoutStartIsNoop() {
        shoes_stop(-1)
        XCTAssertFalse(shoes_is_running())
    }

    func testSetLogFile() {
        let path = NSTemporaryDirectory() + "shoes-mac-test.log"
        XCTAssertEqual(shoes_set_log_file(path), 0)
        try? FileManager.default.removeItem(atPath: path)
    }

    func testSetLogFileNilReturnsError() {
        XCTAssertEqual(shoes_set_log_file(nil), -1)
    }
}
