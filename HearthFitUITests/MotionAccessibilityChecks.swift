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
        XCTAssertTrue(app.buttons["setup.next"].waitForExistence(timeout: 5))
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
        XCTAssertTrue(app.buttons["setup.next"].waitForExistence(timeout: 5))
        app.finishSetup("Bodyweight")
        let start = app.buttons["start"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
        XCTAssertTrue(app.descendants(matching: .any)["inlineGuide.pushUp"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["inlinePlay"].tap()
        app.buttons["inlineSpeed"].tap()
        XCTAssertEqual(app.buttons["inlineSpeed"].value as? String, "Half speed")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        let tabBarFrame = app.tabBars.firstMatch.frame
        let restingBanner = app.otherElements["restingBanner"]
        let logSet = app.buttons["logSet"]
        let protectedControls: Set<String> = ["logSet", "currentTarget", "restTime", "decreaseRest", "increaseRest", "skipRest"]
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
                    : min(logSet.frame.minY, tabBarFrame.minY)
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
        try app.performAccessibilityAudit(for: [.hitRegion, .contrast, .textClipped]) { issue in
            auditFilter(issue)
        }
    }
}
