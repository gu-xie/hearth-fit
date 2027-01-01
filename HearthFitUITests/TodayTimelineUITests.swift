import XCTest

@MainActor
final class TodayTimelineUITests: XCTestCase {
    private func launchToday(
        state: String = "normal",
        appearance: String = "dark",
        clock: String? = "2026-06-16T14:15"
    ) -> XCUIApplication {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchArguments += ["-healthv5-skip-setup", "-healthv5-tab", "today"]
        app.launchArguments += ["-healthv5-state", state]
        if let clock {
            app.launchArguments += ["-healthv5-clock", clock]
        }
        app.launch()
        return app
    }

    private func foldBottomY(in app: XCUIApplication) -> CGFloat {
        let wideTabs = app.otherElements["wideTabs"]
        if wideTabs.exists && wideTabs.frame.minY > 0 {
            return wideTabs.frame.minY
        }
        let tabBar = app.tabBars.firstMatch
        if tabBar.exists && tabBar.frame.minY > 0 {
            return tabBar.frame.minY
        }
        return app.windows.firstMatch.frame.maxY
    }

    private func capture(_ name: String) {
        let image = XCTAttachment(data: XCUIScreen.main.screenshot().pngRepresentation, uniformTypeIdentifier: "public.png")
        image.name = name + ".png"
        image.lifetime = .keepAlways
        add(image)
    }

    func testEmptyPartialAndFullDaysInBothThemes() {
        for theme in ["light", "dark"] {
            for state in ["day1", "normal", "edge-two-workouts"] {
                let app = launchToday(state: state, appearance: theme)
                let verdict = app.staticTexts["today.wake.headline"]
                XCTAssertTrue(verdict.waitForExistence(timeout: 8))
                XCTAssertLessThan(verdict.frame.maxY, foldBottomY(in: app))
                for kind in ["recovery", "strain", "sleep"] {
                    let ring = app.buttons["today.ring." + kind]
                    XCTAssertTrue(ring.isHittable)
                    if state == "day1" {
                        XCTAssertTrue(ring.label.contains("unavailable"), ring.label)
                    }
                }
                if state == "day1" {
                    XCTAssertTrue(app.buttons["today.ring.recovery"].label.contains("Day 1 of 7"))
                }
                capture("today-" + theme + "-" + state)
                app.terminate()
            }
        }
    }

