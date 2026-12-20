import XCTest

@MainActor
final class RoutineUITests: XCTestCase {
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

    private func toggle(_ app: XCUIApplication, _ name: String) {
        let item = app.switches[name]
        XCTAssertTrue(item.waitForExistence(timeout: 8), name)
        let nested = item.switches.firstMatch
        tap(nested.exists ? nested : item)
    }

    private func visibleExerciseIDs(in app: XCUIApplication) -> [String] {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'exercise.'"))
            .allElementsBoundByIndex
            .map(\.identifier)
    }

    private func clearAndType(_ text: String, into field: XCUIElement, in app: XCUIApplication) {
        tap(field)
        // Place cursor at end or select all (works for both single-line and vertical-axis TextFields).
        if let current = field.value as? String, !current.isEmpty {
            field.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count + 8))
        }
        if let remaining = field.value as? String, !remaining.isEmpty, remaining != "Routine name" {
            field.doubleTap()
            let selectAll = app.menuItems["Select All"]
            if selectAll.waitForExistence(timeout: 2) { selectAll.tap() }
            field.typeText(XCUIKeyboardKey.delete.rawValue)
        }
        field.typeText(text)
    }

    private static func isVerifiedSystemAuditFalsePositive(
        _ issue: XCUIAccessibilityAuditIssue, allowSavePicker: Bool = false
    ) -> Bool {
        guard let element = issue.element else { return false }
        if issue.auditType == .contrast {
            // Only exempt the verified iOS 27 Liquid Glass bezel false-positive on standard toolbar pills
            // (verified 5.81:1 actual text contrast: rgb(9,100,187) on rgb(252,253,254)).
            let allowedIDs: Set<String> = ["closeRoutines", "cancelAdaptRoutine", "routineSaveCancel", "routineSaveConfirm"]
            let allowedLabels: Set<String> = ["Done", "Cancel", "Save"]
            return allowedIDs.contains(element.identifier) && allowedLabels.contains(element.label)
        }
        if allowSavePicker && issue.auditType == .textClipped {
            // Native SwiftUI Form menu Picker value label ("Adapt to gym") in SaveRoutineSheet only.
            return element.label == "Adapt to gym"
        }
        return false
    }

    func testSaveAndAdaptRoutineAcrossGymsKeepsOriginalIntact() {
        let app = launch()
        // 1. Setup Full gym with Push / Pull / Legs so we can verify rotation preservation.
        tap(app.buttons["trainingMethod"])
        tap(app.buttons["method.pushPullLegs"])
        tap(app.buttons["setup.Full gym"])
        XCTAssertTrue(app.buttons["split.Push"].waitForExistence(timeout: 6))
        let originalLineup = visibleExerciseIDs(in: app)
        XCTAssertFalse(originalLineup.isEmpty, "Expected Full gym Push lineup")

        // Confirm proposed weights on Full gym so the saved routine has confirmed weights
        // (under H3, unreviewed saves intentionally require review on reload).
        // Note: Today's primary CTA ("Review weights" / "Start workout") has ID "start",
        // and the Review weights sheet's "Apply" button has ID "reviewWeights".
        tap(app.buttons["start"])
        if app.buttons["reviewWeights"].waitForExistence(timeout: 3) {
            tap(app.buttons["reviewWeights"])
        }

        // Save the Push lineup as "Home Push".
        let saveButton = app.buttons["saveRoutine"]
        for _ in 0..<4 {
            if saveButton.exists && saveButton.isHittable { break }
            app.swipeUp()
        }
        tap(saveButton)
        let nameField = app.textFields["routineNameField"]
        clearAndType("Home Push", into: nameField, in: app)
        let benchPin = app.switches["routinePin.benchPress"]
        if benchPin.waitForExistence(timeout: 2) {
            let nested = benchPin.switches.firstMatch
            (nested.exists ? nested : benchPin).tap()
        }
        tap(app.buttons["routineSaveConfirm"])

        // 2. Create a single-dumbbell Home gym so barbell bench press is unavailable.
        let gymMenu = app.buttons["gym"]
        for _ in 0..<4 {
            if gymMenu.exists && gymMenu.isHittable { break }
            app.swipeDown()
        }
        tap(gymMenu)
        tap(app.buttons["Add gym"])
        let gymName = app.textFields["Gym name"]
        tap(gymName)
        gymName.typeText("Home DB")
        toggle(app, "Dumbbells")
        tap(app.buttons["inventory.dumbbells"])
        tap(app.buttons["Just one"])
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])

        // Capture exact Today lineup on Home DB before opening RoutinesView.
        XCTAssertTrue(app.buttons["openRoutines"].waitForExistence(timeout: 6))
        let homeDBBeforeCancel = visibleExerciseIDs(in: app)
        XCTAssertFalse(homeDBBeforeCancel.isEmpty, "Expected Home DB baseline lineup")

        // 3. Open saved routine on Home DB and inspect adaptation explanations before applying.
        tap(app.buttons["openRoutines"])
        tap(app.buttons["routineRow.Home Push"])
        XCTAssertTrue(app.descendants(matching: .any)["routineOriginalIntactNote"].firstMatch.waitForExistence(timeout: 6))
        XCTAssertTrue(app.descendants(matching: .any)["routineAdaptSummary"].firstMatch.waitForExistence(timeout: 6))
        let reasons = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'adaptReason.'"))
        XCTAssertGreaterThan(reasons.count, 0, "Expected explicit adaptation reason before applying")

        // 4. Cancel preview and confirm exact Today lineup is unchanged (no provenance banner).
        tap(app.buttons["cancelAdaptRoutine"])
        tap(app.buttons["closeRoutines"])
        XCTAssertFalse(app.descendants(matching: .any)["routineProvenance"].firstMatch.exists)
        XCTAssertEqual(visibleExerciseIDs(in: app), homeDBBeforeCancel, "Canceling adaptation must leave Today's lineup untouched")

        // 5. Reopen, toggle "Keep saved" -> "Adapt to gym", then apply to Today.
        tap(app.buttons["openRoutines"])
        tap(app.buttons["routineRow.Home Push"])
        let picker = app.segmentedControls["routineModePicker"]
        XCTAssertTrue(picker.waitForExistence(timeout: 6))
        picker.buttons["Keep saved"].tap()
        picker.buttons["Adapt to gym"].tap()
        tap(app.buttons["applyRoutine"])
        let provenance = app.descendants(matching: .any)["routineProvenance"].firstMatch
        XCTAssertTrue(provenance.waitForExistence(timeout: 6))
        XCTAssertTrue(provenance.label.contains("Home Push"))

        // 6. Explicitly confirm weights if review is required before starting.
        tap(app.buttons["start"])
        if app.buttons["reviewWeights"].waitForExistence(timeout: 3) {
            tap(app.buttons["reviewWeights"])
            tap(app.buttons["start"])
        }
        if app.buttons["skipWarmup"].exists { tap(app.buttons["skipWarmup"]) }
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])

        // Require trainingOrder to exist and assert Push is the leading (first) scheduled day.
        tap(app.buttons["Week"])
        let order = app.descendants(matching: .any)["trainingOrder"].firstMatch
        XCTAssertTrue(order.waitForExistence(timeout: 6), "Expected trainingOrder on Week")
        XCTAssertTrue(order.label.hasPrefix("Training order. Push"), "Expected Push first in rotation, got \(order.label)")

        // 7. Verify Journal's completed session exposes "Save routine".
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertTrue(app.buttons["saveJournalRoutine"].waitForExistence(timeout: 6))
        tap(app.buttons["Done"])

        // 8. Switch back to Full gym and verify the original saved routine is still intact with zero swaps.
        tap(app.buttons["Today"])
        tap(app.buttons["gym"])
        tap(app.buttons["Full gym"])
        tap(app.buttons["openRoutines"])
        tap(app.buttons["routineRow.Home Push"])
        let intactSummary = app.descendants(matching: .any)["routineAdaptSummary"].firstMatch
        XCTAssertTrue(intactSummary.waitForExistence(timeout: 6))
        XCTAssertTrue(intactSummary.label.hasPrefix("Ready as saved"), "Expected original routine intact on Full gym, got \(intactSummary.label)")
        for exerciseID in originalLineup {
            let raw = String(exerciseID.dropFirst("exercise.".count))
            XCTAssertTrue(app.descendants(matching: .any)["adaptedLift.\(raw)"].firstMatch.exists,
                          "Expected original lift \(raw) present on Full gym")
        }
        let swapReasons = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'adaptReason.'"))
        XCTAssertEqual(swapReasons.count, 0, "Expected zero swap/omission reasons on original Full gym")
    }

    func testRoutinesAndAdaptSheetAccessibility() throws {
        let app = launch()
        tap(app.buttons["setup.Full gym"])
        let saveButton = app.buttons["saveRoutine"]
        for _ in 0..<4 {
            if saveButton.exists && saveButton.isHittable { break }
            app.swipeUp()
        }
        tap(saveButton)
        // Audit SaveRoutineSheet (exempting only the verified iOS 27 toolbar pills).
        let nameField = app.textFields["routineNameField"]
        XCTAssertTrue(nameField.waitForExistence(timeout: 6))
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            Self.isVerifiedSystemAuditFalsePositive(issue, allowSavePicker: true)
        }
        clearAndType("Audit Routine", into: nameField, in: app)
        tap(app.buttons["routineSaveConfirm"])

        // Audit RoutinesView.
        let openButton = app.buttons["openRoutines"]
        for _ in 0..<4 {
            if openButton.exists && openButton.isHittable { break }
            app.swipeDown()
        }
        tap(openButton)
        XCTAssertTrue(app.buttons["routineRow.Audit Routine"].waitForExistence(timeout: 6))
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            Self.isVerifiedSystemAuditFalsePositive(issue, allowSavePicker: false)
        }

        // Audit RoutineAdaptSheet.
        tap(app.buttons["routineRow.Audit Routine"])
        XCTAssertTrue(app.buttons["applyRoutine"].waitForExistence(timeout: 6))
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            Self.isVerifiedSystemAuditFalsePositive(issue, allowSavePicker: false)
        }
        tap(app.buttons["cancelAdaptRoutine"])
        tap(app.buttons["closeRoutines"])
    }
}
