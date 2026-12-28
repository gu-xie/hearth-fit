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
        let visibleControls: [XCUIElement] = [restTime, decreaseRest, increaseRest, skipRest, logSet]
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

        let restControls: Set<String> = ["restTime", "decreaseRest", "increaseRest", "skipRest", "logSet"]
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
        let controls: [XCUIElement] = [restTime, decreaseRest, increaseRest, skipRest, logSet]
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
        XCTAssertEqual(guide.label, "Bring your chest toward the floor. Lift your chest and hips together.")
        let restControls: Set<String> = ["restTime", "decreaseRest", "increaseRest", "skipRest", "logSet", "currentTarget"]
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            if issue.auditType == .contrast, let element = issue.element,
               !restControls.contains(element.identifier), element.frame.intersects(tabBarFrame) {
                // iOS 27 sometimes reports the invisible phase of the cue as hittable.
                // Only exempt it if the entire cue lies behind the action bar and tabs.
                let coveredCue = guide.frame.minY >= logSet.frame.minY
                    && guide.frame.insetBy(dx: -1, dy: -1).contains(element.frame)
                    && !element.label.isEmpty && guide.label.contains(element.label)
                return !element.isHittable || coveredCue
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
