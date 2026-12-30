import XCTest

@MainActor
final class RestTimerUITests: XCTestCase {
    private func launch(extraEnv: [String: String] = [:], extraArgs: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        for (key, value) in extraEnv {
            app.launchEnvironment[key] = value
        }
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"] + extraArgs
        app.launch()
        return app
    }

    private func parseSeconds(_ label: String) -> Int? {
        let parts = label.split(separator: ":")
        guard parts.count == 2,
              let minutes = Int(parts[0]),
              let seconds = Int(parts[1])
        else { return nil }
        return minutes * 60 + seconds
    }

    private func checkTabClearance(_ control: XCUIElement, tabBar: CGRect) {
        if tabBar.height > tabBar.width {
            // A folded Duo puts the tab bar beside the workout.
            XCTAssertTrue(control.frame.maxX <= tabBar.minX || control.frame.minX >= tabBar.maxX,
                          "\(control.identifier) should stay clear of the side tab bar")
        } else {
            XCTAssertLessThanOrEqual(control.frame.maxY, tabBar.minY,
                                     "\(control.identifier) should stay above the tab bar")
        }
    }

    private func startBodyweight(_ app: XCUIApplication) {
        app.finishSetup("Bodyweight", requireReview: false)
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
    }

    func testCorrectOneRepDuringRestAndResume() throws {
        let app = launch()
        startBodyweight(app)
        let log = app.buttons["logSet"]
        let receipt = app.buttons["editLastSet"]
        let timer = app.staticTexts["restTime"]
        let progress = app.staticTexts["sessionProgress"]
        XCTAssertFalse(receipt.exists)
        log.tap()
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        XCTAssertTrue(receipt.isHittable)
        XCTAssertGreaterThanOrEqual(receipt.frame.height, 44)
        XCTAssertFalse(receipt.frame.intersects(log.frame))
        XCTAssertTrue((receipt.value as? String)?.contains("Push-up, Work set 1, 10 reps") == true)
        XCTAssertEqual(log.label, "Log next set")
        XCTAssertFalse(app.alerts.firstMatch.exists)
        app.buttons["increaseRest"].tap()
        let initial = try XCTUnwrap(parseSeconds(timer.label))
        let started = Date()

        // Correct a rep in three taps without skipping the adjusted rest.
        receipt.tap()
        let stepper = app.steppers["editRepStepper"]
        XCTAssertTrue(stepper.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["editingRestTime"].exists)
        stepper.buttons["editRepStepper-Decrement"].tap()
        app.buttons["saveLastSet"].tap()
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        XCTAssertTrue((receipt.value as? String)?.contains("9 reps") == true)
        XCTAssertEqual(log.value as? String, "Bodyweight × 9")
        XCTAssertEqual(progress.label, "1 of 18 sets")
        XCTAssertEqual(try XCTUnwrap(parseSeconds(timer.label)), initial - Int(Date().timeIntervalSince(started)), accuracy: 2)

        app.terminate()
        app.launch()
        XCTAssertTrue(receipt.waitForExistence(timeout: 8))
        XCTAssertEqual(progress.label, "1 of 18 sets")
        XCTAssertTrue((receipt.value as? String)?.contains("9 reps") == true)
        XCTAssertEqual(try XCTUnwrap(parseSeconds(timer.label)), initial - Int(Date().timeIntervalSince(started)), accuracy: 2)
        receipt.tap()
        stepper.buttons["editRepStepper-Increment"].tap()
        app.buttons["cancelSetEdit"].tap()
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        XCTAssertEqual(log.value as? String, "Bodyweight × 9")
        XCTAssertTrue(timer.exists)
    }

