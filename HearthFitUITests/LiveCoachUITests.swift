import XCTest

@MainActor
final class LiveCoachUITests: XCTestCase {
    private func reveal(_ view: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<7 where !view.exists || !view.isHittable { app.swipeUp() }
        XCTAssertTrue(view.waitForExistence(timeout: 5))
    }

    private func settings(_ app: XCUIApplication) {
        let settings = app.buttons["settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 8))
        settings.tap()
        let link = app.buttons["liveSettings"]
        reveal(link, in: app)
        link.tap()
        XCTAssertTrue(app.navigationBars["Live Coach"].waitForExistence(timeout: 6))
    }

    func testPersonalKeyIsOptInAndOfflineReviewDoesNotRecord() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.finishSetup("Full gym", days: 3, requireReview: false)
        XCTAssertFalse(app.buttons["openLiveCoach"].exists)
        settings(app)
        let key = app.secureTextFields["liveAPIKey"]
        reveal(key, in: app)
        key.tap()
        // Deliberately nonworking, isolated from the personal Keychain item.
        key.typeText(UUID().uuidString.lowercased() + "\n")
        let save = app.buttons["saveLiveKey"]
        reveal(save, in: app)
        XCTAssertFalse(save.isEnabled)
        let consent = app.switches["liveConsent"]
        let nested = consent.switches.firstMatch
        (nested.exists ? nested : consent).tap()
        XCTAssertTrue(save.isEnabled)
        save.tap()
        let forget = app.buttons["forgetLiveKey"]
        reveal(forget, in: app)
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        let open = app.buttons["openLiveCoach"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(app.buttons["startLive"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["stopLive"].exists)
        app.buttons["I have 20 minutes today"].tap()
        let apply = app.buttons["coachApplyPlan"]
        reveal(apply, in: app)
        apply.tap()
        XCTAssertTrue(app.buttons["coachUndo"].waitForExistence(timeout: 5))
        app.buttons["coachUndo"].tap()
        XCTAssertFalse(app.buttons["stopLive"].exists)
        app.navigationBars["Live Coach"].buttons["Done"].tap()
        settings(app)
        reveal(forget, in: app)
        forget.tap()
        app.buttons["Forget on this iPhone"].tap()
        XCTAssertTrue(forget.waitForNonExistence(timeout: 5))
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        XCTAssertTrue(app.buttons["settings"].waitForExistence(timeout: 8))
        XCTAssertFalse(open.exists)
    }
}
