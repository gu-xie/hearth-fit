import XCTest

@MainActor
final class TodayDayRailUITests: XCTestCase {
    private func launchV5(
        state: String? = "normal",
        route: String? = nil,
        reminderPrompt: String? = nil,
        clock: String? = nil,
        storeID: String = UUID().uuidString,
        extraArgs: [String] = [],
        appearance: String = "dark"
    ) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = storeID
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchArguments += ["-healthv5-skip-setup", "-healthv5-tab", "today"]
        if let state {
            app.launchArguments += ["-healthv5-state", state]
        }
        if let route {
            app.launchArguments += ["-healthv5-route", route]
        }
        if let reminderPrompt {
            app.launchArguments += ["-healthv5-reminder-prompt", reminderPrompt]
        }
        if let clock {
            app.launchArguments += ["-healthv5-clock", clock]
        }
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    private func scrollTo(_ element: XCUIElement, in app: XCUIApplication, maxSwipes: Int = 8) {
        for _ in 0..<maxSwipes where !element.exists || !element.isHittable {
            app.swipeUp()
        }
    }

    private func assertTodayClock(_ app: XCUIApplication, time: String, primaryAction: String) {
        let date = app.staticTexts["today.dateSubtitle"]
        XCTAssertTrue(date.waitForExistence(timeout: 8))
        XCTAssertEqual(date.label, "Monday, Jun 15")
        XCTAssertEqual(app.staticTexts["today.headerChip"].label, time)
        XCTAssertEqual(app.buttons["today.nowPill"].label, "Now, \(time).")
        XCTAssertEqual(app.buttons["today.hero.primaryLink"].label, primaryAction)
    }

