import ShoesTunnel
import XCTest

/// Exercises the shoes engine through the ShoesTunnel package, on the iOS
/// Simulator — no Network Extension or TUN device required. What this
/// proves is that the package resolved, the XCFramework's simulator slice
/// linked, and the FFI answers.
final class ShoesEngineTests: XCTestCase {

    private let engine = ShoesEngine.shared

    override func setUpWithError() throws {
        try engine.initialize(logLevel: .debug)
    }

    func testInitializeIsIdempotent() throws {
        for level in ShoesLogLevel.allCases {
            XCTAssertNoThrow(try engine.initialize(logLevel: level), "initialize(\(level)) should not throw")
        }
    }

    func testVersionFollowsSemver() {
        let version = engine.version
        XCTAssertFalse(version.isEmpty, "Version string should not be empty")
        let parts = version.split(separator: ".")
        XCTAssertGreaterThanOrEqual(parts.count, 2, "Version should have at least major.minor: \(version)")
        print("shoes version: \(version)")
    }

    func testNotRunningInitially() {
        XCTAssertFalse(engine.isRunning, "shoes should not be running before start()")
    }

    func testStopWhenNotRunningIsNoop() async {
        await engine.stop()
        XCTAssertFalse(engine.isRunning)
    }

    func testSetLogFileWithValidPath() throws {
        let tmpPath = NSTemporaryDirectory() + "shoes-test.log"
        defer { try? FileManager.default.removeItem(atPath: tmpPath) }
        XCTAssertNoThrow(try engine.setLogFile(tmpPath), "setLogFile should succeed with a writable path")
    }

    func testSetLogLevelLive() throws {
        XCTAssertNoThrow(try engine.setLogLevel(.info))
    }

    func testAppMessagesRoundTrip() throws {
        let request = try ShoesAppMessage.setLogLevel(.warn).encoded()
        XCTAssertEqual(try ShoesAppMessage.decode(request), .setLogLevel(.warn))
        let reply = try ShoesAppReply.version("0.2.15").encoded()
        XCTAssertEqual(try ShoesAppReply.decode(reply), .version("0.2.15"))
    }
}
