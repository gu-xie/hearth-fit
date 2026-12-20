import XCTest

@MainActor
final class EquipmentAndHealthTests: XCTestCase {
    private func launch(health: String = "fixture") -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_HEALTH"] = health
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 8), "Missing \(element)", file: file, line: line)
        element.tap()
    }

    private func toggle(_ app: XCUIApplication, _ name: String) {
        let item = app.switches[name]
        XCTAssertTrue(item.waitForExistence(timeout: 8), name)
        let nested = item.switches.firstMatch
        tap(nested.exists ? nested : item)
    }

    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testPickExactDumbbellsAndChangeProfiles() {
        let app = launch()
        tap(app.buttons["setup.custom"])
        tap(app.buttons["kg"])
        toggle(app, "Dumbbells")
        toggle(app, "Kettlebells")
        capture("ChooseEquipment")
        tap(app.buttons["inventory.dumbbells"])
        tap(app.buttons["Exact weights"])
        let field = app.textFields["inventoryWeight"]
        tap(field)
        for amount in ["5", "12", "18"] {
            field.typeText(amount)
            tap(app.buttons["addInventoryWeight"])
        }
        capture("ExactWeights")
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
        tap(app.buttons["start"])
        XCTAssertTrue(app.staticTexts["5 · 12 · 18 kg"].firstMatch.waitForExistence(timeout: 5))
        tap(app.buttons["Cancel"])
        tap(app.buttons["editEquipment"])
        tap(app.buttons["inventory.dumbbells"])
        XCTAssertTrue(app.buttons["Remove 12 kg"].exists)
        tap(app.buttons["Just one"])
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
        XCTAssertTrue(app.buttons["exercise.pushUp"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["exercise.floorPress"].exists)
        app.terminate()
        app.launch()
        tap(app.buttons["editEquipment"])
        XCTAssertTrue(app.buttons["inventory.dumbbells"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.buttons["inventory.dumbbells"].value as? String, "5–18 kg")
        tap(app.buttons["Cancel"])
        tap(app.buttons["gym"])
        tap(app.buttons["Full gym"])
        XCTAssertTrue(app.buttons["exercise.benchPress"].waitForExistence(timeout: 5))
    }

    func testMachineSelectionStartsWithItsOwnOfflineDemo() {
        let app = launch()
        tap(app.buttons["setup.custom"])
        let chestPress = app.switches["Chest press"]
        for _ in 0..<4 {
            if chestPress.isHittable { break }
            app.swipeUp()
        }
        toggle(app, "Chest press")
        capture("IndividualMachines")
        tap(app.buttons["inventory.chestPressMachine"])
        tap(app.buttons["Exact weights"])
        let field = app.textFields["inventoryWeight"]
        tap(field)
        field.typeText("20")
        tap(app.buttons["applyInventory"])
        tap(app.buttons["saveGym"])
        XCTAssertTrue(app.buttons["exercise.machineChestPress"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["exercise.benchPress"].exists)
        tap(app.buttons["start"])
        tap(app.buttons["reviewWeights"])
        tap(app.buttons["start"])
        let play = app.buttons["inlinePlay"]
        XCTAssertTrue(play.waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["previewActive"].label, "Expand Machine chest press")
        XCTAssertEqual(app.buttons["logSet"].value as? String, "20 lb × 10")
        tap(play)
        capture("ActiveMachine")
        tap(app.buttons["inlineAngle"])
        XCTAssertEqual(app.buttons["inlineAngle"].value as? String, "Side")
        XCTAssertEqual(app.buttons["inlinePlay"].label, "Play demo")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        XCTAssertFalse(app.buttons["increase.weight"].isEnabled)
        capture("MachineSide")
    }

    func testActiveDemoFollowsSetsUndoAndFullScreen() {
        let app = launch()
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["start"])
        let playback = app.buttons["inlinePlay"]
        XCTAssertTrue(playback.waitForExistence(timeout: 8))
        XCTAssertTrue(playback.isHittable)
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        XCTAssertEqual(playback.label, "Pause demo")
        capture("ActivePushUp")
        tap(playback)
        XCTAssertEqual(playback.label, "Play demo")
        tap(app.buttons["inlineSpeed"])
        XCTAssertEqual(app.buttons["inlineSpeed"].value as? String, "Half speed")
        let angle = app.buttons["inlineAngle"]
        let before = angle.value as? String
        tap(angle)
        XCTAssertNotEqual(before, angle.value as? String)
        for _ in 0..<3 { tap(app.buttons["logSet"]) }
        XCTAssertTrue(app.buttons["previewActive"].wait(for: \.label, toEqual: "Expand Prone pull-down", timeout: 6))
        XCTAssertEqual(playback.label, "Play demo")
        XCTAssertTrue(app.buttons["skipRest"].exists)
        capture("ActivePullDown")
        tap(app.buttons["previewActive"])
        XCTAssertTrue(app.staticTexts["previewTitle"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Prone pull-down")
        tap(app.buttons["closePreview"])
        tap(app.buttons["Undo last set"])
        XCTAssertTrue(app.buttons["previewActive"].wait(for: \.label, toEqual: "Expand Push-up", timeout: 6))
        XCTAssertEqual(playback.label, "Play demo")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        tap(playback)
        XCTAssertEqual(playback.label, "Pause demo")
    }

    func testHealthHistoryRecoveryAndNewSessions() {
        let app = launch()
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        toggle(app, "healthImport")
        XCTAssertTrue(app.switches["healthRecovery"].waitForExistence(timeout: 5))
        toggle(app, "healthSave")
        tap(app.buttons["syncHealth"])
        capture("HealthChoices")
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["healthHistory.1"].exists)
        XCTAssertFalse(app.buttons["healthHistory.2"].exists)
        capture("HealthJourney")
        tap(app.buttons["healthHistory.0"])
        let source = app.descendants(matching: .any)["healthSource"].firstMatch
        XCTAssertTrue(source.waitForExistence(timeout: 6))
        XCTAssertEqual(source.value as? String, "Test Watch")
        capture("ImportedRun")
        tap(app.buttons["Done"])
        tap(app.buttons["Search journal"])
        let field = app.textFields["journalSearch"]
        tap(field)
        field.typeText("Cycling")
        XCTAssertTrue(app.buttons["healthHistory.0"].exists)
        XCTAssertFalse(app.buttons["healthHistory.1"].exists)
        tap(app.buttons["Close search"])
        tap(app.buttons["Muscles"])
        XCTAssertTrue(app.staticTexts["healthRecoveryNote"].waitForExistence(timeout: 6))
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertTrue(app.staticTexts["healthDelivered"].waitForExistence(timeout: 6))
        tap(app.buttons["Done"])
        capture("CombinedJournal")
        tap(app.buttons["appleHealth"])
        toggle(app, "healthImport")
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["history.0"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["healthHistory.1"].exists)
        tap(app.buttons["Muscles"])
        XCTAssertFalse(app.staticTexts["healthRecoveryNote"].exists)
    }

    func testHealthWriteFirstThenImportAndRecoveryOptOut() {
        let app = launch()
        tap(app.buttons["setup.Bodyweight"])
        tap(app.buttons["Journal"])
        tap(app.buttons["appleHealth"])
        // Order B: enable saving new workouts first, then importing history.
        toggle(app, "healthSave")
        XCTAssertEqual(app.switches["healthSave"].value as? String, "1")
        toggle(app, "healthImport")
        XCTAssertTrue(app.switches["healthRecovery"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.switches["healthSave"].value as? String, "1")
        // Opt out of recovery while keeping imports visible in Journal.
        toggle(app, "healthRecovery")
        tap(app.buttons["syncHealth"])
        tap(app.buttons["closeHealth"])
        XCTAssertTrue(app.buttons["healthHistory.0"].waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["healthHistory.1"].exists)
        tap(app.buttons["Muscles"])
        XCTAssertFalse(app.staticTexts["healthRecoveryNote"].exists)
        // Week shows zero sets from imported workouts.
        tap(app.buttons["Week"])
        XCTAssertTrue(app.staticTexts["0 of 36 sets"].waitForExistence(timeout: 5))
        // Finish a new strength workout and verify it is still delivered.
        tap(app.buttons["Today"])
        tap(app.buttons["start"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["Journal"])
        tap(app.buttons["history.0"])
        XCTAssertTrue(app.staticTexts["healthDelivered"].waitForExistence(timeout: 6))
        tap(app.buttons["Done"])
        tap(app.buttons["Week"])
        XCTAssertTrue(app.staticTexts["1 of 36 sets"].waitForExistence(timeout: 5))
    }
}
