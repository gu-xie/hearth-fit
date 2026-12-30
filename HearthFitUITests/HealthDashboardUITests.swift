import XCTest

@MainActor
final class HealthDashboardUITests: XCTestCase {
    private func launchApp(extraArgs: [String] = [], appearance: String = "dark") -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    func testFiveTabsAndEmptyHealth() {
        continueAfterFailure = false
        let app = launchApp()
        app.finishSetup("Full gym")
        for name in ["Week", "Muscles", "Journal", "Health", "Today"] {
            let tab = app.buttons[name].firstMatch
            XCTAssertTrue(tab.waitForExistence(timeout: 5))
            XCTAssertTrue(tab.isHittable)
            tab.tap()
            if name == "Health" {
                XCTAssertTrue(app.staticTexts["No health data yet"].waitForExistence(timeout: 5))
            }
        }
        XCTAssertTrue(app.buttons["settings"].waitForExistence(timeout: 5))
    }

    func testNormalHealthOverviewMorningBriefWhyAndBottomClearance() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "normal", "-health-tab"])

        XCTAssertTrue(app.staticTexts["82"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.otherElements["health.horizon.band"].exists)
        XCTAssertTrue(app.buttons["health.morningBriefPill"].exists)

        // Toggle Morning Brief 3-line summary
        app.buttons["health.morningBriefPill"].tap()
        XCTAssertTrue(app.staticTexts["MORNING BRIEF · 3-LINE SUMMARY"].waitForExistence(timeout: 4))
        app.buttons["health.morningBriefPill"].tap()

        // Open Why? local breakdown sheet
        app.buttons["health.why.readiness"].tap()
        XCTAssertTrue(app.staticTexts["Why Readiness is 82"].waitForExistence(timeout: 4))
        app.buttons["Done"].tap()

        // Scroll to bottom and verify Muscle Recovery clears opaque tab bar by >= 16pt
        let muscleRow = app.buttons["health.muscleRecovery"]
        for _ in 0..<6 where !muscleRow.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(muscleRow.waitForExistence(timeout: 4))
        let tabFrame = app.workoutTabFrame
        XCTAssertGreaterThanOrEqual(tabFrame.minY - muscleRow.frame.maxY, 15.0)
    }

    func testLowReadinessLighterPlanSwapAndOneTapUndo() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "low", "-health-tab"])

        XCTAssertTrue(app.staticTexts["41"].waitForExistence(timeout: 6))
        let useLighter = app.buttons["health.useLighterPlan"]
        XCTAssertTrue(useLighter.waitForExistence(timeout: 4))
        useLighter.tap()

        // Jumps to Today with 1-tap Undo bar
        let undoBtn = app.buttons["undoLineupChange"]
        XCTAssertTrue(undoBtn.waitForExistence(timeout: 5))
        undoBtn.tap()
        XCTAssertFalse(undoBtn.waitForExistence(timeout: 2))
    }

    func testBuildingBaselineAndMissingPermissionShowEmDash() {
        continueAfterFailure = false
        let buildingApp = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "building", "-health-tab"])
        XCTAssertTrue(buildingApp.otherElements["health.horizon.calibrationRail"].waitForExistence(timeout: 6))
        XCTAssertTrue(buildingApp.staticTexts["—"].exists)
        buildingApp.terminate()

        let permApp = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "permission", "-health-tab"])
        XCTAssertTrue(permApp.staticTexts["Sleep & HRV read permission off"].waitForExistence(timeout: 6))
        XCTAssertTrue(permApp.staticTexts["52 bpm"].exists)
    }

    func testConflictBadgeAndResolutionFlow() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "conflict", "-health-tab"])

        let healthTab = app.buttons["Health"].firstMatch
        XCTAssertTrue(healthTab.waitForExistence(timeout: 6))
        XCTAssertEqual(healthTab.value as? String, "!")

        XCTAssertTrue(app.staticTexts["Offline triage conflict · 1 item"].waitForExistence(timeout: 6))
        app.buttons["health.banner.conflict.resolve"].tap()
        XCTAssertTrue(app.staticTexts["OFFLINE TRIAGE CONFLICT"].waitForExistence(timeout: 5))

        let keepLocal = app.buttons["health.triage.conflict.keepLocal"]
        XCTAssertTrue(keepLocal.waitForExistence(timeout: 4))
        keepLocal.tap()

        let undo = app.buttons["health.triage.conflict.undo"]
        XCTAssertTrue(undo.waitForExistence(timeout: 4))
        undo.tap()
        XCTAssertTrue(keepLocal.waitForExistence(timeout: 4))
    }
}
