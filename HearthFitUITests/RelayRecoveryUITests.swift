import XCTest

@MainActor
final class RelayRecoveryUITests: XCTestCase {
    func testRelaunchKeepsCheckpointAndRetriesQuotaFailure() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments = ["-relay-recovery-fixture", "-AppleLanguages", "(en)"]
        let status = app.descendants(matching: .any)["health.history.progress"].firstMatch
        for attempt in 1...2 {
            app.launch()
            XCTAssertTrue(status.waitForExistence(timeout: 10))
            let pending = NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "Relay unavailable, will retry", "7 records")
            let wait = XCTNSPredicateExpectation(predicate: pending, object: status)
            XCTAssertEqual(XCTWaiter.wait(for: [wait], timeout: 6), .completed)
            XCTAssertFalse(status.label.contains("Sync pending"))
            let shot = XCTAttachment(screenshot: app.screenshot())
            shot.name = "Relay interruption \(attempt)"
            shot.lifetime = .keepAlways
            add(shot)
            if attempt == 1 { app.terminate() }
        }
        let recovered = NSPredicate(format: "label CONTAINS %@ AND NOT label CONTAINS %@", "8 records", "Relay unavailable")
        let wait = XCTNSPredicateExpectation(predicate: recovered, object: status)
        XCTAssertEqual(XCTWaiter.wait(for: [wait], timeout: 12), .completed)
    }
}
