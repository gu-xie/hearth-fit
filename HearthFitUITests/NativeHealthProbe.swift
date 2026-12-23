import XCTest

/// Native authorization only. Each test requires a fresh, account-free simulator
/// with its own exact name. No fixture app, seeded Health records or write access.
@MainActor
final class NativeHealthProbe: XCTestCase {
    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 8), file: file, line: line)
        XCTAssertTrue(element.wait(for: \.isHittable, toEqual: true, timeout: 6), file: file, line: line)
        element.tap()
    }

    private func toggle(_ name: String, in app: XCUIApplication) {
        let item = app.switches[name]
        XCTAssertTrue(item.waitForExistence(timeout: 8))
        let nested = item.switches.firstMatch
        tap(nested.exists ? nested : item)
    }

    private func begin(on simulator: String) throws -> XCUIApplication {
        #if targetEnvironment(simulator)
        guard ProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] == simulator else {
            throw XCTSkip("Use a fresh isolated simulator named \(simulator)")
        }
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_HEALTH"] = "simulator"
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.openGymChoices()
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["setup.next"])
        tap(app.buttons["setup.next"])
        let status = app.staticTexts["setup.healthStatus"]
        let permission = app.buttons["setup.healthAction"]
        XCTAssertTrue(permission.waitForExistence(timeout: 8))
        XCTAssertTrue(permission.wait(for: \.isEnabled, toEqual: true, timeout: 8))
        XCTAssertTrue(status.label.contains("ask to read workouts"), status.label)
        XCTAssertFalse(app.switches["healthSave"].exists)
        XCTAssertFalse(app.switches["healthMetrics"].exists)
        XCTAssertFalse(app.switches["Workouts"].firstMatch.exists)
        tap(permission)
        XCTAssertTrue(app.switches["Workouts"].firstMatch.waitForExistence(timeout: 20),
                      "Expected a native prompt on a fresh simulator")
        XCTAssertEqual(app.switches.matching(identifier: "Workouts").count, 1, "Only request permission to read workouts")
        XCTAssertFalse(app.switches["Heart Rate"].firstMatch.exists)
        return app
        #else
        throw XCTSkip("Native Health probes are simulator only")
        #endif
    }

    private func verifySetupAndOpenJournal(_ app: XCUIApplication, limited: Bool) {
        let status = app.staticTexts["setup.healthStatus"]
        XCTAssertTrue(status.wait(for: \.label, toEqual: "No workouts visible", timeout: 15), status.label)
        XCTAssertEqual(app.staticTexts["setup.healthLimit"].exists, limited)
        XCTAssertTrue(app.staticTexts["setup.healthDetail"].label.contains("Apps and Services"))
        let action = app.buttons["setup.healthAction"]
        tap(action)
        XCTAssertTrue(action.wait(for: \.isEnabled, toEqual: true, timeout: 8))
        XCTAssertEqual(status.label, "No workouts visible")
        XCTAssertFalse(app.switches["Workouts"].firstMatch.exists)
        tap(app.buttons["setup.next"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        XCTAssertTrue(app.switches["healthImport"].waitForExistence(timeout: 8))
    }

    private func allowWorkouts(in app: XCUIApplication, history: String) {
        let read = app.switches["Workouts"].firstMatch
        if read.value as? String == "0" { tap(read) }
        tap(app.buttons["UIA.Health.Allow.Button"].firstMatch)
        if #available(iOS 27, *) { chooseHistory(history, in: app) }
    }

    private func chooseHistory(_ history: String, in app: XCUIApplication, required: Bool = true) {
        let name = NSPredicate(format: "label BEGINSWITH[c] %@", history)
        let choice = app.descendants(matching: .any).matching(name).firstMatch
        if !required && !choice.waitForExistence(timeout: 5) { return }
        tap(choice)
        tap(app.buttons["Allow"].firstMatch)
    }

    private func allowMetrics(in app: XCUIApplication) {
        tap(app.buttons["appleHealth"])
        let toggleMetrics = app.switches["healthMetrics"]
        XCTAssertTrue(toggleMetrics.waitForExistence(timeout: 8))
        XCTAssertTrue(toggleMetrics.wait(for: \.isEnabled, toEqual: true, timeout: 8))
        toggle("healthMetrics", in: app)

        // Adding metrics must present a new Health sheet. Topic counts vary
        // across OS versions because Apple groups related read permissions.
        let allow = app.buttons["UIA.Health.Allow.Button"].firstMatch
        XCTAssertTrue(allow.waitForExistence(timeout: 8))
        let selectAll = NSPredicate(format: "label BEGINSWITH[c] 'Select All' OR label ==[c] 'Turn On All'")
        let all = app.descendants(matching: .any).matching(selectAll).firstMatch
        if all.waitForExistence(timeout: 3) {
            tap(all)
        } else {
            let heart = app.switches["Heart Rate"].firstMatch
            XCTAssertTrue(heart.waitForExistence(timeout: 6))
            if heart.value as? String == "0" { tap(heart) }
        }
        if !allow.isHittable { app.swipeUp() }
        tap(allow)
        if #available(iOS 27, *) {
            chooseHistory("All Recorded Data", in: app, required: false)
        }
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: toggleMetrics)
        XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 8), .completed)
        XCTAssertEqual(app.switches["healthImport"].value as? String, "1")
    }

    private func verifyEmptyHistory(in app: XCUIApplication, limited: Bool) {
        let refresh = app.buttons["syncHealth"]
        XCTAssertTrue(refresh.waitForExistence(timeout: 8))
        XCTAssertTrue(refresh.wait(for: \.isEnabled, toEqual: true, timeout: 8))
        tap(refresh)
        XCTAssertTrue(refresh.wait(for: \.isEnabled, toEqual: true, timeout: 8))
        let empty = app.staticTexts["healthNoWorkouts"]
        if !empty.isHittable { app.swipeUp() }
        XCTAssertTrue(empty.waitForExistence(timeout: 8))
        XCTAssertEqual(app.staticTexts["healthReadLimit"].exists, limited)
        XCTAssertFalse(app.switches["healthSave"].exists)
        tap(app.buttons["closeHealth"])
        XCTAssertFalse(app.buttons["healthHistory.0"].exists)
    }

    private func verifyLocalLogging(in app: XCUIApplication) {
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
        tap(app.buttons["Journal"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 8))
        XCTAssertFalse(app.buttons["healthHistory.0"].exists)
    }

    func testAuthorization() throws {
        let app = try begin(on: "Hearth Fit Read Only QA")
        allowWorkouts(in: app, history: "All Recorded Data")
        verifySetupAndOpenJournal(app, limited: false)
        XCTAssertTrue(app.switches["healthMetrics"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.switches["healthMetrics"].value as? String, "0")
        verifyEmptyHistory(in: app, limited: false)
        allowMetrics(in: app)
        verifyEmptyHistory(in: app, limited: false)
        verifyLocalLogging(in: app)
    }

    func testLimitedThirtyDayWindow() throws {
        guard #available(iOS 27, *) else { throw XCTSkip("History limits require iOS 27") }
        let app = try begin(on: "Hearth Fit Health 30d QA")
        allowWorkouts(in: app, history: "Past 30 Days")
        verifySetupAndOpenJournal(app, limited: true)
        verifyEmptyHistory(in: app, limited: true)
    }

    func testNativeDeniedAccessKeepsLocalLoggingUsable() throws {
        let app = try begin(on: "Hearth Fit Health Denied QA")
        tap(app.buttons["UIA.Health.DoNotAllow.Button"].firstMatch)
        let ok = app.alerts["Health Access"].buttons["OK"].firstMatch
        if ok.waitForExistence(timeout: 5) { ok.tap() }
        // HealthKit reports the same empty read result for denial and no data.
        verifySetupAndOpenJournal(app, limited: false)
        verifyEmptyHistory(in: app, limited: false)
        verifyLocalLogging(in: app)
    }
}
