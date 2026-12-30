import XCTest

@MainActor
final class ActivePlanUITests: XCTestCase {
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

    private func scrollTo(_ element: XCUIElement, in container: XCUIElement, maxSwipes: Int = 5) {
        for _ in 0..<maxSwipes {
            if element.exists && element.isHittable { return }
            container.swipeUp()
        }
    }

    func testActivePlanSupersetReorderAddRemoveAndUndo() {
        let app = launch()

        // 1. Launch on Bodyweight (Full body) and start workout.
        app.finishSetup("Bodyweight")
        tap(app.buttons["start"])

        // 2. Open Plan sheet, read ordered unstarted lifts, and pair the first two as a superset.
        tap(app.buttons["activePlanEditor"])
        let closePlan = app.buttons["closeActivePlan"]
        XCTAssertTrue(closePlan.waitForExistence(timeout: 8), "Expected ActivePlanSheet with closeActivePlan")

        let removeQuery = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'removeLift.'"))
        XCTAssertTrue(removeQuery.firstMatch.waitForExistence(timeout: 6), "Expected removable lifts in ActivePlanSheet")
        let orderedLifts = removeQuery.allElementsBoundByIndex
            .sorted { $0.frame.minY < $1.frame.minY }
            .map { $0.identifier.replacingOccurrences(of: "removeLift.", with: "") }
        XCTAssertGreaterThanOrEqual(orderedLifts.count, 4, "Expected at least 4 bodyweight Full body lifts, got \(orderedLifts)")

        let liftA = orderedLifts[0]
        let liftB = orderedLifts[1]
        let liftC = orderedLifts[2]
        let liftD = orderedLifts[3]

        let pairAB = app.buttons["toggleSuperset.\(liftA)"]
        tap(pairAB)
        XCTAssertTrue(pairAB.label.localizedCaseInsensitiveContains("Unpair"),
                      "Expected toggleSuperset.\(liftA) to show paired state, got '\(pairAB.label)'")
        tap(closePlan)

        // 3. Verify round-by-round superset interleaving and Undo stepping back cleanly.
        let badge = app.descendants(matching: .any)["supersetRoundBadge"].firstMatch
        XCTAssertTrue(badge.waitForExistence(timeout: 6), "Expected supersetRoundBadge for paired working sets")
        XCTAssertTrue(badge.label.contains("Superset · Round 1"),
                      "Expected Round 1 badge, got '\(badge.label)'")
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.\(liftA)"].firstMatch.waitForExistence(timeout: 6),
                      "Expected active lift A (\(liftA)) before set 1")

