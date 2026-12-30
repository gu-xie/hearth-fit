import XCTest

@MainActor
final class Build11CustomizationUITests: XCTestCase {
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

    private func scrollTo(_ element: XCUIElement, in app: XCUIApplication, maxSwipes: Int = 8) {
        for _ in 0..<maxSwipes where !element.exists || !element.isHittable {
            app.swipeUp()
        }
    }

    private func finishSearchingAndTapDone(in app: XCUIApplication) {
        let done = app.buttons["doneAddExercises"]
        if !done.waitForExistence(timeout: 2) {
            let cancel = app.buttons["Cancel"].firstMatch
            let closeSearch = app.buttons["Close"].firstMatch
            let dismissKeyboard = app.buttons["Dismiss"].firstMatch
            if cancel.exists && cancel.isHittable {
                cancel.tap()
            } else if closeSearch.exists && closeSearch.isHittable {
                closeSearch.tap()
            } else if dismissKeyboard.exists && dismissKeyboard.isHittable {
                dismissKeyboard.tap()
            } else if app.keyboards.buttons["search"].exists {
                app.keyboards.buttons["search"].tap()
            } else if app.keyboards.buttons["Search"].exists {
                app.keyboards.buttons["Search"].tap()
            }
        }
        tap(done)
    }

    private func toggleSwitch(_ toggle: XCUIElement) {
        let nested = toggle.switches.firstMatch
        (nested.exists ? nested : toggle).tap()
    }

    func testAddAndRemoveDraftExerciseOnToday() {
        let app = launch()
        app.finishSetup("Full gym", days: 3)

        app.revealPlanAction("addDraftExercise")
        tap(app.buttons["addDraftExercise"])
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Hammer curl")

        let pick = app.buttons["pickDraftLift.hammerCurl"]
        XCTAssertTrue(pick.waitForExistence(timeout: 5))
        pick.tap()
        finishSearchingAndTapDone(in: app)

        let row = app.buttons["exercise.hammerCurl"]
        scrollTo(row, in: app)
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()

        let remove = app.buttons["removeDraftExercise"]
        scrollTo(remove, in: app)
        XCTAssertTrue(remove.waitForExistence(timeout: 5))
        remove.tap()

        XCTAssertFalse(app.buttons["exercise.hammerCurl"].waitForExistence(timeout: 2))
    }

