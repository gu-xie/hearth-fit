import XCTest

@MainActor
final class WorkoutStartUITests: XCTestCase {
    private func launch(rest: Bool = false, large: Bool = false, needsWeights: Bool = false, tab: String? = nil) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_LIVE_ACTIVITY"] = "disabled"
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = rest ? "dark" : "light"
        app.launchArguments += ["-healthv5-skip-setup", "-workout-start-fixture",
                                "-healthv5-state", rest ? "edge-rest" : "normal"]
        if let tab { app.launchArguments += ["-healthv5-tab", tab] }
        if large {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
        }
        if needsWeights { app.launchArguments.append("-workout-start-weights") }
        app.launch()
        return app
    }

    func testLaunchIntoJournalKeepsTabsAndFilter() {
        let app = launch(tab: "journal")
        let period = app.segmentedControls.buttons["12 months"]
        XCTAssertTrue(period.waitForExistence(timeout: 5))
        for title in ["Today", "Week", "Muscles", "Journal", "Health"] {
            XCTAssertTrue(app.buttons[title].isHittable, title)
        }
        period.tap()
        XCTAssertTrue(period.isSelected)
        app.buttons["Week"].tap()
        XCTAssertTrue(app.buttons["day.0"].waitForExistence(timeout: 5))
        app.buttons["Journal"].tap()
        XCTAssertTrue(period.waitForExistence(timeout: 5))
        XCTAssertTrue(period.isSelected)
    }

    func testAllTabsConfirmAndReturnToToday() {
        let app = launch()
        let button = app.buttons["workoutStart"]
        let wide = app.isWideWindow
        let dock = app.otherElements["wideTabs"]
        let window = app.windows.firstMatch.frame
        // Folded Duo keeps a system status strip beside the app. The custom
        // tab bar spans the usable width, while the window includes the strip.
        let contentEdge = dock.exists ? dock.frame.maxX : window.maxX
        var baseline: CGFloat?
        for tab in ["Today", "Week", "Muscles", "Journal", "Health"] {
            if tab != "Today" { app.buttons[tab].tap() }
            XCTAssertTrue(button.waitForExistence(timeout: 5), tab)
            XCTAssertEqual(button.label, "Start workout")
            XCTAssertTrue(button.isHittable)
            XCTAssertEqual(button.frame.width, 56, accuracy: 1)
            XCTAssertEqual(button.frame.height, 56, accuracy: 1)
            XCTAssertEqual(contentEdge - button.frame.maxX, 16, accuracy: 1, tab)
            if dock.exists {
                XCTAssertEqual(dock.frame.minY - button.frame.maxY, 16, accuracy: 1, tab)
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
        let sheet = app.descendants(matching: .any)["workoutStart.sheet"].firstMatch
        XCTAssertFalse(button.exists)
        XCTAssertFalse(app.buttons["Cancel"].exists)
        if wide {
            XCTAssertGreaterThanOrEqual(sheet.frame.minX, contentEdge / 2 + 5)
            XCTAssertLessThanOrEqual(sheet.frame.maxX, contentEdge + 1)
        }
        app.buttons["workoutStart.other"].tap()
        XCTAssertTrue(app.buttons["workoutStart.recommended"].waitForExistence(timeout: 5))
        app.buttons["workoutStart.close"].tap()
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
        XCTAssertFalse(app.buttons["logSet"].exists)
        XCTAssertLessThan(recent.firstMatch.frame.minY, app.buttons["workoutStart.empty"].frame.minY)
        recent.firstMatch.tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        XCTAssertFalse(button.exists)
    }

    func testLargeTextPinnedStartAndRecommended() {
        let app = launch(large: true)
        let button = app.buttons["workoutStart"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        let start = app.buttons["workoutStart.confirm"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertTrue(start.isHittable)
        XCTAssertEqual(start.frame.height, 52, accuracy: 0.5)
        app.buttons["workoutStart.other"].tap()
        app.buttons["workoutStart.recommended"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
    }

    func testReviewWeightsAndSwipeDismissal() {
        let app = launch(needsWeights: true)
        let button = app.buttons["workoutStart"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        let start = app.buttons["workoutStart.confirm"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        XCTAssertEqual(start.label, "Review weights")
        start.tap()
        XCTAssertTrue(app.textFields["weight.benchPress"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["logSet"].exists)
        app.staticTexts["Review weights"].firstMatch.swipeDown()
        XCTAssertTrue(button.waitForExistence(timeout: 5))
    }

    func testEmptyRequiresExerciseAtAccessibilitySize() {
        let app = launch(rest: true, large: true)
        let button = app.buttons["workoutStart"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        let empty = app.buttons["workoutStart.empty"]
        XCTAssertTrue(empty.waitForExistence(timeout: 5))
        empty.tap()
        let add = app.buttons["emptyWorkout.add"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        XCTAssertFalse(button.exists)
        XCTAssertFalse(app.buttons["logSet"].exists)
        add.tap()
        let search = app.searchFields.firstMatch
        // Folded Duo collapses searchable into a button on the system strip.
        if !search.waitForExistence(timeout: 2), app.buttons["Search"].exists {
            app.buttons["Search"].tap()
        }
        XCTAssertTrue(search.waitForExistence(timeout: 6))
        search.tap()
        search.typeText("Push-up")
        let lift = app.buttons["pickActiveLift.pushUp"]
        XCTAssertTrue(lift.waitForExistence(timeout: 5))
        lift.tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        XCTAssertFalse(button.exists)
    }
}
