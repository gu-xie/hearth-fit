import XCTest

@MainActor
final class WorkoutStartUITests: XCTestCase {
    private func launch(rest: Bool = false, large: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_LIVE_ACTIVITY"] = "disabled"
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = rest ? "dark" : "light"
        app.launchArguments += ["-healthv5-skip-setup", "-workout-start-fixture",
                                "-healthv5-state", rest ? "edge-rest" : "normal"]
        if large {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
        }
        app.launch()
        return app
    }

    func testAllTabsConfirmAndReturnToToday() {
        let app = launch()
        let button = app.buttons["workoutStart"]
        let wide = app.isWideWindow
        var baseline: CGFloat?
        for tab in ["Today", "Week", "Muscles", "Journal", "Health"] {
            if tab != "Today" { app.buttons[tab].tap() }
            XCTAssertTrue(button.waitForExistence(timeout: 5), tab)
            XCTAssertEqual(button.label, "Start workout")
            XCTAssertTrue(button.isHittable)
            XCTAssertEqual(button.frame.width, 56, accuracy: 1)
            XCTAssertEqual(button.frame.height, 56, accuracy: 1)
            let window = app.windows.firstMatch.frame
            if wide {
                XCTAssertLessThan(button.frame.maxX, window.midX + 12)
            } else {
                XCTAssertEqual(window.maxX - button.frame.maxX, 16, accuracy: 1)
            }
            if let baseline {
                XCTAssertEqual(button.frame.maxY, baseline, accuracy: 1, tab)
            } else {
                baseline = button.frame.maxY
            }
            XCTAssertLessThan(button.frame.maxY, app.buttons[tab].frame.minY)
        }
        button.tap()
        let start = app.buttons["workoutStart.confirm"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertEqual(start.label, "Start")
        XCTAssertFalse(app.buttons["logSet"].exists)
        app.buttons["Cancel"].tap()
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertTrue(start.isEnabled)
        start.tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        XCTAssertFalse(button.exists)
        app.buttons["Week"].tap()
        XCTAssertFalse(button.exists)
    }

    func testRestDayChoicesAndReplay() {
        let app = launch(rest: true)
        let button = app.buttons["workoutStart"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        XCTAssertTrue(app.buttons["workoutStart.recommended"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["workoutStart.empty"].exists)
        let recent = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'workoutStart.recent.'"))
        XCTAssertEqual(recent.count, 3)
        recent.firstMatch.tap()
        let start = app.buttons["workoutStart.confirm"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["logSet"].exists)
        start.tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        XCTAssertFalse(button.exists)
    }

    func testEmptyRequiresExerciseAtAccessibilitySize() {
        let app = launch(rest: true, large: true)
        let button = app.buttons["workoutStart"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        let empty = app.buttons["workoutStart.empty"]
        XCTAssertTrue(empty.waitForExistence(timeout: 5))
        empty.tap()
        let start = app.buttons["workoutStart.confirm"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertFalse(start.isEnabled)
        XCTAssertTrue(app.buttons["workoutStart.add"].isHittable)
        XCTAssertFalse(app.buttons["logSet"].exists)
    }
}