    func testToggleAnchorHeavyBarbellInSettings() {
        let app = launch()
        app.finishSetup("Full gym", days: 3)

        tap(app.buttons["settings"])
        let toggle = app.switches["anchorHeavyBarbellFirst"]
        scrollTo(toggle, in: app)
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "1")
        toggleSwitch(toggle)
        XCTAssertEqual(toggle.value as? String, "0")
        toggleSwitch(toggle)
        XCTAssertEqual(toggle.value as? String, "1")
        tap(app.buttons["Done"])
    }

    func testPlateInventoryDuringSetupDrivesLiveWeightSteps() {
        let app = launch()
        app.openSetupProfile()
        tap(app.buttons["setup.experience.Training regularly"])
        app.openGymChoices(days: 3)
        tap(app.buttons["setup.Full gym"])
        let prompt = app.buttons["configurePlates"]
        scrollTo(prompt, in: app)
        tap(prompt)
        for size in ["45", "5", "2.5"] { tap(app.buttons["barPlate.\(size)"]) }
        toggleSwitch(app.switches["limitPlatePairs"])
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "PlateInventory"
        shot.lifetime = .keepAlways
        add(shot)
        tap(app.buttons["applyInventory"])
        app.finishSetupFromGym(requireReview: false)
        XCTAssertFalse(prompt.exists)
        tap(app.buttons["start"])
        XCTAssertEqual(app.staticTexts["barChange"].label, "Start with the empty bar")
        tap(app.buttons["increase.weight"])
        XCTAssertEqual(app.staticTexts["barChange"].label, "Add 10 lb per side")
        tap(app.buttons["logSet"])
        tap(app.buttons["skipRest"])
        let plus = app.buttons["increase.weight"]
        for _ in 0..<3 where app.staticTexts["barPlateBreakdown"].label != "25 lb / side" {
            tap(plus)
        }
        XCTAssertEqual(app.staticTexts["barChange"].label, "Swap 10 for 25 lb per side")
    }

    func testConfirmCustomPlateFromTodayAndReopenTheGym() {
        let app = launch()
        app.openSetupProfile()
        tap(app.buttons["setup.experience.Training regularly"])
        app.finishSetup("Full gym", days: 3, requireReview: false)
        let prompt = app.buttons["configurePlates"]
        scrollTo(prompt, in: app)
        tap(prompt)
        let custom = app.textFields["customPlate"]
        tap(custom)
        custom.typeText("1")
        tap(app.buttons["addPlate"])
        XCTAssertTrue(app.buttons["barPlate.1"].isSelected)
        tap(app.buttons["applyInventory"])
        XCTAssertTrue(prompt.waitForNonExistence(timeout: 5))
        tap(app.buttons["gym"])
        tap(app.buttons["Barbell plates"])
        XCTAssertTrue(app.buttons["barPlate.1"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["barPlate.1"].isSelected)
        tap(app.buttons["Cancel"])
        tap(app.buttons["start"])
        tap(app.buttons["increase.weight"])
        XCTAssertEqual(app.staticTexts["barChange"].label, "Add 1 lb per side")
    }

    func testBarbellPlateChipsInGymEquipmentEditor() {
        let app = launch()
        app.finishSetup("Full gym", days: 3)

        app.revealPlanAction("editEquipment")
        tap(app.buttons["editEquipment"])
        let barbellInv = app.buttons["inventory.barbell"]
        scrollTo(barbellInv, in: app)
        XCTAssertTrue(barbellInv.waitForExistence(timeout: 5))
        barbellInv.tap()

        let plate45 = app.buttons["barPlate.45"]
        let plate35 = app.buttons["barPlate.35"]
        scrollTo(plate45, in: app)
        XCTAssertTrue(plate45.waitForExistence(timeout: 5))
        XCTAssertTrue(plate45.isSelected)
        XCTAssertTrue(plate35.exists)
        XCTAssertFalse(plate35.isSelected)
        plate35.tap()
        XCTAssertTrue(plate35.isSelected)
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
    }

    func testBuildAndSaveCustomRoutineFromRoutinesView() {
        let app = launch()
        app.finishSetup("Full gym", days: 3)

        tap(app.buttons["openRoutines"])
        tap(app.buttons["createRoutine"])

        let name = app.textFields["customRoutineName"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Express Core")

        tap(app.buttons["customRoutineAddExercises"])
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Plank")
        let pick = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'pickDraftLift.'")).firstMatch
        XCTAssertTrue(pick.waitForExistence(timeout: 5))
        pick.tap()
        finishSearchingAndTapDone(in: app)

        let save = app.buttons["saveCustomRoutine"]
        XCTAssertTrue(save.isEnabled)
        save.tap()

        XCTAssertTrue(app.buttons["routineRow.Express Core"].waitForExistence(timeout: 5))
        tap(app.buttons["closeRoutines"])
    }

    func testRestConsoleWorkoutSummaryAndPrefilledLegsReview() {
        let app = launch()
        app.finishSetup("Bodyweight", days: 3)

        // Switch to Legs day so we verify Legs prefill end-to-end.
        tap(app.buttons["openRoutines"])
        tap(app.buttons["routineDay.Legs"])

        tap(app.buttons["start"])
        let logSet = app.buttons["logSet"]
        XCTAssertTrue(logSet.waitForExistence(timeout: 6))
        logSet.tap()

        // Feature 6: Large Blue Steel Resting Focus Console (>= 220pt on standard iPhone).
        let banner = app.otherElements["restingBanner"].firstMatch
        let restTime = app.staticTexts["restTime"]
        let decrease = app.buttons["decreaseRest"]
        let increase = app.buttons["increaseRest"]
        let skip = app.buttons["skipRest"]
        XCTAssertTrue(restTime.waitForExistence(timeout: 6))
        XCTAssertTrue(banner.waitForExistence(timeout: 4))
        XCTAssertGreaterThanOrEqual(banner.frame.height, 220)
        XCTAssertTrue(decrease.isHittable)
        XCTAssertTrue(increase.isHittable)
        XCTAssertTrue(skip.isHittable)
        XCTAssertTrue(logSet.isHittable)

        // Feature 7: Ending early via End -> Save logged sets presents WorkoutSummarySheet.
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        XCTAssertTrue(app.otherElements["sessionRecap"].waitForExistence(timeout: 6)
                      || app.staticTexts["sessionRecap"].exists
                      || app.descendants(matching: .any)["sessionRecap"].firstMatch.waitForExistence(timeout: 6))
        tap(app.buttons["shareSummary"])
        XCTAssertTrue(app.buttons["copyForBevel"].waitForExistence(timeout: 5))
        tap(app.buttons["Done"])

        // Feature 8: Classify & rate auto-selects Legs and saves cleanly.
        let reviewOpen = app.buttons["review.open"]
        scrollTo(reviewOpen, in: app)
        tap(reviewOpen)
        let legsFocus = app.buttons["review.focus.Legs"]
        XCTAssertTrue(legsFocus.waitForExistence(timeout: 5))
        XCTAssertTrue(legsFocus.isSelected)
        let effort7 = app.buttons["review.effort.7"]
        scrollTo(effort7, in: app)
        tap(effort7)
        tap(app.buttons["review.save"])

        XCTAssertTrue(app.descendants(matching: .any)["review.summary"].firstMatch.waitForExistence(timeout: 5))
        tap(app.buttons["dismissWorkoutSummary"])
    }
}
