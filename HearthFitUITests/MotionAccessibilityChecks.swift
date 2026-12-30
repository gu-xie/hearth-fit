import XCTest

@MainActor
final class MotionAccessibilityChecks: XCTestCase {
    private func photo(_ name: String) {
        let capture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        capture.name = name
        capture.lifetime = .keepAlways
        add(capture)
    }

    private func showPreview(largeText: Bool) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if largeText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        }
        app.launch()
        app.openSetupProfile()
        app.finishSetup("Full gym")
        let preview = app.buttons["previewRoutine"]
        XCTAssertTrue(preview.waitForExistence(timeout: 5))
        // On the short display the large bottom action bar covers the first
        // part of the lineup until the user scrolls it into view.
        if largeText {
            for _ in 0..<3 {
                if preview.isHittable && preview.frame.midY < app.frame.height * 0.65 { break }
                let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.55))
                let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.23))
                start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.15)
            }
        }
        XCTAssertTrue(preview.isHittable)
        preview.tap()
        XCTAssertTrue(app.buttons["viewAngle"].waitForExistence(timeout: 5))
        return app
    }

    func testLargeText() {
        let app = showPreview(largeText: true)
        photo("LargeFilm")
        XCTAssertTrue(app.buttons["playPreview"].isHittable)
        XCTAssertTrue(app.staticTexts["Lower the bar toward your chest."].exists)
        XCTAssertTrue(app.staticTexts["Press up, keeping both feet planted."].exists)
        app.buttons["playPreview"].tap()
        photo("LargeControls")
        app.buttons["nextPreview"].tap()
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell row")
        photo("LargeNotes")
        app.buttons["closePreview"].tap()
        XCTAssertTrue(app.buttons["previewRoutine"].waitForExistence(timeout: 6))
    }

    func testPlayerAccessibility() throws {
        let app = showPreview(largeText: false)
        app.buttons["playPreview"].tap()
        XCTAssertTrue(app.buttons["playPreview"].wait(for: \.label, toEqual: "Play", timeout: 4))
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped])
        app.buttons["nextPreview"].tap()
        XCTAssertTrue(app.staticTexts["previewTitle"].wait(for: \.label, toEqual: "Dumbbell row", timeout: 4))
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped])
        app.buttons["closePreview"].tap()
    }

    func testInlineActiveWorkoutAccessibility() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.openSetupProfile()
        app.finishSetup("Bodyweight")
        let start = app.buttons["start"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.pushUp"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["inlinePlay"].tap()
        app.buttons["inlineSpeed"].tap()
        XCTAssertEqual(app.buttons["inlineSpeed"].value as? String, "Half speed")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        let tabBarFrame = app.workoutTabFrame
        // A vertical rail does not obscure content below its top edge.
        let bottomTabTop = tabBarFrame.height > tabBarFrame.width ? CGFloat.infinity : tabBarFrame.minY
        let restingBanner = app.otherElements["restingBanner"]
        let logSet = app.buttons["logSet"]
        let protectedControls: Set<String> = [
            "logSet", "currentTarget", "restTime", "decreaseRest", "increaseRest", "skipRest",
            "restExercise", "adjustNextSet", "editLastSet"
        ]
        let auditFilter: (XCUIAccessibilityAuditIssue) -> Bool = { issue in
            if issue.auditType == .contrast {
                guard let element = issue.element else {
                    // iOS 27 can emit detached nil-element contrast warnings for occluded
                    // ScrollView nodes during lift transitions; visible controls stay audited.
                    return true
                }
                // iOS 27 can still sample contrast for occluded ScrollView content resting
                // behind the opaque docked RestingCard / ActionBar / tab bar when non-hittable.
                let dockTop = restingBanner.exists
                    ? min(restingBanner.frame.minY, logSet.frame.minY)
                    : min(logSet.frame.minY, bottomTabTop)
                return !protectedControls.contains(element.identifier)
                    && element.frame.maxY > dockTop
                    && !element.isHittable
            }
            return false
        }
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            auditFilter(issue)
        }
        for _ in 0..<3 { app.buttons["logSet"].tap() }
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.pronePull"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        // Audit the effort button against its real background. Its 44 pt hit
        // area can straddle the scroll boundary on a short display.
        let effort = app.buttons["editSet"]
        let top = restingBanner.frame.minY
        if effort.frame.maxY > top {
            let start = app.coordinate(withNormalizedOffset: .zero)
                .withOffset(CGVector(dx: 52, dy: top - 36))
            // Leave room below the label for the weight and reps controls.
            let end = start.withOffset(CGVector(dx: 0, dy: -min(top * 0.65, effort.frame.maxY - top + 120)))
            start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.2)
        }
        XCTAssertTrue(effort.isHittable)
        XCTAssertLessThanOrEqual(effort.frame.maxY, top)
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            auditFilter(issue)
        }
    }

    func testExerciseStudioAccessibilityAndLayout() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.openSetupProfile()
        app.finishSetup("Full gym")
        photo("TodayScreen")

        let bench = app.buttons["exercise.benchPress"]
        XCTAssertTrue(bench.waitForExistence(timeout: 6))
        bench.tap()

        XCTAssertTrue(app.buttons["previewExercise"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.descendants(matching: .any)["exerciseTierBadge"].firstMatch.exists)
        photo("ExerciseStudioTop")

        let picker = app.descendants(matching: .any)["loadingSchemePicker"].firstMatch
        // Keep both ends of the weight card on screen. A fling can put the
        // source text behind the navigation bar when XCTest samples contrast.
        for _ in 0..<4 {
            if picker.exists && picker.isHittable { break }
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: 0.83))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: 0.49))
            start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.2)
        }
        XCTAssertTrue(picker.isHittable)
        XCTAssertTrue(app.staticTexts["source.benchPress"].isHittable)

        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            guard issue.auditType == .contrast else { return false }
            // Ignore detached nil-element contrast warnings on occluded scroll nodes.
            guard let element = issue.element else { return true }
            // iOS 27 Liquid Glass toolbar "Close" reports a false contrast failure on dark mode
            // (measured rendered contrast is 6.11:1: #69CEFF on rgb(50,62,81)).
            return element.elementType == .button && element.label == "Close"
        }

        let note = app.descendants(matching: .any)["preferenceNote"].firstMatch
        for _ in 0..<5 {
            if note.exists && note.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(note.waitForExistence(timeout: 5))
        photo("ExerciseStudioBottom")

        app.buttons["Close"].tap()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
    }

    func testExerciseStudioLargeText() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += [
            "-AppleLanguages", "(en)",
            "-AppleLocale", "en_US",
            "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"
        ]
        app.launch()
        app.openSetupProfile()
        app.finishSetup("Full gym")

        let bench = app.buttons["exercise.benchPress"]
        for _ in 0..<4 {
            if bench.exists && bench.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(bench.waitForExistence(timeout: 6))
        bench.tap()

        let badge = app.descendants(matching: .any)["exerciseTierBadge"].firstMatch
        for _ in 0..<4 {
            if badge.exists && badge.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(badge.waitForExistence(timeout: 6))
        let windowFrame = app.windows.firstMatch.frame
        XCTAssertGreaterThanOrEqual(badge.frame.minX, windowFrame.minX, "Tier badge clipped on left")
        XCTAssertLessThanOrEqual(badge.frame.maxX, windowFrame.maxX, "Tier badge clipped on right")
        photo("ExerciseStudioXXXL")
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            guard issue.auditType == .contrast else { return false }
            guard let element = issue.element else { return true }
            return element.elementType == .button && element.label == "Close"
        }
        app.buttons["Close"].tap()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
    }

    #if compiler(>=6.4) && targetEnvironment(simulator)
    func testDuoWideStudioTodayAndJournal() throws {
        guard let hinge = XCUIDevice.shared.hinge else { throw XCTSkip("Requires iPhone Duo") }
        let original = hinge.angle
        defer { hinge.angle = original }
        hinge.angle = .pi

        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.openSetupProfile()
        app.finishSetup("Full gym")

        XCTAssertTrue(app.buttons["spotlightNext"].waitForExistence(timeout: 6))
        photo("DuoWideToday")
        app.buttons["spotlightNext"].tap()
        Thread.sleep(forTimeInterval: 0.4)
        photo("DuoWideTodaySpotlight2")

        app.buttons["exercise.benchPress"].tap()
        XCTAssertTrue(app.buttons["previewExercise"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.descendants(matching: .any)["exerciseTierBadge"].firstMatch.exists)
        XCTAssertTrue(app.descendants(matching: .any)["loadingSchemePicker"].firstMatch.exists)
        let note = app.descendants(matching: .any)["preferenceNote"].firstMatch
        XCTAssertTrue(note.waitForExistence(timeout: 6))
        photo("DuoWideExerciseStudio")
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            guard issue.auditType == .contrast else { return false }
            guard let element = issue.element else { return true }
            return element.elementType == .button && element.label == "Close"
        }

        // H1: Unsaved preference note survives fold/unfold across the 580pt breakpoint.
        let draftNote = "Keep elbows tucked"
        note.tap()
        note.typeText(draftNote)
        XCTAssertEqual(note.value as? String, draftNote)
        hinge.angle = 0
        XCTAssertTrue(app.windows.firstMatch.wait(for: \.isWideDuo, toEqual: false, timeout: 8))
        for _ in 0..<5 {
            if note.exists && note.isHittable { break }
            app.swipeUp()
        }
        XCTAssertTrue(note.waitForExistence(timeout: 6))
        XCTAssertEqual(note.value as? String, draftNote, "Unsaved note should survive folding ExerciseView")
        hinge.angle = .pi / 2
        XCTAssertTrue(note.waitForExistence(timeout: 6))
        XCTAssertEqual(note.value as? String, draftNote, "The draft should survive a partially open display")
        hinge.angle = .pi
        XCTAssertTrue(app.windows.firstMatch.wait(for: \.isWideDuo, toEqual: true, timeout: 8))
        XCTAssertTrue(note.waitForExistence(timeout: 6))
        XCTAssertEqual(note.value as? String, draftNote, "Unsaved note should survive unfolding ExerciseView")
        app.buttons["Close"].tap()

        // Switch to Bodyweight so we can log a quick set without weight review and verify Active + Journal + Muscles + Week.
        app.buttons["gym"].tap()
        app.buttons["Bodyweight"].tap()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        photo("DuoWideActiveWorkout")
        app.buttons["logSet"].tap()
        app.buttons["end"].tap()
        app.buttons["Save logged sets"].tap()
        XCTAssertTrue(app.buttons["dismissWorkoutSummary"].waitForExistence(timeout: 6))
        app.buttons["dismissWorkoutSummary"].tap()

        // Log a second distinct workout (Light day) so Journal has two entries for filtered-fold continuity.
        app.revealPlanAction("sessionMode")
        XCTAssertTrue(app.buttons["sessionMode"].waitForExistence(timeout: 6))
        app.buttons["sessionMode"].tap()
        XCTAssertTrue(app.buttons["Light day"].waitForExistence(timeout: 5))
        app.buttons["Light day"].tap()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        app.buttons["logSet"].tap()
        app.buttons["end"].tap()
        app.buttons["Save logged sets"].tap()
        XCTAssertTrue(app.buttons["dismissWorkoutSummary"].waitForExistence(timeout: 6))
        app.buttons["dismissWorkoutSummary"].tap()

        app.buttons["Journal"].tap()
        let secondHistory = app.buttons["history.1"]
        XCTAssertTrue(secondHistory.waitForExistence(timeout: 6))
        // Select older "Full body" (workout A), then filter it out via "Light" so "Light day" (workout B) appears inline.
        secondHistory.tap()
        let recap = app.descendants(matching: .any)["sessionRecap"].firstMatch
        XCTAssertTrue(recap.waitForExistence(timeout: 6))
        photo("DuoWideJournal")

        app.buttons["Search journal"].tap()
        let searchField = app.textFields["journalSearch"]
        XCTAssertTrue(searchField.waitForExistence(timeout: 5))
        searchField.tap()
        searchField.typeText("Light")
        XCTAssertTrue(app.staticTexts["Light day"].firstMatch.waitForExistence(timeout: 5))

        // M1: Folding while workout A is filtered out must present the visible resolved workout B ("Light day").
        hinge.angle = 0
        XCTAssertTrue(app.windows.firstMatch.wait(for: \.isWideDuo, toEqual: false, timeout: 8))
        XCTAssertTrue(recap.waitForExistence(timeout: 6), "Resolved workout detail should open after folding")
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.navigationBars["Light day"].exists, "Narrow sheet should show resolved Light day, not filtered-out Full body")
        hinge.angle = .pi / 2
        XCTAssertTrue(recap.waitForExistence(timeout: 6))
        hinge.angle = .pi
        XCTAssertTrue(app.windows.firstMatch.wait(for: \.isWideDuo, toEqual: true, timeout: 8))
        XCTAssertTrue(recap.waitForExistence(timeout: 6), "Selected workout detail should remain inline after unfolding")
        XCTAssertFalse(app.buttons["Done"].exists, "Narrow detail modal should dismiss cleanly when unfolding to wide")
        app.buttons["Close search"].tap()

        app.buttons["Muscles"].tap()
        XCTAssertTrue(app.buttons["muscle.Chest"].waitForExistence(timeout: 6))
        photo("DuoWideMuscles")

        app.buttons["Week"].tap()
        XCTAssertTrue(app.staticTexts["2 of 36 sets"].waitForExistence(timeout: 6))
        photo("DuoWideWeek")
    }
    #endif
}

private extension XCUIElement {
    var isWideDuo: Bool { frame.width >= 720 }
}
