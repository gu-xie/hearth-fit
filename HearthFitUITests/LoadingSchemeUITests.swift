import XCTest

@MainActor
final class LoadingSchemeUITests: XCTestCase {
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

    func testExerciseTierAndLoadingSchemeOverridePersists() {
        let app = launch()
        app.finishSetup("Full gym")
        let firstLift = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'")).firstMatch
        XCTAssertTrue(firstLift.waitForExistence(timeout: 8), "Expected first lift on Today")
        let liftID = firstLift.identifier
        firstLift.tap()

        // Verify tier badge and change loading scheme to "Top set + back-off".
        let badge = app.descendants(matching: .any)["exerciseTierBadge"].firstMatch
        XCTAssertTrue(badge.waitForExistence(timeout: 6), "Expected exerciseTierBadge in Exercise detail")
        let picker = app.descendants(matching: .any)["loadingSchemePicker"].firstMatch
        for _ in 0..<4 {
            if picker.exists && picker.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(picker.waitForExistence(timeout: 6), "Expected loadingSchemePicker in Exercise detail")
        picker.tap()
        tap(app.buttons["Top set + back-off"])
        tap(app.buttons["Close"])

        // Reopen the same lift and verify the selected loading scheme persisted.
        tap(app.buttons[liftID])
        let persistedPicker = app.descendants(matching: .any)["loadingSchemePicker"].firstMatch
        for _ in 0..<4 {
            if persistedPicker.exists && persistedPicker.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(persistedPicker.waitForExistence(timeout: 6))
        XCTAssertTrue(persistedPicker.label.contains("Top set + back-off") || (persistedPicker.value as? String)?.contains("Top set + back-off") == true,
                      "Expected Top set + back-off persisted, got label='\(persistedPicker.label)' value='\(persistedPicker.value ?? "nil")'")
    }

    func testAddedWeightOnBodyweightExerciseLogsAndShowsInJournal() {
        let app = launch()
        app.finishSetup("Bodyweight")
        tap(app.buttons["start"])

        // Verify initial load shows Bodyweight.
        let target = app.descendants(matching: .any)["currentTarget"].firstMatch
        XCTAssertTrue(target.waitForExistence(timeout: 6))
        XCTAssertTrue(target.label.contains("Bodyweight"), "Expected initial Bodyweight target, got \(target.label)")

        // Tap + twice (2 × 2.5 lb = +5 lb) and verify display updates to "+5 lb".
        let increase = app.buttons["increase.weight"]
        XCTAssertTrue(increase.waitForExistence(timeout: 6))
        increase.tap()
        increase.tap()
        XCTAssertTrue(target.label.contains("+5 lb"), "Expected +5 lb target, got \(target.label)")

        // Log 1 working set, end workout, and verify "+5 lb" appears in Journal.
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        let addedSummary = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'journalAddedLoad.'")).firstMatch
        XCTAssertTrue(addedSummary.waitForExistence(timeout: 6), "Expected journalAddedLoad summary in SessionDetail")
        XCTAssertTrue(addedSummary.label.contains("+5 lb"), "Expected +5 lb in Journal detail, got \(addedSummary.label)")
    }

    func testReplayOnboardingPreservesHistory() {
        let app = launch()
        // 1. Setup Bodyweight and log 1 working set so Journal has a saved session.
        app.finishSetup("Bodyweight")
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])

        // 2. Open Training settings, verify resetAllData confirmation dialog can be canceled safely, then replayOnboarding.
        tap(app.buttons["settings"])
        let reset = app.buttons["resetAllData"]
        let replay = app.buttons["replayOnboarding"]
        for _ in 0..<4 {
            if replay.exists && reset.exists && reset.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(reset.waitForExistence(timeout: 6))
        XCTAssertTrue(reset.isEnabled)
        reset.tap()
        XCTAssertTrue(app.buttons["confirmResetAllData"].waitForExistence(timeout: 5), "Expected reset confirmation dialog")
        let cancelReset = app.buttons["Cancel"].firstMatch
        if cancelReset.exists {
            cancelReset.tap()
        } else {
            // iOS 27 renders confirmationDialog as a popover dismissed via PopoverDismissRegion.
            let dismissRegion = app.otherElements["PopoverDismissRegion"].firstMatch
            XCTAssertTrue(dismissRegion.waitForExistence(timeout: 4), "Expected PopoverDismissRegion to dismiss reset dialog")
            dismissRegion.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
        }
        XCTAssertTrue(app.buttons["confirmResetAllData"].waitForNonExistence(timeout: 5))
        for _ in 0..<3 {
            if replay.exists && replay.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(replay.waitForExistence(timeout: 6))
        replay.tap()

        // 3. Verify WelcomeView appears, pick Bodyweight again, and confirm Journal kept history.0.
        XCTAssertTrue(app.buttons["setup.next"].waitForExistence(timeout: 6), "Expected WelcomeView after replayOnboarding")
        app.finishSetup("Bodyweight")
        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 6), "Expected local history preserved after replayOnboarding")
    }
}