    func testVerdictStaysAboveTheFoldWithThreeIndependentRings() {
        let app = launchToday(state: "normal", appearance: "dark")

        let verdict = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(verdict.waitForExistence(timeout: 8), "Expected Today verdict headline")
        XCTAssertFalse(app.sheets.firstMatch.waitForExistence(timeout: 1), "Must open with 0 launch modals")
        XCTAssertFalse(app.alerts.firstMatch.exists, "Must open with 0 launch alerts")

        let foldY = foldBottomY(in: app)
        XCTAssertGreaterThanOrEqual(verdict.frame.minY, 0, "Verdict top must be on screen")
        XCTAssertLessThan(verdict.frame.maxY, foldY, "Verdict must stay strictly above the fold")

        // All 3 scorecard rings are independent tap targets
        XCTAssertTrue(app.buttons["today.ring.recovery"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.buttons["today.ring.strain"].exists)
        XCTAssertTrue(app.buttons["today.ring.sleep"].exists)
    }

    func testVerdictStaysAboveFoldInLightModeAndDuoFoldedUnfolded() {
        #if compiler(>=6.4) && targetEnvironment(simulator)
        if let hinge = XCUIDevice.shared.hinge {
            let original = hinge.angle
            defer { hinge.angle = original }

            // 1. Duo Unfolded (wide dual-pane)
            hinge.angle = .pi
            let app = launchToday(state: "normal", appearance: "light")
            let verdict = app.staticTexts["today.wake.headline"]
            XCTAssertTrue(app.otherElements["duo.today.split"].waitForExistence(timeout: 8))
            XCTAssertTrue(verdict.waitForExistence(timeout: 8), "Expected verdict on Duo unfolded")
            XCTAssertLessThan(verdict.frame.maxY, foldBottomY(in: app), "Verdict must stay above the fold on Duo unfolded")

            capture("duo-unfolded")
            // 2. Duo Folded (narrow single-pane)
            hinge.angle = 0
            XCTAssertTrue(app.otherElements["duo.today.split"].waitForNonExistence(timeout: 5))
            XCTAssertTrue(verdict.waitForExistence(timeout: 8), "Expected verdict on Duo folded")
            XCTAssertLessThan(verdict.frame.maxY, foldBottomY(in: app), "Verdict must stay above the fold on Duo folded")
            capture("duo-folded")
            return
        }
        #endif

        let app = launchToday(state: "normal", appearance: "light")
        let verdict = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(verdict.waitForExistence(timeout: 8))
        XCTAssertLessThan(verdict.frame.maxY, foldBottomY(in: app), "Verdict must stay above the fold in light mode")
    }

    func testTappingEachRingOpensLatestCompletedReadingAndMatchesStrainSum() {
        let app = launchToday(state: "normal")

        let recoveryRing = app.buttons["today.ring.recovery"]
        XCTAssertTrue(recoveryRing.waitForExistence(timeout: 8))
        recoveryRing.tap()

        XCTAssertTrue(app.staticTexts["today.ringDetail.title"].waitForExistence(timeout: 5))
        let recTimestamp = app.staticTexts["today.ringDetail.timestamp"]
        XCTAssertTrue(recTimestamp.exists)
        XCTAssertFalse(recTimestamp.label.isEmpty, "Latest reading must show an explicit timestamp/date")

        if app.buttons["today.ringDetail.close"].exists {
            app.buttons["today.ringDetail.close"].tap()
        } else if app.buttons["duo.today.backToDayRail"].exists {
            app.buttons["duo.today.backToDayRail"].tap()
        }

        // Tap Strain ring -> verify total matches exact past-feed strain sum
        let strainRing = app.buttons["today.ring.strain"]
        XCTAssertTrue(strainRing.waitForExistence(timeout: 5))
        strainRing.tap()
        let strainTotal = app.staticTexts["today.ringDetail.strainTotal"]
        XCTAssertTrue(strainTotal.waitForExistence(timeout: 5))
        XCTAssertTrue(strainRing.label.contains(strainTotal.label), "Strain ring label must match exact past-feed total")

        if app.buttons["today.ringDetail.close"].exists {
            app.buttons["today.ringDetail.close"].tap()
        } else if app.buttons["duo.today.backToDayRail"].exists {
            app.buttons["duo.today.backToDayRail"].tap()
        }

        // Tap Sleep ring -> opens latest sleep reading
        let sleepRing = app.buttons["today.ring.sleep"]
        XCTAssertTrue(sleepRing.waitForExistence(timeout: 5))
        sleepRing.tap()
        XCTAssertTrue(app.staticTexts["sleep.headline"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Trends"].exists)
    }

    func testRestWalkKeepsVerdictChipAndQuietTimeline() {
        let app = launchToday(state: "edge-rest")
        let headline = app.staticTexts["today.wake.headline"]
        XCTAssertTrue(headline.waitForExistence(timeout: 8))
        XCTAssertEqual(headline.label, "Time to recover")
        XCTAssertTrue(app.staticTexts["today.restChip"].exists)
        let walk = app.buttons["today.past.card.load:rest-walk"]
        if app.isWideWindow {
            // The unfolded layout starts at the top of a separate past-feed pane.
            if !walk.isHittable {
                app.scrollViews.containing(.button, identifier: walk.identifier).firstMatch.swipeUp()
            }
        } else {
            app.scrollViews.firstMatch.swipeDown()
            XCTAssertTrue(app.buttons["today.hero.compactNow"].waitForExistence(timeout: 5))
        }
        XCTAssertTrue(app.staticTexts["today.restChip"].exists)
        XCTAssertTrue(walk.waitForExistence(timeout: 5))
        XCTAssertTrue(walk.label.contains("◌ Walk · 32 min"), walk.label)
        XCTAssertTrue(walk.label.contains("2.6 km · 98 bpm"), walk.label)
        XCTAssertTrue(walk.label.contains("Light activity · counts toward strain"), walk.label)
        XCTAssertFalse(app.staticTexts["today.past.strain.load:rest-walk"].exists)
        capture("rest-with-walk")
        walk.tap()
        XCTAssertTrue(app.descendants(matching: .any)["today.ringDetail.strain"].waitForExistence(timeout: 5))
    }

    func testHeaderCollapsesAfterScrollAndRestoresOnNowTap() {
        #if compiler(>=6.4) && targetEnvironment(simulator)
        let hinge = XCUIDevice.shared.hinge
        let original = hinge?.angle
        defer { if let original { hinge?.angle = original } }
        hinge?.angle = 0
        #endif

        let app = launchToday(state: "normal")
        XCTAssertTrue(app.staticTexts["today.wake.headline"].waitForExistence(timeout: 8))

        let scrollView = app.scrollViews.firstMatch
        XCTAssertTrue(scrollView.waitForExistence(timeout: 5))
        scrollView.swipeDown()

        let compactNow = app.buttons["today.hero.compactNow"]
        XCTAssertTrue(compactNow.waitForExistence(timeout: 5), "Hero must collapse to sticky compact bar after scrolling past 42 pt")
        XCTAssertTrue(app.buttons["today.compactRing.recovery"].exists)
        XCTAssertTrue(app.buttons["today.compactRing.strain"].exists)
        XCTAssertTrue(app.buttons["today.compactRing.sleep"].exists)

        // Tap Now chip -> restores expanded Hero
        compactNow.tap()
        XCTAssertTrue(app.buttons["today.ring.recovery"].waitForExistence(timeout: 5), "Tapping Now must restore expanded Hero")
        scrollView.swipeUp()
        XCTAssertTrue(compactNow.waitForExistence(timeout: 5), "Future scroll also collapses the header")
    }
}
