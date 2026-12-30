import UIKit
import XCTest

@MainActor
final class RecoveryMapUITests: XCTestCase {
    private func launch(appearance: String, largeText: Bool = false, profile: String? = nil) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if largeText {
            app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        }
        app.launch()
        if let profile {
            app.openSetupProfile()
            let sex = app.buttons["profile.sex"]
            XCTAssertTrue(sex.waitForExistence(timeout: 6))
            if !sex.isHittable || sex.frame.maxY > app.buttons["setup.next"].frame.minY { app.swipeUp() }
            tap(sex)
            tap(app.buttons[profile])
            XCTAssertEqual(sex.value as? String, profile)
            XCTAssertLessThan(sex.frame.maxY, app.buttons["setup.next"].frame.minY)
            if profile == "Female" { photo("Anatomy-setup") }
        }
        app.finishSetup("Full gym")
        tap(app.buttons["Muscles"])
        XCTAssertTrue(app.staticTexts["Estimated recovery"].waitForExistence(timeout: 6))
        return app
    }

    private func tap(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 6), file: file, line: line)
        element.tap()
    }

    private func photo(_ name: String) {
        let capture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        capture.name = name
        capture.lifetime = .keepAlways
        add(capture)
    }

    private func figure(_ app: XCUIApplication, _ side: String, enlarged: Bool = false) -> XCUIElement {
        let map = enlarged ? "enlargedRecoveryMap" : "recoveryMap"
        let element = app.descendants(matching: .any)["\(map).\(side)"].firstMatch
        XCTAssertTrue(element.waitForExistence(timeout: 6))
        XCTAssertEqual(element.frame.width * 2, element.frame.height, accuracy: 2)
        return element
    }

    // Sample rendered pixels. A stale neutral figure or a missing
    // resource could otherwise pass every control and accessibility assertion.
    private func color(_ figure: XCUIElement, x: CGFloat, y: CGFloat) throws -> [Int] {
        let shot = figure.screenshot().image
        let image = try XCTUnwrap(shot.cgImage)
        let point = CGRect(x: CGFloat(image.width) * x - 2, y: CGFloat(image.height) * y - 2, width: 5, height: 5)
        let crop = try XCTUnwrap(image.cropping(to: point))
        var rgba = [UInt8](repeating: 0, count: 4)
        try rgba.withUnsafeMutableBytes { buffer in
            let canvas = try XCTUnwrap(
                CGContext(
                    data: buffer.baseAddress, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                    space: try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB)),
                    bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
                ))
            canvas.draw(crop, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        }
        return rgba.prefix(3).map(Int.init)
    }

    private func shoulderColor(_ figure: XCUIElement) throws -> [Int] {
        try color(figure, x: 0.28, y: 0.21)
    }

    private func logCrunch(_ app: XCUIApplication) {
        tap(app.buttons["Today"])
        tap(app.buttons["openRoutines"])
        tap(app.buttons["createRoutine"])
        let name = app.textFields["customRoutineName"]
        tap(name)
        name.typeText("Mat work")
        tap(app.buttons["customRoutineAddExercises"])
        tap(app.buttons["addExerciseFilter.Core"])
        tap(app.buttons["pickDraftLift.crunch"])
        tap(app.buttons["doneAddExercises"])
        tap(app.buttons["saveCustomRoutine"])
        tap(app.buttons["routineRow.Mat work"])
        tap(app.buttons["startRoutine"])
        tap(app.buttons["logSet"])
        tap(app.buttons["end"])
        tap(app.buttons["Save logged sets"])
        tap(app.buttons["dismissWorkoutSummary"])
    }

    func testCoreWorkoutUpdatesMapAndHistoryAfterRelaunch() throws {
        let app = launch(appearance: "dark", profile: "Female")
        let front = figure(app, "front")
        front.coordinate(withNormalizedOffset: CGVector(dx: 0.50, dy: 0.37)).tap()
        XCTAssertTrue(app.navigationBars["Core"].waitForExistence(timeout: 5))
        tap(app.buttons["manualRecoveryToggle"])
        tap(app.buttons["applyManualRecovery"])
        tap(app.buttons["Done"])
        try assertVioletCore(on: figure(app, "front"))

        // A fresh work set cancels the adjustment and supplies the estimate
        // even after the app relaunches.
        logCrunch(app)
        app.terminate()
        app.launch()
        tap(app.buttons["Muscles"])
        let map = figure(app, "front")
        let rgb = try color(map, x: 0.46, y: 0.36)
        XCTAssertGreaterThan(rgb[2] - rgb[0], 60, "The new estimate should tint the abs blue")
        tap(app.descendants(matching: .any)["sortMuscles"].firstMatch)
        tap(app.buttons["Most recent"])
        let core = app.buttons["muscle.Core"]
        XCTAssertTrue(core.waitForExistence(timeout: 6))
        XCTAssertLessThan(core.frame.midY, app.buttons["muscle.Chest"].frame.midY)
        let value = try XCTUnwrap(core.value as? String)
        XCTAssertTrue(value.contains("92%"), value)
        XCTAssertFalse(value.contains("Manual") || value.contains("No activity"))
        for muscle in ["Back", "Shoulders", "Quads"] {
            let other = try XCTUnwrap(app.buttons["muscle.\(muscle)"].value as? String)
            XCTAssertTrue(other.contains("No estimate"), other)
        }
        photo("Core-workout")
        tap(core)
        XCTAssertTrue(app.buttons["watch.crunch"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["watch.birdDog"].exists)
        photo("Core-history")
        tap(app.buttons["watch.crunch"])
        XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Crunch")
        tap(app.buttons["closePreview"])
        tap(app.buttons["Done"])
        XCTAssertTrue((core.value as? String)?.contains("92%") == true)
    }

    func testCoreWeekAndJournalCheckIn() throws {
        let app = launch(appearance: "dark")
        logCrunch(app)
        tap(app.buttons["Week"])
        XCTAssertTrue(app.staticTexts["0 of 36 sets"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["weekCoreTotal"].label, "1 Core set tracked separately")
        let day = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'day.' AND value CONTAINS 'Core 1'"))
        XCTAssertEqual(day.count, 1)
        tap(day.firstMatch)
        XCTAssertTrue(app.buttons["watch.crunch"].waitForExistence(timeout: 6))
        photo("Core-week")

        tap(app.buttons["Journal"])
        tap(app.buttons["Search journal"])
        let search = app.textFields["journalSearch"]
        tap(search)
        search.typeText("Core")
        tap(app.buttons["history.0"])
        tap(app.buttons["review.open"])
        let focus = app.buttons["review.muscle.Core"]
        XCTAssertTrue(focus.waitForExistence(timeout: 5) && focus.isSelected)
        XCTAssertFalse(app.buttons["review.muscle.Back"].isSelected)
        tap(app.buttons["review.feeling.Core.sore"])
        tap(app.buttons["review.save"])
        let summary = app.descendants(matching: .any)["review.summary"].firstMatch
        XCTAssertTrue(summary.waitForExistence(timeout: 6) && summary.label.contains("Core"))
        if app.buttons["Done"].exists { tap(app.buttons["Done"]) }
        tap(app.buttons["Close search"])
        tap(app.buttons["Muscles"])
        tap(app.descendants(matching: .any)["sortMuscles"].firstMatch)
        tap(app.buttons["Lowest first"])
        let core = app.buttons["muscle.Core"]
        let value = try XCTUnwrap(core.value as? String)
        XCTAssertTrue(value.contains("60%") && value.contains("Sore"), value)
        photo("Core-check-in")
        tap(core)
        let feeling = app.descendants(matching: .any)["muscle.feeling"].firstMatch
        XCTAssertTrue(feeling.waitForExistence(timeout: 6))
        XCTAssertEqual(feeling.value as? String, "Sore")
    }

    private func assertVioletCore(on front: XCUIElement) throws {
        // Sample both abs and both obliques inside all three silhouettes.
        // The relaxed stance shifts the waist slightly off the centerline.
        for x: CGFloat in [0.40, 0.46, 0.54, 0.58] {
            let rgb = try color(front, x: x, y: 0.36)
            XCTAssertGreaterThan(rgb[2] - rgb[1], 30, "Expected highlighted abs and obliques, got \(rgb)")
        }
    }

    func testProfileSwitchUpdatesBothFiguresAndKeepsCore() throws {
        let app = launch(appearance: "light", profile: "Male")
        let front = figure(app, "front")
        let back = figure(app, "back")
        front.coordinate(withNormalizedOffset: CGVector(dx: 0.60, dy: 0.35)).tap()
        XCTAssertTrue(app.navigationBars["Core"].waitForExistence(timeout: 5))
        tap(app.buttons["manualRecoveryToggle"])
        tap(app.buttons["applyManualRecovery"])
        tap(app.buttons["Done"])
        try assertVioletCore(on: front)
        // This point is inside the outer deltoid on one silhouette and on
        // the card background on the other, independent of recovery tint.
        let before = try [front, back].map { try color($0, x: 0.235, y: 0.211) }
        photo("Anatomy-male")
        func changeProfile(to value: String) {
            tap(app.buttons["Today"])
            tap(app.buttons["settings"])
            tap(app.buttons["strengthProfile"])
            tap(app.buttons["profile.sex"])
            tap(app.buttons[value])
            tap(app.buttons["saveProfile"])
            tap(app.buttons["Done"])
            tap(app.buttons["Muscles"])
            XCTAssertTrue(front.waitForExistence(timeout: 6))
        }
        changeProfile(to: "Female")
        for (old, side) in zip(before, [front, back]) {
            let new = try color(side, x: 0.235, y: 0.211)
            XCTAssertGreaterThan(new[0] - old[0], 45, "Expected profile-specific geometry on both sides")
        }
        try assertVioletCore(on: front)
        photo("Anatomy-female")
        tap(app.buttons["expandRecoveryMap"])
        let large = figure(app, "front", enlarged: true)
        try assertVioletCore(on: large)
        photo("Anatomy-female-enlarged")
        large.coordinate(withNormalizedOffset: CGVector(dx: 0.40, dy: 0.35)).tap()
        XCTAssertTrue(app.navigationBars["Core"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["50%"].exists)
        tap(app.navigationBars["Core"].buttons["Done"])
        tap(app.navigationBars["Estimated recovery"].buttons["Done"])
        let female = try [front, back].map { try color($0, x: 0.260, y: 0.211) }
        changeProfile(to: "Skip")
        for (old, side) in zip(female, [front, back]) {
            let shoulder = try color(side, x: 0.260, y: 0.211)
            let background = try color(side, x: 0.235, y: 0.211)
            XCTAssertGreaterThan(old[0] - shoulder[0], 45)
            XCTAssertGreaterThan(background[0] - shoulder[0], 45)
        }
        try assertVioletCore(on: front)
        photo("Anatomy-neutral")
        let row = app.buttons["muscle.Core"]
        for _ in 0..<3 where !row.isHittable { app.swipeUp() }
        XCTAssertTrue(row.isHittable)
        XCTAssertTrue(row.label.contains("abs and obliques"))
        XCTAssertTrue((row.value as? String)?.contains("50%") == true)
        photo("Core-group")
        tap(row)
        tap(app.buttons["resetManualRecovery"])
        tap(app.buttons["Done"])
        XCTAssertTrue((row.value as? String)?.contains("No estimate") == true)
    }

    func testTappingShoulderUpdatesBothFiguresAndRowThenResets() throws {
        let app = launch(appearance: "dark")
        let front = figure(app, "front")
        let rear = figure(app, "back")
        XCTAssertLessThan(front.frame.maxX, rear.frame.minX)
        let neutral = try [shoulderColor(front), shoulderColor(rear)]
        func upperArms() throws -> [Int] {
            try color(front, x: 0.246, y: 0.30) + color(rear, x: 0.246, y: 0.29)
        }
        let arms = try upperArms()
        photo("Recovery-empty")
        front.coordinate(withNormalizedOffset: CGVector(dx: 0.26, dy: 0.21)).tap()
        XCTAssertTrue(app.navigationBars["Shoulders"].waitForExistence(timeout: 5))
        tap(app.buttons["manualRecoveryToggle"])
        tap(app.buttons["applyManualRecovery"])
        XCTAssertTrue(app.descendants(matching: .any)["manualRecoveryBadge"].firstMatch.waitForExistence(timeout: 5))
        photo("Recovery-shoulders")
        tap(app.buttons["Done"])
        let row = app.buttons["muscle.Shoulders"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue((row.value as? String)?.contains("50%") == true)
        XCTAssertTrue((row.value as? String)?.contains("Manual") == true)
        for side in [front, rear] {
            let rgb = try shoulderColor(side)
            XCTAssertGreaterThan(rgb[2] - rgb[1], 30, "A 50% override should appear violet on both shoulders")
        }
        for (before, after) in zip(arms, try upperArms()) {
            XCTAssertEqual(before, after, accuracy: 3, "Shoulder recovery must leave biceps and triceps unchanged")
        }
        tap(app.descendants(matching: .any)["sortMuscles"].firstMatch)
        tap(app.buttons["Lowest first"])
        XCTAssertLessThan(row.frame.midY, app.buttons["muscle.Chest"].frame.midY)
        photo("Recovery-sorted")
        tap(row)
        tap(app.buttons["resetManualRecovery"])
        tap(app.buttons["Done"])
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue((row.value as? String)?.contains("No estimate") == true)
        for (before, after) in zip(neutral, try [shoulderColor(front), shoulderColor(rear)]) {
            for (a, b) in zip(before, after) { XCTAssertEqual(a, b, accuracy: 6) }
        }
    }

    func testEnlargedMapOpensHistoryAndReturnsToSelectedSide() throws {
        let app = launch(appearance: "light")
        let width = figure(app, "front").frame.width
        tap(app.buttons["expandRecoveryMap"])
        let picker = app.segmentedControls["recoveryView"]
        tap(picker.buttons["Back"])
        let rear = figure(app, "back", enlarged: true)
        XCTAssertGreaterThan(rear.frame.width, width)
        photo("Recovery-enlarged-back")
        rear.coordinate(withNormalizedOffset: CGVector(dx: 0.64, dy: 0.79)).tap()
        XCTAssertTrue(app.navigationBars["Calves"].waitForExistence(timeout: 5))
        tap(app.navigationBars["Calves"].buttons["Done"])
        XCTAssertTrue(picker.waitForExistence(timeout: 6))
        XCTAssertTrue(picker.buttons["Back"].isSelected)
        tap(picker.buttons["Front"])
        figure(app, "front", enlarged: true).coordinate(withNormalizedOffset: CGVector(dx: 0.60, dy: 0.23)).tap()
        XCTAssertTrue(app.navigationBars["Chest"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["watch.benchPress"].waitForExistence(timeout: 5))
    }

    func testRecoveryAcrossAllMuscles() throws {
        let app = launch(appearance: "dark", profile: "Male")
        let front = figure(app, "front")
        let back = figure(app, "back")
        // Work through the real controls. A new adjustment must not hide an
        // earlier layer, even on an adjacent muscle or the opposite figure.
        let regions: [(XCUIElement, String, CGFloat, CGFloat, Int)] = [
            (front, "Core", 0.45, 0.36, 50),
            (front, "Chest", 0.40, 0.23, 95),
            (front, "Shoulders", 0.26, 0.21, 30),
            (front, "Biceps", 0.23, 0.30, 80),
            (front, "Quads", 0.38, 0.56, 100),
            (back, "Back", 0.40, 0.27, 90),
            (back, "Triceps", 0.23, 0.29, 65),
            (back, "Glutes", 0.40, 0.47, 100),
            (back, "Hamstrings", 0.39, 0.58, 75),
            (back, "Calves", 0.36, 0.79, 0)
        ]
        var overrides: [String: String] = [:]
        for (side, name, x, y, target) in regions {
            side.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
            XCTAssertTrue(app.navigationBars[name].waitForExistence(timeout: 5), name)
            app.buttons["manualRecoveryToggle"].tap()
            let slider = app.sliders["manualRecoverySlider"]
            XCTAssertTrue(slider.waitForExistence(timeout: 5))
            if target != 50 { slider.adjust(toNormalizedSliderPosition: CGFloat(target) / 100) }
            let value = try XCTUnwrap(slider.value as? String)
            let actual = try XCTUnwrap(Int(value.filter(\.isNumber)))
            // XCUITest drags a physical thumb. Use its displayed, snapped
            // value to verify every saved percentage after reopening the app.
            XCTAssertTrue((0...100).contains(actual) && actual.isMultiple(of: 5), name)
            switch target {
            case 0, 50, 100: XCTAssertEqual(actual, target, name)
            case ..<50: XCTAssertLessThan(actual, 50, name)
            default: XCTAssertGreaterThan(actual, 50, name)
            }
            overrides[name] = "\(actual)%, Manual"
            app.buttons["applyManualRecovery"].tap()
            app.navigationBars[name].buttons["Done"].tap()
        }
        app.terminate()
        app.launch()
        tap(app.buttons["Muscles"])
        for (name, value) in overrides {
            XCTAssertEqual(app.buttons["muscle.\(name)"].value as? String, value, name)
        }
        try assertVioletCore(on: front)
        for (side, name, x, y, _) in regions {
            let pixel = try color(side, x: x, y: y)
            let spread = try XCTUnwrap(pixel.max()) - XCTUnwrap(pixel.min())
            XCTAssertGreaterThan(spread, 30, "Missing color for \(name) at \(x), \(y)")
        }
        photo("Recovery-full")
        tap(app.descendants(matching: .any)["sortMuscles"].firstMatch)
        tap(app.buttons["Lowest first"])
        XCTAssertLessThan(app.buttons["muscle.Calves"].frame.midY, app.buttons["muscle.Core"].frame.midY)
        photo("Recovery-priority")
    }

    func testRecoveryLargerText() throws {
        let app = launch(appearance: "dark", largeText: true)
        XCTAssertLessThan(figure(app, "front").frame.maxX, figure(app, "back").frame.minX)
        photo("Recovery-larger-text")
        try app.performAccessibilityAudit(for: [.hitRegion, .textClipped, .contrast])
        let chest = app.buttons["muscle.Chest"]
        for _ in 0..<3 where !chest.isHittable { app.swipeUp() }
        XCTAssertTrue(chest.isHittable)
        XCTAssertLessThanOrEqual(chest.frame.maxX, app.windows.firstMatch.frame.maxX)
        tap(chest)
        XCTAssertTrue(app.buttons["manualRecoveryToggle"].waitForExistence(timeout: 5))
    }

    func testCoreRecoveryAcrossLayouts() throws {
        let app = launch(appearance: "dark", profile: "Female")
        let window = app.windows.firstMatch
        let front = figure(app, "front")
        front.coordinate(withNormalizedOffset: CGVector(dx: 0.40, dy: 0.36)).tap()
        XCTAssertTrue(app.navigationBars["Core"].waitForExistence(timeout: 6))
        tap(app.buttons["manualRecoveryToggle"])
        tap(app.buttons["applyManualRecovery"])
        tap(app.buttons["Done"])
        tap(app.descendants(matching: .any)["sortMuscles"].firstMatch)
        tap(app.buttons["Lowest first"])
        let row = app.buttons["muscle.Core"]
        XCTAssertTrue(row.waitForExistence(timeout: 6))
        XCTAssertLessThan(row.frame.midY, app.buttons["muscle.Chest"].frame.midY)
        XCTAssertTrue((row.value as? String)?.contains("50%") == true)
        try assertVioletCore(on: front)
        photo("Core-portrait")

        // Check the actual pane positions. Narrow displays can keep the list
        // below the figures in both orientations, including a folded Duo.
        defer { XCUIDevice.shared.orientation = .portrait }
        XCUIDevice.shared.orientation = .landscapeRight
        XCTAssertTrue(window.wait(for: \.showsLandscape, toEqual: true, timeout: 8))
        let back = figure(app, "back")
        if window.frame.width >= 820 {
            XCTAssertLessThan(back.frame.maxX, row.frame.minX)
        } else if window.frame.width < 720 {
            XCTAssertLessThan(back.frame.maxY, row.frame.minY)
        }
        XCTAssertLessThan(row.frame.midY, app.buttons["muscle.Chest"].frame.midY)
        XCTAssertTrue((row.value as? String)?.contains("50%") == true)
        photo("Core-landscape")
        tap(row)
        XCTAssertTrue(app.navigationBars["Core"].waitForExistence(timeout: 6))
        XCUIDevice.shared.orientation = .portrait
        XCTAssertTrue(window.wait(for: \.showsLandscape, toEqual: false, timeout: 8))
        XCTAssertTrue(app.buttons["resetManualRecovery"].waitForExistence(timeout: 6))
        tap(app.buttons["Done"])
        try assertVioletCore(on: figure(app, "front"))
        XCTAssertTrue((row.value as? String)?.contains("50%") == true)
    }
}

extension XCUIElement {
    fileprivate var showsLandscape: Bool { frame.width > frame.height }
}
