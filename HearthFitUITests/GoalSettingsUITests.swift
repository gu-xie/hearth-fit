import XCTest

@MainActor
final class GoalSettingsUITests: XCTestCase {
    private func launch(storeID: String) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = storeID
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 8), "Missing \(element)", file: file, line: line)
        element.tap()
    }

    private func scrollTo(_ element: XCUIElement, in app: XCUIApplication, maxSwipes: Int = 5) {
        for _ in 0..<maxSwipes {
            if element.exists && element.isHittable { return }
            app.swipeUp()
        }
    }

    private func selectGoal(_ goal: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let picker = app.descendants(matching: .any)["goalPicker"].firstMatch
        scrollTo(picker, in: app)
        XCTAssertTrue(picker.waitForExistence(timeout: 6), "Expected goalPicker in Settings", file: file, line: line)
        picker.tap()
        tap(app.buttons[goal], file: file, line: line)
        XCTAssertTrue(picker.label.contains(goal) || (picker.value as? String)?.contains(goal) == true,
                      "Expected goalPicker to reflect '\(goal)', got label='\(picker.label)' value='\(picker.value ?? "nil")'",
                      file: file, line: line)
    }

    private func assertGoalPersisted(_ goal: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let picker = app.descendants(matching: .any)["goalPicker"].firstMatch
        scrollTo(picker, in: app)
        XCTAssertTrue(picker.waitForExistence(timeout: 6), "Expected goalPicker in Settings", file: file, line: line)
        XCTAssertTrue(picker.label.contains(goal) || (picker.value as? String)?.contains(goal) == true,
                      "Expected goal '\(goal)' persisted, got label='\(picker.label)' value='\(picker.value ?? "nil")'",
                      file: file, line: line)
    }

    func testTrainingGoalSwitchUpdatesTodayAndPersists() {
        let storeID = UUID().uuidString
        let app = launch(storeID: storeID)

        // 1. Setup on Bodyweight (fast, deterministic, no weight review prompt).
        tap(app.buttons["setup.Bodyweight"])

        // 2. Switch Training goal to Hypertrophy -> verify Today shows "Double progression".
        tap(app.buttons["settings"])
        selectGoal("Hypertrophy", in: app)
        tap(app.buttons["Done"])

        let doubleProgRow = app.buttons.matching(
            NSPredicate(format: "identifier BEGINSWITH 'exercise.' AND label CONTAINS 'Double progression'")
        ).firstMatch
        XCTAssertTrue(doubleProgRow.waitForExistence(timeout: 6),
                      "Expected Today exercise row to display 'Double progression' for Hypertrophy goal")

        // 3. Terminate and relaunch with the SAME store UUID -> verify Hypertrophy persists across process restart.
        app.terminate()
        let relaunched = launch(storeID: storeID)
        let doubleProgAfterRelaunch = relaunched.buttons.matching(
            NSPredicate(format: "identifier BEGINSWITH 'exercise.' AND label CONTAINS 'Double progression'")
        ).firstMatch
        XCTAssertTrue(doubleProgAfterRelaunch.waitForExistence(timeout: 8),
                      "Expected Today exercise row to still display 'Double progression' after relaunch")

        tap(relaunched.buttons["settings"])
        assertGoalPersisted("Hypertrophy", in: relaunched)
        selectGoal("Strength", in: relaunched)
        tap(relaunched.buttons["Done"])

        // 4. Verify Strength updates Today secondary compound rows to "Top set + back-off" and "6, 8, 8 reps".
        let topSetRow = relaunched.buttons.matching(
            NSPredicate(format: "identifier BEGINSWITH 'exercise.' AND label CONTAINS 'Top set + back-off' AND label CONTAINS '6, 8, 8 reps'")
        ).firstMatch
        XCTAssertTrue(topSetRow.waitForExistence(timeout: 6),
                      "Expected Today secondary compound row to display 'Top set + back-off' and '6, 8, 8 reps' for Strength goal")

        // 5. Reopen Settings -> confirm Strength persisted, switch back to Balanced -> verify defaults restored.
        tap(relaunched.buttons["settings"])
        assertGoalPersisted("Strength", in: relaunched)
        selectGoal("Balanced", in: relaunched)
        tap(relaunched.buttons["Done"])

        let anyTopSetRow = relaunched.buttons.matching(
            NSPredicate(format: "identifier BEGINSWITH 'exercise.' AND label CONTAINS 'Top set + back-off'")
        ).firstMatch
        XCTAssertTrue(doubleProgAfterRelaunch.waitForNonExistence(timeout: 5),
                      "Expected 'Double progression' cleared under Balanced goal")
        XCTAssertTrue(anyTopSetRow.waitForNonExistence(timeout: 5),
                      "Expected 'Top set + back-off' cleared under Balanced goal")

        tap(relaunched.buttons["settings"])
        assertGoalPersisted("Balanced", in: relaunched)
        tap(relaunched.buttons["Done"])
    }
}
