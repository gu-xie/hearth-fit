import XCTest

/// Use the real setup UI in every journey. Tests of the separate review sheet
/// explicitly opt into it. New installations can start with the displayed weights.
@MainActor
extension XCUIApplication {
    var workoutTabFrame: CGRect {
        let wide = otherElements["wideTabs"]
        if wide.exists { return wide.frame }
        let bar = tabBars.firstMatch
        if bar.exists { return bar.frame }
        // The closed Duo presents the tabs inside a full-screen toolbar.
        // Only the vertical strip of buttons is off limits to the workout.
        let tabs = toolbars.buttons
        return tabs["Today"].frame.union(tabs["Health"].frame)
    }

    func revealPlanAction(_ id: String) {
        if !buttons[id].exists {
            XCTAssertTrue(buttons["editPlan"].waitForExistence(timeout: 6))
            if !buttons[id].exists { buttons["editPlan"].tap() }
        }
        XCTAssertTrue(buttons[id].waitForExistence(timeout: 5))
    }

    private func revealSetupButton(_ id: String) -> XCUIElement {
        let button = buttons[id]
        for _ in 0..<8 where !button.exists || !button.isHittable { swipeUp() }
        XCTAssertTrue(button.isHittable, "Could not reach \(id)")
        return button
    }

    func openSetupProfile() {
        let name = textFields["profile.name"]
        if name.exists { return }

        // Fresh installs now land on Today with defaults. Edit those defaults
        // through Settings so each journey still gets its requested gym and plan.
        let offline = buttons["onboarding.choice.offline"]
        if offline.waitForExistence(timeout: 8) {
            offline.tap()
            let skip = buttons["onboarding.health.notNow"]
            XCTAssertTrue(skip.waitForExistence(timeout: 5))
            skip.tap()
            openFullWorkoutIfOnDayRail()
            buttons["settings"].tap()
            XCTAssertTrue(navigationBars["Training settings"].waitForExistence(timeout: 6))
            revealSetupButton("customizeTraining").tap()
        }
        XCTAssertTrue(name.waitForExistence(timeout: 8))
    }

    func openTrainingChoices() {
        let goal = buttons["setup.goal.balanced"]
        if !goal.exists {
            openSetupProfile()
            buttons["setup.next"].tap()
        }
        XCTAssertTrue(goal.waitForExistence(timeout: 5))
    }

    func openGymChoices(days: Int = 1) {
        openTrainingChoices()
        let day = revealSetupButton("setup.days.\(days)")
        if !day.isSelected { day.tap() }
        buttons["setup.next"].tap()
        let custom = buttons["setup.custom"]
        XCTAssertTrue(custom.exists || custom.waitForExistence(timeout: 6))
    }

    func openFullWorkoutIfOnDayRail() {
        let settings = buttons["settings"]
        if !settings.exists && staticTexts["today.title"].waitForExistence(timeout: 8) {
            revealSetupButton("today.workout.fullView").tap()
        }
        XCTAssertTrue(settings.waitForExistence(timeout: 8))
    }

    func finishSetupFromGym(requireReview: Bool = true, openFullView: Bool = true) {
        let next = buttons["setup.next"]
        XCTAssertTrue(next.exists || next.waitForExistence(timeout: 6))
        XCTAssertEqual(next.label, "Continue")
        next.tap()
        XCTAssertTrue(textFields["setup.weight.benchPress"].waitForExistence(timeout: 5))
        XCTAssertEqual(next.label, "See my plan")
        next.tap()
        if requireReview {
            let toggle = switches["setup.quickStart"]
            if toggle.exists && toggle.value as? String == "1" {
                let nested = toggle.switches.firstMatch
                (nested.exists ? nested : toggle).tap()
            }
        }
        XCTAssertEqual(next.label, "Finish setup")
        next.tap()
        let done = navigationBars["Training settings"].buttons["Done"]
        if done.waitForExistence(timeout: 5) {
            done.tap()
            XCTAssertTrue(buttons["settings"].waitForExistence(timeout: 6))
            if openFullView { return }
            buttons["today.fullWorkout.back"].tap()
        }
        if openFullView {
            openFullWorkoutIfOnDayRail()
        } else {
            let fullView = buttons["today.workout.fullView"]
            XCTAssertTrue(fullView.exists || fullView.waitForExistence(timeout: 8))
        }
    }

    func finishSetup(_ name: String, days: Int = 1, requireReview: Bool = true, openFullView: Bool = true) {
        openGymChoices(days: days)
        let gym = buttons["setup.\(name)"]
        XCTAssertTrue(gym.exists || gym.waitForExistence(timeout: 6))
        if !gym.isSelected { gym.tap() }
        finishSetupFromGym(requireReview: requireReview, openFullView: openFullView)
    }
}
