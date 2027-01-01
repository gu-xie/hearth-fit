import XCTest

@MainActor
final class DuoHealthV5UITests: XCTestCase {
    private func launchApp(
        extraArgs: [String] = [],
        appearance: String = "dark",
        ax3: Bool = false
    ) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if ax3 {
            app.launchArguments += [
                "-UIPreferredContentSizeCategoryName",
                "UICTContentSizeCategoryAccessibilityXL"
            ]
        }
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    private func assertNoHorizontalOverflow(
        _ element: XCUIElement,
        in windowWidth: CGFloat,
        name: String,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        let frame = element.frame
        XCTAssertGreaterThan(frame.width, 0, "\(name) should have non-zero width", file: file, line: line)
        XCTAssertGreaterThanOrEqual(frame.minX, -1.0, "\(name) overflows left edge (\(frame.minX))", file: file, line: line)
        XCTAssertLessThanOrEqual(frame.maxX, windowWidth + 1.0, "\(name) overflows right edge (\(frame.maxX) > \(windowWidth))", file: file, line: line)
    }

    func testDuoTodayDefaultsToDayRailSplitWithoutDebugFlagsAndHidesPostWorkoutCTA() throws {
        // Pin only the local clock (zero -healthv5-state / -healthv5-route / -healthv5-skip-setup args)
        // so the default-launch test never flakes near 6 PM or midnight.
        let app = launchApp(extraArgs: ["-healthv5-clock", "2026-06-15T20:30"])

        try XCTSkipUnless(app.isWideWindow, "Requires an unfolded window")

        let offline = app.buttons["onboarding.choice.offline"]
        XCTAssertTrue(offline.waitForExistence(timeout: 8))
        offline.tap()
        let skip = app.buttons["onboarding.health.notNow"]
        XCTAssertTrue(skip.waitForExistence(timeout: 5))
        skip.tap()

        // 1. Duo Today lands directly on the 45%/55% Day Rail split view by default
        let wideTabs = app.otherElements["wideTabs"]
        XCTAssertTrue(wideTabs.waitForExistence(timeout: 6))
        let leading = app.otherElements["duo.today.leading"]
        let trailing = app.scrollViews["duo.today.trailing"]
        XCTAssertTrue(leading.waitForExistence(timeout: 5))
        XCTAssertTrue(trailing.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(leading.frame.maxX, trailing.frame.minX + 2.0)
        XCTAssertTrue(app.staticTexts["today.title"].exists)

        // Clock-driven header date, evening dayMode, and suppressed morning reminder at night
        XCTAssertTrue(leading.staticTexts["Monday, Jun 15"].exists)
        XCTAssertTrue(leading.staticTexts["8:30 PM"].exists)
        XCTAssertFalse(app.staticTexts["today.reminder.headline"].exists)

        // Live evening clock automatically defaults right pane to Tomorrow preview WITHOUT requiring a completed workout
        let tomorrowPreview = app.otherElements["duo.today.tomorrowPreview"]
        XCTAssertTrue(tomorrowPreview.waitForExistence(timeout: 4))
        let trailingHeader = app.descendants(matching: .any)["duo.today.trailingHeader"].firstMatch
        XCTAssertTrue(trailingHeader.waitForExistence(timeout: 4))
        XCTAssertTrue(
            trailingHeader.label.contains("Tomorrow"),
            "Expected evening trailing header to show Tomorrow preview, got: \(trailingHeader.label)"
        )

        // Switching to Workout Controls via leading Day Rail still works and keeps post-workout CTA hidden
        let workoutTitleButton = app.buttons["today.workout.titleButton"]
        XCTAssertTrue(workoutTitleButton.waitForExistence(timeout: 4))
        workoutTitleButton.tap()
        XCTAssertTrue(app.buttons["today.controls.split.Push"].waitForExistence(timeout: 4))

        // 2. No completed workout -> post-workout CTA and Finished / Workout saved copy MUST NOT appear
        let forbiddenFinished = NSPredicate(format: "label CONTAINS[c] 'Finished'")
        let assertNoPostWorkoutState = {
            XCTAssertFalse(app.buttons["duo.today.finishOrSummary"].exists)
            XCTAssertFalse(app.buttons["Finish workout & rate effort"].exists)
            XCTAssertFalse(app.staticTexts["Finish workout & rate effort"].exists)
            XCTAssertFalse(app.staticTexts["Workout saved"].exists)
            XCTAssertEqual(app.staticTexts.matching(forbiddenFinished).count, 0)
        }
        assertNoPostWorkoutState()
        for _ in 0..<3 {
            trailing.swipeUp()
            assertNoPostWorkoutState()
        }

        // 3. Full view > opens full WorkoutView inline (keeping 5-tab bar) and back returns to split
        let fullView = app.buttons["today.workout.fullView"]
        XCTAssertTrue(fullView.waitForExistence(timeout: 4))
        fullView.tap()
        XCTAssertTrue(app.buttons["settings"].waitForExistence(timeout: 5))
        XCTAssertTrue(wideTabs.buttons["Health"].isHittable)
        let backToDayRail = app.buttons["today.fullWorkout.back"]
        XCTAssertTrue(backToDayRail.waitForExistence(timeout: 4))
        backToDayRail.tap()
        XCTAssertTrue(leading.waitForExistence(timeout: 5))
        XCTAssertTrue(trailing.waitForExistence(timeout: 5))
    }

    func testDuoWideFiveTabBarAndTodaySplitInspector() throws {
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "today",
            "-healthv5-state", "normal"
        ])

