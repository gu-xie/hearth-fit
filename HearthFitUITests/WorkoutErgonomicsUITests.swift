import XCTest

@MainActor
final class WorkoutErgonomicsUITests: XCTestCase {
    private func launch(gym: String = "Full gym") -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.finishSetup(gym)
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.exists || element.waitForExistence(timeout: 6), "Missing \(element)", file: file, line: line)
        element.tap()
    }

    private func waitForLogSetValue(_ expected: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let expectation = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value == %@", expected), object: app.buttons["logSet"])
        XCTAssertEqual(
            XCTWaiter.wait(for: [expectation], timeout: 5), .completed,
            "Expected logSet value \(expected), got \(String(describing: app.buttons["logSet"].value))",
            file: file, line: line
        )
    }

    func testWheelAdjustmentsCarryForwardAndUndo() {
        let app = launch(gym: "Full gym")
        tap(app.buttons["exercise.benchPress"])
        XCTAssertTrue(app.buttons["previewExercise"].waitForExistence(timeout: 5))
        if !app.buttons["replace.floorPress"].exists || !app.buttons["replace.floorPress"].isHittable {
            app.swipeUp(velocity: .slow)
        }
        tap(app.buttons["replace.floorPress"])
        XCTAssertTrue(app.buttons["exercise.floorPress"].waitForExistence(timeout: 5))

        tap(app.buttons["start"])
        let review = app.buttons["reviewWeights"]
        if review.waitForExistence(timeout: 3) {
            tap(review)
            tap(app.buttons["start"])
        }

        // Slot 1 dumbbell hero starts with 1 warm-up set (which never carries forward to work sets).
        if app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Warm-up'")).firstMatch.waitForExistence(timeout: 2) {
            tap(app.buttons["logSet"])
            if app.buttons["skipRest"].waitForExistence(timeout: 3) {
                tap(app.buttons["skipRest"])
            }
        }

        let weightPicker = app.pickers["wheel.weight"]
        let repsPicker = app.pickers["wheel.reps"]
        let weightWheel = weightPicker.pickerWheels.firstMatch.exists
            ? weightPicker.pickerWheels.firstMatch
            : app.pickerWheels.element(boundBy: 0)
        let repsWheel = repsPicker.pickerWheels.firstMatch.exists
            ? repsPicker.pickerWheels.firstMatch
            : app.pickerWheels.element(boundBy: 1)
        XCTAssertTrue(weightWheel.waitForExistence(timeout: 6))
        XCTAssertTrue(repsWheel.waitForExistence(timeout: 6))

        let initialValue = app.buttons["logSet"].value as? String ?? ""
        weightWheel.adjust(toPickerWheelValue: "25")
        repsWheel.adjust(toPickerWheelValue: "12")
        waitForLogSetValue("25 lb × 12", in: app)

        tap(app.buttons["logSet"])

        let restingBanner = app.otherElements["restingBanner"]
        let restTime = app.staticTexts["restTime"]
        XCTAssertTrue(restTime.waitForExistence(timeout: 5))
        XCTAssertTrue(restTime.isHittable)
        if restingBanner.exists {
            XCTAssertTrue(restingBanner.isHittable)
        }

        XCTAssertEqual(app.buttons["logSet"].value as? String, "25 lb × 12")
        let currentTarget = app.staticTexts["currentTarget"]
        XCTAssertTrue(currentTarget.waitForExistence(timeout: 5))
        XCTAssertTrue(currentTarget.label.contains("25 lb × 12"), "Unexpected currentTarget: \(currentTarget.label)")

        tap(app.buttons["Undo last set"])
        XCTAssertTrue(app.staticTexts["sessionProgress"].wait(for: \.label, toEqual: "1 of 16 sets", timeout: 5))
        XCTAssertEqual(app.buttons["logSet"].value as? String, initialValue)
        XCTAssertFalse(restTime.exists)

        weightWheel.adjust(toPickerWheelValue: "25")
        repsWheel.adjust(toPickerWheelValue: "12")
        waitForLogSetValue("25 lb × 12", in: app)
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])

        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        tap(app.buttons["useAgain"])
        tap(app.buttons["start"])
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        if app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Warm-up'")).firstMatch.waitForExistence(timeout: 2) {
            tap(app.buttons["logSet"])
            if app.buttons["skipRest"].waitForExistence(timeout: 3) {
                tap(app.buttons["skipRest"])
            }
        }
        XCTAssertEqual(app.buttons["logSet"].value as? String, "25 lb × 12")
    }

    func testInlineDemoPlaysTwiceAndAutoPauses() {
        let app = launch(gym: "Bodyweight")
        tap(app.buttons["start"])
        let play = app.buttons["inlinePlay"]
        XCTAssertTrue(play.waitForExistence(timeout: 6))
        XCTAssertEqual(play.label, "Pause demo")
        XCTAssertTrue(
            play.wait(for: \.label, toEqual: "Play demo", timeout: 12),
            "Expected inline demo to auto-pause after 2 loops (8s)"
        )
        play.tap()
        XCTAssertTrue(play.wait(for: \.label, toEqual: "Pause demo", timeout: 4))
    }

    func testCoreFinisherWovenAtEndWithHighRepsNoWeights() {
        let app = launch(gym: "Full gym")
        let rows = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'"))
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 6))
        let count = rows.count
        XCTAssertGreaterThanOrEqual(count, 3)
        let lastRow = rows.element(boundBy: count - 1)
        let coreIDs: Set<String> = [
            "exercise.plankUpDown", "exercise.birdDog", "exercise.swimmer",
            "exercise.crunch", "exercise.bicycleCrunch", "exercise.deadBug",
            "exercise.lyingLegRaise", "exercise.vUp", "exercise.russianTwist",
            "exercise.plankShoulderTap", "exercise.sidePlankDip", "exercise.mountainClimber",
            "exercise.hangingKneeRaise", "exercise.bandPallofPress"
        ]
        XCTAssertTrue(coreIDs.contains(lastRow.identifier), "Expected core finisher last, got \(lastRow.identifier)")
        XCTAssertTrue(lastRow.label.contains("Core · 3 × 20"), "Unexpected core label: \(lastRow.label)")

        let coreID = lastRow.identifier
        tap(app.buttons["start"])
        let review = app.buttons["reviewWeights"]
        if review.waitForExistence(timeout: 3) {
            tap(review)
            tap(app.buttons["start"])
        }
        // Advance through prior lifts to reach the core finisher and verify no weight input is shown.
        let progress = app.staticTexts["sessionProgress"]
        XCTAssertTrue(progress.waitForExistence(timeout: 6))
        let totalSets = progress.label.split(separator: " ").dropFirst(2).first.flatMap { Int($0) } ?? 0
        XCTAssertGreaterThan(totalSets, 3)
        let setsBeforeCore = totalSets - 3
        for _ in 0..<setsBeforeCore {
            tap(app.buttons["logSet"])
        }
        let inlineID = "inlineGuide." + coreID.replacingOccurrences(of: "exercise.", with: "")
        XCTAssertTrue(app.descendants(matching: .any)[inlineID].firstMatch.waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["decrease.reps"].exists)
        XCTAssertTrue(app.buttons["increase.reps"].exists)
        XCTAssertFalse(app.buttons["increase.weight"].exists)
        XCTAssertFalse(app.buttons["decrease.weight"].exists)
        XCTAssertFalse(app.pickers["wheel.weight"].exists)
        XCTAssertEqual(app.buttons["logSet"].value as? String, "20 reps")
    }

    func testCompletionShowsScienceRecapAndJournalRetainsIt() {
        let app = launch(gym: "Bodyweight")
        tap(app.buttons["sessionMode"])
        tap(app.buttons["Light day"])
        tap(app.buttons["start"])
        for _ in 0..<8 {
            tap(app.buttons["logSet"])
        }
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "8 of 8 sets")
        let recap = app.descendants(matching: .any)["sessionRecap"].firstMatch
        XCTAssertTrue(recap.waitForExistence(timeout: 6))
        tap(app.buttons["finish"])

        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertTrue(app.descendants(matching: .any)["sessionRecap"].firstMatch.waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["copyForBevel"].waitForExistence(timeout: 4))
        tap(app.buttons["openBevelExport"])
        XCTAssertTrue(app.buttons["exportCopyText"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["exportShareImage"].waitForExistence(timeout: 5))
        tap(app.buttons["exportCopyText"])
        tap(app.buttons["closeBevelExport"])
    }
}
