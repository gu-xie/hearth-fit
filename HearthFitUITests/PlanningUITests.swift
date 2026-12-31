import XCTest

@MainActor
final class PlanningUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.exists || element.waitForExistence(timeout: 6), "Missing \(element)", file: file, line: line)
        element.tap()
    }

    private func capture(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func switchMethod(_ id: String, in app: XCUIApplication) {
        app.revealPlanAction("trainingMethod")
        tap(app.buttons["trainingMethod"])
        tap(app.buttons["method.\(id)"])
    }

    private func rows(_ app: XCUIApplication) -> [String] {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'"))
            .allElementsBoundByIndex.map(\.identifier)
    }

    func testMakeFirstKeepsEditingAndStartsTheDisplayedOrder() {
        let app = launch()
        app.finishSetup("Full gym", requireReview: false)
        let makeFirst = app.buttons["makeFirst.dumbbellRow"]
        let bench = app.buttons["makeFirst.benchPress"]
        XCTAssertFalse(makeFirst.exists)
        let original = rows(app)
        let pin = app.buttons["hold.benchPress"]
        tap(pin)
        tap(app.buttons["editPlan"])
        XCTAssertTrue(makeFirst.waitForExistence(timeout: 5))
        XCTAssertFalse(bench.exists)
        XCTAssertEqual(makeFirst.label, "Make Dumbbell row first")
        XCTAssertGreaterThanOrEqual(makeFirst.frame.height, 44)
        tap(makeFirst)
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        XCTAssertEqual(rows(app), ["exercise.dumbbellRow"] + original.filter { $0 != "exercise.dumbbellRow" })
        XCTAssertEqual(pin.label, "Release Bench press")
        XCTAssertTrue(app.buttons["start"].isHittable)
        XCTAssertTrue(app.buttons["previewRoutine"].isHittable)
        capture("Today reordered")
        tap(app.buttons["undoLineupChange"])
        XCTAssertTrue(makeFirst.waitForExistence(timeout: 5))
        XCTAssertEqual(rows(app), original)
        XCTAssertEqual(pin.label, "Release Bench press")
        tap(makeFirst)
        tap(app.buttons["previewRoutine"])
        XCTAssertTrue(app.staticTexts["previewTitle"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell row")
        tap(app.buttons["previewStart"])
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["previewActive"].label, "Expand Dumbbell row")
    }

    func testCustomizedDayAndRoutineSurviveCancelAndRating() {
        let app = launch()
        app.finishSetup("Full gym", days: 3, requireReview: false)
        let pin = app.buttons["hold.benchPress"]
        tap(pin)
        let push = rows(app)
        tap(app.buttons["split.Pull"])
        tap(app.buttons["Keep current workout"])
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        XCTAssertEqual(rows(app), push)
        XCTAssertEqual(pin.label, "Release Bench press")
        tap(app.buttons["split.Pull"])
        tap(app.buttons["Load Pull"])
        XCTAssertTrue(app.buttons["exercise.barbellRow"].waitForExistence(timeout: 6))
        let save = app.buttons["saveRoutine"]
        for _ in 0..<5 where !save.isHittable { app.swipeUp() }
        tap(save)
        tap(app.buttons["routineSaveConfirm"])
        XCTAssertTrue(app.buttons["routineSaveConfirm"].waitForNonExistence(timeout: 6))
        tap(app.buttons["openRoutines"])
        tap(app.buttons["routineRow.Pull routine"])
        tap(app.buttons["applyRoutine"])
        let provenance = app.staticTexts["routineProvenance"]
        XCTAssertTrue(provenance.waitForExistence(timeout: 6))
        let pull = rows(app)
        tap(app.buttons["exercise.barbellRow"])
        let preferred = app.buttons["preference.Preferred"]
        tap(preferred)
        XCTAssertTrue(preferred.waitForNonExistence(timeout: 6))
        XCTAssertTrue(provenance.exists)
        XCTAssertEqual(rows(app), pull)
        XCTAssertTrue(app.buttons["start"].isHittable)
    }

    func testReorderedDraftSurvivesReselectingSplitAndCancellingScheduleChange() {
        let app = launch()
        app.finishSetup("Bodyweight", requireReview: false)
        tap(app.buttons["editPlan"])
        tap(app.buttons["makeFirst.squat"])
        XCTAssertTrue(app.buttons["undoLineupChange"].waitForExistence(timeout: 6))
        let chosen = rows(app)
        XCTAssertEqual(chosen.first, "exercise.squat")
        switchMethod("fullBody", in: app)
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        XCTAssertEqual(rows(app), chosen)
        switchMethod("upperLower", in: app)
        tap(app.buttons["Keep current workout"])
        tap(app.buttons["Cancel"])
        XCTAssertEqual(rows(app), chosen)
        tap(app.buttons["settings"])
        let schedule = app.buttons["trainingDays"]
        let done = app.navigationBars["Training settings"].buttons["Done"]
        tap(schedule)
        tap(app.buttons["2 · Upper / Lower"])
        tap(app.buttons["Keep current workout"])
        tap(done)
        XCTAssertEqual(rows(app), chosen)
        XCTAssertTrue(app.buttons["undoLineupChange"].exists)

        tap(app.buttons["settings"])
        tap(schedule)
        tap(app.buttons["2 · Upper / Lower"])
        tap(app.buttons["Switch to Upper / Lower"])
        tap(done)
        XCTAssertTrue(app.buttons["split.Upper body"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["undoLineupChange"].exists)
    }

    func testPickMethodSwitchDaysAndInspectTiming() {
        let app = launch()
        app.finishSetup("Full gym", days: 3)
        app.revealPlanAction("trainingMethod")
        tap(app.buttons["trainingMethod"])
        XCTAssertTrue(app.buttons["method.fullBody"].waitForExistence(timeout: 5))
        capture("Methods")
        tap(app.buttons["method.pushPullLegs"])
        XCTAssertTrue(app.buttons["split.Push"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        XCTAssertFalse(app.buttons["split.Upper body"].exists)
        XCTAssertEqual(rows(app).count, 5)
        capture("Push30")
        tap(app.buttons["split.Pull"])
        XCTAssertTrue(app.buttons["split.Pull"].isSelected)
        XCTAssertTrue(app.buttons["exercise.barbellRow"].exists)
        capture("Pull30")
        tap(app.buttons["split.Legs"])
        XCTAssertTrue(app.buttons["exercise.backSquat"].exists)
        tap(app.buttons["duration"])
        tap(app.buttons["45 min"])
        XCTAssertEqual(rows(app).count, 8)
        capture("Legs45")
        tap(app.buttons["timeSummary"])
        XCTAssertTrue(app.staticTexts["Time estimate"].waitForExistence(timeout: 5))
        capture("TimeBudget")
        tap(app.buttons["Done"])
        switchMethod("upperLower", in: app)
        XCTAssertTrue(app.buttons["split.Upper body"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["split.Push"].exists)
        tap(app.buttons["split.Lower body"])
        XCTAssertTrue(app.buttons["split.Lower body"].isSelected)
        capture("Lower45")
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        XCTAssertTrue(app.buttons["split.Upper body"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["split.Upper body"].isSelected)
        XCTAssertEqual(rows(app).count, 8)
        switchMethod("fullBody", in: app)
        XCTAssertFalse(app.buttons["split.Lower body"].exists)
        XCTAssertEqual(app.buttons["trainingMethod"].value as? String, "Full body")
        capture("Full45")
    }

    func testRateWithoutMovingRowsAndClearFromSettings() {
        let app = launch()
        app.finishSetup("Full gym")
        app.revealPlanAction("rateLifts")
        tap(app.buttons["rateLifts"])
        let original = rows(app)
        let up = app.buttons["rate.benchPress.Preferred"]
        let down = app.buttons["rate.dumbbellRow.Less often"]
        tap(up)
        tap(down)
        XCTAssertTrue(up.isSelected && down.isSelected)
        XCTAssertEqual(rows(app), original)
        capture("Reactions")
        tap(down)
        XCTAssertFalse(down.isSelected)
        app.revealPlanAction("rateLifts")
        tap(app.buttons["rateLifts"])
        tap(app.buttons["exercise.benchPress"])
        XCTAssertTrue(app.buttons["preference.Preferred"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["preference.Preferred"].isSelected)
        capture("LiftRating")
        tap(app.buttons["Close"])
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        tap(app.buttons["settings"])
        tap(app.buttons["Exercise preferences"])
        XCTAssertTrue(up.waitForExistence(timeout: 5))
        XCTAssertTrue(up.isSelected)
        capture("Preferences")
        tap(up)
        XCTAssertFalse(up.isSelected)
        tap(app.buttons["Done"])
        app.revealPlanAction("rateLifts")
        tap(app.buttons["rateLifts"])
        XCTAssertFalse(up.isSelected)
    }

    func testFamiliarSetChangesEstimateAndManualEditStillWins() {
        let app = launch()
        app.finishSetup("Full gym")
        tap(app.buttons["start"])
        let bench = app.textFields["weight.benchPress"]
        XCTAssertTrue(bench.waitForExistence(timeout: 6))
        XCTAssertEqual(bench.value as? String, "45")
        tap(app.buttons["strengthProfile"])
        tap(app.buttons["profile.experience"])
        tap(app.buttons["Training regularly"])
        tap(app.buttons["profile.age"])
        tap(app.buttons["40–59"])
        tap(app.buttons["profile.sex"])
        tap(app.buttons["Male"])
        tap(app.buttons["addReference"])
        let input = app.textFields["referenceWeight"]
        tap(input)
        input.typeText("185")
        tap(app.buttons["saveReference"])
        XCTAssertTrue(app.buttons["reference.benchPress"].waitForExistence(timeout: 5))
        capture("StrengthProfile")
        tap(app.buttons["saveProfile"])
        XCTAssertTrue(bench.waitForExistence(timeout: 6))
        XCTAssertEqual(bench.value as? String, "185")
        capture("FamiliarWeight")
        tap(app.buttons["clearWeight.benchPress"])
        bench.typeText("175")
        tap(app.buttons["reviewWeights"])
        XCTAssertTrue(app.buttons["exercise.benchPress"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["exercise.benchPress"].label.contains("175"))
        tap(app.buttons["start"])
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["logSet"].value as? String, "45 lb × 10")
        tap(app.buttons["end"])
        tap(app.buttons["Discard empty workout"])
        // The system menu can dismiss before SwiftUI delivers its action.
        // Verify the discard on Today as well as after a cold launch.
        app.openFullWorkoutIfOnDayRail()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["logSet"].exists)
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        tap(app.buttons["start"])
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        XCTAssertEqual(bench.value as? String, "185")
    }

    func testOwnLoggedWeightBecomesNextSuggestion() {
        let app = launch()
        app.finishSetup("Home gym")
        tap(app.buttons["exercise.floorPress"])
        tap(app.buttons["preference.Preferred"])
        tap(app.buttons["start"])
        let field = app.textFields["weight.floorPress"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "10")
        tap(app.buttons["reviewWeights"])
        tap(app.buttons["start"])
        // Slot 1 dumbbell hero starts with 1 warm-up set; log warm-up first, then raise Work Set 1 to 15 lb.
        tap(app.buttons["logSet"])
        tap(app.buttons["skipRest"])
        tap(app.buttons["increase.weight"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        app.openFullWorkoutIfOnDayRail()
        tap(app.buttons["start"])
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "15")
        XCTAssertTrue(app.staticTexts["source.floorPress"].label.contains("15 lb each × 10"))
        capture("PriorWeight")
    }

    func testChangeSplitOnWeekAndResumeItsOwnRotation() {
        let app = launch()
        app.finishSetup("Bodyweight")
        tap(app.buttons["Week"])
        tap(app.buttons["weekMethod"])
        tap(app.buttons["method.upperLower"])
        let order = app.descendants(matching: .any)["trainingOrder"].firstMatch
        XCTAssertTrue(order.waitForExistence(timeout: 5))
        XCTAssertTrue(order.label.contains("Upper body, then Lower body"))
        tap(app.buttons["Today"])
        XCTAssertTrue(app.buttons["split.Upper body"].isSelected)
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        app.openFullWorkoutIfOnDayRail()
        XCTAssertTrue(app.buttons["split.Lower body"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["split.Lower body"].isSelected)
        tap(app.buttons["settings"])
        tap(app.buttons["settingsMethod"])
        tap(app.buttons["method.pushPullLegs"])
        tap(app.buttons["Done"])
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        tap(app.buttons["Week"])
        XCTAssertTrue(order.label.contains("Push, then Pull, then Legs"))
        capture("RotationWeek")
        tap(app.buttons["weekMethod"])
        tap(app.buttons["method.upperLower"])
        XCTAssertTrue(order.label.contains("Lower body, then Upper body"))
        tap(app.buttons["Today"])
        XCTAssertTrue(app.buttons["split.Lower body"].isSelected)
    }

    func testBelowMinimumOffersASwapAndNeverRoundsUp() {
        let app = launch()
        app.finishSetup("Full gym")
        tap(app.buttons["start"])
        tap(app.buttons["strengthProfile"])
        tap(app.buttons["addReference"])
        let input = app.textFields["referenceWeight"]
        tap(input)
        input.typeText("35")
        tap(app.buttons["saveReference"])
        tap(app.buttons["saveProfile"])
        let swap = app.buttons["weightSwap.benchPress"]
        XCTAssertTrue(swap.waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["reviewWeights"].isEnabled)
        capture("BelowMinimum")
        tap(swap)
        XCTAssertTrue(app.buttons["reviewWeights"].isEnabled)
        tap(app.buttons["undoWeightSwap.benchPress"])
        XCTAssertTrue(swap.exists)
        tap(swap)
        tap(app.buttons["Cancel"])
        XCTAssertTrue(app.buttons["exercise.benchPress"].exists)
        tap(app.buttons["start"])
        tap(swap)
        tap(app.buttons["reviewWeights"])
        XCTAssertFalse(app.buttons["exercise.benchPress"].exists)
        XCTAssertTrue(app.buttons["exercise.bandChestPress"].exists)
    }
}
