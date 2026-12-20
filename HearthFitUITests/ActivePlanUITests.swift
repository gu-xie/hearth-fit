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
        tap(app.buttons["trainingMethod"])
        tap(app.buttons["method.fullBody"])
        tap(app.buttons["setup.Bodyweight"])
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

        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 8),
                      "Expected saved session in Journal at history.0")
    }

    func testActivePlanWeightedAddConfirmation() {
        let app = launch()

        // Launch on Full gym (Push day by default), confirm starting weights if prompted, start workout.
        tap(app.buttons["setup.Full gym"])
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
}