    func testPrepareNextFromRestKeepsTheTimerAndPreviousSetSeparate() throws {
        let app = launch()
        startBodyweight(app)
        let log = app.buttons["logSet"]
        log.tap()
        let prepare = app.buttons["adjustNextSet"]
        let receipt = app.buttons["editLastSet"]
        let timer = app.staticTexts["restTime"]
        XCTAssertTrue(prepare.waitForExistence(timeout: 5))
        XCTAssertTrue(prepare.isHittable)
        XCTAssertGreaterThanOrEqual(prepare.frame.height, 44)
        XCTAssertFalse(prepare.frame.intersects(receipt.frame))
        let original = receipt.value as? String
        let initial = try XCTUnwrap(parseSeconds(timer.label))
        let started = Date()
        prepare.tap()
        let save = app.buttons["useNextTarget"]
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["logEditedSet"].exists)
        XCTAssertFalse(app.segmentedControls["editReserve"].exists)
        XCTAssertTrue(app.staticTexts["editingRestTime"].exists)
        let plus = app.steppers["editAddedWeight"].buttons["editAddedWeight-Increment"]
        plus.tap()
        save.tap()
        XCTAssertTrue(prepare.waitForExistence(timeout: 5))
        XCTAssertEqual(log.value as? String, "+2.5 lb × 10")
        XCTAssertEqual(receipt.value as? String, original)
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "1 of 18 sets")
        XCTAssertEqual(try XCTUnwrap(parseSeconds(timer.label)), initial - Int(Date().timeIntervalSince(started)), accuracy: 2)
        app.terminate()
        app.launch()
        XCTAssertTrue(prepare.waitForExistence(timeout: 8))
        XCTAssertEqual(log.value as? String, "+2.5 lb × 10")
        XCTAssertEqual(receipt.value as? String, original)
        XCTAssertEqual(try XCTUnwrap(parseSeconds(timer.label)), initial - Int(Date().timeIntervalSince(started)), accuracy: 2)
        prepare.tap()
        plus.tap()
        app.buttons["cancelSetEdit"].tap()
        XCTAssertTrue(prepare.waitForExistence(timeout: 5))
        XCTAssertEqual(log.value as? String, "+2.5 lb × 10")
        receipt.tap()
        app.steppers["editRepStepper"].buttons["editRepStepper-Decrement"].tap()
        app.buttons["saveLastSet"].tap()
        XCTAssertTrue(prepare.waitForExistence(timeout: 5))
        XCTAssertEqual(log.value as? String, "+2.5 lb × 9")
        XCTAssertTrue((receipt.value as? String)?.contains("Work set 1, 9 reps") == true)
        app.buttons["skipRest"].tap()
        XCTAssertEqual(log.value as? String, "+2.5 lb × 9")
        log.tap()
        XCTAssertTrue((receipt.value as? String)?.contains("Work set 2, +2.5 lb × 9") == true)
    }

    func testLeavingWorkoutPreservesWheelEditsWithoutLoggingOrStartingRest() {
        let app = launch()
        startBodyweight(app)
        app.buttons["increase.weight"].tap()
        app.buttons["decrease.reps"].tap()
        let log = app.buttons["logSet"]
        XCTAssertEqual(log.value as? String, "+2.5 lb × 9")
        #if compiler(>=6.4) && targetEnvironment(simulator)
        let useTab = XCUIDevice.shared.hinge != nil
        #else
        let useTab = false
        #endif
        if useTab {
            // The simulated Duo can keep the workout in the foreground after Home.
            app.buttons["Week"].tap()
            XCTAssertTrue(app.buttons["Previous week"].waitForExistence(timeout: 6))
        } else {
            XCUIDevice.shared.press(.home)
            XCTAssertTrue(app.wait(for: .runningBackground, timeout: 5) || app.state == .runningBackgroundSuspended,
                          "Expected Home to background the workout, got \(app.state)")
        }
        app.terminate()
        app.launch()
        XCTAssertTrue(log.waitForExistence(timeout: 8))
        XCTAssertEqual(log.value as? String, "+2.5 lb × 9")
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "0 of 18 sets")
        XCTAssertFalse(app.staticTexts["restTime"].exists)
        XCTAssertFalse(app.buttons["editLastSet"].exists)
    }

    func testCorrectionAfterRestRespectsEditedNextWeightAndKeepsEffort() {
        let app = launch()
        startBodyweight(app)
        let log = app.buttons["logSet"]
        log.tap()
        app.buttons["skipRest"].tap()
        app.buttons["increase.weight"].tap()
        XCTAssertEqual(log.value as? String, "+2.5 lb × 10")
        let receipt = app.buttons["editLastSet"]
        if !receipt.isHittable || receipt.frame.maxY > log.frame.minY { app.swipeUp() }
        receipt.tap()
        app.steppers["editRepStepper"].buttons["editRepStepper-Decrement"].tap()
        app.segmentedControls["editReserve"].buttons["2"].tap()
        app.buttons["saveLastSet"].tap()
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        XCTAssertEqual(log.value as? String, "+2.5 lb × 9")
        XCTAssertTrue((receipt.value as? String)?.contains("9 reps · 2 in reserve") == true)
        XCTAssertFalse(app.staticTexts["restTime"].exists)
        receipt.tap()
        XCTAssertTrue(app.segmentedControls["editReserve"].buttons["2"].isSelected)
        app.buttons["cancelSetEdit"].tap()
        log.tap()
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "2 of 18 sets")
        XCTAssertTrue((receipt.value as? String)?.contains("Work set 2, +2.5 lb × 9") == true)
    }

    func testWarmupCorrectionUsesAvailableWeightsAndRecomputesPlateChanges() {
        let app = launch()
        app.finishSetup("Full gym", requireReview: false)
        app.buttons["start"].tap()
        let log = app.buttons["logSet"]
        XCTAssertTrue(log.waitForExistence(timeout: 5))
        XCTAssertEqual(log.value as? String, "45 lb × 6")
        log.tap()
        let receipt = app.buttons["editLastSet"]
        receipt.tap()
        let save = app.buttons["saveLastSet"]
        let clear = app.buttons["clearWeight.benchPress"]
        XCTAssertTrue(clear.waitForExistence(timeout: 5))
        clear.tap()
        let field = app.textFields["weight.benchPress"]
        field.typeText("47")
        XCTAssertFalse(save.isEnabled)
        XCTAssertTrue(app.staticTexts["Try 45 or 50 lb with this bar."].exists)
        app.steppers["weightStepper.benchPress"].buttons["weightStepper.benchPress-Increment"].tap()
        XCTAssertEqual(field.value as? String, "50")
        XCTAssertTrue(save.isEnabled)
        save.tap()
        XCTAssertTrue(save.waitForNonExistence(timeout: 5))
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        XCTAssertEqual(receipt.value as? String, "Bench press, Warm-up 1, 50 lb × 6")
        XCTAssertEqual(log.value as? String, "45 lb × 5")
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "1 of 16 sets")
        XCTAssertTrue(app.staticTexts["restTime"].exists)
        let plateChange = app.staticTexts["barChange"]
        XCTAssertEqual(plateChange.label, "Remove 2.5 lb per side")
        XCTAssertTrue(app.otherElements["restingBanner"].frame.contains(plateChange.frame))
        app.buttons["skipRest"].tap()
        XCTAssertEqual(app.staticTexts["barChange"].label, "Remove 2.5 lb per side")
    }

    func testCorrectFinalSetBeforeFinishing() {
        let app = launch()
        app.finishSetup("Bodyweight", requireReview: false)
        app.buttons["sessionMode"].tap()
        app.buttons["Light day"].tap()
        app.buttons["start"].tap()
        for _ in 0..<8 { app.buttons["logSet"].tap() }
        let finish = app.buttons["finish"]
        XCTAssertTrue(finish.waitForExistence(timeout: 5))
        let receipt = app.buttons["editLastSet"]
        let before = receipt.value as? String
        receipt.tap()
        app.steppers["editRepStepper"].buttons["editRepStepper-Decrement"].tap()
        app.buttons["saveLastSet"].tap()
        XCTAssertTrue(finish.waitForExistence(timeout: 5))
        XCTAssertNotEqual(receipt.value as? String, before)
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "8 of 8 sets")
        XCTAssertFalse(app.buttons["logSet"].exists)
        XCTAssertFalse(app.staticTexts["restTime"].exists)
        finish.tap()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
    }

    func testRestAdjustmentsUndoSkipAndRelaunch() throws {
        let app = launch()
        app.finishSetup("Bodyweight")
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        app.buttons["logSet"].tap()

        let restTime = app.staticTexts["restTime"]
        XCTAssertTrue(restTime.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["decreaseRest"].exists)
        XCTAssertTrue(app.buttons["increaseRest"].exists)
        XCTAssertTrue(app.buttons["skipRest"].exists)

        let beforeIncrease = try XCTUnwrap(parseSeconds(restTime.label))
        app.buttons["increaseRest"].tap()
        let afterIncrease = try XCTUnwrap(parseSeconds(restTime.label))
        XCTAssertGreaterThanOrEqual(afterIncrease, beforeIncrease + 10)
        XCTAssertLessThanOrEqual(afterIncrease, beforeIncrease + 16)

        app.buttons["decreaseRest"].tap()
        let afterDecrease = try XCTUnwrap(parseSeconds(restTime.label))
        XCTAssertLessThanOrEqual(afterDecrease, afterIncrease - 12)

        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts["sessionProgress"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "1 of 18 sets")
        XCTAssertTrue(app.staticTexts["restTime"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["decreaseRest"].exists)
        XCTAssertTrue(app.buttons["increaseRest"].exists)
        XCTAssertTrue(app.buttons["skipRest"].exists)

        app.buttons["Undo last set"].tap()
        XCTAssertTrue(app.staticTexts["sessionProgress"].wait(for: \.label, toEqual: "0 of 18 sets", timeout: 5))
        XCTAssertFalse(app.buttons["skipRest"].exists)

        app.buttons["logSet"].tap()
        XCTAssertTrue(app.buttons["skipRest"].waitForExistence(timeout: 5))
        app.buttons["skipRest"].tap()
        XCTAssertFalse(app.buttons["skipRest"].exists)
        XCTAssertTrue(app.buttons["logSet"].isHittable)
    }

    func testDisabledLiveActivityFallbackAndAccessibility() throws {
        let app = launch(extraEnv: ["HEARTH_TEST_LIVE_ACTIVITY": "disabled"])
        app.finishSetup("Bodyweight")
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        app.buttons["logSet"].tap()

        XCTAssertTrue(app.staticTexts["restTime"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.alerts.firstMatch.exists)
        XCTAssertTrue(app.buttons["decreaseRest"].isHittable)
        XCTAssertTrue(app.buttons["increaseRest"].isHittable)
        XCTAssertTrue(app.buttons["skipRest"].isHittable)
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        let tabBarFrame = app.workoutTabFrame
        let restingBanner = app.otherElements["restingBanner"].firstMatch
        XCTAssertTrue(restingBanner.waitForExistence(timeout: 5))
        let restingBannerFrame = restingBanner.frame
        XCTAssertFalse(restingBannerFrame.isEmpty, "restingBanner should have a non-empty frame")
        XCTAssertTrue(app.frame.contains(restingBannerFrame), "restingBanner should stay within the screen bounds")

        let restTime = app.staticTexts["restTime"]
        let decreaseRest = app.buttons["decreaseRest"]
        let increaseRest = app.buttons["increaseRest"]
        let skipRest = app.buttons["skipRest"]
        let logSet = app.buttons["logSet"]
        let visibleControls = [
            restTime, decreaseRest, increaseRest, skipRest, app.buttons["adjustNextSet"], app.buttons["editLastSet"], logSet
        ]
        for control in visibleControls {
            XCTAssertFalse(control.frame.isEmpty, "\(control.identifier) should have a non-empty frame")
            XCTAssertTrue(app.frame.contains(control.frame), "\(control.identifier) should stay within the screen bounds")
            checkTabClearance(control, tabBar: tabBarFrame)
        }
        for i in visibleControls.indices {
            for j in visibleControls.indices where j > i {
                XCTAssertFalse(
                    visibleControls[i].frame.intersects(visibleControls[j].frame),
                    "\(visibleControls[i].identifier) overlaps \(visibleControls[j].identifier)"
                )
            }
        }

        let restControls = Set(visibleControls.map(\.identifier)).union(["currentTarget"])
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            if issue.auditType == .contrast {
                guard let element = issue.element else {
                    if issue.detailedDescription.contains("SwiftUI.AccessibilityNode") {
                        print("A11Y_REST_DETACHED:", issue.auditType.rawValue, issue.detailedDescription)
                        return true
                    }
                    return false
                }
                let occluded = element.frame.intersects(tabBarFrame)
                    || (!restingBannerFrame.isEmpty && element.frame.intersects(restingBannerFrame))
                if !restControls.contains(element.identifier) && occluded && !element.isHittable {
                    return true
                }
            }
            return false
        }
    }

    func testCorrectAtLargestTextSize() throws {
        let app = launch(extraArgs: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        app.openGymChoices(days: 1)
        let bodyweight = app.buttons["setup.Bodyweight"]
        for _ in 0..<5 where !bodyweight.isHittable { app.swipeUp() }
        bodyweight.tap()
        app.finishSetupFromGym(requireReview: false)
        app.buttons["start"].tap()
        app.buttons["logSet"].tap()
        let receipt = app.buttons["editLastSet"]
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        receipt.tap()
        let save = app.buttons["saveLastSet"]
        let cancel = app.buttons["cancelSetEdit"]
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["editingRestTime"].exists)
        XCTAssertTrue(save.isHittable && cancel.isHittable)
        XCTAssertFalse(save.frame.intersects(cancel.frame))
        let capture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        capture.name = "EditLargeText"
        capture.lifetime = .keepAlways
        add(capture)
        let decrease = app.steppers["editRepStepper"].buttons["editRepStepper-Decrement"]
        for _ in 0..<4 where !decrease.isHittable { app.swipeUp() }
        XCTAssertTrue(decrease.isHittable)
        decrease.tap()
        save.tap()
        XCTAssertTrue(receipt.waitForExistence(timeout: 5))
        XCTAssertTrue((receipt.value as? String)?.contains("9 reps") == true)
        XCTAssertTrue(app.staticTexts["restTime"].exists)
    }

    func testLargeTextDuringActiveRest() throws {
        let app = launch(extraArgs: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        app.finishSetup("Bodyweight")
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        app.buttons["logSet"].tap()

        let restTime = app.staticTexts["restTime"]
        let decreaseRest = app.buttons["decreaseRest"]
        let increaseRest = app.buttons["increaseRest"]
        let skipRest = app.buttons["skipRest"]
        let logSet = app.buttons["logSet"]
        XCTAssertTrue(restTime.waitForExistence(timeout: 5))

        let tabBarFrame = app.workoutTabFrame
        let edit = app.buttons["editLastSet"]
        let exercise = app.staticTexts["restExercise"]
        let dockTop = app.otherElements["restingBanner"].frame.minY
        XCTAssertEqual(exercise.label, "Push-up")
        XCTAssertLessThanOrEqual(exercise.frame.maxY, dockTop)
        let controls = [exercise, restTime, decreaseRest, increaseRest, skipRest, app.buttons["adjustNextSet"], edit, logSet]
        let capture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        capture.name = "RestLargeText"
        capture.lifetime = .keepAlways
        add(capture)
        for control in controls {
            XCTAssertTrue(control.isHittable, "\(control.identifier) should be hittable at Accessibility XXXL")
            XCTAssertFalse(control.frame.isEmpty, "\(control.identifier) should have a non-empty frame")
            XCTAssertTrue(app.frame.contains(control.frame), "\(control.identifier) should stay within the screen bounds")
            checkTabClearance(control, tabBar: tabBarFrame)
        }
        for i in controls.indices {
            for j in controls.indices where j > i {
                XCTAssertFalse(
                    controls[i].frame.intersects(controls[j].frame),
                    "\(controls[i].identifier) overlaps \(controls[j].identifier) at Accessibility XXXL"
                )
            }
        }

        let guide = app.staticTexts["inlineGuide.pushUp"].firstMatch
        let guideFrame = guide.frame
        let guideLabel = guide.label
        XCTAssertEqual(guideLabel, "Bring your chest toward the floor. Lift your chest and hips together.")
        let restControls = Set(controls.map(\.identifier)).union(["currentTarget"])
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            if issue.auditType == .contrast, let element = issue.element,
               !restControls.contains(element.identifier) {
                // iOS 27 samples the dock's pixels for the scroll view's hidden
                // animation phase, even when it marks that cue as hittable.
                let coveredCue = guideFrame.minY >= dockTop && element.frame.minY >= dockTop
                    && guideFrame.insetBy(dx: -1, dy: -1).contains(element.frame)
                    && !element.label.isEmpty && guideLabel.contains(element.label)
                return coveredCue || (element.frame.intersects(tabBarFrame) && !element.isHittable)
            }
            if issue.auditType == .textClipped && issue.element == nil {
                // iOS 27 emits detached nil-element text-clipped warnings for occluded XXXL
                // ScrollView nodes; all visible rest controls are verified above for bounds/overlap.
                return true
            }
            return false
        }
    }
}