        // Log set 1 (Lift A) -> switches to Lift B, still Round 1.
        tap(app.buttons["logSet"])
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.\(liftB)"].firstMatch.waitForExistence(timeout: 6),
                      "Expected active lift to switch to B (\(liftB)) after logging A1")
        XCTAssertTrue(badge.waitForExistence(timeout: 4))
        XCTAssertTrue(badge.label.contains("Round 1"),
                      "Expected Round 1 badge on B1, got '\(badge.label)'")

        // Log set 2 (Lift B) -> switches back to Lift A, now Round 2.
        tap(app.buttons["logSet"])
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.\(liftA)"].firstMatch.waitForExistence(timeout: 6),
                      "Expected active lift to switch back to A (\(liftA)) after logging B1")
        XCTAssertTrue(badge.waitForExistence(timeout: 4))
        XCTAssertTrue(badge.label.contains("Round 2"),
                      "Expected Round 2 badge on A2, got '\(badge.label)'")

        // Undo last set (B1) -> steps cleanly back to Lift B, Round 1.
        tap(app.buttons["Undo last set"])
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.\(liftB)"].firstMatch.waitForExistence(timeout: 6),
                      "Expected Undo to step back to lift B (\(liftB))")
        XCTAssertTrue(badge.waitForExistence(timeout: 4))
        XCTAssertTrue(badge.label.contains("Round 1"),
                      "Expected Round 1 badge after undoing B1, got '\(badge.label)'")

        // 4. Reopen Plan sheet: reorder remaining unstarted lifts, remove one, add an eligible lift.
        tap(app.buttons["activePlanEditor"])
        XCTAssertTrue(closePlan.waitForExistence(timeout: 8))

        let moveCDown = app.buttons["moveLiftDown.\(liftC)"]
        scrollTo(moveCDown, in: app)
        tap(moveCDown)

        let moveCUp = app.buttons["moveLiftUp.\(liftC)"]
        scrollTo(moveCUp, in: app)
        XCTAssertTrue(moveCUp.waitForExistence(timeout: 4) && moveCUp.isEnabled,
                      "Expected moveLiftUp.\(liftC) enabled after moving down")

        // Verify liftD is now positioned above liftC.
        let removeC = app.buttons["removeLift.\(liftC)"]
        let removeD = app.buttons["removeLift.\(liftD)"]
        if removeC.exists && removeD.exists {
            XCTAssertLessThan(removeD.frame.minY, removeC.frame.minY,
                              "Expected \(liftD) to sit above \(liftC) after reordering")
        }

        // Remove liftC after confirming moveLiftUp moves it back above liftD.
        tap(moveCUp)
        if removeC.exists && removeD.exists {
            XCTAssertLessThan(removeC.frame.minY, removeD.frame.minY,
                              "Expected \(liftC) back above \(liftD) after moveLiftUp")
        }

        scrollTo(removeC, in: app)
        tap(removeC)
        XCTAssertTrue(removeC.waitForNonExistence(timeout: 5), "Expected \(liftC) removed from active plan")

        // Add an eligible bodyweight lift.
        let addButton = app.buttons["addActiveLift"]
        scrollTo(addButton, in: app)
        tap(addButton)

        let pickQuery = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'pickActiveLift.'"))
        let firstAddition = pickQuery.firstMatch
        XCTAssertTrue(firstAddition.waitForExistence(timeout: 6), "Expected at least one eligible bodyweight lift to add")
        let addedRaw = firstAddition.identifier.replacingOccurrences(of: "pickActiveLift.", with: "")
        firstAddition.tap()

        // Confirm the sheet dismissed and the new lift appears in ActivePlanSheet.
        let addedRowRemove = app.buttons["removeLift.\(addedRaw)"]
        scrollTo(addedRowRemove, in: app, maxSwipes: 6)
        XCTAssertTrue(addedRowRemove.waitForExistence(timeout: 6),
                      "Expected newly added lift (\(addedRaw)) in ActivePlanSheet")

        // Close plan sheet, end & save workout, verify Journal shows the saved session.
        tap(closePlan)
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])

        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 8),
                      "Expected saved session in Journal at history.0")
    }

    func testActivePlanWeightedAddConfirmation() {
        let app = launch()

        // Launch on Full gym (Push day by default), confirm starting weights if prompted, start workout.
        app.finishSetup("Full gym")
        tap(app.buttons["start"])
        if app.buttons["reviewWeights"].waitForExistence(timeout: 4) {
            tap(app.buttons["reviewWeights"])
            tap(app.buttons["start"])
        }

        let planButton = app.buttons["activePlanEditor"]
        tap(planButton)
        let closePlan = app.buttons["closeActivePlan"]
        XCTAssertTrue(closePlan.waitForExistence(timeout: 8), "Expected ActivePlanSheet with closeActivePlan")

        // Add an eligible weighted lift (Back squat is guaranteed weighted and off the Push day plan).
        let addButton = app.buttons["addActiveLift"]
        scrollTo(addButton, in: app, maxSwipes: 6)
        tap(addButton)

        let searchField = app.searchFields.firstMatch
        XCTAssertTrue(searchField.waitForExistence(timeout: 6), "Expected searchable field in AddActiveLiftSheet")
        searchField.tap()
        searchField.typeText("Back squat")

        let pickSquat = app.buttons["pickActiveLift.backSquat"]
        tap(pickSquat)

        // Confirm starting weight in ConfirmActiveLiftLoadSheet.
        let confirmAdd = app.buttons["confirmAddActiveLift"]
        XCTAssertTrue(confirmAdd.waitForExistence(timeout: 6), "Expected confirmAddActiveLift in ConfirmActiveLiftLoadSheet")
        confirmAdd.tap()

        // Both sheets should return to ActivePlanSheet with backSquat appended.
        let addedRowRemove = app.buttons["removeLift.backSquat"]
        scrollTo(addedRowRemove, in: app, maxSwipes: 8)
        XCTAssertTrue(addedRowRemove.waitForExistence(timeout: 6), "Expected backSquat in ActivePlanSheet after confirming load")

        tap(closePlan)
        XCTAssertTrue(planButton.waitForExistence(timeout: 6), "Expected return to ActiveWorkoutView after closing plan sheet")
    }

    func testSwapOnTodayActiveWorkoutAndPlanPreservesSetsRestPinsAndAutoplay() {
        let app = launch()
        app.finishSetup("Bodyweight", requireReview: false)

        // 1. Verify immediate pin/unpin redraw on Today and pin retention on draft swap.
        let holdPushUp = app.buttons["hold.pushUp"]
        XCTAssertTrue(holdPushUp.waitForExistence(timeout: 6))
        XCTAssertEqual(holdPushUp.label, "Hold Push-up")
        holdPushUp.tap()
        XCTAssertEqual(holdPushUp.label, "Release Push-up")
        holdPushUp.tap()
        XCTAssertEqual(holdPushUp.label, "Hold Push-up")
        holdPushUp.tap()
        XCTAssertEqual(holdPushUp.label, "Release Push-up")

        // 2. Tap visible Swap button on Today for Push-up and replace with Wall push-up.
        tap(app.buttons["today.swap.pushUp"])
        tap(app.buttons["replace.wallPushUp"])
        XCTAssertTrue(app.buttons["exercise.wallPushUp"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["exercise.pushUp"].exists)
        XCTAssertEqual(app.buttons["hold.wallPushUp"].label, "Release Wall push-up")

        // 3. Start workout, verify inline autoplay, log 1 set (starts rest timer), then tap active Swap.
        tap(app.buttons["start"])
        let inlinePlay = app.buttons["inlinePlay"]
        XCTAssertTrue(inlinePlay.wait(for: \.label, toEqual: "Pause demo", timeout: 6))
        tap(app.buttons["logSet"])
        XCTAssertTrue(app.otherElements["restingBanner"].waitForExistence(timeout: 6))
        let progress = app.staticTexts["sessionProgress"]
        XCTAssertTrue(progress.label.hasPrefix("1 of "))

        tap(app.buttons["active.swap"])
        let pickQuery = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'pickActiveLift.'"))
        let firstChoice = pickQuery.firstMatch
        XCTAssertTrue(firstChoice.waitForExistence(timeout: 6))
        let replacementRaw = firstChoice.identifier.replacingOccurrences(of: "pickActiveLift.", with: "")
        firstChoice.tap()

        // Completed set, rest timer, and inline autoplay must all survive the mid-lift swap.
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.\(replacementRaw)"].firstMatch.waitForExistence(timeout: 6))
        XCTAssertTrue(progress.label.hasPrefix("1 of "))
        XCTAssertTrue(app.otherElements["restingBanner"].exists)
        XCTAssertTrue(inlinePlay.wait(for: \.label, toEqual: "Pause demo", timeout: 6))

        // 4. Open Plan, verify upcoming Swap buttons exist, and swap an upcoming exercise.
        tap(app.buttons["activePlanEditor"])
        let closePlan = app.buttons["closeActivePlan"]
        XCTAssertTrue(closePlan.waitForExistence(timeout: 6))
        let swapReplacement = app.buttons["active.swap.\(replacementRaw)"]
        XCTAssertTrue(swapReplacement.waitForExistence(timeout: 6))
        let upcomingSwap = app.buttons["active.swap.squat"]
        scrollTo(upcomingSwap, in: app, maxSwipes: 6)
        tap(upcomingSwap)
        let pickLunge = app.buttons["pickActiveLift.lunge"]
        scrollTo(pickLunge, in: app, maxSwipes: 6)
        tap(pickLunge)
        let swappedUpcoming = app.buttons["active.swap.lunge"]
        scrollTo(swappedUpcoming, in: app, maxSwipes: 6)
        XCTAssertTrue(swappedUpcoming.waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["active.swap.squat"].exists)

        // 5. Pair the current unstarted lift with the next lift, close Plan, log 1 set, and verify started superset locks swap.
        let togglePair = app.buttons["toggleSuperset.\(replacementRaw)"]
        for _ in 0..<5 where !togglePair.exists || !togglePair.isHittable { app.swipeDown() }
        tap(togglePair)
        tap(closePlan)
        tap(app.buttons["logSet"])
        XCTAssertTrue(app.descendants(matching: .any)["supersetRoundBadge"].firstMatch.waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["active.swap"].exists)
        tap(app.buttons["activePlanEditor"])
        XCTAssertTrue(closePlan.waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["active.swap.\(replacementRaw)"].exists)
        tap(closePlan)
    }

    func testActiveSwapWeightedConfirmation() {
        let app = launch()
        app.finishSetup("Full gym", days: 3, requireReview: false)
        tap(app.buttons["start"])

        // Tap visible Swap next to Bench press and choose Dumbbell bench press (weighted -> confirmation required).
        tap(app.buttons["active.swap"])
        let pickDBBench = app.buttons["pickActiveLift.dumbbellBenchPress"]
        XCTAssertTrue(pickDBBench.waitForExistence(timeout: 6))
        pickDBBench.tap()

        let confirmSwap = app.buttons["confirmAddActiveLift"]
        XCTAssertTrue(confirmSwap.waitForExistence(timeout: 6))
        XCTAssertEqual(confirmSwap.label, "Swap")
        confirmSwap.tap()

        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.dumbbellBenchPress"].firstMatch.waitForExistence(timeout: 6))
    }
}
