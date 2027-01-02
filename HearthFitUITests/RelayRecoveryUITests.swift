import XCTest

@MainActor
final class RelayRecoveryUITests: XCTestCase {
    func testTransientChipOpensSourceAndRefreshShowsProgressAndResult() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["sync-qa=health,transient,dark", "-AppleLanguages", "(en)"]
        app.launch()
        let chip = app.buttons["sync.chip"]
        XCTAssertTrue(chip.waitForExistence(timeout: 6))
        XCTAssertEqual(chip.label, "Syncing")
        XCTAssertGreaterThanOrEqual(chip.frame.height, 44)
        chip.tap()
        let refresh = app.buttons["sync.refresh"]
        XCTAssertTrue(refresh.waitForExistence(timeout: 5))
        let status = app.descendants(matching: .any)["health.history.progress"].firstMatch
        XCTAssertTrue(status.label.contains("12,480 records · 64% of windows · 310/s · about 1 min left"))
        refresh.tap()
        XCTAssertTrue(app.staticTexts["Refresh vault data?"].waitForExistence(timeout: 3))
        app.buttons["Refresh"].tap()
        for text in ["Refreshing · ", "Refreshed · nothing new", "Up to date"] {
            let predicate = NSPredicate(format: "label CONTAINS %@", text)
            let wait = XCTNSPredicateExpectation(predicate: predicate, object: status)
            XCTAssertEqual(XCTWaiter.wait(for: [wait], timeout: 6), .completed)
        }
    }

    func testRelaunchKeepsCheckpointAndRetriesQuotaFailure() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments = ["-relay-recovery-fixture", "-AppleLanguages", "(en)"]
        let status = app.descendants(matching: .any)["health.history.progress"].firstMatch
        for attempt in 1...2 {
            app.launch()
            XCTAssertTrue(status.waitForExistence(timeout: 10))
            let pending = NSPredicate(format: "label CONTAINS %@ AND NOT label CONTAINS %@", "7 records", "Relay unavailable")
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
