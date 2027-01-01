import XCTest

@MainActor
final class WeekRingsUITests: XCTestCase {
    func testWeekAndDatedPastFeed() {
        continueAfterFailure = false
        for theme in ["light", "dark"] {
            let app = makeApp(theme: theme)
            app.launch()
            if !app.buttons["day.0"].waitForExistence(timeout: 2) { app.buttons["Week"].tap() }
            XCTAssertTrue(app.buttons["day.0"].waitForExistence(timeout: 10))
            let date = app.staticTexts["week.timeline.date"]
            let wide = app.isWideWindow
            if wide {
                let today = app.buttons["day.4"]
                XCTAssertTrue(date.waitForExistence(timeout: 5))
                XCTAssertTrue(today.isSelected)
                XCTAssertEqual(date.label, "Thursday, Oct 15")
                XCTAssertGreaterThan(date.frame.minX, app.buttons["day.6"].frame.maxX)
            } else {
                XCTAssertFalse(date.exists)
            }
            capture("week-" + theme)
            XCTAssertTrue(app.buttons["day.0"].label.contains("Sunday"))
            XCTAssertTrue(app.buttons["day.1"].label.contains("37 active minutes"))
            XCTAssertTrue(app.buttons["day.2"].label.contains("Rest, Rest, 0 sets, with a 28 minute walk"),
                          app.buttons["day.2"].label)
            XCTAssertFalse(app.buttons["day.2"].label.localizedCaseInsensitiveContains("cardio"))
            let mixed = app.buttons["day.3"]
            XCTAssertTrue(mixed.label.contains("2 sessions"), mixed.label)
            app.buttons["week.dismiss"].tap()
            app.buttons["Undo"].tap()
            mixed.tap()
            XCTAssertTrue(date.waitForExistence(timeout: 5))
            XCTAssertTrue(date.label.contains("14"), date.label)
            XCTAssertTrue(app.staticTexts["today.past.strainSum"].exists)
            capture("timeline-" + theme)
            if !wide { app.buttons["week.back"].tap() }
            XCTAssertTrue(app.buttons["day.0"].waitForExistence(timeout: 3))
            app.buttons["Previous week"].tap()
            XCTAssertFalse(app.buttons["week.dismiss"].exists)
            app.buttons["Next week"].tap()
            XCTAssertTrue(app.buttons["week.dismiss"].waitForExistence(timeout: 3))
            app.terminate()
        }
    }

    func testAccessibleStackAndFoldedWidth() {
        continueAfterFailure = false
        for stacked in [false, true] {
            let app = makeApp(theme: "light")
            if stacked {
                app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
            }
            app.launch()
            let first = app.buttons["day.0"]
            if !first.waitForExistence(timeout: 3) { app.buttons["Week"].tap() }
            XCTAssertTrue(first.waitForExistence(timeout: 6))
            let second = app.buttons["day.1"]
            XCTAssertEqual(second.frame.minY > first.frame.maxY, stacked)
            capture(stacked ? "week-accessible" : (app.isWideWindow ? "week-wide" : "week-compact"))
            for index in 0..<7 {
                let cell = app.buttons["day." + String(index)]
                XCTAssertGreaterThanOrEqual(cell.frame.width, 44)
                XCTAssertGreaterThanOrEqual(cell.frame.height, 44)
                XCTAssertLessThanOrEqual(cell.frame.maxX, app.windows.firstMatch.frame.maxX)
            }
            if stacked {
                app.swipeUp()
                capture("week-stacked")
            } else {
                let goals = app.buttons["Edit goals"]
                if !goals.isHittable { app.swipeUp() }
                goals.tap()
                XCTAssertTrue(app.navigationBars["Weekly targets"].waitForExistence(timeout: 5))
                XCTAssertTrue(app.steppers.count >= 3)
                app.buttons["Cancel"].tap()
                let change = app.buttons["weekMethod"]
                if !change.isHittable { app.swipeUp() }
                change.tap()
                XCTAssertTrue(app.navigationBars["Training split"].waitForExistence(timeout: 5))
                app.buttons["Cancel"].tap()
            }
            app.terminate()
        }
    }

    private func makeApp(theme: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = theme
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US",
            "-healthv5-skip-setup", "-healthv5-tab", "week", "-healthv5-state", "day1",
            "-healthv5-clock", "2026-10-15T14:15", "-week-activity-fixture"]
        return app
    }

    private func capture(_ name: String) {
        let image = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
        image.name = name + ".png"
        image.lifetime = .keepAlways
        add(image)
    }
}
