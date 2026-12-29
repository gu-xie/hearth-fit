import XCTest

@MainActor
final class EquipmentAndHealthTests: XCTestCase {
    private func launch(health: String = "fixture") -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_HEALTH"] = health
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 8), "Missing \(element)", file: file, line: line)
        element.tap()
    }

    private func toggle(_ app: XCUIApplication, _ name: String) {
        let item = app.switches[name]
        XCTAssertTrue(item.waitForExistence(timeout: 8), name)
        let nested = item.switches.firstMatch
        tap(nested.exists ? nested : item)
    }

    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testDipBarFiltersThePlanAndShowsBothOfflineVariations() {
        let app = launch()
        app.openGymChoices(days: 3)
        tap(app.buttons["setup.custom"])
        let bar = app.switches["Dip bar"]
        if !bar.isHittable { app.swipeUp() }
        toggle(app, "Dip bar")
        XCTAssertFalse(app.buttons["inventory.dipBar"].exists)
        tap(app.buttons["saveGym"])
        XCTAssertTrue(app.staticTexts["setup.available"].label.contains("exercises"))
        app.finishSetupFromGym(requireReview: false)
        let chest = app.buttons["exercise.chestDip"]
        XCTAssertTrue(chest.waitForExistence(timeout: 5))
        tap(app.buttons["previewRoutine"])
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Chest dip")
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Angled")
        tap(app.buttons["viewAngle"])
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Front")
        capture("ChestDip")
        tap(app.buttons["closePreview"])
        tap(chest)
        tap(app.buttons["swapExercise"])
        let replacement = app.buttons["replace.tricepsDip"]
        for _ in 0..<4 where !replacement.isHittable { app.swipeUp() }
        tap(replacement)
        let triceps = app.buttons["exercise.tricepsDip"]
        tap(triceps)
        tap(app.buttons["increaseAddedWeight"])
        XCTAssertEqual(app.staticTexts["exerciseAddedWeight"].label, "+2.5 lb")
        tap(app.buttons["Close"])
        tap(app.buttons["start"])
        let demo = app.descendants(matching: .any)["inlineGuide.tricepsDip"].firstMatch
        XCTAssertTrue(demo.waitForExistence(timeout: 8))
        tap(app.buttons["inlinePlay"])
        tap(app.buttons["inlineSpeed"])
        tap(app.buttons["inlineAngle"])
        XCTAssertEqual(app.buttons["inlineAngle"].value as? String, "Angled")
        XCTAssertEqual(app.buttons["inlineSpeed"].value as? String, "Half speed")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        XCTAssertTrue((app.buttons["logSet"].value as? String)?.contains("2.5 lb") == true)
        capture("TricepsDip")
        tap(app.buttons["logSet"])
        XCTAssertTrue(app.buttons["skipRest"].exists)
        app.terminate()
        app.launch()
        XCTAssertTrue(demo.waitForExistence(timeout: 10))
        tap(app.buttons["Undo last set"])
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        XCTAssertTrue((app.buttons["logSet"].value as? String)?.contains("2.5 lb") == true)
    }

    func testSetupHealthCheckAndJournalFocusDriveNextDayWithoutOverridingManualChoice() {
        let app = launch()
        app.openGymChoices(days: 4)
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["setup.next"])
        tap(app.buttons["setup.next"])
        let action = app.buttons["setup.healthAction"]
        XCTAssertTrue(action.waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["setup.healthStatus"].label.contains("Import is off"))
        tap(action)
        let status = app.staticTexts["setup.healthStatus"]
        XCTAssertTrue(status.wait(for: \.label, toEqual: "3 workouts visible · Read only", timeout: 6))
        tap(action)
        XCTAssertEqual(status.label, "3 workouts visible · Read only")
        capture("WorkoutAccess")
        tap(app.buttons["setup.classifyStrength"])
        tap(app.buttons["review.focus.Pull"])
        tap(app.buttons["review.save"])
        let rotation = app.descendants(matching: .any)["setup.rotation"].firstMatch
        XCTAssertTrue(rotation.waitForExistence(timeout: 6))
        XCTAssertTrue(rotation.label.contains("Legs"), rotation.label)
        XCTAssertTrue(app.buttons["setup.lift.squat"].exists)
        capture("SetupAfterPull")
        tap(app.buttons["setup.next"])
        XCTAssertTrue(app.buttons["split.Legs"].isSelected)
        func classify(_ focus: String, next: String) {
            tap(app.buttons["Journal"])
            tap(app.buttons["healthHistory.0"])
            tap(app.buttons["review.open"])
            tap(app.buttons["review.focus." + focus])
            tap(app.buttons["review.save"])
            let reason = app.descendants(matching: .any)["review.nextDay"].firstMatch
            XCTAssertTrue(reason.waitForExistence(timeout: 6))
            XCTAssertTrue(reason.label.contains(next), reason.label)
            tap(app.buttons["Done"])
            tap(app.buttons["Today"])
        }
        classify("Push", next: "Pull")
        XCTAssertTrue(app.buttons["split.Pull"].isSelected)
        let explanation = app.descendants(matching: .any)["today.rotation"].firstMatch
        XCTAssertTrue(explanation.label.contains("Push") && explanation.label.contains("Pull"))
        capture("NextAfterPush")
        tap(app.buttons["openRoutines"])
        XCTAssertTrue(app.buttons["routineDay.Pull"].label.contains("Up next"))
        tap(app.buttons["routineDay.Pull"])
        app.terminate()
        app.launch()
        XCTAssertTrue(explanation.waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["split.Pull"].isSelected)
        tap(app.buttons["split.Push"])
        classify("Pull", next: "Legs")
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        XCTAssertTrue(explanation.label.contains("Legs"))
        app.revealPlanAction("sessionMode")
        tap(app.buttons["sessionMode"])
        tap(app.buttons["Standard"])
        XCTAssertTrue(app.buttons["split.Legs"].isSelected)
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        toggle(app, "healthRecovery")
        tap(app.buttons["closeHealth"])
        tap(app.buttons["Today"])
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        XCTAssertFalse(explanation.exists)
    }

    func testPickExactDumbbellsAndChangeProfiles() {
        let app = launch()
        app.openGymChoices()
        tap(app.buttons["setup.custom"])
        tap(app.buttons["kg"])
        toggle(app, "Dumbbells")
        toggle(app, "Kettlebells")
        capture("ChooseEquipment")
        tap(app.buttons["inventory.dumbbells"])
        tap(app.buttons["Exact weights"])
        let field = app.textFields["inventoryWeight"]
        tap(field)
        for amount in ["5", "12", "18"] {
            field.typeText(amount)
            tap(app.buttons["addInventoryWeight"])
        }
        capture("ExactWeights")
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
        app.finishSetupFromGym()
        tap(app.buttons["start"])
        XCTAssertTrue(app.staticTexts["5 · 12 · 18 kg"].firstMatch.waitForExistence(timeout: 5))
        tap(app.buttons["Cancel"])
        app.revealPlanAction("editEquipment")
        tap(app.buttons["editEquipment"])
        tap(app.buttons["inventory.dumbbells"])
        XCTAssertTrue(app.buttons["Remove 12 kg"].exists)
        tap(app.buttons["Just one"])
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
        XCTAssertTrue(app.buttons["exercise.tricepsExtension"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["exercise.kettlebellPress"].exists)
        XCTAssertFalse(app.buttons["exercise.floorPress"].exists)
        app.terminate()
        app.launch()
        app.revealPlanAction("editEquipment")
        tap(app.buttons["editEquipment"])
        XCTAssertTrue(app.buttons["inventory.dumbbells"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.buttons["inventory.dumbbells"].value as? String, "5–18 kg")
        tap(app.buttons["Cancel"])
        tap(app.buttons["gym"])
        tap(app.buttons["Full gym"])
        XCTAssertTrue(app.buttons["exercise.benchPress"].waitForExistence(timeout: 5))
    }

    func testMachineSelectionStartsWithItsOwnOfflineDemo() {
        let app = launch()
        app.openGymChoices()
        tap(app.buttons["setup.custom"])
        let chestPress = app.switches["Chest press"]
        for _ in 0..<4 {
            if chestPress.isHittable { break }
            app.swipeUp()
        }
        toggle(app, "Chest press")
        capture("IndividualMachines")
        tap(app.buttons["inventory.chestPressMachine"])
        tap(app.buttons["Exact weights"])
        let field = app.textFields["inventoryWeight"]
        tap(field)
        field.typeText("20")
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
        app.finishSetupFromGym()
        XCTAssertTrue(app.buttons["exercise.machineChestPress"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["exercise.benchPress"].exists)
        tap(app.buttons["start"])
        tap(app.buttons["reviewWeights"])
        tap(app.buttons["start"])
        let play = app.buttons["inlinePlay"]
        XCTAssertTrue(play.waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["previewActive"].label, "Expand Machine chest press")
        XCTAssertEqual(app.buttons["logSet"].value as? String, "20 lb × 10")
        tap(play)
        capture("ActiveMachine")
        tap(app.buttons["inlineAngle"])
        XCTAssertEqual(app.buttons["inlineAngle"].value as? String, "Side")
        XCTAssertEqual(app.buttons["inlinePlay"].label, "Play demo")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        XCTAssertFalse(app.buttons["increase.weight"].isEnabled)
        capture("MachineSide")
    }

    func testActiveDemoFollowsSetsUndoAndFullScreen() {
        let app = launch()
        app.finishSetup("Bodyweight")
        tap(app.buttons["start"])
        let playback = app.buttons["inlinePlay"]
        XCTAssertTrue(playback.waitForExistence(timeout: 8))
        XCTAssertTrue(playback.isHittable)
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        XCTAssertEqual(playback.label, "Pause demo")
        capture("ActivePushUp")
        tap(playback)
        XCTAssertEqual(playback.label, "Play demo")
        tap(app.buttons["inlineSpeed"])
        XCTAssertEqual(app.buttons["inlineSpeed"].value as? String, "Half speed")
        let angle = app.buttons["inlineAngle"]
        let before = angle.value as? String
        tap(angle)
        XCTAssertNotEqual(before, angle.value as? String)
        for _ in 0..<3 { tap(app.buttons["logSet"]) }
        XCTAssertTrue(app.buttons["previewActive"].wait(for: \.label, toEqual: "Expand Prone pull-down", timeout: 6))
        XCTAssertEqual(playback.label, "Play demo")
        XCTAssertTrue(app.buttons["skipRest"].exists)
        capture("ActivePullDown")
        tap(app.buttons["previewActive"])
        XCTAssertTrue(app.staticTexts["previewTitle"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Prone pull-down")
        tap(app.buttons["closePreview"])
        tap(app.buttons["Undo last set"])
        XCTAssertTrue(app.buttons["previewActive"].wait(for: \.label, toEqual: "Expand Push-up", timeout: 6))
        XCTAssertEqual(playback.label, "Play demo")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        tap(playback)
        XCTAssertEqual(playback.label, "Pause demo")
    }

    private func value(_ app: XCUIApplication, _ id: String) -> String? {
        let item = app.descendants(matching: .any)[id].firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 6), id)
        return item.value as? String
    }

    private func enableImports(_ app: XCUIApplication, metrics: Bool = false) {
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        XCTAssertFalse(app.switches["healthSave"].exists)
        XCTAssertFalse(app.buttons["healthBoth"].exists)
        toggle(app, "healthImport")
        XCTAssertTrue(app.switches["healthRecovery"].waitForExistence(timeout: 5))
        if metrics { toggle(app, "healthMetrics") }
        tap(app.buttons["syncHealth"])
    }

    func testCoreTrainingImportFeedsCoreAndRespectsRecoveryOptOut() throws {
        let app = launch(health: "fixture-core")
        app.finishSetup("Bodyweight")
        enableImports(app)
        tap(app.buttons["closeHealth"])
        tap(app.buttons["Muscles"])
        tap(app.descendants(matching: .any)["sortMuscles"].firstMatch)
        tap(app.buttons["Most recent"])
        let core = app.buttons["muscle.Core"]
        XCTAssertTrue(core.waitForExistence(timeout: 6))
        let estimate = try XCTUnwrap(core.value as? String)
        XCTAssertTrue(estimate.contains("82%"), estimate)
        XCTAssertTrue((app.buttons["muscle.Back"].value as? String)?.contains("No estimate") == true)
        capture("Core-import")
        tap(core)
        XCTAssertTrue(app.staticTexts["Core training"].waitForExistence(timeout: 6))
        tap(app.buttons["Done"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        toggle(app, "healthRecovery")
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 6))
        tap(app.buttons["Muscles"])
        XCTAssertTrue(core.waitForExistence(timeout: 6))
        XCTAssertTrue((core.value as? String)?.contains("No estimate") == true)
        XCTAssertFalse(app.staticTexts["healthRecoveryNote"].exists)
    }

    func testFitnessStrengthReviewPersistsAndFeedsMuscles() throws {
        let app = launch()
        app.finishSetup("Bodyweight")
        enableImports(app, metrics: true)
        capture("HealthChoices")
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["healthHistory.1"].exists)
        capture("HealthJourney")
        tap(app.buttons["healthHistory.0"])
        XCTAssertEqual(value(app, "healthSource"), "Test Watch")
        XCTAssertEqual(value(app, "healthAverageHR"), "132 bpm")
        XCTAssertEqual(value(app, "healthMaximumHR"), "165 bpm")
        XCTAssertEqual(value(app, "healthEffort"), "7/10")
        capture("ImportedStrength")
        tap(app.buttons["review.open"])
        XCTAssertFalse(app.buttons["review.save"].isEnabled)
        tap(app.buttons["review.focus.Push"])
        tap(app.buttons["review.effort.8"])
        tap(app.buttons["review.feeling.Chest.sore"])
        tap(app.buttons["review.feeling.Triceps.fine"])
        capture("ClassifyPush")
        let notes = app.descendants(matching: .any)["review.notes"].firstMatch
        tap(notes)
        notes.typeText("Incline and dips")
        tap(app.buttons["review.save"])
        let summary = app.descendants(matching: .any)["review.summary"].firstMatch
        XCTAssertTrue(summary.waitForExistence(timeout: 6))
        for text in ["Push", "8/10", "Chest", "Triceps", "Incline and dips"] {
            XCTAssertTrue(summary.label.contains(text), summary.label)
        }
        XCTAssertEqual(value(app, "healthEffort"), "7/10")
        capture("ReviewedStrength")
        tap(app.buttons["Done"])
        tap(app.buttons["Muscles"])
        XCTAssertTrue(app.staticTexts["healthRecoveryNote"].waitForExistence(timeout: 6))
        let chest = app.buttons["muscle.Chest"]
        XCTAssertTrue((chest.value as? String)?.contains("Sore") == true)
        XCTAssertTrue((app.buttons["muscle.Triceps"].value as? String)?.contains("Fine") == true)
        capture("MuscleFeedback")
        tap(chest)
        XCTAssertEqual(value(app, "muscle.feeling"), "Sore")
        app.terminate()
        app.launch()
        tap(app.buttons["Journal"])
        tap(app.buttons["Search journal"])
        let field = app.textFields["journalSearch"]
        tap(field)
        field.typeText("incline")
        tap(app.buttons["healthHistory.0"])
        XCTAssertTrue(summary.waitForExistence(timeout: 6))
        XCTAssertTrue(summary.label.contains("Push"))
        tap(app.buttons["review.open"])
        XCTAssertTrue(app.buttons["review.focus.Push"].isSelected)
        XCTAssertTrue(app.buttons["review.effort.8"].isSelected)
        tap(app.buttons["review.focus.Pull"])
        tap(app.buttons["review.save"])
        XCTAssertTrue(summary.waitForExistence(timeout: 6))
        XCTAssertTrue(summary.label.contains("Pull"), summary.label)
        tap(app.buttons["review.open"])
        tap(app.buttons["review.clear"])
        tap(app.buttons["review.save"])
        XCTAssertTrue(summary.waitForNonExistence(timeout: 6))
        tap(app.buttons["Done"])
        tap(app.buttons["Close search"])
        tap(app.buttons["Muscles"])
        XCTAssertFalse((chest.value as? String)?.contains("Sore") == true)
    }

    func testReadOnlyHistoryLocalReviewAndRecoveryOptOut() {
        let app = launch()
        app.finishSetup("Bodyweight")
        enableImports(app)
        toggle(app, "healthRecovery")
        tap(app.buttons["closeHealth"])
        tap(app.buttons["healthHistory.0"])
        XCTAssertFalse(app.descendants(matching: .any)["healthAverageHR"].firstMatch.exists)
        tap(app.buttons["review.open"])
        tap(app.buttons["review.focus.custom"])
        tap(app.buttons["review.muscle.Back"])
        tap(app.buttons["review.feeling.Back.sore"])
        tap(app.buttons["review.save"])
        tap(app.buttons["Done"])
        tap(app.buttons["Muscles"])
        XCTAssertFalse(app.staticTexts["healthRecoveryNote"].exists)
        XCTAssertFalse((app.buttons["muscle.Back"].value as? String)?.contains("Sore") == true)
        tap(app.buttons["Week"])
        XCTAssertTrue(app.staticTexts["0 of 36 sets"].waitForExistence(timeout: 5))
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        XCTAssertTrue(app.staticTexts["fitnessReminder"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        tap(app.buttons["logSet"])
        XCTAssertFalse(app.staticTexts["fitnessReminder"].exists)
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertFalse(app.staticTexts["healthDelivered"].exists)
        tap(app.buttons["review.open"])
        tap(app.buttons["review.effort.6"])
        tap(app.buttons["review.feeling.Chest.sore"])
        tap(app.buttons["review.save"])
        let summary = app.descendants(matching: .any)["review.summary"].firstMatch
        XCTAssertTrue(summary.waitForExistence(timeout: 6))
        XCTAssertTrue(summary.label.contains("6/10"))
        tap(app.buttons["Done"])
        capture("CombinedJournal")
        tap(app.buttons["appleHealth"])
        toggle(app, "healthReminder")
        toggle(app, "healthImport")
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["healthHistory.1"].exists)
        tap(app.buttons["Week"])
        XCTAssertTrue(app.staticTexts["1 of 36 sets"].waitForExistence(timeout: 5))
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.staticTexts["fitnessReminder"].exists)
    }

    func testImportedReviewAccessibilityAndCancel() throws {
        let app = launch()
        app.finishSetup("Bodyweight")
        enableImports(app)
        tap(app.buttons["closeHealth"])
        tap(app.buttons["healthHistory.0"])
        tap(app.buttons["review.open"])
        tap(app.buttons["review.focus.Legs"])
        tap(app.buttons["review.effort.7"])
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped])
        tap(app.buttons["review.cancel"])
        XCTAssertFalse(app.descendants(matching: .any)["review.summary"].firstMatch.exists)
    }
}
