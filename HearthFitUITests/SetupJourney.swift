import XCTest

/// Use the real setup UI in every journey. Tests of the separate review sheet
/// explicitly opt into it. New installations can start with the displayed weights.
@MainActor
extension XCUIApplication {
    var workoutTabFrame: CGRect {
        let bar = tabBars.firstMatch
        if bar.exists { return bar.frame }
        // The closed Duo presents the tabs inside a full-screen toolbar.
        // Only the vertical strip of buttons is off limits to the workout.
        let tabs = toolbars.buttons
        return tabs["Today"].frame.union(tabs["Journal"].frame)
    }

    func revealPlanAction(_ id: String) {
        if !buttons[id].exists {
            XCTAssertTrue(buttons["editPlan"].waitForExistence(timeout: 6))
            if !buttons[id].exists { buttons["editPlan"].tap() }
        }
        XCTAssertTrue(buttons[id].waitForExistence(timeout: 5))
    }

    func openSetupProfile() {
        let personalize = buttons["setup.personalize"]
        XCTAssertTrue(personalize.waitForExistence(timeout: 8))
        for _ in 0..<4 where !personalize.isHittable { swipeUp() }
        personalize.tap()
        XCTAssertTrue(textFields["profile.name"].waitForExistence(timeout: 5))
    }

    func openTrainingChoices() {
        let next = buttons["setup.next"]
        // Replay starts on the profile, and some tests already edited it.
        if !next.exists { openSetupProfile() }
        if textFields["profile.name"].exists { next.tap() }
        XCTAssertTrue(buttons["setup.goal.balanced"].waitForExistence(timeout: 5))
    }

    func openGymChoices(days: Int = 1) {
        openTrainingChoices()
        if days != 1 { buttons["setup.days.\(days)"].tap() }
        buttons["setup.next"].tap()
        let custom = buttons["setup.custom"]
        XCTAssertTrue(custom.exists || custom.waitForExistence(timeout: 6))
    }

    func finishSetupFromGym(requireReview: Bool = true) {
        let next = buttons["setup.next"]
        XCTAssertTrue(next.exists || next.waitForExistence(timeout: 6))
        if next.label == "Continue" {
            next.tap()
            XCTAssertTrue(textFields["setup.weight.benchPress"].waitForExistence(timeout: 5))
        }
        XCTAssertEqual(next.label, "See my plan")
        next.tap()
        if requireReview {
            let toggle = switches["setup.quickStart"]
            if toggle.exists && toggle.value as? String == "1" {
                let nested = toggle.switches.firstMatch
                (nested.exists ? nested : toggle).tap()
            }
        }
        next.tap()
        let settings = buttons["settings"]
        XCTAssertTrue(settings.exists || settings.waitForExistence(timeout: 8))
    }

    func finishSetup(_ name: String, days: Int = 1, requireReview: Bool = true) {
        openGymChoices(days: days)
        let gym = buttons["setup.\(name)"]
        XCTAssertTrue(gym.exists || gym.waitForExistence(timeout: 6))
        if !gym.isSelected { gym.tap() }
        finishSetupFromGym(requireReview: requireReview)
    }
}
