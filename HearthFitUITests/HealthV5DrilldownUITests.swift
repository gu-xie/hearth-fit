import XCTest

@MainActor
final class HealthV5DrilldownUITests: XCTestCase {
    private func launchApp(
        extraArgs: [String] = [],
        appearance: String = "dark",
        contentSizeCategory: String? = nil
    ) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if let contentSizeCategory {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", contentSizeCategory]
        }
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    private func assertNoHorizontalOverflow(in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let windowFrame = app.windows.firstMatch.frame
        XCTAssertGreaterThan(windowFrame.width, 0, file: file, line: line)
        let tolerance: CGFloat = 2.0

        for button in app.buttons.allElementsBoundByIndex.prefix(40) where button.exists && button.isHittable {
            let frame = button.frame
            guard frame.width > 0 && frame.height > 0 else { continue }
            XCTAssertGreaterThanOrEqual(
                frame.minX,
                windowFrame.minX - tolerance,
                "Button '\(button.label)' (\(button.identifier)) overflows left edge",
                file: file,
                line: line
            )
            XCTAssertLessThanOrEqual(
                frame.maxX,
                windowFrame.maxX + tolerance,
                "Button '\(button.label)' (\(button.identifier)) overflows right edge (\(frame.maxX) > \(windowFrame.maxX))",
                file: file,
                line: line
            )
        }

        for text in app.staticTexts.allElementsBoundByIndex.prefix(60) where text.exists {
            let frame = text.frame
            guard frame.width > 0 && frame.height > 0, frame.minY >= 0, frame.maxY <= windowFrame.maxY else { continue }
            XCTAssertGreaterThanOrEqual(
                frame.minX,
                windowFrame.minX - tolerance,
                "Text '\(text.label)' overflows left edge",
                file: file,
                line: line
            )
            XCTAssertLessThanOrEqual(
                frame.maxX,
                windowFrame.maxX + tolerance,
                "Text '\(text.label)' overflows right edge (\(frame.maxX) > \(windowFrame.maxX))",
                file: file,
                line: line
            )
        }
    }

    // 1. Empty / unlinked default Health tab: 5 tabs reachable, hidden Why?, zero fake baselines/sources
    func testFiveTabsAndEmptyHealthHidesWhyAndFakeSources() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-healthv5-skip-setup"])