        let windowWidth = app.windows.firstMatch.frame.width
        try XCTSkipUnless(windowWidth >= 720, "Duo wide test requires a >=720pt screen (got \(windowWidth)pt)")

        // 1. Opaque full-width 5-tab bar on Duo wide
        let wideTabs = app.otherElements["wideTabs"]
        XCTAssertTrue(wideTabs.waitForExistence(timeout: 6))
        XCTAssertGreaterThan(wideTabs.frame.width, wideTabs.frame.height)
        for title in ["Today", "Week", "Muscles", "Journal", "Health"] {
            let tab = wideTabs.buttons[title]
            XCTAssertTrue(tab.exists && tab.isHittable, "Expected Duo bottom tab \(title) to be hittable")
        }

        // 2. 45%/55% split panes on Today with independent scroll containers
        let leading = app.scrollViews["duo.today.leading"]
        let trailing = app.scrollViews["duo.today.trailing"]
        XCTAssertTrue(leading.waitForExistence(timeout: 5))
        XCTAssertTrue(trailing.waitForExistence(timeout: 5))
        XCTAssertLessThanOrEqual(leading.frame.maxX, trailing.frame.minX + 2.0)

        let combinedWidth = leading.frame.width + trailing.frame.width
        let leadingRatio = leading.frame.width / max(combinedWidth, 1)
        XCTAssertGreaterThanOrEqual(leadingRatio, 0.40)
        XCTAssertLessThanOrEqual(leadingRatio, 0.50)

        // 3. Leading Day Rail shows Set 1 Revised copy + gauge; trailing shows live Workout Controls
        XCTAssertTrue(app.staticTexts["Good day to train hard"].exists)
        XCTAssertFalse(app.staticTexts["Good day to push"].exists)
        XCTAssertTrue(app.otherElements["today.wake.gauge"].exists)
        XCTAssertTrue(app.buttons["today.controls.split.Push"].exists)
        XCTAssertTrue(app.buttons["today.controls.mode.Normal"].exists)
        XCTAssertTrue(app.buttons["today.controls.toggleWarmups"].exists)
        XCTAssertFalse(app.buttons["duo.today.finishOrSummary"].exists)
        XCTAssertFalse(app.buttons["Finish workout & rate effort"].exists)

