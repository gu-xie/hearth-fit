import XCTest

@MainActor
final class SetupUITests: XCTestCase {
    private func launch(largeText: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if largeText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        }
        app.launch()
        XCTAssertTrue(app.textFields["profile.name"].waitForExistence(timeout: 10))
        return app
    }

    private func photo(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func enter(_ value: String, in field: XCUIElement, app: XCUIApplication) {
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(value)
        let done = app.buttons["setup.doneTyping"]
        XCTAssertTrue(done.exists || done.waitForExistence(timeout: 3))
        done.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 4))
    }

    func testFiveStepBodyweightOnboardingIncludesOptionalBenchmarksAndConfirmation() {
        let app = launch()
        XCTAssertTrue(app.staticTexts["Your training profile"].exists)
        XCTAssertTrue(app.staticTexts["Step 1 of 5"].exists)
        XCTAssertFalse(app.buttons["setup.back"].exists)
        XCTAssertFalse(app.buttons["setup.personalize"].exists)
        XCTAssertFalse(app.buttons["setup.healthAction"].exists)
        photo("Onboarding Step 1 Profile")

        let next = app.buttons["setup.next"]
        next.tap()
        XCTAssertTrue(app.staticTexts["How do you want to train?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Step 2 of 5"].exists)
        app.buttons["setup.days.2"].tap()
        next.tap()

        XCTAssertTrue(app.staticTexts["Where are you lifting?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Step 3 of 5"].exists)
        let bodyweight = app.buttons["setup.Bodyweight"]
        bodyweight.tap()
        // Bodyweight still proceeds to Step 4 of 5 (optional strength benchmarks).
        XCTAssertEqual(next.label, "Continue")
        XCTAssertTrue(app.staticTexts["Step 3 of 5"].exists)
        next.tap()

        XCTAssertTrue(app.staticTexts["Step 4 of 5"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.textFields["setup.weight.benchPress"].exists)
        XCTAssertEqual(next.label, "See my plan")
        XCTAssertTrue(next.isEnabled)
        next.tap()

        XCTAssertTrue(app.staticTexts["Step 5 of 5"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["setup.experienceSummary"].label.contains("2 days"))
        XCTAssertEqual(next.label, "Finish setup")

        // Back navigation preserves Bodyweight and all five steps.
        app.buttons["setup.back"].tap()
        XCTAssertTrue(app.textFields["setup.weight.benchPress"].waitForExistence(timeout: 5))
        app.buttons["setup.back"].tap()
        XCTAssertTrue(bodyweight.isSelected)
        XCTAssertTrue(app.staticTexts["Step 3 of 5"].exists)
        next.tap()
        XCTAssertTrue(app.textFields["setup.weight.benchPress"].waitForExistence(timeout: 5))
        next.tap()
        XCTAssertEqual(next.label, "Finish setup")

        // Relaunching before tapping Finish setup does NOT save yet.
        app.terminate()
        app.launch()
        XCTAssertTrue(app.textFields["profile.name"].waitForExistence(timeout: 6))

        // Complete all 5 steps and verify Today + active workout + relaunch.
        app.finishSetup("Bodyweight", days: 2, requireReview: false)
        let start = app.buttons["start"]
        XCTAssertTrue(start.waitForExistence(timeout: 6))
        XCTAssertEqual(start.label, "Start workout")
        XCTAssertTrue(app.buttons["split.Upper body"].isSelected)
        XCTAssertTrue(app.buttons["gym"].label.contains("Bodyweight"))
        XCTAssertTrue(app.buttons["exercise.pushUp"].exists)
        XCTAssertTrue(app.buttons["today.swap.pushUp"].exists)
        XCTAssertFalse(app.buttons["logSet"].exists)
        start.tap()

        let log = app.buttons["logSet"]
        XCTAssertTrue(log.waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["previewActive"].label.contains("Push-up"))
        log.tap()
        let progress = app.staticTexts["sessionProgress"]
        XCTAssertTrue(progress.waitForExistence(timeout: 5))
        XCTAssertTrue(progress.label.hasPrefix("1 of "))
        app.terminate()
        app.launch()
        XCTAssertTrue(progress.waitForExistence(timeout: 6))
        XCTAssertTrue(progress.label.hasPrefix("1 of "))
    }

    func testHomeGymOnboardingMatchesPreviewAndSurvivesRelaunch() {
        let app = launch()
        app.finishSetup("Home gym", days: 1, requireReview: false)
        XCTAssertTrue(app.buttons["exercise.floorPress"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["exercise.benchPress"].exists)
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["gym"].label.contains("Home gym"))
        XCTAssertFalse(app.buttons["logSet"].exists)
    }

    func testUnder18ProfileRequiresMissingWeightsAfterFiveStepOnboarding() {
        let app = launch()
        app.openSetupProfile()
        if !app.buttons["profile.age"].isHittable { app.swipeUp() }
        app.buttons["profile.age"].tap()
        app.buttons["Under 18"].tap()
        app.finishSetup("Full gym", days: 1, requireReview: false)
        let start = app.buttons["start"]
        XCTAssertTrue(start.waitForExistence(timeout: 6))
        XCTAssertEqual(start.label, "Review weights")
        start.tap()
        XCTAssertTrue(app.buttons["weightSwap.benchPress"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["reviewWeights"].isEnabled)
        XCTAssertFalse(app.buttons["logSet"].exists)
    }

    func testReplayOnboardingWalksAllFiveStepsAndPreservesHistory() {
        let app = launch()
        app.finishSetup("Bodyweight", days: 1, requireReview: false)
        app.buttons["start"].tap()
        app.buttons["logSet"].tap()
        app.buttons["end"].tap()
        app.buttons["Save logged sets"].tap()
        app.buttons["dismissWorkoutSummary"].tap()

        app.buttons["settings"].tap()
        let replay = app.buttons["replayOnboarding"]
        for _ in 0..<5 where !replay.isHittable { app.swipeUp() }
        replay.tap()

        let next = app.buttons["setup.next"]
        XCTAssertTrue(app.textFields["profile.name"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.staticTexts["Step 1 of 5"].exists)
        XCTAssertFalse(app.buttons["setup.back"].exists)
        next.tap()
        XCTAssertTrue(app.staticTexts["Step 2 of 5"].waitForExistence(timeout: 5))
        next.tap()
        XCTAssertTrue(app.staticTexts["Step 3 of 5"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["setup.Bodyweight"].isSelected)
        next.tap()
        XCTAssertTrue(app.staticTexts["Step 4 of 5"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.textFields["setup.weight.benchPress"].exists)
        next.tap()
        XCTAssertTrue(app.staticTexts["Step 5 of 5"].waitForExistence(timeout: 5))
        XCTAssertEqual(next.label, "Finish setup")
        next.tap()

        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        app.buttons["Journal"].tap()
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 6))
    }

    func testOnboardingAtLargestTextSize() throws {
        let app = launch(largeText: true)
        XCTAssertTrue(app.textFields["profile.name"].isHittable)
        try app.performAccessibilityAudit(for: [.hitRegion, .textClipped])
        let next = app.buttons["setup.next"]
        XCTAssertTrue(next.isHittable)
        next.tap()
        XCTAssertTrue(app.buttons["setup.back"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["setup.back"].isHittable)
    }

    func testPersonalProfileEditsChangePreviewAndSurviveReplaySetup() {
        let app = launch()
        app.openSetupProfile()
        let name = app.textFields["profile.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Alex\n")
        let experience = app.buttons["setup.experience.Experienced"]
        experience.tap()
        XCTAssertTrue(experience.isSelected)
        if !app.buttons["profile.age"].isHittable { app.swipeUp() }
        app.buttons["profile.age"].tap()
        app.buttons["Under 18"].tap()
        XCTAssertTrue(app.staticTexts["setup.profileGuidance"].label.contains("for adults"))
        app.buttons["profile.age"].tap()
        app.buttons["18–39"].tap()
        app.swipeDown()
        photo("Training profile")
        app.openTrainingChoices()
        app.buttons["setup.back"].tap()
        XCTAssertEqual(name.value as? String, "Alex")
        XCTAssertTrue(experience.isSelected)
        app.openGymChoices(days: 3)
        let next = app.buttons["setup.next"]
        next.tap()
        next.tap()
        XCTAssertTrue(app.staticTexts["Your plan, Alex"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["setup.experienceSummary"].label.contains("Experienced"))
        XCTAssertTrue(app.buttons["setup.lift.benchPress"].label.contains("90 lb"))
        next.tap()
        XCTAssertTrue(app.staticTexts["today.greeting"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["today.greeting"].label, "Hi, Alex")
        XCTAssertTrue(app.buttons["exercise.benchPress"].label.contains("90 lb"))
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts["today.greeting"].waitForExistence(timeout: 6))
        app.buttons["settings"].tap()
        let replay = app.buttons["replayOnboarding"]
        for _ in 0..<5 where !replay.isHittable { app.swipeUp() }
        replay.tap()
        XCTAssertTrue(name.waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["setup.back"].exists)
        XCTAssertFalse(app.buttons["setup.personalize"].exists)
        XCTAssertEqual(name.value as? String, "Alex")
        XCTAssertTrue(experience.isSelected)
    }

    func testStrengthScheduleAndBenchmarksStartTheDisplayedWorkout() throws {
        let app = launch()
        app.openTrainingChoices()
        let next = app.buttons["setup.next"]
        let split = app.staticTexts["setup.split"]
        XCTAssertEqual(split.label, "Full body")
        app.buttons["setup.goal.strength"].tap()
        app.buttons["setup.days.2"].tap()
        XCTAssertEqual(split.label, "Upper / Lower")
        app.buttons["setup.days.5"].tap()
        XCTAssertEqual(split.label, "Push / Pull / Legs")
        photo("Training")
        next.tap()
        app.buttons["setup.Full gym"].tap()
        photo("Gym")
        XCTAssertTrue(app.staticTexts["setup.available"].label.contains("100"))
        next.tap()
        for (lift, weight, reps) in [("benchPress", "165", "5"), ("backSquat", "205", "6"), ("deadlift", "255", "4")] {
            enter(weight, in: app.textFields["setup.weight.\(lift)"], app: app)
            XCTAssertFalse(next.isEnabled)
            enter(reps, in: app.textFields["setup.reps.\(lift)"], app: app)
            XCTAssertTrue(next.isEnabled)
            XCTAssertTrue(app.staticTexts["setup.estimate.\(lift)"].exists)
        }
        app.swipeDown()
        photo("Familiar sets")
        next.tap()
        let bench = app.buttons["setup.lift.benchPress"]
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        XCTAssertTrue(bench.label.contains("165 lb"))
        app.buttons["setup.back"].tap()
        XCTAssertEqual(app.textFields["setup.weight.benchPress"].value as? String, "165")
        next.tap()
        XCTAssertTrue(bench.waitForExistence(timeout: 5))
        photo("First plan")
        bench.tap()
        XCTAssertTrue(app.staticTexts["previewTitle"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Bench press")
        XCTAssertTrue(app.staticTexts["previewLoad"].label.contains("165 lb"))
        XCTAssertFalse(app.buttons["previewStart"].exists)
        app.buttons["closePreview"].tap()
        next.tap()
        XCTAssertTrue(app.buttons["split.Push"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["split.Push"].isSelected)
        XCTAssertTrue(app.buttons["exercise.benchPress"].label.contains("165 lb"))
        XCTAssertEqual(app.buttons["start"].label, "Start workout")
        photo("Ready to start")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["exercise.benchPress"].waitForExistence(timeout: 8))
        XCTAssertTrue(app.buttons["exercise.benchPress"].label.contains("165 lb"))
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["previewActive"].label, "Expand Bench press")
        XCTAssertEqual(app.buttons["logSet"].value as? String, "45 lb × 10")
        photo("Guided workout")
    }

    func testChangingPresetBeforeFinishFiltersTodayAndSurvivesRelaunch() throws {
        let app = launch()
        app.openTrainingChoices()
        app.buttons["setup.goal.hypertrophy"].tap()
        app.buttons["setup.duration"].tap()
        app.buttons["45 min"].tap()
        XCTAssertEqual(app.buttons["setup.duration"].value as? String, "45 minutes")
        app.openGymChoices(days: 2)
        app.buttons["setup.Home gym"].tap()
        app.buttons["setup.editGym"].tap()
        app.buttons["inventory.dumbbells"].tap()
        app.buttons["Just one"].tap()
        app.buttons["applyInventory"].tap()
        app.buttons["saveGym"].tap()
        let home = app.buttons["setup.Home gym"]
        XCTAssertTrue(home.label.contains("One dumbbell"))
        let count = app.staticTexts["setup.available"].label
        app.buttons["setup.Full gym"].tap()
        XCTAssertNotEqual(app.staticTexts["setup.available"].label, count)
        app.buttons["setup.next"].tap()
        app.buttons["setup.back"].tap()
        home.tap()
        XCTAssertEqual(app.staticTexts["setup.available"].label, count)
        app.finishSetupFromGym(requireReview: false)
        XCTAssertTrue(app.buttons["split.Upper body"].isSelected)
        XCTAssertFalse(app.buttons["exercise.floorPress"].exists)
        XCTAssertTrue(app.buttons["exercise.pushUp"].label.contains("Double progression"))
        app.buttons["split.Lower body"].tap()
        XCTAssertTrue(app.buttons["exercise.gobletSquat"].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["split.Upper body"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["split.Upper body"].isSelected)
        XCTAssertTrue(app.buttons["duration"].label.contains("45 min"))
        XCTAssertFalse(app.buttons["exercise.floorPress"].exists)
    }

    func testGuidedPreviewStartsShownWorkoutAndKeepsEditingAvailable() {
        let app = launch()
        app.finishSetup("Full gym", days: 3, requireReview: false)
        app.revealPlanAction("editDraftWeights")
        XCTAssertTrue(app.buttons["editDraftWeights"].exists)
        app.buttons["previewRoutine"].tap()
        XCTAssertTrue(app.staticTexts["previewLoad"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["previewLoad"].label.contains("45 lb"))
        app.buttons["nextPreview"].tap()
        XCTAssertNotEqual(app.staticTexts["previewTitle"].label, "Bench press")
        XCTAssertEqual(app.staticTexts["previewFirstLift"].label, "Bench press")
        XCTAssertTrue(app.buttons["previewStart"].isHittable)
        app.buttons["previewStart"].tap()
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["previewActive"].label, "Expand Bench press")
    }

    func testBelowGymMinimumNeedsReviewInSetupAndGuide() {
        let app = launch()
        app.openGymChoices(days: 3)
        app.buttons["setup.next"].tap()
        let weight = app.textFields["setup.weight.benchPress"]
        weight.tap()
        weight.typeText("35")
        app.buttons["setup.nextField"].tap()
        app.textFields["setup.reps.benchPress"].typeText("5")
        app.buttons["setup.doneTyping"].tap()
        app.buttons["setup.next"].tap()
        XCTAssertTrue(app.staticTexts["setup.weightGuidance"].label.contains("Review weights"))
        XCTAssertTrue(app.buttons["setup.lift.benchPress"].label.contains("Choose a weight"))
        app.buttons["setup.next"].tap()
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["start"].label, "Review weights")
        app.buttons["previewRoutine"].tap()
        XCTAssertTrue(app.staticTexts["previewNeedsWeight"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["previewLoad"].exists)
        XCTAssertFalse(app.buttons["previewStart"].exists)
        app.buttons["closePreview"].tap()
        app.buttons["start"].tap()
        XCTAssertTrue(app.buttons["weightSwap.benchPress"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["reviewWeights"].isEnabled)
    }

    func testSetupAccessibility() throws {
        let app = launch()
        for _ in 0..<5 {
            try app.performAccessibilityAudit(for: [.hitRegion, .textClipped, .contrast])
            app.buttons["setup.next"].tap()
        }
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
    }
}