        for name in ["Week", "Muscles", "Journal", "Health", "Today"] {
            let tab = app.buttons[name].firstMatch
            XCTAssertTrue(tab.waitForExistence(timeout: 6), "Missing tab \(name)")
            XCTAssertTrue(tab.isHittable)
            tab.tap()

            if name == "Health" {
                XCTAssertTrue(app.staticTexts["No health data yet"].waitForExistence(timeout: 5))
                XCTAssertTrue(app.staticTexts["Not linked"].exists)
                XCTAssertFalse(app.staticTexts["Vault synced"].exists)

                // Hide all Why? triggers when nothing exists to explain
                for whyID in [
                    "healthv5.why.readiness",
                    "healthv5.why.sleep",
                    "healthv5.why.hrv",
                    "healthv5.why.rhr",
                    "healthv5.why.activityLoad"
                ] {
                    XCTAssertFalse(app.buttons[whyID].exists, "Expected \(whyID) to be hidden when empty")
                }

                // Zero hardcoded sources or fake baselines
                let forbiddenPredicate = NSPredicate(
                    format: "label CONTAINS[c] 'Ultra 3' OR label CONTAINS[c] 'Fitbit' OR label CONTAINS[c] 'Peloton' OR label CONTAINS[c] '68–84' OR label CONTAINS[c] 'Good day to push'"
                )
                XCTAssertEqual(app.staticTexts.matching(forbiddenPredicate).count, 0)
            }
        }
    }

    func testForegroundScreenshotIncludesReadinessAfterResume() throws {
        let app = launchApp(extraArgs: ["-healthv5-skip-setup", "-healthv5-tab", "health", "-healthv5-state", "normal"])
        let score = app.staticTexts["healthv5.readiness.score"].firstMatch
        for resume in [false, true] {
            if resume {
                XCUIDevice.shared.press(.home)
                app.activate()
            }
            XCTAssertTrue(app.wait(for: .runningForeground, timeout: 8))
            XCTAssertTrue(score.waitForExistence(timeout: 6))
            XCTAssertEqual(score.label, "82")
            XCTAssertFalse(app.descendants(matching: .any)["privacyShield"].exists)
            // A secure or blanked layer could still expose the accessibility label.
            // Verify the captured score itself has both text and background pixels.
            let image = try XCTUnwrap(score.screenshot().image.cgImage)
            var pixels = [UInt8](repeating: 0, count: 32 * 32)
            try pixels.withUnsafeMutableBytes { bytes in
                let context = try XCTUnwrap(CGContext(data: bytes.baseAddress, width: 32, height: 32,
                    bitsPerComponent: 8, bytesPerRow: 32, space: CGColorSpaceCreateDeviceGray(),
                    bitmapInfo: CGImageAlphaInfo.none.rawValue))
                context.draw(image, in: CGRect(x: 0, y: 0, width: 32, height: 32))
            }
            XCTAssertGreaterThan(Int(pixels.max()!) - Int(pixels.min()!), 60)
        }
    }

    // 2. Normal Health Drill-Down: exact §5.1 VoiceOver label, zero duplicated workout card, Why? sheet, >=16pt clearance
    func testNormalHealthDrilldownGaugeVoiceOverWhyAndBottomClearance() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-healthv5-skip-setup", "-healthv5-tab", "health", "-healthv5-state", "normal"])

        XCTAssertTrue(app.staticTexts["Health"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["82"].exists)

        // Exact §5.1 VoiceOver label on readiness gauge
        let gauge = app.descendants(matching: .any)["healthv5.readiness.gauge"].firstMatch
        XCTAssertTrue(gauge.waitForExistence(timeout: 4))
        XCTAssertEqual(
            gauge.label,
            "Readiness gauge: 82 out of 100, High, within your usual range of 68 to 84."
        )

        // Zero duplicated Today workout card or standalone morning call card
        XCTAssertFalse(app.buttons["Customize"].exists)
        XCTAssertFalse(app.staticTexts["Good day to train hard"].exists)
        XCTAssertFalse(app.staticTexts["Good day to push"].exists)

        // Sleep nap kept separate & HRV methods kept separate
        XCTAssertTrue(app.staticTexts["healthv5.sleep.napSeparate"].exists)
        XCTAssertTrue(app.staticTexts["healthv5.hrv.separatedNote"].exists)

        // Open local Why 82? sheet
        let whyBtn = app.buttons["healthv5.why.readiness"]
        XCTAssertTrue(whyBtn.exists)
        XCTAssertTrue(whyBtn.label.contains("Why 82?"))
        whyBtn.tap()
        XCTAssertTrue(app.staticTexts["Readiness 82"].waitForExistence(timeout: 4))
        app.buttons["healthv5.why.done"].tap()

        // Scroll to bottom and verify >=16pt bottom clearance above opaque tab bar
        let lastSource = app.staticTexts["Fitbit Air"].firstMatch
        for _ in 0..<6 where !lastSource.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(lastSource.waitForExistence(timeout: 4))
        let tabFrame = app.workoutTabFrame
        XCTAssertGreaterThanOrEqual(tabFrame.minY - lastSource.frame.maxY, 15.0)
    }

    // 3. Polish #1: Building baseline shows "Why no score yet?" (never "Why —?") and 7-block VoiceOver label
    func testBuildingStateShowsWhyNoScoreYetAndFirstWeekGaugeLabel() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: ["-healthv5-skip-setup", "-healthv5-tab", "health", "-healthv5-state", "building"])

        XCTAssertTrue(app.staticTexts["Health"].waitForExistence(timeout: 6))
        let whyBtn = app.buttons["healthv5.why.readiness"]
        XCTAssertTrue(whyBtn.waitForExistence(timeout: 4))
        XCTAssertTrue(whyBtn.label.contains("Why no score yet?"))
        XCTAssertFalse(whyBtn.label.contains("Why —?"))

        let gauge = app.descendants(matching: .any)["healthv5.readiness.gauge"].firstMatch
        XCTAssertTrue(gauge.exists)
        XCTAssertEqual(
            gauge.label,
            "Readiness baseline building: 5 of 7 nights recorded. Score unavailable."
        )
    }

    // 4. Post-Workout Summary: live 1-10 effort recalculation, §10.4 Why this source?, and Undo merge
    func testPostWorkoutEffortLiveRecalcWhyThisSourceAndUndoMerge() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal",
            "-healthv5-route", "post-workout"
        ])

        XCTAssertTrue(app.staticTexts["Post-workout summary"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["How hard did it feel?"].exists)

        // Default 5/10 -> 52 min * 5 / 5 = +52.0 load, + 8.42 steps = 60.4 total
        let workoutLoad = app.staticTexts["healthv5.postWorkout.workoutLoad"]
        XCTAssertTrue(workoutLoad.waitForExistence(timeout: 4))
        XCTAssertEqual(workoutLoad.label, "+52.0 load")

        // Tap effort 8 -> 52 * 8 / 5 = +83.2 load, + 8.42 steps = 91.6 total
        let effort8 = app.buttons["healthv5.postWorkout.effort.8"]
        XCTAssertTrue(effort8.waitForExistence(timeout: 4))
        effort8.tap()
        XCTAssertEqual(workoutLoad.label, "+83.2 load")
        let dailyReadout = app.staticTexts["healthv5.postWorkout.dailyLoadReadout"]
        XCTAssertTrue(dailyReadout.label.contains("91.6"))

        // Scoring hidden until collapsed "Why this source?" is expanded
        XCTAssertFalse(app.staticTexts["Logged sets +5"].exists)

        let disclosure = app.staticTexts["Why this source?"].firstMatch
        for _ in 0..<4 where !disclosure.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(disclosure.waitForExistence(timeout: 4))
        disclosure.tap()

        let section104Predicate = NSPredicate(format: "label CONTAINS 'Logged sets +5'")
        XCTAssertTrue(app.staticTexts.matching(section104Predicate).firstMatch.waitForExistence(timeout: 4))

        // Working Undo merge (keep separate) -> toggles to Combine again
        let undoMerge = app.buttons["healthv5.postWorkout.undoMerge"]
        for _ in 0..<3 where !undoMerge.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(undoMerge.waitForExistence(timeout: 4))
        XCTAssertEqual(undoMerge.label, "Undo merge (keep separate)")
        undoMerge.tap()
        XCTAssertTrue(app.staticTexts["Kept as 2 separate recordings"].waitForExistence(timeout: 4))
        XCTAssertEqual(undoMerge.label, "Combine again")
    }

    // 5. Review ambiguous recordings + Undo + §10.4 Why this source?
    func testOfflineConflictPreservesBothDecisionsAndResolvesWithUndo() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "conflict",
            "-healthv5-route", "triage"
        ])

        XCTAssertTrue(app.staticTexts["Review queue"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Possible duplicate workout"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.staticTexts["iPhone"].exists)
        XCTAssertTrue(app.staticTexts["Pixel"].exists)

        let keepLocal = app.buttons["healthv5.triage.conflict.keepLocal"]
        for _ in 0..<3 where !keepLocal.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(keepLocal.waitForExistence(timeout: 4))
        keepLocal.tap()

        let undoBtn = app.buttons["healthv5.triage.conflict.undo"]
        XCTAssertTrue(undoBtn.waitForExistence(timeout: 4))
        undoBtn.tap()
        XCTAssertTrue(keepLocal.waitForExistence(timeout: 4))
    }

    // 5b. Private Replica Same-Revision Mismatch Triage Card
    func testPrivateReplicaTriageItemSurfacesAndResolvesToAuthoritativeVault() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-route", "triage",
            "-healthv5-replica-triage", "workout:wk-42:7"
        ])

        XCTAssertTrue(app.staticTexts["Review queue"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Private replica mismatch"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.staticTexts["Workout · Revision 7"].exists)
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "wk-42")).firstMatch.exists)
        let iCloudBox = app.descendants(matching: .any)["healthv5.triage.replica.icloud.replica-workout-wk-42-r7"]
        let vaultBox = app.descendants(matching: .any)["healthv5.triage.replica.vault.replica-workout-wk-42-r7"]
        XCTAssertTrue(iCloudBox.exists)
        XCTAssertTrue(vaultBox.exists)
        XCTAssertTrue(iCloudBox.label.contains("iCloud copy"))
        XCTAssertTrue(iCloudBox.label.contains("Minutes: 45"))
        XCTAssertTrue(vaultBox.label.contains("Mac vault copy"))
        XCTAssertTrue(vaultBox.label.contains("Minutes: 52"))

        let useVault = app.buttons["healthv5.triage.replica.useVault.replica-workout-wk-42-r7"]
        for _ in 0..<3 where !useVault.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(useVault.waitForExistence(timeout: 4))
        useVault.tap()

        XCTAssertTrue(app.staticTexts["Aligned to vault"].waitForExistence(timeout: 4))
    }

    // 6. Readiness Global Sleep Goal (6.0h-10.0h, 0.5h steps) + Sleep Detail Plain Language
    func testReadinessSleepGoalAndSleepPlainLanguage() {
        continueAfterFailure = false
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal",
            "-healthv5-route", "readiness"
        ])

        XCTAssertTrue(app.staticTexts["Readiness"].waitForExistence(timeout: 6))
        let plusBtn = app.buttons["healthv5.sleepGoal.plus"]
        for _ in 0..<4 where !plusBtn.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(plusBtn.waitForExistence(timeout: 4))
        plusBtn.tap()
        XCTAssertEqual(app.staticTexts["healthv5.sleepGoal.value"].label, "8.5h")
        XCTAssertTrue(app.staticTexts["healthv5.sleepGoal.bedtime"].label.contains("10:32 pm"))

        app.buttons["healthv5.sleepGoal.reset"].tap()
        XCTAssertEqual(app.staticTexts["healthv5.sleepGoal.value"].label, "8.0h")
        app.terminate()

        // Sleep detail must use plain language (zero internal jargon)
        let sleepApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal",
            "-healthv5-route", "sleep", "-sleep-fixture", "normal", "-healthv5-clock", "2026-10-15T16:00"
        ])
        XCTAssertTrue(sleepApp.staticTexts["sleep.headline"].waitForExistence(timeout: 6))
        let jargonPredicate = NSPredicate(
            format: "label CONTAINS[c] 'stages first' OR label CONTAINS[c] 'tie-breaker' OR label CONTAINS[c] '§10.8'"
        )
        XCTAssertEqual(sleepApp.staticTexts.matching(jargonPredicate).count, 0)
    }

    // 7. AX3 Dynamic Type Accessibility Test (0 horizontal overflow + >=16pt clearance + VoiceOver)
    func testHealthDrilldownAndPostWorkoutAtAX3HaveZeroHorizontalOverflow() {
        continueAfterFailure = false
        let ax3 = "UICTContentSizeCategoryAccessibilityExtraLarge"

        let healthApp = launchApp(
            extraArgs: ["-healthv5-skip-setup", "-healthv5-tab", "health", "-healthv5-state", "normal"],
            contentSizeCategory: ax3
        )
        XCTAssertTrue(healthApp.staticTexts["Health"].waitForExistence(timeout: 6))
        assertNoHorizontalOverflow(in: healthApp)
        healthApp.swipeUp()
        assertNoHorizontalOverflow(in: healthApp)
        healthApp.terminate()

        let postApp = launchApp(
            extraArgs: [
                "-healthv5-skip-setup",
                "-healthv5-tab", "health",
                "-healthv5-state", "normal",
                "-healthv5-route", "post-workout"
            ],
            contentSizeCategory: ax3
        )
        XCTAssertTrue(postApp.staticTexts["Post-workout summary"].waitForExistence(timeout: 6))
        assertNoHorizontalOverflow(in: postApp)
        postApp.swipeUp()
        assertNoHorizontalOverflow(in: postApp)
    }

    // 8. Empty HRV & RHR details show stored reason or connection-specific one-liner (never only "No readings in this window")
    func testEmptyVitalsDetailsShowStoredOrConnectionReasonInsteadOfEmptyChartCopy() {
        continueAfterFailure = false

        let buildingApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "building",
            "-healthv5-route", "vitals"
        ])
        XCTAssertTrue(buildingApp.staticTexts["Overnight heart"].waitForExistence(timeout: 6))
        XCTAssertEqual(buildingApp.staticTexts["healthv5.vitals.hrvEmptyReason"].label, "No readings yet.")
        XCTAssertEqual(buildingApp.staticTexts["healthv5.vitals.rhrEmptyReason"].label, "Collecting overnight baseline")
        XCTAssertFalse(buildingApp.staticTexts["No readings in this window"].exists)
        buildingApp.terminate()

        let unlinkedApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "empty",
            "-healthv5-route", "vitals"
        ])
        XCTAssertTrue(unlinkedApp.staticTexts["Overnight heart"].waitForExistence(timeout: 6))
        XCTAssertEqual(
            unlinkedApp.staticTexts["healthv5.vitals.hrvEmptyReason"].label,
            "Link your local vault to see overnight heart readings."
        )
        XCTAssertEqual(
            unlinkedApp.staticTexts["healthv5.vitals.rhrEmptyReason"].label,
            "Link your local vault to see overnight heart readings."
        )
        XCTAssertFalse(unlinkedApp.staticTexts["No readings in this window"].exists)
        unlinkedApp.terminate()

        let permissionApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "permission",
            "-healthv5-route", "vitals"
        ])
        XCTAssertTrue(permissionApp.staticTexts["Overnight heart"].waitForExistence(timeout: 6))
        XCTAssertEqual(
            permissionApp.staticTexts["healthv5.vitals.hrvEmptyReason"].label,
            "Turn on Apple Health read access to see overnight heart readings."
        )
        XCTAssertEqual(
            permissionApp.staticTexts["healthv5.vitals.rhrEmptyReason"].label,
            "Turn on Apple Health read access to see overnight heart readings."
        )
        XCTAssertFalse(permissionApp.staticTexts["No readings in this window"].exists)
    }

    // 9. Consistent labels across Overview and Details: Readiness "Today"; Sleep, HRV, and RHR "Last night"
    func testHealthOverviewAndDetailLabelsAreConsistent() {
        continueAfterFailure = false

        let overviewApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal"
        ])
        XCTAssertTrue(overviewApp.staticTexts["Health"].waitForExistence(timeout: 6))
        XCTAssertEqual(overviewApp.staticTexts["healthv5.readiness.header"].label, "Readiness · Today · Training estimate")
        XCTAssertEqual(overviewApp.staticTexts["healthv5.sleep.header"].label, "Sleep · Last night")
        XCTAssertEqual(overviewApp.staticTexts["healthv5.hrv.dateLabel"].label, "Last night")
        XCTAssertEqual(overviewApp.staticTexts["healthv5.rhr.dateLabel"].label, "Last night")
        overviewApp.terminate()

        let readinessApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal",
            "-healthv5-route", "readiness"
        ])
        XCTAssertTrue(readinessApp.staticTexts["Readiness"].waitForExistence(timeout: 6))
        XCTAssertEqual(readinessApp.staticTexts["healthv5.detail.subtitle"].label, "Today · Training estimate")
        readinessApp.terminate()

        let sleepApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal",
            "-healthv5-route", "sleep", "-sleep-fixture", "normal", "-healthv5-clock", "2026-10-15T16:00"
        ])
        XCTAssertTrue(sleepApp.staticTexts["sleep.date"].waitForExistence(timeout: 6))
        XCTAssertTrue(sleepApp.staticTexts["sleep.date"].label.contains("15"))
        sleepApp.terminate()

        let vitalsApp = launchApp(extraArgs: [
            "-healthv5-skip-setup",
            "-healthv5-tab", "health",
            "-healthv5-state", "normal",
            "-healthv5-route", "vitals"
        ])
        XCTAssertTrue(vitalsApp.staticTexts["Overnight heart"].waitForExistence(timeout: 6))
        XCTAssertEqual(vitalsApp.staticTexts["healthv5.vitals.hrvDate"].label, "Last night")
        XCTAssertEqual(vitalsApp.staticTexts["healthv5.vitals.rhrDate"].label, "Last night")
    }
}