        // 4. Driving trailing inspector from leading Day Rail (Bedtime -> Tomorrow -> Readiness)
        let bedtimeToken = app.buttons["today.bedtime.token"]
        for _ in 0..<4 where !bedtimeToken.isHittable {
            leading.swipeUp()
        }
        XCTAssertTrue(bedtimeToken.waitForExistence(timeout: 4))
        bedtimeToken.tap()
        XCTAssertTrue(app.staticTexts["today.bedtimeSheet.goalValue"].waitForExistence(timeout: 4))

        let tomorrowCard = app.buttons["today.tomorrow.card"]
        for _ in 0..<3 where !tomorrowCard.isHittable {
            leading.swipeUp()
        }
        XCTAssertTrue(tomorrowCard.waitForExistence(timeout: 4))
        tomorrowCard.tap()
        XCTAssertTrue(app.staticTexts["Pull A"].waitForExistence(timeout: 4))

        // Scroll leading pane to bottom and verify >=16pt clearance above opaque tab bar
        XCTAssertGreaterThanOrEqual(wideTabs.frame.minY - tomorrowCard.frame.maxY, 15.0)
    }

    func testDuoWideEdgeTwoWorkoutsAndLivePostWorkoutInspector() throws {
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "today",
            "-healthv5-state", "edge-two-workouts"
        ])

        let windowWidth = app.windows.firstMatch.frame.width
        try XCTSkipUnless(windowWidth >= 720, "Duo wide test requires a >=720pt screen (got \(windowWidth)pt)")

        let leading = app.scrollViews["duo.today.leading"]
        let trailing = app.scrollViews["duo.today.trailing"]
        XCTAssertTrue(leading.waitForExistence(timeout: 6))
        XCTAssertTrue(trailing.waitForExistence(timeout: 6))

        XCTAssertTrue(app.staticTexts["Completed workout"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.buttons["today.controls.split.Push"].exists)

        // Tap Summary > in leading pane to open Post-Workout Summary in 55% trailing inspector
        let summaryButton = app.buttons["today.workout.summary"]
        XCTAssertTrue(summaryButton.waitForExistence(timeout: 4))
        summaryButton.tap()

        let effortBadge = app.staticTexts["healthv5.postWorkout.effortBadge"]
        XCTAssertTrue(effortBadge.waitForExistence(timeout: 4))
        XCTAssertEqual(effortBadge.label, "5/10")

        let effort8 = app.buttons["healthv5.postWorkout.effort.8"]
        XCTAssertTrue(effort8.waitForExistence(timeout: 4))
        effort8.tap()
        XCTAssertEqual(effortBadge.label, "8/10")

        // Wide Post-Workout Summary provides a clear back control returning to Workout Controls
        let wideBack = app.buttons["healthv5.postWorkout.back"]
        XCTAssertTrue(wideBack.waitForExistence(timeout: 4))
        wideBack.tap()
        XCTAssertTrue(app.buttons["today.controls.split.Push"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["healthv5.postWorkout.effortBadge"].exists)

        // When a completed workout exists, the trailing CTA can reopen summary and Done returns back
        let reopenSummary = app.buttons["duo.today.finishOrSummary"]
        for _ in 0..<6 where !reopenSummary.isHittable {
            trailing.swipeUp()
        }
        XCTAssertTrue(reopenSummary.waitForExistence(timeout: 4))
        reopenSummary.tap()
        XCTAssertTrue(effortBadge.waitForExistence(timeout: 4))

        let wideDone = app.buttons["healthv5.postWorkout.done"]
        for _ in 0..<5 where !wideDone.isHittable {
            trailing.swipeUp()
        }
        XCTAssertTrue(wideDone.waitForExistence(timeout: 4))
        wideDone.tap()
        XCTAssertTrue(app.buttons["today.controls.split.Push"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["healthv5.postWorkout.effortBadge"].exists)
    }

    func testDuoWideHealthSplitInspectorHonestyAndConflictBadge() throws {
        // 1. Default empty/unlinked Health tab: 45%/55% split, zero Why?, zero hardcoded devices
        let emptyApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health"
        ])

        let windowWidth = emptyApp.windows.firstMatch.frame.width
        try XCTSkipUnless(windowWidth >= 720, "Duo wide test requires a >=720pt screen (got \(windowWidth)pt)")

        XCTAssertTrue(emptyApp.scrollViews["duo.health.leading"].waitForExistence(timeout: 6))
        XCTAssertTrue(emptyApp.scrollViews["duo.health.trailing"].waitForExistence(timeout: 6))
        XCTAssertTrue(emptyApp.staticTexts["healthv5.status.notLinked"].waitForExistence(timeout: 4))
        for whyID in [
            "healthv5.why.readiness",
            "healthv5.why.sleep",
            "healthv5.why.hrv",
            "healthv5.why.rhr",
            "healthv5.why.activityLoad",
            "healthv5.detail.why.readiness"
        ] {
            XCTAssertFalse(emptyApp.buttons[whyID].exists, "Expected \(whyID) to be hidden when unlinked")
        }
        let forbiddenPredicate = NSPredicate(
            format: "label CONTAINS[c] 'Ultra 3' OR label CONTAINS[c] 'Fitbit' OR label CONTAINS[c] 'Peloton'"
        )
        XCTAssertEqual(emptyApp.staticTexts.matching(forbiddenPredicate).count, 0)
        emptyApp.terminate()

        // 2. Building baseline state: Polish #1 "Why no score yet?" (never "Why —?")
        let buildingApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "building"
        ])
        XCTAssertTrue(buildingApp.scrollViews["duo.health.leading"].waitForExistence(timeout: 6))
        let whyNoScore = buildingApp.buttons["healthv5.why.readiness"]
        XCTAssertTrue(whyNoScore.waitForExistence(timeout: 4))
        XCTAssertEqual(whyNoScore.label, "Why no score yet?")
        XCTAssertFalse(buildingApp.buttons["Why —?"].exists)
        buildingApp.terminate()

        // 3. Conflict state: Health tab shows "!" badge and defaults trailing pane to Review Queue
        let conflictApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "conflict"
        ])
        let wideTabs = conflictApp.otherElements["wideTabs"]
        XCTAssertTrue(wideTabs.waitForExistence(timeout: 6))
        XCTAssertEqual(wideTabs.buttons["Health"].value as? String, "!")
        XCTAssertTrue(conflictApp.scrollViews["duo.health.leading"].waitForExistence(timeout: 4))
        XCTAssertTrue(conflictApp.scrollViews["duo.health.trailing"].waitForExistence(timeout: 4))
        XCTAssertTrue(conflictApp.buttons["healthv5.triage.conflict.keepLocal"].waitForExistence(timeout: 4))
        XCTAssertTrue(conflictApp.buttons["healthv5.triage.conflict.keepRemote"].exists)

        // Switching trailing inspector via leading pane rows works live
        let sleepRow = conflictApp.buttons["healthv5.open.sleep"]
        if !sleepRow.isHittable {
            conflictApp.scrollViews["duo.health.leading"].swipeUp()
        }
        XCTAssertTrue(sleepRow.waitForExistence(timeout: 4))
        sleepRow.tap()
        XCTAssertTrue(conflictApp.staticTexts["healthv5.sleep.selectionReason"].waitForExistence(timeout: 4))
    }

    func testDuoWideAX3SingleColumnReflowZeroOverflow() throws {
        // Measure default-type Duo tab bar button height first so we can verify Dynamic Type scaling at AX3.
        let defaultApp = launchApp(
            extraArgs: [
                "-healthv5-skip-setup",
                "-healthv5-tab", "today",
                "-healthv5-state", "normal"
            ],
            ax3: false
        )
        let defaultWindowWidth = defaultApp.windows.firstMatch.frame.width
        try XCTSkipUnless(defaultWindowWidth >= 720, "Duo wide test requires a >=720pt screen (got \(defaultWindowWidth)pt)")
        let defaultTabs = defaultApp.otherElements["wideTabs"]
        XCTAssertTrue(defaultTabs.waitForExistence(timeout: 6))
        let defaultTabHeight = defaultTabs.buttons["Today"].frame.height
        defaultApp.terminate()

        let app = launchApp(
            extraArgs: [
                "-healthv5-skip-setup",
                "-healthv5-tab", "today",
                "-healthv5-state", "normal"
            ],
            ax3: true
        )

        let windowWidth = app.windows.firstMatch.frame.width
        try XCTSkipUnless(windowWidth >= 720, "Duo wide test requires a >=720pt screen (got \(windowWidth)pt)")

        // Opaque 5-tab bar remains visible, hittable, scaled with Dynamic Type (> default height),
        // and free of horizontal overlap or vertical clipping at AX3.
        let wideTabs = app.otherElements["wideTabs"]
        XCTAssertTrue(wideTabs.waitForExistence(timeout: 6))
        let tabTitles = ["Today", "Week", "Muscles", "Journal", "Health"]
        var previousMaxX: CGFloat = -1
        for title in tabTitles {
            let tab = wideTabs.buttons[title]
            XCTAssertTrue(tab.exists && tab.isHittable, "Expected AX3 Duo bottom tab \(title) to be hittable")
            assertNoHorizontalOverflow(tab, in: windowWidth, name: "wideTabs.\(title)")
            XCTAssertGreaterThan(
                tab.frame.height,
                defaultTabHeight + 6.0,
                "Expected AX3 Duo tab '\(title)' to scale taller than default (\(tab.frame.height) vs \(defaultTabHeight))"
            )
            XCTAssertGreaterThanOrEqual(
                tab.frame.minY,
                wideTabs.frame.minY - 1.0,
                "AX3 Duo tab '\(title)' clipped at top of wideTabs"
            )
            XCTAssertLessThanOrEqual(
                tab.frame.maxY,
                wideTabs.frame.maxY + 1.0,
                "AX3 Duo tab '\(title)' clipped at bottom of wideTabs"
            )
            if previousMaxX >= 0 {
                XCTAssertLessThanOrEqual(
                    previousMaxX,
                    tab.frame.minX + 1.0,
                    "AX3 Duo tab '\(title)' overlaps previous tab (\(previousMaxX) > \(tab.frame.minX))"
                )
            }
            previousMaxX = tab.frame.maxX
        }

        // At AX3 (> .xxLarge), Today reflows cleanly to single column with 0px horizontal overflow
        XCTAssertFalse(app.scrollViews["duo.today.leading"].exists)
        XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 5))
        assertNoHorizontalOverflow(app.staticTexts["today.title"], in: windowWidth, name: "today.title")
        if app.otherElements["today.wake.gauge"].exists {
            assertNoHorizontalOverflow(app.otherElements["today.wake.gauge"], in: windowWidth, name: "today.wake.gauge")
        }

        // Health tab at AX3 also reflows cleanly to single column with 0px horizontal overflow
        wideTabs.buttons["Health"].tap()
        XCTAssertFalse(app.scrollViews["duo.health.leading"].exists)
        let readinessScore = app.staticTexts["healthv5.readiness.score"]
        XCTAssertTrue(readinessScore.waitForExistence(timeout: 5))
        assertNoHorizontalOverflow(readinessScore, in: windowWidth, name: "healthv5.readiness.score")
        let readinessGauge = app.otherElements["healthv5.readiness.gauge"]
        if readinessGauge.exists {
            assertNoHorizontalOverflow(readinessGauge, in: windowWidth, name: "healthv5.readiness.gauge")
        }
    }
}
