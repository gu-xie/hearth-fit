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
        if ProcessInfo.processInfo.environment["HEARTH_DUO_CAPTURE"] == "1" {
            Thread.sleep(forTimeInterval: 4)
        }
    }

    private func tap(_ element: XCUIElement, in app: XCUIApplication) {
        XCTAssertTrue(element.waitForExistence(timeout: 8))
        for _ in 0..<5 where !element.isHittable { app.swipeUp() }
        XCTAssertTrue(element.isHittable)
        element.tap()
    }

    func testChartScrollAndScrub() throws {
        let app = launch()
        let cursor = app.sliders["sleep.cursor"]
        XCTAssertTrue(cursor.waitForExistence(timeout: 4))
        let initial = try XCTUnwrap(cursor.value as? String)
        let before = cursor.frame.midY
        // The stage plot is directly above the timeline slider in both layouts.
        let plot = cursor.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .withOffset(CGVector(dx: 0, dy: -85))
        let left = plot.withOffset(CGVector(dx: -cursor.frame.width * 0.2, dy: 0))
        let right = plot.withOffset(CGVector(dx: cursor.frame.width * 0.3, dy: 0))
        right.press(forDuration: 0.1, thenDragTo: left, withVelocity: .slow, thenHoldForDuration: 0.2)
        let inspected = try XCTUnwrap(cursor.value as? String)
        XCTAssertNotEqual(inspected, initial)
        XCTAssertTrue(inspected.contains("Core / Light"), inspected)

        let above = plot.withOffset(CGVector(dx: 0, dy: -120))
        plot.press(forDuration: 0.1, thenDragTo: above, withVelocity: .slow, thenHoldForDuration: 0.2)
        XCTAssertLessThan(cursor.frame.midY, before - 50)
        XCTAssertEqual(cursor.value as? String, inspected)
        capture("chart-scroll")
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

    func testOvernightVitals() {
        let rows = [
            ("sdnn", "HRV · SDNN", "62 ms"),
            ("rmssd", "HRV · RMSSD", "41 ms"),
            ("respiratory_rate", "Respiratory rate", "14.2 br/min"),
            ("oxygen_saturation", "SpO₂", "97%"),
            ("skin_temperature", "Wrist temperature", "+0.1 °C")
        ]
        for scenario in ["normal", "rmssd-only", "both-hrv", "missing-vitals", "6"] {
            let app = launch(scenario)
            for (key, label, measurement) in rows {
                let row = app.buttons["sleep.vital.\(key)"]
                XCTAssertTrue(row.waitForExistence(timeout: 5), label)
                XCTAssertEqual(row.label, label)
                let absent = scenario == "missing-vitals"
                    || (key == "sdnn" && scenario == "rmssd-only")
                    || (key == "rmssd" && ["normal", "6"].contains(scenario))
                let expected: String
                if scenario == "6" && key == "skin_temperature" {
                    expected = "— · Fewer than 7 wrist temperature nights"
                } else if absent {
                    expected = "— · No recorded samples during sleep"
                } else {
                    expected = "\(measurement) · Apple Watch"
                }
                XCTAssertEqual(row.value as? String, expected, "\(scenario) · \(key)")
            }
            // Scroll in short steps so the first and last rows fit in one capture when possible.
            let last = app.buttons["sleep.vital.skin_temperature"]
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.55))
            for _ in 0..<12 where !last.isHittable {
                start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.2)
            }
            XCTAssertTrue(last.isHittable)
            capture("vitals-" + scenario)
            app.terminate()
        }
    }

    // The native gate changes the real Duo pose through its bound driver while this app stays open.
    func testDuoFoldContinuity() async throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["HEARTH_SLEEP_FOLD"] == "1",
                          "Requires the Duo driver in run-sleep-ios-native.sh")
        let app = launch()
        XCTAssertTrue(app.isWideWindow)
        app.buttons["Previous night"].tap()
        let date = app.staticTexts["sleep.date"].label
        XCTAssertTrue(date.contains("14"))
        let cursor = app.sliders["sleep.cursor"]
        let initial = try XCTUnwrap(cursor.value as? String)
        cursor.adjust(toNormalizedSliderPosition: 0.35)
        let inspected = try XCTUnwrap(cursor.value as? String)
        XCTAssertNotEqual(initial, inspected)
        capture("hinge-start")
        for pose in ["closed", "open"] {
            tap(app.buttons["30-day average"], in: app)
            XCTAssertTrue(app.staticTexts["sleep.count"].waitForExistence(timeout: 4))
            print("Sleep hinge ready \(pose)")
            let window = app.windows.firstMatch
            for _ in 0..<90 {
                let width = window.frame.width
                if width > 0 && (width >= 720) == (pose == "open") { break }
                try await Task.sleep(for: .milliseconds(500))
            }
            XCTAssertGreaterThan(window.frame.width, 0)
            XCTAssertEqual(window.frame.width >= 720, pose == "open")
            XCTAssertEqual(app.staticTexts["sleep.date"].label, date)
            XCTAssertTrue(app.staticTexts["sleep.count"].exists)
            capture("hinge-\(pose)-average")
            tap(app.buttons["Timeline"], in: app)
            XCTAssertTrue(cursor.waitForExistence(timeout: 4))
            XCTAssertEqual(cursor.value as? String, inspected)
            capture("hinge-\(pose)-cursor")
        }
    }

    func testEntryPoints() {
        let today = launch("late", tab: "today", detail: false)
        tap(today.buttons["today.ring.sleep"], in: today)
        let stamp = today.staticTexts["today.ringDetail.timestamp"]
        XCTAssertTrue(stamp.waitForExistence(timeout: 5))
        XCTAssertEqual(stamp.label, "No sleep recorded last night")
        XCTAssertFalse(today.staticTexts["sleep.date"].exists)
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