    private func assertCompactVerdictAndReturnToNow(_ app: XCUIApplication, verdict: String) {
        app.scrollViews.firstMatch.swipeUp()
        let compact = app.otherElements["today.hero.compact"]
        XCTAssertTrue(compact.waitForExistence(timeout: 5))
        XCTAssertTrue(compact.staticTexts[verdict].isHittable)
        compact.buttons["today.hero.compactNow"].tap()
        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 5))
        XCTAssertEqual(headline.label, verdict)
    }

    func testLaunchHasNoModalOnFirstRunAndReturningDayRail() {
        continueAfterFailure = false
        let app = XCUIApplication()
        let id = UUID().uuidString
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = id
        app.launch()
        assertUnobstructed(app, anchor: app.buttons["onboarding.choice.google"])
        XCTAssertTrue(app.buttons["onboarding.choice.offline"].exists)
        app.terminate()

        for state in ["permission", "day1", "conflict", "empty"] {
            let rail = launchV5(state: state, reminderPrompt: "show", clock: "2026-06-16T08:15", storeID: id)
            let verdict = rail.staticTexts["today.wake.headline"]
            assertUnobstructed(rail, anchor: verdict)
            let wide = rail.isWideWindow
            XCTAssertEqual(rail.otherElements["duo.today.split"].exists, wide)
            XCTAssertLessThan(verdict.frame.maxY, rail.workoutTabFrame.minY)
            if state == "permission" || state == "empty" {
                let prompt = rail.staticTexts[state == "permission" ? "Sleep and heartbeat access is off" : "Connect your Mac mini"]
                XCTAssertTrue(prompt.waitForExistence(timeout: 3))
                if wide {
                    XCTAssertGreaterThan(prompt.frame.minX, verdict.frame.maxX)
                } else {
                    XCTAssertGreaterThan(prompt.frame.minY, verdict.frame.maxY)
                }
                if state == "permission" {
                    let image = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
                    image.name = "today-permission.png"
                    image.lifetime = .keepAlways
                    add(image)
                }
            }
            rail.terminate()
        }
    }

    private func assertUnobstructed(_ app: XCUIApplication, anchor: XCUIElement) {
        XCTAssertTrue(anchor.waitForExistence(timeout: 8))
        XCTAssertFalse(app.sheets.firstMatch.waitForExistence(timeout: 1))
        XCTAssertFalse(app.alerts.firstMatch.exists)
        XCTAssertFalse(app.dialogs.firstMatch.exists)
        XCTAssertFalse(app.popovers.firstMatch.exists)
        XCTAssertTrue(anchor.isHittable)
    }

    func testMorningDayRailAboveTheFoldPolish2AndPolish3() {
        let app = launchV5(state: "normal", reminderPrompt: "show")

        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 8))
        XCTAssertEqual(headline.label, "Good day to train hard")
        XCTAssertFalse(app.staticTexts["Good day to push"].exists)

        let whyBtn = app.buttons["today.wake.why"]
        XCTAssertTrue(whyBtn.exists)
        XCTAssertTrue(whyBtn.label.contains("Why 82?"))

        // Both Wake and Planned Workout must be visible above the fold on 393x852!
        let tabFrame = app.workoutTabFrame
        let workoutTitle = app.buttons["today.workout.titleButton"]
        XCTAssertTrue(workoutTitle.waitForExistence(timeout: 5))
        XCTAssertLessThan(workoutTitle.frame.maxY, tabFrame.minY)

        // Polish #3: On 393px screens, Customize stacks cleanly BELOW workout stats.
        let stats = app.staticTexts["today.workout.stats"]
        let customize = app.buttons["today.workout.customize"]
        XCTAssertTrue(stats.exists)
        XCTAssertTrue(customize.exists)
        XCTAssertGreaterThanOrEqual(customize.frame.minY, stats.frame.maxY - 2.0)

        // Polish #2: Reminder prompt sits AFTER Planned Workout, exact copy, no "Local only" / "No server push".
        let reminderHeadline = app.staticTexts["today.reminder.headline"]
        scrollTo(reminderHeadline, in: app, maxSwipes: 3)
        XCTAssertTrue(reminderHeadline.waitForExistence(timeout: 5))
        XCTAssertEqual(reminderHeadline.label, "Get a quiet nudge when your day is ready")
        XCTAssertGreaterThanOrEqual(reminderHeadline.frame.minY, customize.frame.maxY - 4.0)

        let forbiddenCopy = NSPredicate(format: "label CONTAINS[c] 'Local only' OR label CONTAINS[c] 'No server push'")
        XCTAssertEqual(app.staticTexts.matching(forbiddenCopy).count, 0)

        let time730 = app.buttons["today.reminder.time.7:30 AM"]
        scrollTo(time730, in: app, maxSwipes: 2)
        XCTAssertTrue(time730.waitForExistence(timeout: 4))
        time730.tap()

        let notNow = app.buttons["today.reminder.notNow"]
        scrollTo(notNow, in: app, maxSwipes: 2)
        notNow.tap()
        XCTAssertFalse(reminderHeadline.waitForExistence(timeout: 2))
    }

    func testOneTapWorkoutControlsSplitModePinSwapPrefAndWarmups() {
        let app = launchV5(state: "normal")

        let customize = app.buttons["today.workout.customize"]
        XCTAssertTrue(customize.waitForExistence(timeout: 8))
        customize.tap()

        // The scorecard stays expanded until the user scrolls through the controls.
        XCTAssertEqual(customize.value as? String, "Expanded")
        XCTAssertEqual(app.staticTexts["today.wake.headline"].label, "Good day to train hard")

        // 8 split pills + 3 mode pills + Mix
        for split in ["Push", "Pull", "Legs", "Upper", "Lower", "Full Body", "Cardio", "Rest"] {
            XCTAssertTrue(app.buttons["today.controls.split.\(split)"].exists, "Missing split \(split)")
        }
        for mode in ["Normal", "Quick", "Light"] {
            XCTAssertTrue(app.buttons["today.controls.mode.\(mode)"].exists, "Missing mode \(mode)")
        }
        XCTAssertTrue(app.buttons["today.controls.mix"].exists)

        // Heavy compound warm-up ramp auto-expanded with separate checkmarks from working sets.
        let warmupToggle = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'today.controls.warmupToggle.'")).firstMatch
        scrollTo(warmupToggle, in: app, maxSwipes: 4)
        XCTAssertTrue(warmupToggle.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["today.hero.compactNow"].waitForExistence(timeout: 5))

        let warmupCheck = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'today.controls.warmupSet.'")).firstMatch
        scrollTo(warmupCheck, in: app, maxSwipes: 3)
        XCTAssertTrue(warmupCheck.exists)
        warmupCheck.tap()
        XCTAssertEqual(warmupCheck.value as? String, "Completed")

        // Pin toggles to Pinned
        let pinBtn = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'today.controls.pin.'")).firstMatch
        if !pinBtn.isHittable { app.swipeDown() }
        XCTAssertTrue(pinBtn.waitForExistence(timeout: 4))
        pinBtn.tap()
        XCTAssertTrue(pinBtn.isSelected)

        // Swap -> Choose a replacement -> Undo
        let swapBtn = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'today.controls.swap.'")).firstMatch
        XCTAssertTrue(swapBtn.exists)
        swapBtn.tap()
        XCTAssertTrue(app.navigationBars["Choose a replacement"].waitForExistence(timeout: 5))
        let replacement = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'today.swap.option.'")).firstMatch
        XCTAssertTrue(replacement.waitForExistence(timeout: 4))
        replacement.tap()

        let undoSwap = app.buttons["today.toast.undoSwap"]
        XCTAssertTrue(undoSwap.waitForExistence(timeout: 5))
        undoSwap.tap()
        XCTAssertFalse(undoSwap.waitForExistence(timeout: 2))

        // Like / Avoid -> More often + reason -> Save
        let prefBtn = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'today.controls.pref.'")).firstMatch
        XCTAssertTrue(prefBtn.waitForExistence(timeout: 4))
        prefBtn.tap()
        XCTAssertTrue(app.staticTexts["How often should this exercise appear?"].waitForExistence(timeout: 5))
        app.buttons["today.pref.choice.More often"].tap()
        app.buttons["today.pref.reason.Joint discomfort"].tap()
        app.buttons["today.pref.save"].tap()
        XCTAssertTrue(app.staticTexts["Reason: Joint discomfort"].waitForExistence(timeout: 5))
    }

    func testLowReadinessLighterPlanAndUndo() {
        let app = launchV5(state: "low")

        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 8))
        XCTAssertEqual(headline.label, "Lighter day suggested")

        let useLighter = app.buttons["today.lighter.use"]
        scrollTo(useLighter, in: app, maxSwipes: 3)
        XCTAssertTrue(useLighter.waitForExistence(timeout: 5))
        useLighter.tap()

        let inlineUndo = app.buttons["today.lighter.inlineUndo"]
        XCTAssertTrue(inlineUndo.waitForExistence(timeout: 5))
        inlineUndo.tap()
        XCTAssertTrue(useLighter.waitForExistence(timeout: 5))
    }

    func testFirstWeekDay1Day4Day7AndNight7ReadyTransition() {
        // Day 1: 0 of 7 nights, Polish #1 "Why no score yet?" (never "Why —?"), active workout ready.
        let day1 = launchV5(state: "day1", reminderPrompt: "show")
        XCTAssertTrue(day1.staticTexts["today.wake.headline"].waitForExistence(timeout: 8))
        XCTAssertEqual(day1.staticTexts["today.wake.headline"].label, "Follow your usual plan")
        let whyDay1 = day1.buttons["today.wake.why"]
        XCTAssertTrue(whyDay1.exists)
        XCTAssertTrue(whyDay1.label.contains("Why no score yet?"))
        XCTAssertFalse(whyDay1.label.contains("Why —?"))
        XCTAssertTrue(day1.staticTexts["today.wake.reason"].label.contains("Baseline in 7 nights"))
        XCTAssertTrue(day1.buttons["today.workout.start"].exists)
        day1.terminate()

        // Day 4: 3 of 7 nights, real sleep logged.
        let day4 = launchV5(state: "day4")
        XCTAssertTrue(day4.staticTexts["today.wake.reason"].waitForExistence(timeout: 8))
        XCTAssertTrue(day4.staticTexts["today.wake.reason"].label.contains("Baseline in 4 nights"))
        XCTAssertTrue(day4.staticTexts["today.wake.reason"].label.contains("7h 35m"))
        day4.terminate()

        // The timeline has no simulation control. Use the same store before and after night seven.
        let storeID = UUID().uuidString
        let day7 = launchV5(state: "day7", storeID: storeID)
        let dots = day7.otherElements["today.wake.baselineDots"]
        XCTAssertTrue(dots.waitForExistence(timeout: 8))
        XCTAssertEqual(dots.label, "Baseline progress: 6 of 7 nights")
        XCTAssertEqual(day7.buttons["today.wake.why"].label, "Why no score yet?")
        XCTAssertTrue(day7.buttons["today.workout.titleButton"].label.contains("30-min Tempo Run"))
        day7.terminate()

        let ready = launchV5(state: "day7-ready", storeID: storeID)
        let headline = ready.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 8))
        XCTAssertEqual(headline.label, "Good day for steady training")
        XCTAssertFalse(ready.otherElements["today.wake.baselineDots"].exists)
        XCTAssertEqual(ready.otherElements["today.wake.baselineReadyBar"].label,
                       "7 of 7 nights recorded. Baseline ready.")
        XCTAssertEqual(ready.buttons["today.wake.why"].label, "Why 68?")
        XCTAssertTrue(ready.buttons["today.workout.titleButton"].label.contains("30-min Tempo Run"))
    }

    func testFiveEdgeDaysAndPolish4CollapsedAlerts() {
        // 1. Rest day
        let restApp = launchV5(state: "edge-rest")
        XCTAssertTrue(restApp.staticTexts["today.wake.headline"].waitForExistence(timeout: 8))
        XCTAssertEqual(restApp.staticTexts["today.wake.headline"].label, "Time to recover")
        XCTAssertTrue(restApp.staticTexts["Rest Day"].exists)
        XCTAssertTrue(restApp.buttons["today.rest.logAnyway"].exists)
        restApp.terminate()

        // 2. Two workouts
        let twoApp = launchV5(state: "edge-two-workouts")
        let combined = twoApp.staticTexts["today.secondWorkout.combinedLoad"]
        scrollTo(combined, in: twoApp, maxSwipes: 4)
        XCTAssertTrue(combined.waitForExistence(timeout: 6))
        XCTAssertTrue(combined.label.contains("91.4"))
        twoApp.terminate()

        // 3. Missed workout
        let missedApp = launchV5(state: "edge-missed")
        let moveBtn = missedApp.buttons["today.missed.moveToTomorrow"]
        scrollTo(moveBtn, in: missedApp, maxSwipes: 3)
        XCTAssertTrue(moveBtn.waitForExistence(timeout: 6))
        moveBtn.tap()
        let undoMove = missedApp.buttons["today.missed.undoMove"]
        XCTAssertTrue(undoMove.waitForExistence(timeout: 5))
        undoMove.tap()
        XCTAssertTrue(moveBtn.waitForExistence(timeout: 5))
        missedApp.terminate()

        // 4. Travel (TZ change, zero NaN)
        let travelApp = launchV5(state: "edge-travel")
        let banner = travelApp.otherElements["today.banner.travel"]
        XCTAssertTrue(banner.waitForExistence(timeout: 8))
        let bedtimeSub = travelApp.staticTexts["today.bedtime.subtitle"]
        scrollTo(bedtimeSub, in: travelApp, maxSwipes: 5)
        XCTAssertTrue(bedtimeSub.waitForExistence(timeout: 5))
        XCTAssertEqual(bedtimeSub.label, "Based on your wake time · adjusting to local clock")
        let nanPred = NSPredicate(format: "label CONTAINS[c] 'NaN'")
        XCTAssertEqual(travelApp.staticTexts.matching(nanPred).count, 0)
        travelApp.terminate()

        // 5. 3+ alerts collapsed + Polish #4 padded Review button + live decrement
        let alertsApp = launchV5(state: "edge-alerts3")
        let reviewToggle = alertsApp.buttons["today.alerts.reviewToggle"]
        scrollTo(reviewToggle, in: alertsApp, maxSwipes: 4)
        XCTAssertTrue(reviewToggle.waitForExistence(timeout: 6))
        XCTAssertEqual(alertsApp.staticTexts["today.alerts.countTitle"].label, "3 things to review")
        XCTAssertGreaterThanOrEqual(reviewToggle.frame.width, 72.0)
        reviewToggle.tap()

        let syncBtn = alertsApp.buttons["today.alert.sync.stale-fitbit"]
        scrollTo(syncBtn, in: alertsApp, maxSwipes: 4)
        XCTAssertTrue(syncBtn.waitForExistence(timeout: 5))
        syncBtn.tap()
        XCTAssertEqual(alertsApp.staticTexts["today.alerts.countTitle"].label, "2 things to review")
    }

    func testEveningModeZeroTapTomorrowAndBedtimeGoalSheet() {
        let app = launchV5(state: "normal", route: "evening")

        // Evening puts tomorrow's action, bedtime and tomorrow's plan at Now without scrolling.
        let review = app.buttons["today.hero.primaryLink"]
        XCTAssertTrue(review.waitForExistence(timeout: 8))
        XCTAssertTrue(review.label.hasPrefix("Review tomorrow"))
        XCTAssertEqual(app.buttons["today.nowPill"].label, "Now, 9:10 PM.")
        XCTAssertTrue(app.staticTexts["today.wake.headline"].isHittable)
        let bedtimeToken = app.buttons["today.bedtime.token"]
        XCTAssertTrue(bedtimeToken.waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["today.bedtime.subtitle"].label, "Based on your wake time")

        let tomorrowCard = app.buttons["today.tomorrow.card"]
        XCTAssertTrue(tomorrowCard.exists)
        XCTAssertLessThan(tomorrowCard.frame.maxY, app.workoutTabFrame.minY)

        // Tap bedtime token -> adjust goal +30 min -> bedtime updates live from 11:02 pm to 10:32 pm.
        bedtimeToken.tap()
        XCTAssertEqual(app.staticTexts["today.bedtimeSheet.time"].label, "11:02 pm")
        app.buttons["today.bedtimeSheet.plus30"].tap()
        XCTAssertEqual(app.staticTexts["today.bedtimeSheet.goalValue"].label, "8.5h")
        XCTAssertEqual(app.staticTexts["today.bedtimeSheet.time"].label, "10:32 pm")
        app.buttons["today.bedtimeSheet.done"].tap()
        XCTAssertTrue(app.staticTexts["today.bedtime.goal"].label.contains("8.5h"))
    }

    func testEmptyStateHidesWhyButton() {
        let app = launchV5(state: "empty")
        XCTAssertTrue(app.staticTexts["today.wake.headline"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.staticTexts["today.wake.headline"].label, "Follow your usual plan")
        XCTAssertFalse(app.buttons["today.wake.why"].exists)
    }

    func testAX3DynamicTypeZeroOverflowAndBottomClearance() {
        let app = launchV5(
            state: "normal",
            reminderPrompt: "show",
            extraArgs: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityExtraLarge"]
        )

        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 8))

        let windowMaxX = app.windows.firstMatch.frame.maxX
        for id in ["today.wake.headline", "today.workout.customize", "today.workout.start"] {
            let el = app.descendants(matching: .any)[id].firstMatch
            if el.exists {
                XCTAssertLessThanOrEqual(el.frame.maxX, windowMaxX + 1.0, "\(id) overflowed horizontally at AX3")
            }
        }

        // Scroll to bottom and verify Tomorrow card clears opaque tab bar by >= 16pt.
        let tomorrowCard = app.buttons["today.tomorrow.card"]
        scrollTo(tomorrowCard, in: app, maxSwipes: 10)
        XCTAssertTrue(tomorrowCard.waitForExistence(timeout: 5))
        app.swipeUp()
        XCTAssertGreaterThanOrEqual(app.workoutTabFrame.minY - tomorrowCard.frame.maxY, 15.0)
    }

    func testCardioAndRestPersistAcrossRelaunchAndCardioStartShowsMergeNotice() {
        let storeID = UUID().uuidString
        let app = launchV5(state: "normal", storeID: storeID)

        // Open controls -> select Cardio -> never invents "30-min Tempo Run"
        let customize = app.buttons["today.workout.customize"]
        XCTAssertTrue(customize.waitForExistence(timeout: 8))
        customize.tap()
        app.buttons["today.controls.split.Cardio"].tap()
        XCTAssertFalse(app.staticTexts["30-min Tempo Run"].exists)
        XCTAssertTrue(app.staticTexts["today.controls.cardioNotice"].waitForExistence(timeout: 4))

        // Collapse controls -> tap Start workout -> shows watch/Peloton merge notice & NEVER opens ActiveWorkoutView
        customize.tap()
        let startBtn = app.buttons["today.workout.start"]
        XCTAssertTrue(startBtn.waitForExistence(timeout: 5))
        startBtn.tap()

        let alert = app.alerts["Cardio"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertTrue(alert.staticTexts["Record it on your watch or Peloton — it'll merge here"].exists)
        alert.buttons["OK"].tap()
        XCTAssertFalse(app.buttons["logSet"].exists)

        // Relaunch with same storeID -> Cardio override persisted in TrainingLog JSON!
        app.terminate()
        let relaunched = launchV5(state: "normal", storeID: storeID)
        let titleBtn = relaunched.buttons["today.workout.titleButton"]
        XCTAssertTrue(titleBtn.waitForExistence(timeout: 8))
        XCTAssertEqual(titleBtn.label, "Cardio")
        XCTAssertFalse(relaunched.staticTexts["30-min Tempo Run"].exists)

        // Switch to Rest -> persists across relaunch -> switching back to Push clears Rest
        relaunched.buttons["today.workout.customize"].tap()
        relaunched.buttons["today.controls.split.Rest"].tap()
        relaunched.terminate()

        let relaunchedRest = launchV5(state: "normal", storeID: storeID)
        XCTAssertTrue(relaunchedRest.staticTexts["Rest Day"].waitForExistence(timeout: 8))
        relaunchedRest.buttons["today.rest.logAnyway"].tap()
        relaunchedRest.buttons["today.controls.split.Push"].tap()
        relaunchedRest.terminate()

        let relaunchedPush = launchV5(state: "normal", storeID: storeID)
        XCTAssertTrue(relaunchedPush.buttons["today.workout.titleButton"].waitForExistence(timeout: 8))
        XCTAssertNotEqual(relaunchedPush.buttons["today.workout.titleButton"].label, "Cardio")
        XCTAssertFalse(relaunchedPush.staticTexts["Rest Day"].exists)
    }

    func testReleaseModeReminderPromptAndRealPlanWithoutForcedSuffixOrFakeSets() {
        let storeID = UUID().uuidString
        // 1. Morning clock (8:15 AM) WITHOUT -healthv5-state, -healthv5-route, or -healthv5-reminder-prompt:
        //    real header date, real NOW time + VoiceOver, real WorkoutStore plan, and first-morning reminder visible.
        let app = launchV5(state: nil, route: nil, reminderPrompt: nil, clock: "2026-06-15T08:15", storeID: storeID)

        assertTodayClock(app, time: "8:15 AM", primaryAction: "Start Push")

        // Real plan title has no forced " A" suffix, and Tomorrow derives from real rotation
        let titleBtn = app.buttons["today.workout.titleButton"]
        XCTAssertTrue(titleBtn.waitForExistence(timeout: 5))
        XCTAssertFalse(titleBtn.label.hasSuffix(" A"), "Unexpected forced ' A' suffix in \(titleBtn.label)")
        XCTAssertEqual(titleBtn.label, "Push")

        // First-morning reminder prompt is visible by default during Morning until handled
        let reminderHeadline = app.staticTexts["today.reminder.headline"]
        scrollTo(reminderHeadline, in: app, maxSwipes: 3)
        XCTAssertTrue(reminderHeadline.waitForExistence(timeout: 5))
        XCTAssertEqual(reminderHeadline.label, "Get a quiet nudge when your day is ready")

        // Tomorrow derives from real Pull rotation (no hardcoded "Pull A")
        let tomorrowCard = app.buttons["today.tomorrow.card"]
        scrollTo(tomorrowCard, in: app, maxSwipes: 5)
        XCTAssertTrue(tomorrowCard.waitForExistence(timeout: 5))
        XCTAssertTrue(tomorrowCard.label.contains("Pull"))
        XCTAssertFalse(tomorrowCard.label.contains("Pull A"))

        // The date stays fixed while the clock and primary action switch to evening.
        app.terminate()
        let eveningApp = launchV5(state: nil, clock: "2026-06-15T21:15", storeID: storeID)
        assertTodayClock(eveningApp, time: "9:15 PM", primaryAction: "Review tomorrow · Pull")
        XCTAssertFalse(eveningApp.staticTexts["today.reminder.headline"].exists)

        // Back to Morning -> prompt still appears until dismissed ("Not now"), then persists hidden across relaunch
        eveningApp.terminate()
        let app2 = launchV5(state: nil, route: nil, reminderPrompt: nil, clock: "2026-06-16T08:15", storeID: storeID)
        let notNow = app2.buttons["today.reminder.notNow"]
        scrollTo(notNow, in: app2, maxSwipes: 4)
        XCTAssertTrue(notNow.waitForExistence(timeout: 5))
        notNow.tap()
        XCTAssertFalse(app2.staticTexts["today.reminder.headline"].waitForExistence(timeout: 2))

        app2.terminate()
        let app3 = launchV5(state: nil, route: nil, reminderPrompt: nil, clock: "2026-06-16T08:15", storeID: storeID)
        XCTAssertTrue(app3.buttons["today.workout.titleButton"].waitForExistence(timeout: 8))
        XCTAssertFalse(app3.staticTexts["today.reminder.headline"].exists)
    }

    func testDefaultLaunchAfterSetupLandsDirectlyOnDayRailWithoutAnyHealthV5Args() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = "dark"
        // Pin clock deterministically (zero -healthv5-state / -healthv5-route / -healthv5-skip-setup args)
        // so this test never flakes around the 6 PM or midnight boundaries.
        app.launchArguments += [
            "-AppleLanguages", "(en)",
            "-AppleLocale", "en_US",
            "-healthv5-clock", "2026-06-15T20:30"
        ]
        app.launch()

        // Complete the default offline journey without a setup bypass or fixture state.
        let offline = app.buttons["onboarding.choice.offline"]
        XCTAssertTrue(offline.waitForExistence(timeout: 8))
        offline.tap()
        let skipHealth = app.buttons["onboarding.health.notNow"]
        XCTAssertTrue(skipHealth.waitForExistence(timeout: 5))
        skipHealth.tap()

        XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 6))
        assertTodayClock(app, time: "8:30 PM", primaryAction: "Review tomorrow · Full body")
        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertEqual(headline.label, "Follow your usual plan")
        XCTAssertFalse(app.staticTexts["today.reminder.headline"].exists)

        // Scroll to compact the scorecard, then return to Now without changing evening mode.
        assertCompactVerdictAndReturnToNow(app, verdict: "Follow your usual plan")
        assertTodayClock(app, time: "8:30 PM", primaryAction: "Review tomorrow · Full body")
        XCTAssertFalse(app.staticTexts["today.reminder.headline"].exists)

        let titleBtn = app.buttons["today.workout.titleButton"]
        XCTAssertEqual(titleBtn.label, "Full body")

        // Full view > opens WorkoutView and Back returns to Day Rail.
        let fullView = app.buttons["today.workout.fullView"]
        scrollTo(fullView, in: app)
        XCTAssertTrue(fullView.waitForExistence(timeout: 5))
        fullView.tap()
        XCTAssertTrue(app.buttons["settings"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["start"].exists)
        let back = app.buttons["today.fullWorkout.back"]
        XCTAssertTrue(back.waitForExistence(timeout: 5))
        back.tap()
        XCTAssertTrue(titleBtn.waitForExistence(timeout: 6))
    }

    func testSelectingRestImmediatelyUpdatesWakeHeadlineAndVoiceOverToTimeToRecover() {
        let storeID = UUID().uuidString
        let app = launchV5(state: "normal", storeID: storeID)

        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 8))
        XCTAssertEqual(headline.label, "Good day to train hard")

        // The scorecard heading is the VoiceOver verdict. Rest changes it immediately.
        app.buttons["today.workout.customize"].tap()
        app.buttons["today.controls.split.Rest"].tap()
        XCTAssertEqual(headline.label, "Time to recover")
        XCTAssertTrue(headline.isHittable)
        XCTAssertTrue(app.buttons["today.ring.recovery"].label.contains("82 out of 100"))

        assertCompactVerdictAndReturnToNow(app, verdict: "Time to recover")

        // Recovery opens the ring detail, then the full Health readiness view.
        app.buttons["today.ring.recovery"].tap()
        let openHealth = app.buttons["today.ringDetail.openHealth"]
        XCTAssertTrue(openHealth.waitForExistence(timeout: 5))
        openHealth.tap()
        let detailHeadline = app.staticTexts["healthv5.readinessDetail.headline"]
        XCTAssertTrue(detailHeadline.waitForExistence(timeout: 6))
        XCTAssertEqual(detailHeadline.label, "Time to recover")
        app.buttons["Today"].firstMatch.tap()

        // Persists across relaunch; switching back to Push restores training headline
        app.terminate()
        let relaunched = launchV5(state: "normal", storeID: storeID)
        XCTAssertTrue(relaunched.staticTexts["today.wake.headline"].waitForExistence(timeout: 8))
        XCTAssertEqual(relaunched.staticTexts["today.wake.headline"].label, "Time to recover")
        relaunched.buttons["today.rest.logAnyway"].tap()
        relaunched.buttons["today.controls.split.Push"].tap()
        XCTAssertEqual(relaunched.staticTexts["today.wake.headline"].label, "Good day to train hard")
        relaunched.terminate()

        // Also on building / unscored day: Rest sets headline to "Time to recover" while keeping readiness unscored
        let buildingApp = launchV5(state: "day1")
        XCTAssertTrue(buildingApp.staticTexts["today.wake.headline"].waitForExistence(timeout: 8))
        XCTAssertEqual(buildingApp.staticTexts["today.wake.headline"].label, "Follow your usual plan")
        buildingApp.buttons["today.workout.customize"].tap()
        buildingApp.buttons["today.controls.split.Rest"].tap()
        XCTAssertEqual(buildingApp.staticTexts["today.wake.headline"].label, "Time to recover")
        XCTAssertEqual(buildingApp.buttons["today.wake.why"].label, "Why no score yet?")
        XCTAssertTrue(buildingApp.buttons["today.ring.recovery"].label.contains("Recovery ring: unavailable"))
    }

    func testCardioHidesLighterPlanOfferAndBlocksLogWorkoutAndFullViewStart() {
        let app = launchV5(state: "low")

        // Low readiness starts with "Use lighter plan" offered on a strength day
        let useLighter = app.buttons["today.lighter.use"]
        scrollTo(useLighter, in: app, maxSwipes: 3)
        XCTAssertTrue(useLighter.waitForExistence(timeout: 6))

        // Switch to Cardio -> "Use lighter plan" MUST disappear
        let customize = app.buttons["today.workout.customize"]
        if !customize.isHittable { app.swipeDown() }
        customize.tap()
        app.buttons["today.controls.split.Cardio"].tap()
        customize.tap()

        XCTAssertFalse(app.buttons["today.lighter.use"].exists)
        XCTAssertFalse(app.otherElements["today.lighter.offer"].exists)

        // Tapping "Log workout" on Cardio day shows watch/Peloton merge alert & never opens/starts strength workout
        let logWorkout = app.buttons["today.workout.logWorkout"]
        XCTAssertTrue(logWorkout.waitForExistence(timeout: 5))
        logWorkout.tap()
        let logAlert = app.alerts["Cardio"]
        XCTAssertTrue(logAlert.waitForExistence(timeout: 5))
        XCTAssertTrue(logAlert.staticTexts["Record it on your watch or Peloton — it'll merge here"].exists)
        logAlert.buttons["OK"].tap()
        XCTAssertFalse(app.buttons["logSet"].exists)

        // Opening Full view on Cardio day and tapping Start ALSO shows merge alert & never starts a strength session
        app.buttons["today.workout.fullView"].tap()
        let fullStart = app.buttons["start"]
        XCTAssertTrue(fullStart.waitForExistence(timeout: 6))
        fullStart.tap()
        let fullAlert = app.alerts["Cardio"]
        XCTAssertTrue(fullAlert.waitForExistence(timeout: 5))
        XCTAssertTrue(fullAlert.staticTexts["Record it on your watch or Peloton — it'll merge here"].exists)
        fullAlert.buttons["OK"].tap()
        XCTAssertFalse(app.buttons["logSet"].exists)

        // Starting a saved routine on Cardio day shows the Cardio merge notice (NOT the weights error!)
        let openRoutines = app.buttons["openRoutines"]
        XCTAssertTrue(openRoutines.waitForExistence(timeout: 5))
        openRoutines.tap()
        let createRoutine = app.buttons["createRoutine"]
        XCTAssertTrue(createRoutine.waitForExistence(timeout: 5))
        createRoutine.tap()
        let routineName = app.textFields["customRoutineName"]
        XCTAssertTrue(routineName.waitForExistence(timeout: 5))
        routineName.tap()
        routineName.typeText("Cardio Guard Core")
        app.buttons["customRoutineAddExercises"].tap()
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Plank")
        let pick = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'pickDraftLift.'")).firstMatch
        XCTAssertTrue(pick.waitForExistence(timeout: 5))
        pick.tap()
        let doneAdd = app.buttons["doneAddExercises"]
        if !doneAdd.waitForExistence(timeout: 2) {
            let cancel = app.buttons["Cancel"].firstMatch
            let closeSearch = app.buttons["Close"].firstMatch
            let dismissKeyboard = app.buttons["Dismiss"].firstMatch
            if cancel.exists && cancel.isHittable {
                cancel.tap()
            } else if closeSearch.exists && closeSearch.isHittable {
                closeSearch.tap()
            } else if dismissKeyboard.exists && dismissKeyboard.isHittable {
                dismissKeyboard.tap()
            } else if app.keyboards.buttons["search"].exists {
                app.keyboards.buttons["search"].tap()
            } else if app.keyboards.buttons["Search"].exists {
                app.keyboards.buttons["Search"].tap()
            }
        }
        XCTAssertTrue(doneAdd.waitForExistence(timeout: 5))
        doneAdd.tap()
        app.buttons["saveCustomRoutine"].tap()

        let routineRow = app.buttons["routineRow.Cardio Guard Core"]
        XCTAssertTrue(routineRow.waitForExistence(timeout: 5))
        routineRow.tap()
        let startRoutine = app.buttons["startRoutine"]
        XCTAssertTrue(startRoutine.waitForExistence(timeout: 5))
        startRoutine.tap()

        let routineAlert = app.alerts["Hearth Fit"]
        XCTAssertTrue(routineAlert.waitForExistence(timeout: 5))
        XCTAssertTrue(routineAlert.staticTexts["Record it on your watch or Peloton — it'll merge here"].exists)
        XCTAssertFalse(routineAlert.staticTexts["Check the weights for this gym."].exists)
        routineAlert.buttons["OK"].tap()
        XCTAssertFalse(app.buttons["logSet"].exists)
    }
}
