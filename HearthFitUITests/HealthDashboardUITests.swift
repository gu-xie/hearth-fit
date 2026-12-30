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
                // Item 4: Production default launch starts empty, never labeled "Vault synced"
                XCTAssertTrue(app.staticTexts["Not linked"].exists)
                XCTAssertFalse(app.staticTexts["Vault synced"].exists)
                // Item 1: Hide Why? triggers when there is nothing to explain
                for whyID in [
                    "health.why.readiness",
                    "health.why.sleep",
                    "health.why.strain",
                    "health.why.hrv",
                    "health.why.rhr"
                ] {
                    XCTAssertFalse(app.buttons[whyID].exists, "Expected \(whyID) to be hidden on empty dashboard")
                }
                // Item 2: Never assert hardcoded sources or collapse claims when empty
                let forbiddenPredicate = NSPredicate(
                    format: "label CONTAINS[c] 'Ultra 3' OR label CONTAINS[c] 'Fitbit' OR label CONTAINS[c] 'Watch-first' OR label CONTAINS[c] 'collapsed'"
                )
                XCTAssertEqual(app.staticTexts.matching(forbiddenPredicate).count, 0)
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
        // Item 1: Readiness has no score while building baseline -> Why? must be hidden
        XCTAssertFalse(buildingApp.buttons["health.why.readiness"].exists)
        buildingApp.terminate()

        let permApp = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "permission", "-health-tab"])
        XCTAssertTrue(permApp.staticTexts["Sleep & HRV read permission off"].waitForExistence(timeout: 6))
        XCTAssertTrue(permApp.staticTexts["52 bpm"].exists)
        // Item 1: Missing permission hides Why? for Readiness, Sleep, and HRV while keeping RHR
        XCTAssertFalse(permApp.buttons["health.why.readiness"].exists)
        XCTAssertFalse(permApp.buttons["health.why.sleep"].exists)
        XCTAssertFalse(permApp.buttons["health.why.hrv"].exists)
        XCTAssertTrue(permApp.buttons["health.why.rhr"].exists)
    }

    func testEmptyVitalsDetailHidesWhyAndHardcodedSources() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-health-demo-gym", "-health-tab", "-health-detail", "vitals"])

        XCTAssertTrue(app.staticTexts["HRV & Resting HR"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["health.vitals.hrvValue"].exists)
        XCTAssertEqual(app.staticTexts["health.vitals.hrvValue"].label, "—")
        XCTAssertEqual(app.staticTexts["health.vitals.rhrValue"].label, "—")
        XCTAssertFalse(app.buttons["health.why.hrv"].exists)
        XCTAssertFalse(app.buttons["health.vitals.why.hrv"].exists)
        XCTAssertFalse(app.buttons["health.vitals.why.rhr"].exists)

        let forbiddenPredicate = NSPredicate(
            format: "label CONTAINS[c] 'Ultra 3' OR label CONTAINS[c] 'Fitbit'"
        )
        XCTAssertEqual(app.staticTexts.matching(forbiddenPredicate).count, 0)
        XCTAssertEqual(app.buttons.matching(forbiddenPredicate).count, 0)
    }

    func testTriageWhyThisSourceUsesSection104FactorsOnly() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-health-demo-gym", "-health-state", "triage", "-health-tab", "-health-detail", "triage"])

        XCTAssertTrue(app.staticTexts["Duplicate Triage"].waitForExistence(timeout: 6))
        let triage2Title = app.staticTexts["Core & Strength"].firstMatch
        for _ in 0..<4 where !triage2Title.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(triage2Title.waitForExistence(timeout: 4))

        let whyLabels = app.staticTexts.matching(NSPredicate(format: "label == 'Why this source?'"))
        XCTAssertGreaterThanOrEqual(whyLabels.count, 2)
        let triage2Why = whyLabels.element(boundBy: whyLabels.count - 1)
        for _ in 0..<3 where !triage2Why.isHittable {
            app.swipeUp()
        }
        triage2Why.tap()

        let expectedSection104 = NSPredicate(
            format: "label CONTAINS 'Completed sets +5' AND label CONTAINS 'Active energy +1'"
        )
        XCTAssertTrue(app.staticTexts.matching(expectedSection104).firstMatch.waitForExistence(timeout: 4))

        let forbiddenScoring = NSPredicate(
            format: "label CONTAINS[c] 'Core tag' OR label CONTAINS[c] 'Duration +'"
        )
        XCTAssertEqual(app.staticTexts.matching(forbiddenScoring).count, 0)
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
