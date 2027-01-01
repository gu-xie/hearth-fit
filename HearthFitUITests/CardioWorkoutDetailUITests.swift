import XCTest

/// Permanent RC gate (#115): verifies workout detail invariants on iPhone 18 Pro and folded iPhone Duo:
///   (a) No 24/36/48-hour recovery estimate anywhere (text, label, accessibility string).
///   (b) Tomorrow line sits directly below the strain strip and is fully above the fold at default text size.
///   (c) Tomorrow line equals Week's #110 suggestion for the same day.
@MainActor
final class CardioWorkoutDetailUITests: XCTestCase {
    private static let forbiddenPatterns = [
        #"\b(?:24|36|48)\s*[-]?\s*(?:h|hr|hrs|hour|hours)\b"#,
        #"\brecovery\s+estimate\b"#,
        #"\bhours?\s+to\s+recover\b"#,
        #"affects\s+the\s+training\s+estimate"#,
    ]

    private static let weekActivities = [
        "Full body", "Push", "Pull", "Legs", "Upper", "Lower", "Cardio", "Rest",
    ]

    func testLiveWorkoutDetailMatchesWeekNoRecoveryHoursAndTomorrowAboveFold() {
        continueAfterFailure = false

        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_HEALTH"] = "fixture"
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = "light"
        app.launchArguments += [
            "-AppleLanguages", "(en)", "-AppleLocale", "en_US",
            "-healthv5-skip-setup", "-healthv5-tab", "journal", "-healthv5-state", "low",
        ]
        app.launch()

        // Enable fixture Health import so Journal & Week show the synthetic Running cardio workout.
        let healthButton = app.buttons["appleHealth"]
        if healthButton.waitForExistence(timeout: 6) {
            healthButton.tap()
            let importSwitch = app.switches["healthImport"]
            if importSwitch.waitForExistence(timeout: 5) {
                let nested = importSwitch.switches.firstMatch
                let target = nested.exists ? nested : importSwitch
                let value = (target.value as? String) ?? (importSwitch.value as? String) ?? ""
                if value == "0" || value.lowercased() == "off" {
                    target.tap()
                }
            }
            let closeHealth = app.buttons["closeHealth"]
            if closeHealth.waitForExistence(timeout: 4) {
                closeHealth.tap()
            }
        }

        // 1. Read Week's Tomorrow suggestion (#110) for the current day.
        app.buttons["Week"].tap()
        XCTAssertTrue(app.buttons["day.0"].waitForExistence(timeout: 8), "Week rings did not load")
        capture("week-before-detail")
        let weekSuggestion = extractWeekSuggestion(from: app)

        // 2. Open imported Running cardio workout detail from Journal.
        app.buttons["Journal"].tap()
        let runRow = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'Running'")).firstMatch
        XCTAssertTrue(runRow.waitForExistence(timeout: 8), "Imported Running row not found in Journal")
        runRow.tap()

        let webView = app.webViews.firstMatch
        XCTAssertTrue(webView.waitForExistence(timeout: 8), "CardioReport WKWebView did not open")
        let tomorrowButton = webView.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] 'Tomorrow' OR label CONTAINS[c] 'No suggestion yet'")
        ).firstMatch
        let tomorrowText = webView.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] 'Tomorrow'")
        ).firstMatch
        XCTAssertTrue(
            tomorrowButton.waitForExistence(timeout: 8) || tomorrowText.waitForExistence(timeout: 4),
            "Tomorrow line not found in CardioReport"
        )
        capture("workout-detail-live")

        // (a) Assert zero 24/36/48-hour recovery estimate anywhere in text, labels, or accessibility tree.
        let treeDump = webView.debugDescription
        for pattern in Self.forbiddenPatterns {
            let regex = try! NSRegularExpression(pattern: pattern, options: [.caseInsensitive])
            let range = NSRange(treeDump.startIndex..<treeDump.endIndex, in: treeDump)
            XCTAssertNil(
                regex.firstMatch(in: treeDump, options: [], range: range),
                "(a) Forbidden recovery estimate matched pattern '\(pattern)' in workout detail accessibility tree"
            )
        }

        // (b) Assert Tomorrow line sits directly below the strain strip and is fully above the fold.
        let windowFrame = app.windows.firstMatch.frame
        let strainEl = webView.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS[c] 'strain'")
        ).firstMatch
        let tomorrowEl: XCUIElement = tomorrowButton.exists ? tomorrowButton : tomorrowText
        let tomorrowFrame = tomorrowEl.frame
        XCTAssertFalse(tomorrowFrame.isEmpty, "(b) Tomorrow line frame is empty")
        if strainEl.exists && !strainEl.frame.isEmpty {
            XCTAssertGreaterThanOrEqual(
                tomorrowFrame.minY,
                strainEl.frame.minY,
                "(b) Tomorrow line (\(tomorrowFrame)) must sit below strain strip (\(strainEl.frame))"
            )
        }
        XCTAssertLessThanOrEqual(
            tomorrowFrame.maxY,
            windowFrame.maxY,
            "(b) Tomorrow line extends below the fold: bottom=\(tomorrowFrame.maxY) > window=\(windowFrame.maxY)"
        )

        // (c) Assert Tomorrow line matches Week's suggestion for the same day.
        let tomorrowCombined = [tomorrowEl.label, tomorrowEl.value as? String ?? ""].joined(separator: " ")
        if let expected = weekSuggestion {
            XCTAssertTrue(
                tomorrowCombined.localizedCaseInsensitiveContains(expected),
                "(c) Workout detail Tomorrow '\(tomorrowCombined)' does not match Week suggestion '\(expected)'"
            )
        } else {
            XCTAssertTrue(
                tomorrowCombined.localizedCaseInsensitiveContains("No suggestion yet")
                    || webView.staticTexts["No suggestion yet"].exists,
                "(c) Expected 'No suggestion yet' when Week has no suggestion, got '\(tomorrowCombined)'"
            )
        }
    }

    func testUnfoldedDuoWeekPreselectsTodayInRightPane() throws {
        continueAfterFailure = false

        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = "light"
        app.launchArguments += [
            "-AppleLanguages", "(en)", "-AppleLocale", "en_US",
            "-healthv5-skip-setup", "-healthv5-tab", "week", "-healthv5-state", "day1",
            "-healthv5-clock", "2026-10-15T14:15", "-week-activity-fixture",
        ]
        app.launch()

        let windowWidth = app.windows.firstMatch.frame.width
        try XCTSkipUnless(windowWidth >= 720, "Unfolded Duo Week test requires wide screen >=720pt (got \(windowWidth)pt)")

        if !app.buttons["day.0"].waitForExistence(timeout: 3) {
            app.buttons["Week"].tap()
        }
        XCTAssertTrue(app.buttons["day.0"].waitForExistence(timeout: 10), "Week rings did not load")
        let timelineDate = app.staticTexts["week.timeline.date"]
        XCTAssertTrue(timelineDate.waitForExistence(timeout: 6), "Right-pane timeline date missing on unfolded Duo")
        XCTAssertTrue(
            timelineDate.label.contains("15"),
            "Expected today (Oct 15) preselected in unfolded Duo right pane, got '\(timelineDate.label)'"
        )
        capture("duo-unfolded-week-light")
    }

    private func extractWeekSuggestion(from app: XCUIApplication) -> String? {
        let elements = app.descendants(matching: .any).matching(
            NSPredicate(format: "label CONTAINS[c] 'Suggestion · Tomorrow' OR label CONTAINS[c] 'day'")
        )
        for idx in 0..<min(elements.count, 30) {
            let label = elements.element(boundBy: idx).label
            guard label.localizedCaseInsensitiveContains("Suggestion") || label.localizedCaseInsensitiveContains("Tomorrow") else {
                continue
            }
            for activity in Self.weekActivities {
                if label.localizedCaseInsensitiveContains("\(activity) day") {
                    return activity
                }
            }
        }
        return nil
    }

    private func capture(_ name: String) {
        let image = XCTAttachment(
            data: XCUIScreen.main.screenshot().pngRepresentation,
            uniformTypeIdentifier: "public.png"
        )
        image.name = name + ".png"
        image.lifetime = .keepAlways
        add(image)
    }
}
