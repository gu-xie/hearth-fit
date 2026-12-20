import XCTest

/// One-off smoke test for a fresh, account-free simulator created for this task.
@MainActor
final class NativeHealthProbe: XCTestCase {
    private func tap(_ element: XCUIElement) {
        XCTAssertTrue(element.waitForExistence(timeout: 9), element.description)
        XCTAssertTrue(element.wait(for: \.isHittable, toEqual: true, timeout: 7), element.description)
        element.tap()
    }

    private func capture(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func allowWorkouts(_ app: XCUIApplication, history: String? = nil, required: Bool = true) {
        let allow = app.buttons["UIA.Health.Allow.Button"].firstMatch
        let ready = app.switches["Workouts"].firstMatch
        if required {
            XCTAssertTrue(ready.waitForExistence(timeout: 8), "Expected native HealthKit permission sheet")
        } else if !ready.waitForExistence(timeout: 4) {
            return
        }
        let both = app.staticTexts["Select All 2 Topics"].firstMatch
        if both.exists {
            tap(both)
            app.swipeUp()
        } else if ready.value as? String == "0" { tap(ready) }
        capture("Permission")
        tap(allow)
        if let history {
            let name = NSPredicate(format: "label BEGINSWITH[c] %@", history)
            let choice = app.descendants(matching: .any).matching(name).firstMatch
            if !choice.waitForExistence(timeout: 6) {
                print("CHOICES", app.debugDescription.split(separator: "\n").filter {
                    $0.contains("30 Days") || $0.contains("Recorded Data") || $0.contains("Allow.Button")
                }.suffix(10))
                capture("HistoryChoice")
            }
            tap(choice)
            capture("RangeChosen")
            tap(app.buttons["Allow"].firstMatch)
        }
        XCTAssertTrue(app.staticTexts["Health Access"].firstMatch.waitForNonExistence(timeout: 8))
    }

    private func denyWorkouts(_ app: XCUIApplication) {
        let ready = app.switches["Workouts"].firstMatch
        XCTAssertTrue(ready.waitForExistence(timeout: 8), "Expected native HealthKit permission sheet")
        let dontAllow = app.buttons["UIA.Health.DoNotAllow.Button"].firstMatch
        XCTAssertTrue(dontAllow.waitForExistence(timeout: 6), "Expected native HealthKit deny button")
        capture("DenyPermission")
        tap(dontAllow)
        // iOS shows a "Health Access" alert explaining you can turn categories on later in Health, with an OK button.
        let ok = app.alerts["Health Access"].buttons["OK"].firstMatch
        if ok.waitForExistence(timeout: 5) {
            capture("DenyOK")
            ok.tap()
        }
        XCTAssertTrue(app.staticTexts["Health Access"].firstMatch.waitForNonExistence(timeout: 8))
    }

    private func enable(_ name: String, _ app: XCUIApplication, history: String? = nil, required: Bool = true) {
        let item = app.switches[name]
        XCTAssertTrue(item.waitForExistence(timeout: 8))
        let nested = item.switches.firstMatch
        tap(nested.exists ? nested : item)
        allowWorkouts(app, history: history, required: required)
        XCTAssertTrue(item.wait(for: \.isEnabled, toEqual: true, timeout: 7))
        XCTAssertEqual(item.value as? String, "1")
    }

    private func seedFixtureRuns() {
        let seed = XCUIApplication(bundleIdentifier: "org.hearthfit.simulatorfixture")
        seed.launch()
        tap(seed.buttons["Add two runs"])
        allowWorkouts(seed, required: false)
        XCTAssertTrue(seed.staticTexts["Fixture saved"].waitForExistence(timeout: 8))
        seed.terminate()
    }

    private func launchApp(storeID: UUID, extraEnv: [String: String] = [:]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = storeID.uuidString
        app.launchEnvironment["HEARTH_TEST_HEALTH"] = "simulator"
        for (key, value) in extraEnv { app.launchEnvironment[key] = value }
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func parseAbbreviatedDate(_ raw: String) -> Date? {
        let normalized = raw.replacingOccurrences(of: "\u{202F}", with: " ").replacingOccurrences(of: "\u{00A0}", with: " ")
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US")
        formatter.dateStyle = .medium
        formatter.timeStyle = .short
        return formatter.date(from: normalized)
    }

    private func startedDate(ofRow index: Int, in app: XCUIApplication) -> Date {
        tap(app.buttons["healthHistory.\(index)"])
        let started = app.descendants(matching: .any)["healthStartedDate"].firstMatch
        XCTAssertTrue(started.waitForExistence(timeout: 6), "Missing healthStartedDate on row \(index)")
        let raw = (started.value as? String) ?? started.label
        guard let date = parseAbbreviatedDate(raw) else {
            XCTFail("Could not parse healthStartedDate value: \(raw)")
            return .distantPast
        }
        tap(app.buttons["Done"])
        return date
    }

    func testAuthorization() throws {
        guard ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] == "Hearth Fit Full History QA"
        else { throw XCTSkip("Isolated Health verification device only") }
        continueAfterFailure = false
        seedFixtureRuns()
        let app = launchApp(storeID: UUID())
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        enable("healthImport", app, history: "All Recorded Data")
        tap(app.buttons["syncHealth"])
        capture("FullHistory")
        XCTAssertFalse(app.staticTexts["healthReadLimit"].exists)
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 7))
        XCTAssertTrue(app.buttons["healthHistory.1"].exists)
        XCTAssertFalse(app.buttons["healthHistory.2"].exists)
        let cutoff = try XCTUnwrap(Calendar.current.date(byAdding: .day, value: -30, to: .now))
        let recentDate = startedDate(ofRow: 0, in: app)
        let oldDate = startedDate(ofRow: 1, in: app)
        XCTAssertGreaterThanOrEqual(recentDate, cutoff, "Expected newest run within 30 days, got \(recentDate)")
        XCTAssertLessThan(oldDate, cutoff, "Expected older run beyond 30 days in full history, got \(oldDate)")
        capture("BothRuns")
        tap(app.buttons["appleHealth"])
        enable("healthSave", app, history: "All Recorded Data", required: true)
        tap(app.buttons["syncHealth"])
        capture("CombinedSettings")
        tap(app.buttons["closeHealth"])
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertTrue(app.staticTexts["healthDelivered"].waitForExistence(timeout: 12))
        capture("HealthDelivery")
        tap(app.buttons["Done"])
        XCTAssertTrue(app.buttons["healthHistory.1"].waitForExistence(timeout: 7))
        XCTAssertTrue(app.buttons["healthHistory.2"].exists)
        XCTAssertFalse(app.buttons["healthHistory.3"].exists)
        capture("CombinedNativeJournal")
    }

    func testWriteFirstThenImportFullHistory() throws {
        guard ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] == "Hearth Fit Full History QA"
        else { throw XCTSkip("Isolated Health verification device only") }
        continueAfterFailure = false
        seedFixtureRuns()
        let app = launchApp(storeID: UUID())
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        enable("healthSave", app, required: true)
        enable("healthImport", app, history: "All Recorded Data", required: true)
        tap(app.buttons["syncHealth"])
        XCTAssertFalse(app.staticTexts["healthReadLimit"].exists)
        capture("WriteFirstCombined")
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 7))
        XCTAssertTrue(app.buttons["healthHistory.1"].exists)
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertTrue(app.staticTexts["healthDelivered"].waitForExistence(timeout: 12))
        capture("WriteFirstDelivery")
    }

    func testLimitedThirtyDayWindow() throws {
        guard ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] == "Hearth Fit Health 30d QA"
        else { throw XCTSkip("Isolated 30-day Health verification device only") }
        continueAfterFailure = false
        seedFixtureRuns()
        let app = launchApp(storeID: UUID())
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        enable("healthImport", app, history: "Past 30 Days", required: true)
        tap(app.buttons["syncHealth"])
        XCTAssertTrue(app.staticTexts["healthReadLimit"].waitForExistence(timeout: 7))
        capture("LimitedWindow30d")
        tap(app.buttons["closeHealth"])
        // Recent (~2-day-old) synthetic run IS imported; 60-day-old run IS excluded.
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 7))
        XCTAssertFalse(app.buttons["healthHistory.1"].exists)
        let cutoff = try XCTUnwrap(Calendar.current.date(byAdding: .day, value: -30, to: .now))
        let survivingDate = startedDate(ofRow: 0, in: app)
        XCTAssertGreaterThanOrEqual(survivingDate, cutoff, "Expected surviving run within 30 days, got \(survivingDate)")
        XCTAssertLessThanOrEqual(survivingDate, .now, "Expected surviving run in the past, got \(survivingDate)")
        capture("LimitedWindowFilteredJournal")
    }

    func testNativeDeniedAccessKeepsLocalLoggingUsable() throws {
        guard ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] == "Hearth Fit Health Denied QA"
        else { throw XCTSkip("Isolated denied-access Health verification device only") }
        continueAfterFailure = false
        let app = launchApp(storeID: UUID())
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        let save = app.switches["healthSave"]
        XCTAssertTrue(save.waitForExistence(timeout: 8))
        let nested = save.switches.firstMatch
        tap(nested.exists ? nested : save)
        denyWorkouts(app)
        XCTAssertEqual(save.value as? String, "0")
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS[c] 'Allow Hearth Fit'")).firstMatch.waitForExistence(timeout: 5))
        capture("DeniedWriteStatus")
        tap(app.buttons["closeHealth"])
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 6))
        capture("LocalLoggingAfterDenial")
    }

    func testCrashAfterCommitRetryProducesSingleHealthKitSample() throws {
        guard ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] == "Hearth Fit Health Retry QA"
        else { throw XCTSkip("Isolated retry Health verification device only") }
        continueAfterFailure = false
        let storeID = UUID()
        let first = launchApp(storeID: storeID, extraEnv: ["HEARTH_TEST_FAIL_AFTER_HEALTH_SAVE": "1"])
        tap(first.buttons["setup.Bodyweight"])
        tap(first.buttons["Journal"])
        tap(first.buttons["appleHealth"])
        enable("healthSave", first, required: true)
        tap(first.buttons["closeHealth"])
        tap(first.buttons["Today"])
        tap(first.buttons["start"])
        tap(first.buttons["logSet"])
        tap(first.buttons["end"])
        tap(first.buttons["Save logged sets"])
        tap(first.buttons["Journal"])
        tap(first.buttons["history.0"])
        XCTAssertFalse(first.staticTexts["healthDelivered"].exists)
        tap(first.buttons["Done"])
        tap(first.buttons["appleHealth"])
        XCTAssertTrue(first.descendants(matching: .any)["healthPendingCount"].firstMatch.waitForExistence(timeout: 7))
        let preMatch = first.descendants(matching: .any)["healthNativeMatchCount"].firstMatch
        XCTAssertTrue(preMatch.waitForExistence(timeout: 7))
        XCTAssertEqual(preMatch.value as? String, "1")
        capture("PendingAfterCommitFailure")
        first.terminate()

        // Relaunch without failure injection: retry must match existing sample and avoid duplicates.
        let second = launchApp(storeID: storeID)
        tap(second.buttons["Journal"])
        tap(second.buttons["history.0"])
        XCTAssertTrue(second.staticTexts["healthDelivered"].waitForExistence(timeout: 12))
        tap(second.buttons["Done"])
        tap(second.buttons["appleHealth"])
        XCTAssertFalse(second.descendants(matching: .any)["healthPendingCount"].exists)
        let sent = second.descendants(matching: .any)["healthSentCount"].firstMatch
        XCTAssertTrue(sent.waitForExistence(timeout: 7))
        XCTAssertEqual(sent.value as? String, "1")
        let postMatch = second.descendants(matching: .any)["healthNativeMatchCount"].firstMatch
        XCTAssertTrue(postMatch.waitForExistence(timeout: 7))
        XCTAssertEqual(postMatch.value as? String, "1")
        capture("RetryResolvedNoDuplicate")
    }
}
