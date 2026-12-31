import XCTest

@MainActor
final class WorkoutUITests: XCTestCase {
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

    private func method(_ id: String, in app: XCUIApplication) {
        app.revealPlanAction("trainingMethod")
        tap(app.buttons["trainingMethod"])
        tap(app.buttons["method.\(id)"])
    }

    private func weight(_ amount: String, for lift: String, in app: XCUIApplication) {
        let clear = app.buttons["clearWeight.\(lift)"]
        let field = app.textFields["weight.\(lift)"]
        if !clear.exists && !field.exists { app.swipeUp() }
        if clear.exists { tap(clear) } else { tap(field) }
        field.typeText(amount)
        if app.keyboards.firstMatch.exists {
            tap(app.buttons["doneEditingWeights"])
            XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5))
        }
    }

    func testFiveTabsAreOneTapAway() {
        let app = launch()
        app.finishSetup("Full gym", requireReview: false)
        let wide = app.otherElements["wideTabs"]
        let native = app.tabBars.firstMatch.exists ? app.tabBars.buttons : app.toolbars.buttons
        let tabs = wide.exists ? wide.buttons : native
        let frame = app.workoutTabFrame
        if wide.exists {
            XCTAssertGreaterThan(frame.width, frame.height)
        } else if !app.tabBars.firstMatch.exists {
            XCTAssertGreaterThan(frame.height, frame.width)
        }
        let titles = ["Today", "Week", "Muscles", "Journal", "Health"]
        for destination in titles.dropFirst() + ["Today"] {
            for title in titles {
                XCTAssertTrue(tabs[title].isHittable, "Missing tab: \(title)")
            }
            let button = tabs[destination]
            button.tap()
            XCTAssertTrue(button.wait(for: \.isSelected, toEqual: true, timeout: 3))
        }
    }

    func testReviewAndReuseWorkoutWithLessTimeAndDifferentEquipment() {
        let app = launch()
        app.openSetupProfile()
        tap(app.buttons["setup.experience.Training regularly"])
        app.finishSetup("Full gym", days: 3, requireReview: false)
        let bench = app.buttons["exercise.benchPress"]
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        let rows = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'"))
        XCTAssertEqual(rows.count, 5)
        XCTAssertLessThan(rows.element(boundBy: 4).frame.maxY, app.buttons["start"].frame.minY)
        capture("Today")
        tap(bench)
        XCTAssertTrue(app.buttons["swapExercise"].waitForExistence(timeout: 4))
        capture("Bench demo")
        tap(app.buttons["Close"])
        tap(app.buttons["start"])
        for _ in 0..<4 { tap(app.buttons["logSet"]) }
        XCTAssertTrue(app.buttons["skipRest"].exists)
        capture("Rest console")
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        let sets = app.buttons["recapSets"]
        XCTAssertTrue(sets.waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Workout saved"].exists)
        let strength = app.descendants(matching: .any)["recapStrength"].firstMatch
        XCTAssertTrue(strength.label.contains("baseline"))
        XCTAssertFalse(strength.label.contains("pts"))
        capture("Workout saved")
        XCTAssertEqual(sets.label, "View all 4 sets")
        tap(sets)
        XCTAssertTrue(app.descendants(matching: .any)["loggedSet.3"].firstMatch.waitForExistence(timeout: 4))
        tap(sets)
        let save = app.buttons["saveSummaryRoutine"]
        if !save.isHittable { app.swipeUp() }
        tap(save)
        tap(app.buttons["routineSaveConfirm"])
        tap(app.buttons["dismissWorkoutSummary"])
        app.openFullWorkoutIfOnDayRail()

        tap(app.buttons["openRoutines"])
        tap(app.buttons["routineRow.Push routine"])
        tap(app.buttons["applyRoutine"])
        let provenance = app.staticTexts["routineProvenance"]
        XCTAssertTrue(provenance.waitForExistence(timeout: 6))
        tap(app.buttons["duration"])
        tap(app.segmentedControls["draftDuration"].buttons["20 min"])
        capture("Time available")
        tap(app.buttons["applyDuration"])
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        XCTAssertTrue(provenance.exists)
        XCTAssertTrue(app.buttons["duration"].label.contains("20"))

        tap(app.buttons["gym"])
        tap(app.buttons["Home gym"])
        XCTAssertTrue(app.buttons["applyGymChange"].waitForExistence(timeout: 5))
        capture("Review gym change")
        tap(app.buttons["keepGym"])
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        tap(app.buttons["gym"])
        tap(app.buttons["Home gym"])
        let stepper = app.steppers["gymWeight.floorPress"]
        XCTAssertTrue(stepper.waitForExistence(timeout: 5))
        tap(stepper.buttons["gymWeight.floorPress-Increment"])
        tap(app.buttons["applyGymChange"])
        let floorPress = app.buttons["exercise.floorPress"]
        XCTAssertTrue(floorPress.waitForExistence(timeout: 5))
        XCTAssertTrue(floorPress.label.contains("20 lb each"), floorPress.label)
        XCTAssertTrue(provenance.exists)
        capture("Adapted routine")
        tap(app.buttons["gym"])
        tap(app.buttons["Full gym"])
        tap(app.buttons["applyGymChange"])
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        tap(app.buttons["returnToPlan"])
        tap(app.buttons["Use scheduled Pull"])
        XCTAssertTrue(app.buttons["split.Pull"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["split.Pull"].isSelected)
        XCTAssertTrue(app.buttons["duration"].label.contains("30"))
    }

    func testLogAndResume() {
        let app = launch()
        XCTAssertTrue(app.textFields["profile.name"].waitForExistence(timeout: 10))
        capture("Welcome")
        app.finishSetup("Bodyweight")
        method("pushPullLegs", in: app)
        tap(app.buttons["duration"])
        tap(app.buttons["20 min"])
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        capture("Plan")
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "1 of 12 sets")
        XCTAssertTrue(app.buttons["skipRest"].exists)
        capture("Rest")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts["sessionProgress"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "1 of 12 sets")
        tap(app.buttons["skipRest"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        app.openFullWorkoutIfOnDayRail()
        XCTAssertTrue(app.buttons["split.Pull"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["split.Pull"].isSelected)
        tap(app.buttons["Muscles"])
        XCTAssertTrue(app.staticTexts["Estimated recovery"].waitForExistence(timeout: 5))
        capture("Muscles")
        tap(app.buttons["Week"])
        XCTAssertTrue(app.staticTexts["1 of 36 sets"].waitForExistence(timeout: 5))
        capture("Week")
        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 5))
        capture("Journal")
        tap(app.buttons["history.0"])
        tap(app.buttons["useAgain"])
        XCTAssertTrue(app.buttons["returnToPlan"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Push · From journal"].exists)
        XCTAssertTrue(app.buttons["start"].isHittable)
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'")).count, 1)
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        XCTAssertTrue(app.buttons["split.Pull"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["split.Pull"].isSelected)
    }

    func testSearchJournalAndMatchAnEditedSet() {
        let app = launch()
        app.finishSetup("Bodyweight")
        method("pushPullLegs", in: app)
        tap(app.buttons["start"])
        tap(app.buttons["increase.reps"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 11")
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        tap(app.buttons["Journal"])
        tap(app.buttons["Search journal"])
        let field = app.textFields["journalSearch"]
        tap(field)
        field.typeText("push")
        XCTAssertTrue(app.buttons["history.0"].exists)
        field.typeText("zzz")
        XCTAssertFalse(app.buttons["history.0"].exists)
        tap(app.buttons["Close search"])
        tap(app.buttons["history.0"])
        tap(app.buttons["useAgain"])
        tap(app.buttons["start"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 11")
        tap(app.buttons["decrease.reps"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 10")
        capture("Match")
        XCTAssertTrue(app.buttons["matchPrevious"].waitForExistence(timeout: 3))
        tap(app.buttons["matchPrevious"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 11")
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "0 of 3 sets")
        tap(app.buttons["logSet"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 11")
        XCTAssertFalse(app.buttons["matchPrevious"].exists)
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertFalse(app.buttons["useAgain"].isEnabled)
    }

    func testHoldMixAndRelease() {
        let app = launch()
        app.finishSetup("Full gym")
        let pin = app.buttons["hold.benchPress"]
        let rows = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'"))
        let before = rows.allElementsBoundByIndex.map(\.identifier)
        tap(pin)
        tap(app.buttons["shuffle"])
        XCTAssertTrue(pin.label.hasPrefix("Release"))
        let after = rows.allElementsBoundByIndex.map(\.identifier)
        XCTAssertEqual(before.first, after.first)
        XCTAssertNotEqual(before, after)
        capture("Held")
        tap(app.buttons["undoLineupChange"])
        XCTAssertEqual(rows.allElementsBoundByIndex.map(\.identifier), before)
        XCTAssertTrue(pin.label.hasPrefix("Release"))
        tap(pin)
        XCTAssertTrue(pin.label.hasPrefix("Hold"))
    }

    func testWarmupRestClearsAndBothWheelsFitAboveLogSet() {
        #if compiler(>=6.4) && targetEnvironment(simulator)
        let hinge = XCUIDevice.shared.hinge
        let original = hinge?.angle
        defer { if let original { hinge?.angle = original } }
        hinge?.angle = 0
        #endif
        let app = launch()
        app.openSetupProfile()
        tap(app.buttons["setup.experience.Training regularly"])
        app.finishSetup("Full gym", days: 3, requireReview: false)
        tap(app.buttons["start"])
        let log = app.buttons["logSet"]
        tap(log)
        capture("WarmupRest")
        let timer = app.otherElements["restingBanner"]
        for id in ["inlinePlay", "inlineSpeed", "inlineAngle"] {
            let button = app.buttons[id]
            XCTAssertTrue(button.isHittable, id)
            XCTAssertLessThan(button.frame.maxY, timer.frame.minY, id)
        }
        let next = log.value as? String
        tap(app.buttons["decreaseRest"])
        XCTAssertTrue(app.buttons["skipRest"].waitForNonExistence(timeout: 18))
        XCTAssertFalse(app.staticTexts["restTime"].exists)
        XCTAssertFalse(app.buttons["dismissRest"].exists)
        XCTAssertEqual(log.value as? String, next)
        capture("ClosedReady")
        for id in ["decrease.weight", "increase.weight", "decrease.reps", "increase.reps", "editLastSet"] {
            let button = app.buttons[id]
            XCTAssertTrue(button.isHittable, id)
            XCTAssertLessThan(button.frame.maxY, log.frame.minY - 8, id)
        }
        tap(app.buttons["increase.reps"])
        XCTAssertNotEqual(log.value as? String, next)
    }

    func testRestExpiresDuringExpandedDemoWithoutChangingTheSet() {
        let app = launch()
        app.openSetupProfile()
        tap(app.buttons["setup.experience.Training regularly"])
        app.finishSetup("Full gym", days: 3, requireReview: false)
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        let next = app.buttons["logSet"].value as? String
        tap(app.buttons["previewActive"])
        let countdown = app.staticTexts["previewRest"]
        XCTAssertTrue(countdown.waitForExistence(timeout: 5))
        XCTAssertTrue(countdown.waitForNonExistence(timeout: 35))
        tap(app.buttons["closePreview"])
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["skipRest"].exists)
        XCTAssertFalse(app.staticTexts["restTime"].exists)
        XCTAssertEqual(app.buttons["logSet"].value as? String, next)
    }

    func testChooseWeightsAndLogTheRamp() {
        #if compiler(>=6.4) && targetEnvironment(simulator)
        let hinge = XCUIDevice.shared.hinge
        let original = hinge?.angle
        defer { if let original { hinge?.angle = original } }
        hinge?.angle = 0
        #endif
        let app = launch()
        app.finishSetup("Full gym")
        capture("InitialDraft")
        method("pushPullLegs", in: app)
        tap(app.buttons["duration"])
        tap(app.buttons["20 min"])
        tap(app.buttons["start"])
        weight("185", for: "benchPress", in: app)
        let apply = app.buttons["reviewWeights"]
        XCTAssertTrue(apply.wait(for: \.isEnabled, toEqual: true, timeout: 6))
        XCTAssertTrue(apply.wait(for: \.isHittable, toEqual: true, timeout: 6))
        tap(apply)
        XCTAssertTrue(apply.waitForNonExistence(timeout: 6))
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["start"].label, "Start workout")
        capture("BarbellPlan")
        tap(app.buttons["start"])
        XCTAssertTrue(app.buttons["editSet"].waitForExistence(timeout: 5))
        capture("Warmup")
        XCTAssertEqual(app.staticTexts["barChange"].label, "Start with the empty bar")
        tap(app.buttons["increase.weight"])
        XCTAssertEqual(app.staticTexts["barChange"].label, "Add 2.5 lb per side")
        tap(app.buttons["decrease.weight"])
        let plate = app.buttons["plate.4"]
        XCTAssertTrue(plate.waitForExistence(timeout: 6))
        if plate.frame.midY >= app.buttons["logSet"].frame.minY - 8 {
            app.swipeUp()
        }
        tap(plate)
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "0 of 10 sets")
        let steps = [
            ("65 lb × 6", "Add 10 lb per side"),
            ("95 lb × 4", "Swap 10 for 25 lb per side"),
            ("135 lb × 2", "Swap 25 for 45 lb per side"),
            ("165 lb × 5", "Add 10 + 5 lb per side"),
        ]
        for (index, step) in steps.enumerated() {
            tap(app.buttons["logSet"])
            tap(app.buttons["skipRest"])
            XCTAssertEqual(app.buttons["logSet"].value as? String, step.0)
            XCTAssertEqual(app.staticTexts["barChange"].label, step.1)
            if index < 3 { capture("Warmup\(index + 2)") }
        }
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "4 of 10 sets")
        capture("WorkingSet")
        tap(app.buttons["editSet"])
        tap(app.buttons["logEditedSet"])
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "5 of 10 sets")
        capture("WorkingRest")
        #if compiler(>=6.4) && targetEnvironment(simulator)
        if let hinge {
            for (angle, name) in [(CGFloat.pi, "BenchOpen"), (0, "BenchClosed")] {
                hinge.angle = angle
                // Wait for the display transition and check the layout itself.
                // The old controls can still be hittable while the hinge moves.
                XCTAssertTrue(app.windows.firstMatch.wait(for: \.wideLayout, toEqual: angle == .pi, timeout: 8))
                let firstPlate = app.buttons["plate.0"]
                XCTAssertTrue(firstPlate.waitForExistence(timeout: 8))
                // The demonstration is the leading column. The adjustment
                // controls and the diagram share the trailing column.
                let sideBySide = firstPlate.frame.minX > app.buttons["previewActive"].frame.maxX
                XCTAssertEqual(sideBySide, angle == .pi)
                XCTAssertTrue(app.buttons["logSet"].isHittable)
                XCTAssertEqual(app.buttons["logSet"].value as? String, "175 lb × 4")
                XCTAssertEqual(app.staticTexts["sessionProgress"].label, "5 of 10 sets")
                XCTAssertTrue(app.buttons["skipRest"].exists)
                capture(name)
            }
        }
        #endif
        XCTAssertEqual(app.staticTexts["barChange"].label, "Swap 5 for 10 lb per side")
        let decreaseWeight = app.buttons["decrease.weight"]
        let restingBanner = app.otherElements["restingBanner"]
        for _ in 0..<5 {
            if decreaseWeight.isHittable && (!restingBanner.exists || decreaseWeight.frame.maxY <= restingBanner.frame.minY) {
                break
            }
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.28))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.06))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        tap(decreaseWeight)
        XCTAssertEqual(app.staticTexts["barChange"].label, "Add 2.5 lb per side")
        tap(decreaseWeight)
        XCTAssertEqual(app.staticTexts["barChange"].label, "Keep the same weight")
        tap(app.buttons["Undo last set"])
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "4 of 10 sets")
        XCTAssertEqual(app.buttons["logSet"].value as? String, "165 lb × 5")
        tap(app.buttons["logSet"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "175 lb × 4")
        tap(app.buttons["logSet"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "185 lb × 3")
        capture("TopSet")
        tap(app.buttons["logSet"])
        XCTAssertEqual(app.buttons["logSet"].value as? String, "20 reps")
        XCTAssertFalse(app.staticTexts["barChange"].exists)
    }

    func testFinishLightDayAndKeepExclusion() {
        let app = launch()
        app.finishSetup("Bodyweight")
        tap(app.buttons["exercise.pushUp"])
        tap(app.buttons["preference.Exclude"])
        XCTAssertFalse(app.buttons["exercise.pushUp"].exists)
        tap(app.buttons["sessionMode"])
        tap(app.buttons["Light day"])
        tap(app.buttons["start"])
        for _ in 0..<8 { tap(app.buttons["logSet"]) }
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "8 of 8 sets")
        let reaction = app.buttons["rate.pikePushUp.Preferred"]
        XCTAssertTrue(reaction.waitForExistence(timeout: 5))
        let finishButton = app.buttons["finish"]
        for _ in 0..<6 where !reaction.isHittable || (finishButton.exists && reaction.frame.maxY > finishButton.frame.minY) {
            app.swipeUp()
        }
        tap(reaction)
        XCTAssertTrue(reaction.isSelected)
        capture("FinishRatings")
        tap(app.buttons["finish"])
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        app.revealPlanAction("trainingMethod")
        XCTAssertTrue(app.buttons["trainingMethod"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.buttons["trainingMethod"].value as? String, "Full body")
        XCTAssertFalse(app.buttons["exercise.pushUp"].exists)
        tap(app.buttons["shuffle"])
        XCTAssertFalse(app.buttons["exercise.pushUp"].exists)
        tap(app.buttons["Week"])
        // The fourth lift is a core finisher. Both of its sets are tracked
        // apart from the six credited to Push, Pull and Legs.
        XCTAssertTrue(app.staticTexts["6 of 36 sets"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["weekCoreTotal"].label, "2 Core sets tracked separately")
        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 5))
    }

    func testPreferenceNoteAndRestoringAnExcludedExercise() {
        let app = launch()
        app.finishSetup("Bodyweight")
        tap(app.buttons["exercise.pushUp"])
        let note = app.descendants(matching: .any)["preferenceNote"].firstMatch
        tap(note)
        note.typeText("Use a bench instead")
        tap(app.buttons["preference.Exclude"])
        XCTAssertFalse(app.buttons["exercise.pushUp"].exists)
        app.terminate()
        app.launch()
        app.openFullWorkoutIfOnDayRail()
        tap(app.buttons["settings"])
        tap(app.buttons["Exercise preferences"])
        tap(app.buttons["filterRatings"])
        tap(app.buttons["Excluded"])
        tap(app.buttons["preferenceEditor.pushUp"])
        XCTAssertTrue(note.waitForExistence(timeout: 5))
        XCTAssertEqual(note.value as? String, "Use a bench instead")
        tap(app.buttons["preference.Preferred"])
        tap(app.buttons["Done"])
        XCTAssertTrue(app.buttons["exercise.pushUp"].waitForExistence(timeout: 5))
    }

    func testCreateMetricGymAndSwitchToBodyweight() {
        let app = launch()
        app.finishSetup("Full gym")
        XCTAssertTrue(app.buttons["exercise.benchPress"].exists)
        tap(app.buttons["settings"])
        let addGym = app.buttons["Add gym"]
        for _ in 0..<4 where !addGym.exists || !addGym.isHittable { app.swipeUp() }
        tap(addGym)
        let name = app.textFields["Gym name"]
        tap(name)
        name.typeText("Hotel")
        tap(app.buttons["kg"])
        let equipment = app.switches["Dumbbells"]
        let toggle = equipment.switches.firstMatch
        tap(toggle.exists ? toggle : equipment)
        XCTAssertEqual(equipment.value as? String, "1")
        tap(app.buttons["saveGym"])
        tap(app.buttons["Done"])
        XCTAssertTrue(app.buttons["exercise.floorPress"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["exercise.benchPress"].exists)
        tap(app.buttons["start"])
        XCTAssertTrue(app.staticTexts["2.5–25 kg in 2.5 kg steps"].firstMatch.waitForExistence(timeout: 5))
        tap(app.buttons["Cancel"])
        tap(app.buttons["gym"])
        tap(app.buttons["Bodyweight"])
        XCTAssertTrue(app.buttons["exercise.pushUp"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["exercise.floorPress"].exists)
    }

    #if compiler(>=6.4) && targetEnvironment(simulator)
    func testDuoKeepsTheActiveSetAcrossDisplays() throws {
        guard let hinge = XCUIDevice.shared.hinge else { throw XCTSkip("Requires iPhone Duo") }
        let original = hinge.angle
        defer { hinge.angle = original }
        hinge.angle = 0
        let app = launch()
        app.finishSetup("Bodyweight")
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        let increaseReps = app.buttons["increase.reps"]
        let restingBanner = app.otherElements["restingBanner"]
        XCTAssertTrue(increaseReps.waitForExistence(timeout: 6))
        for _ in 0..<5 {
            if increaseReps.isHittable && (!restingBanner.exists || increaseReps.frame.maxY <= restingBanner.frame.minY) {
                break
            }
            // Drag strictly inside the visible ScrollView area above the half-page RestingCard.
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.28))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.06))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        tap(increaseReps)
        XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 11")
        let progress = app.staticTexts["sessionProgress"]
        XCTAssertEqual(progress.label, "1 of 18 sets")
        let folded = app.windows.firstMatch.frame.size
        for (angle, name) in [(CGFloat.pi, "Open"), (.pi / 2, "PartlyOpen"), (0, "Closed")] {
            hinge.angle = angle
            if angle == .pi || angle == 0 {
                XCTAssertTrue(app.windows.firstMatch.wait(for: \.wideLayout, toEqual: angle == .pi, timeout: 8))
            }
            XCTAssertTrue(progress.waitForExistence(timeout: 8))
            XCTAssertEqual(progress.label, "1 of 18 sets")
            if angle == .pi { XCTAssertNotEqual(app.windows.firstMatch.frame.size, folded) }
            XCTAssertTrue(app.buttons["logSet"].isHittable)
            XCTAssertEqual(app.buttons["logSet"].value as? String, "Bodyweight × 11")
            capture(name)
            tap(app.buttons["Week"])
            XCTAssertTrue(app.staticTexts["1 of 36 sets"].waitForExistence(timeout: 5))
            tap(app.buttons["Today"])
        }
        tap(app.buttons["logSet"])
        XCTAssertEqual(progress.label, "2 of 18 sets")
    }
    #endif
}

private extension XCUIElement {
    var wideLayout: Bool { frame.width >= 720 }
}
