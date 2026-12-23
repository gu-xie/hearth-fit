import XCTest

@MainActor
final class AnalyticsAndRecoveryUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 8), "Missing \(element)", file: file, line: line)
        element.tap()
    }

    func testManualRecoveryOverrideStrengthScoresCalendarAndVariability() {
        let app = launch()
        // 1. Log 1 weighted set on Full gym so Strength Scores and Calendar have real data.
        app.finishSetup("Full gym")
        tap(app.buttons["start"])
        if app.buttons["reviewWeights"].waitForExistence(timeout: 4) {
            tap(app.buttons["reviewWeights"])
            tap(app.buttons["start"])
        }
        if app.buttons["skipWarmup"].exists { tap(app.buttons["skipWarmup"]) }
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])

        // 2. Open Muscles: verify strengthScoresCard, set & clear a manual recovery override.
        tap(app.buttons["Muscles"])
        let scoresCard = app.descendants(matching: .any)["strengthScoresCard"].firstMatch
        for _ in 0..<4 {
            if scoresCard.exists && scoresCard.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(scoresCard.waitForExistence(timeout: 6), "Expected strengthScoresCard on Muscles")

        let chest = app.buttons["muscle.Chest"]
        for _ in 0..<4 {
            if chest.exists && chest.isHittable { break }
            app.swipeDown()
        }
        tap(chest)
        tap(app.buttons["manualRecoveryToggle"])
        tap(app.buttons["applyManualRecovery"])
        let badge = app.descendants(matching: .any)["manualRecoveryBadge"].firstMatch
        XCTAssertTrue(badge.waitForExistence(timeout: 6), "Expected manualRecoveryBadge after applying manual override")
        // Verify "Manual" indicator also appears on the main Muscles row after dismissing detail (L1).
        if app.buttons["Done"].waitForExistence(timeout: 2) { app.buttons["Done"].tap() }
        let chestRow = app.buttons["muscle.Chest"]
        XCTAssertTrue(chestRow.waitForExistence(timeout: 6))
        XCTAssertTrue(chestRow.label.contains("Manual") || (chestRow.value as? String)?.contains("Manual") == true,
                      "Expected Manual indicator on main Chest row, got label='\(chestRow.label)' value='\(chestRow.value ?? "nil")'")
        tap(chestRow)
        tap(app.buttons["resetManualRecovery"])
        XCTAssertTrue(badge.waitForNonExistence(timeout: 6), "Expected manualRecoveryBadge removed after reset")
        if app.buttons["Done"].waitForExistence(timeout: 2) { app.buttons["Done"].tap() }

        // 3. Open Journal: verify Monthly History Calendar renders, navigates months, and filters by day.
        tap(app.buttons["Journal"])
        let calendar = app.descendants(matching: .any)["journalCalendar"].firstMatch
        for _ in 0..<4 {
            if calendar.exists && calendar.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(calendar.waitForExistence(timeout: 6), "Expected journalCalendar on Journal")
        tap(app.buttons["calendarPrevMonth"])
        tap(app.buttons["calendarNextMonth"])
        let todayLabel = Date.now.formatted(date: .abbreviated, time: .omitted)
        let todayButton = app.buttons[todayLabel]
        XCTAssertTrue(todayButton.waitForExistence(timeout: 5), "Expected today's button (\(todayLabel)) on journalCalendar")
        todayButton.tap()
        XCTAssertTrue(app.buttons["clearCalendarDay"].waitForExistence(timeout: 4), "Expected clearCalendarDay after selecting today")
        XCTAssertTrue(app.buttons["history.0"].exists, "Expected today's session visible when today is selected")
        tap(app.buttons["clearCalendarDay"])
        XCTAssertTrue(app.buttons["clearCalendarDay"].waitForNonExistence(timeout: 4))

        // 4. Open Today -> Training settings: verify variabilityPicker persists "Varied".
        tap(app.buttons["Today"])
        tap(app.buttons["settings"])
        let variability = app.descendants(matching: .any)["variabilityPicker"].firstMatch
        for _ in 0..<4 {
            if variability.exists && variability.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(variability.waitForExistence(timeout: 6), "Expected variabilityPicker in Settings")
        variability.tap()
        tap(app.buttons["Varied"])
        tap(app.buttons["Done"])

        tap(app.buttons["settings"])
        let persisted = app.descendants(matching: .any)["variabilityPicker"].firstMatch
        for _ in 0..<4 {
            if persisted.exists && persisted.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(persisted.waitForExistence(timeout: 6))
        XCTAssertTrue(persisted.label.contains("Varied") || (persisted.value as? String)?.contains("Varied") == true,
                      "Expected Varied persisted, got label='\(persisted.label)' value='\(persisted.value ?? "nil")'")
    }
}
