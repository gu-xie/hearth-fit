import XCTest

@MainActor
final class SleepReportUITests: XCTestCase {
    private func launch(_ scenario: String = "normal", tab: String = "health", detail: Bool = true,
                        theme: String = "dark", large: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = theme
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US", "-healthv5-skip-setup",
            "-healthv5-tab", tab, "-healthv5-state", "normal", "-healthv5-clock", "2026-10-15T16:00",
            "-sleep-fixture", scenario]
        if detail { app.launchArguments += ["-healthv5-route", "sleep"] }
        if large { app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"] }
        app.launch()
        if detail { XCTAssertTrue(app.staticTexts["sleep.headline"].waitForExistence(timeout: 10)) }
        return app
    }

    private func capture(_ name: String) {
        let image = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
        image.name = "sleep-" + name + ".png"
        image.lifetime = .keepAlways
        add(image)
    }

    private func tap(_ element: XCUIElement, in app: XCUIApplication) {
        XCTAssertTrue(element.waitForExistence(timeout: 8))
        for _ in 0..<5 where !element.isHittable { app.swipeUp() }
        XCTAssertTrue(element.isHittable)
        element.tap()
    }

    func testLayoutsAndLargeText() {
        for (theme, large) in [("light", false), ("dark", false), ("light", true), ("dark", true)] {
            let app = launch(theme: theme, large: large)
            let wide = app.isWideWindow
            XCTAssertEqual(app.staticTexts["sleep.headline"].label, "Solid sleep with a long morning pause")
            XCTAssertEqual(app.staticTexts["sleep.duration"].label, "7h 20m")
            XCTAssertEqual(app.staticTexts["sleep.goal"].label, "92")
            let bounds = app.windows.firstMatch.frame
            let source = app.buttons["sleep.source"]
            XCTAssertTrue(source.exists)
            if wide && !large {
                XCTAssertGreaterThan(app.staticTexts["Overnight vitals"].frame.minX, source.frame.maxX)
            }
            for item in app.staticTexts.allElementsBoundByIndex + app.buttons.allElementsBoundByIndex where item.exists {
                let frame = item.frame
                if frame.intersects(bounds) {
                    XCTAssertGreaterThanOrEqual(frame.minX, bounds.minX - 2, item.label)
                    XCTAssertLessThanOrEqual(frame.maxX, bounds.maxX + 2, item.label)
                }
            }
            capture(theme + (large ? "-large" : ""))
            app.terminate()
        }
    }

    func testLensSourcesAndNavigation() {
        let app = launch()
        tap(app.buttons["sleep.source"], in: app)
        XCTAssertTrue(app.staticTexts["Sleep recordings"].waitForExistence(timeout: 4))
        capture("sources")
        app.buttons["Done"].tap()
        let cursor = app.sliders["sleep.cursor"]
        XCTAssertTrue(cursor.waitForExistence(timeout: 4))
        cursor.adjust(toNormalizedSliderPosition: 0.35)
        XCTAssertTrue(String(describing: cursor.value).contains("Core / Light"))
        tap(app.buttons["30-day average"], in: app)
        XCTAssertEqual(app.staticTexts["sleep.count"].label, "Based on 28 of 30 nights")
        capture("average")
        app.buttons["Previous night"].tap()
        XCTAssertTrue(app.staticTexts["sleep.date"].label.contains("14"))
        app.buttons["Next night"].tap()
        XCTAssertTrue(app.staticTexts["sleep.date"].label.contains("15"))
        app.buttons["Trends"].tap()
        for range in ["90D", "30D", "7D"] { app.buttons[range].tap() }
        capture("trends")
        let past = app.buttons["sleep.trend.2026-10-13"]
        for _ in 0..<4 where !past.isHittable { app.swipeUp() }
        tap(past, in: app)
        XCTAssertEqual(app.staticTexts["sleep.goal"].label, "100")
        XCTAssertTrue(app.staticTexts["sleep.date"].label.contains("13"))
    }

    func testEntryPoints() {
        let today = launch("late", tab: "today", detail: false)
        tap(today.buttons["today.ring.sleep"], in: today)
        XCTAssertTrue(today.staticTexts["Last night hasn't synced yet"].waitForExistence(timeout: 5))
        XCTAssertTrue(today.staticTexts["sleep.date"].label.contains("14"))
        today.terminate()
        let health = launch(detail: false)
        tap(health.buttons["healthv5.open.sleep"], in: health)
        XCTAssertTrue(health.staticTexts["sleep.date"].waitForExistence(timeout: 5))
        XCTAssertTrue(health.staticTexts["sleep.date"].label.contains("15"))
        health.terminate()
        let week = launch(tab: "week", detail: false)
        if !week.buttons["day.2"].waitForExistence(timeout: 3) { week.buttons["Week"].tap() }
        tap(week.buttons["day.2"], in: week)
        tap(week.buttons["today.past.card.sleep:overnight"], in: week)
        XCTAssertTrue(week.staticTexts["sleep.date"].waitForExistence(timeout: 5))
        XCTAssertTrue(week.staticTexts["sleep.date"].label.contains("13"))
        capture("week-past")
    }

    func testMissingAndFirstWeek() {
        let app = launch("unstaged")
        XCTAssertTrue(app.staticTexts["Stages not recorded"].exists)
        XCTAssertEqual(app.staticTexts["sleep.total.deep"].label, "—")
        capture("unstaged")
        app.terminate()
        for count in [6, 7] {
            let app = launch(String(count))
            tap(app.buttons["30-day average"], in: app)
            XCTAssertEqual(app.staticTexts["sleep.count"].label, count == 6 ?
                "6 of 7 prior nights available" : "Based on 7 of 30 nights")
            app.terminate()
        }
    }
}
