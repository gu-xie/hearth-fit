import UIKit
import XCTest

@MainActor
final class MovementPreviewTests: XCTestCase {
    private func launch(gym: String = "Full gym", appearance: String? = nil, studio: String? = nil) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchEnvironment["HEARTH_TEST_STUDIO"] = studio
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.finishSetup(gym)
        XCTAssertTrue(app.buttons["previewRoutine"].waitForExistence(timeout: 6))
        return app
    }

    private func tap(_ app: XCUIApplication, _ name: String, file: StaticString = #filePath, line: UInt = #line) {
        let button = app.buttons[name]
        XCTAssertTrue(button.exists || button.waitForExistence(timeout: 5), name, file: file, line: line)
        button.tap()
    }

    private func photo(_ name: String, shot: XCUIScreenshot = XCUIScreen.main.screenshot()) {
        let capture = XCTAttachment(screenshot: shot)
        capture.name = name
        capture.lifetime = .keepAlways
        add(capture)
    }

    func testStudioBackdropInBothAppearances() throws {
        // The contrasting test color also detects an opaque background baked into a video.
        for (appearance, studio) in [("light", "gray"), ("dark", "gray"), ("dark", "teal")] {
            let app = launch(appearance: appearance, studio: studio)
            tap(app, "previewRoutine")
            let play = app.buttons["playPreview"]
            XCTAssertTrue(play.waitForExistence(timeout: 6))
            if play.label == "Pause" { play.tap() }
            var firstView: [UInt8]?
            for changeCamera in [false, true] {
                if changeCamera { tap(app, "viewAngle") }
                XCTAssertEqual(play.label, "Play")
                let angle = try XCTUnwrap(app.buttons["viewAngle"].value as? String)
                let shot = XCUIScreen.main.screenshot()
                photo("Studio-\(appearance)-\(angle)-\(studio)", shot: shot)
                XCTAssertFalse(app.staticTexts["This demo is unavailable."].exists)
                let view = try checkStudio(
                    shot.image,
                    above: app.otherElements["previewSeek"].frame,
                    dark: appearance == "dark",
                    target: studio == "teal"
                        ? (130, 182, 177)
                        : (appearance == "dark" ? (32, 45, 64) : (226, 235, 244))
                )
                if let firstView {
                    // A loading thumbnail has the same background but cannot switch angles.
                    let changed = zip(firstView, view).count { abs(Int($0.0) - Int($0.1)) > 24 }
                    XCTAssertGreaterThan(changed, view.count / 20, "Both views show the same pose and camera")
                } else {
                    firstView = view
                }
            }
            app.terminate()
        }
    }

    private func checkStudio(_ screen: UIImage, above seek: CGRect, dark: Bool, target: (Int, Int, Int)) throws -> [UInt8] {
        // The film fills a 6:5 rectangle directly above the scrubber. Check the
        // displayed video, including AVPlayer's color conversion and SwiftUI layers.
        let columns = 60, rows = 50, margin = 2
        let height = seek.width / 1.2
        let film = CGRect(x: seek.minX, y: seek.minY - height, width: seek.width, height: height)
        // Include the page margin to confirm iOS really is in the requested appearance.
        let sample = film.insetBy(dx: -seek.width * CGFloat(margin) / CGFloat(columns), dy: 0)
        let pixels = sample.applying(CGAffineTransform(scaleX: screen.scale, y: screen.scale))
        let frame = try XCTUnwrap(screen.cgImage?.cropping(to: pixels))
        let width = columns + 2 * margin
        var rgba = [UInt8](repeating: 0, count: width * rows * 4)
        try rgba.withUnsafeMutableBytes { buffer in
            let canvas = try XCTUnwrap(CGContext(
                data: buffer.baseAddress, width: width, height: rows, bitsPerComponent: 8, bytesPerRow: width * 4,
                space: try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB)),
                bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
            ))
            canvas.draw(frame, in: CGRect(x: 0, y: 0, width: width, height: rows))
        }
        XCTAssertEqual(rgba[(rows / 2) * width * 4] < 128, dark, "Unexpected page appearance")
        let floor = (0..<(columns * rows)).count { pixel in
            let i = ((pixel / columns) * width + margin + pixel % columns) * 4
            return abs(Int(rgba[i]) - target.0) <= 12 && abs(Int(rgba[i + 1]) - target.1) <= 12
                && abs(Int(rgba[i + 2]) - target.2) <= 12
        }
        XCTAssertGreaterThan(floor, columns * rows / 2, "Expected the configured studio behind the bench press")
        XCTAssertLessThan(floor, columns * rows * 9 / 10, "The figure is missing")
        return rgba
    }

    func testControls() {
        let app = launch()
        photo("Today")
        tap(app, "previewRoutine")
        XCTAssertTrue(app.buttons["playPreview"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
        tap(app, "playPreview")
        XCTAssertEqual(app.buttons["playPreview"].label, "Play")
        photo("Bench")
        tap(app, "viewAngle")
        tap(app, "speedToggle")
        tap(app, "repeatPreview")
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Overhead")
        XCTAssertEqual(app.buttons["speedToggle"].value as? String, "Half speed")
        photo("BenchTop")
        tap(app, "demo.gobletSquat")
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Goblet squat")
        let seek = app.otherElements["previewSeek"]
        XCTAssertTrue(seek.exists)
        let start = seek.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.5))
        let end = seek.coordinate(withNormalizedOffset: CGVector(dx: 0.49, dy: 0.5))
        start.press(forDuration: 0.12, thenDragTo: end)
        Thread.sleep(forTimeInterval: 0.35)
        let progress = (seek.value as? String)?.split(separator: " ").compactMap { Int($0) }.first
        XCTAssertTrue((44...54).contains(progress ?? 0))
        photo("Squat")
        tap(app, "pathToggle")
        XCTAssertEqual(app.buttons["pathToggle"].value as? String, "Off")
        tap(app, "viewAngle")
        tap(app, "playPreview")
        Thread.sleep(forTimeInterval: 1.1)
        photo("Side")
        tap(app, "previousPreview")
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell row")
        Thread.sleep(forTimeInterval: 1.74)
        photo("Row")
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["previewRoutine"].waitForExistence(timeout: 4))
        XCTAssertTrue(app.buttons["exercise.benchPress"].exists)
        XCTAssertTrue(app.buttons["start"].exists)
    }

    func testRoutine() {
        verifyRoutine(
            in: launch(),
            order: [
                "Bench press", "Dumbbell row", "Goblet squat", "Dumbbell shoulder press", "Plank up-down",
            ])
    }

    func testBodyweightRoutine() {
        verifyRoutine(
            in: launch(gym: "Bodyweight"),
            order: [
                "Push-up", "Prone pull-down", "Bodyweight squat", "Pike push-up", "Self-resisted curl", "Plank up-down",
            ])
    }

    private func verifyRoutine(in app: XCUIApplication, order: [String]) {
        tap(app, "previewRoutine")
        let play = app.buttons["playPreview"]
        let title = app.staticTexts["previewTitle"]
        XCTAssertTrue(play.waitForExistence(timeout: 8))
        for lift in order + order.prefix(1) {
            XCTAssertTrue(title.wait(for: \.label, toEqual: lift, timeout: 9), lift)
            XCTAssertEqual(play.label, "Pause")
        }
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["previewRoutine"].waitForExistence(timeout: 4))
    }

    func testExerciseDetailsAutoplayInlineAndRespectPauseOnReturn() {
        let app = launch()
        tap(app, "exercise.benchPress")
        let play = app.buttons["inlinePlay"]
        XCTAssertTrue(play.wait(for: \.label, toEqual: "Pause demo", timeout: 5))
        play.tap()
        XCTAssertTrue(play.wait(for: \.label, toEqual: "Play demo", timeout: 3))
        tap(app, "previewExercise")
        tap(app, "closePreview")
        XCTAssertTrue(play.wait(for: \.label, toEqual: "Play demo", timeout: 5))
    }

    func testLibraryAndDetailsAreReadOnly() {
        let app = launch()
        tap(app, "exercise.dumbbellRow")
        tap(app, "previewExercise")
        XCTAssertTrue(app.buttons["playPreview"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell row")
        XCTAssertEqual(app.buttons["repeatPreview"].value as? String, "On")
        photo("Focused")
        tap(app, "closePreview")
        tap(app, "Close")
        tap(app, "settings")
        tap(app, "Exercise preferences")
        XCTAssertTrue(app.buttons["watch.benchPress"].waitForExistence(timeout: 6))
        photo("ExerciseLibrary")
        tap(app, "watch.benchPress")
        XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["nextPreview"].exists)
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Bench press")
        XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
        tap(app, "restartPreview")
        photo("LibraryPreview")
        tap(app, "closePreview")
        XCTAssertFalse(app.buttons["rate.benchPress.Preferred"].isSelected)
        tap(app, "Done")
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.buttons["start"].label, "Review weights")
    }

    @discardableResult
    private func searchLibrary(_ query: String, in app: XCUIApplication) -> XCUIElement {
        tap(app, "settings")
        tap(app, "Exercise preferences")
        let search = app.searchFields.firstMatch
        // On the folded Duo the toolbar initially shows only a search button.
        if !search.waitForExistence(timeout: 2) { tap(app, "Search") }
        XCTAssertTrue(search.waitForExistence(timeout: 6))
        search.tap()
        search.typeText(query)
        return search
    }

    func testSearchOpensAnOffPlanExerciseAndRetainsTheQuery() {
        let app = launch()
        let search = searchLibrary("wall push up", in: app)
        XCTAssertTrue(app.buttons["watch.wallPushUp"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.buttons["watch.benchPress"].exists)
        tap(app, "watch.wallPushUp")
        XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Wall push-up")
        tap(app, "viewAngle")
        XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["watch.wallPushUp"].waitForExistence(timeout: 6))
        XCTAssertEqual(search.value as? String, "wall push up")
        XCTAssertFalse(app.buttons["rate.wallPushUp.Preferred"].isSelected)
    }

    func testOverheadExtensionKeepsTheLoweredPoseAcrossAngles() {
        let app = launch()
        tap(app, "settings")
        tap(app, "Exercise preferences")
        let demo = app.buttons["watch.tricepsExtension"]
        if !demo.waitForExistence(timeout: 2) || !demo.isHittable { app.swipeUp() }
        tap(app, "watch.tricepsExtension")
        let play = app.buttons["playPreview"]
        XCTAssertTrue(play.waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Overhead triceps extension")
        if play.label == "Pause" { play.tap() }
        let seek = app.otherElements["previewSeek"]
        let middle = seek.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        middle.tap()
        for angle in ["Angled", "Side"] {
            if angle == "Side" { tap(app, "viewAngle") }
            XCTAssertEqual(app.buttons["viewAngle"].value as? String, angle)
            XCTAssertEqual(play.label, "Play")
            let progress = (seek.value as? String)?.split(separator: " ").compactMap { Int($0) }.first
            XCTAssertTrue((47...53).contains(progress ?? 0))
            photo("Triceps" + angle)
        }
        tap(app, "closePreview")
    }

    func testAlternatingCurlCanSeekPastFourSecondsAndSwitchCamera() {
        let app = launch()
        searchLibrary("Cross-body hammer curl", in: app)
        tap(app, "watch.crossBodyCurl")
        let play = app.buttons["playPreview"]
        XCTAssertTrue(play.waitForExistence(timeout: 5))
        if play.label == "Pause" { play.tap() }
        let seek = app.otherElements["previewSeek"]
        func check(_ fraction: Double, _ label: String) {
            seek.coordinate(withNormalizedOffset: CGVector(dx: fraction, dy: 0.5)).tap()
            let value = seek.value as? String ?? ""
            XCTAssertTrue(value.hasPrefix(label), value)
        }
        check(0.20, "Curl · 1/2")
        photo("CurlFirstSide")
        check(0.38, "Lower · 1/2")
        check(0.70, "Curl · 2/2")
        photo("CurlSecondSide")
        check(0.85, "Lower · 2/2")
        let paused = seek.value as? String
        tap(app, "speedToggle")
        tap(app, "viewAngle")
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Angled")
        XCTAssertEqual(play.label, "Play")
        XCTAssertEqual(seek.value as? String, paused)
        photo("CurlReturnOtherAngle")
        tap(app, "closePreview")
    }

    func testClimberLoopsToTheFirstKneeAfterTheSecondReturn() {
        let app = launch()
        searchLibrary("Mountain climber", in: app)
        tap(app, "watch.mountainClimber")
        let play = app.buttons["playPreview"]
        XCTAssertTrue(play.waitForExistence(timeout: 6))
        if play.label == "Pause" { play.tap() }
        tap(app, "speedToggle")
        let seek = app.otherElements["previewSeek"]
        seek.coordinate(withNormalizedOffset: CGVector(dx: 0.67, dy: 0.5)).tap()
        let paused = seek.value as? String
        XCTAssertTrue(paused?.hasPrefix("Drive · 2/2") == true)
        tap(app, "viewAngle")
        XCTAssertEqual(seek.value as? String, paused)
        photo("ClimberSecondDrive")
        play.tap()
        for phase in ["Extend · 2/2", "Drive · 1/2"] {
            let reached = XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "value BEGINSWITH %@", phase), object: seek)
            XCTAssertEqual(XCTWaiter.wait(for: [reached], timeout: 5), .completed, phase)
        }
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Mountain climber")
        XCTAssertEqual(app.buttons["speedToggle"].value as? String, "Half speed")
        tap(app, "closePreview")
    }

    func testPreviewDuringRestPreservesAdjustmentAndSetCount() {
        let app = launch()
        tap(app, "start")
        tap(app, "reviewWeights")
        tap(app, "start")
        tap(app, "logSet")
        XCTAssertTrue(app.buttons["skipRest"].waitForExistence(timeout: 6))
        tap(app, "increase.weight")
        let adjusted = app.buttons["logSet"].value as? String
        let progress = app.staticTexts["sessionProgress"].label
        photo("Logging")
        tap(app, "previewActive")
        XCTAssertTrue(app.staticTexts["previewRest"].waitForExistence(timeout: 6))
        XCTAssertFalse(app.staticTexts["previewPlanRest"].exists)
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Bench press")
        XCTAssertEqual(app.buttons["repeatPreview"].value as? String, "On")
        let before = app.staticTexts["previewRest"].label
        tap(app, "viewAngle")
        photo("DuringRest")
        let tick = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label != %@", before), object: app.staticTexts["previewRest"])
        XCTAssertEqual(XCTWaiter.wait(for: [tick], timeout: 4), .completed)
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["logSet"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["logSet"].value as? String, adjusted)
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, progress)
        XCTAssertTrue(app.buttons["skipRest"].exists)
    }

    func testPreviewBeforeSwappingAndAfterReplacement() {
        let app = launch()
        tap(app, "exercise.benchPress")
        XCTAssertTrue(app.buttons["previewExercise"].waitForExistence(timeout: 5))
        tap(app, "swapExercise")
        tap(app, "watch.floorPress")
        XCTAssertTrue(app.buttons["playPreview"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell floor press")
        XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["replace.floorPress"].waitForExistence(timeout: 5))
        photo("Replacement")
        tap(app, "replace.floorPress")
        XCTAssertTrue(app.buttons["exercise.floorPress"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["exercise.benchPress"].exists)
        tap(app, "previewRoutine")
        XCTAssertTrue(app.buttons["playPreview"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell floor press")
        XCTAssertEqual(app.staticTexts["previewSets"].label, "3 × 10 reps")
        XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
        photo("Replaced")
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["exercise.floorPress"].waitForExistence(timeout: 5))
    }

    func testPreviewFromMusclesAndWeightReview() {
        let app = launch()
        tap(app, "Muscles")
        tap(app, "muscle.Chest")
        tap(app, "watch.benchPress")
        XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Bench press")
        tap(app, "closePreview")
        tap(app, "Done")
        tap(app, "Today")
        tap(app, "start")
        tap(app, "watch.benchPress")
        XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Bench press")
        tap(app, "closePreview")
        tap(app, "Cancel")
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["start"].label, "Review weights")
    }

    func testLoggedMovementsCanBeReviewedWithoutChangingHistory() {
        let app = launch(gym: "Bodyweight")
        tap(app, "start")
        tap(app, "logSet")
        tap(app, "end")
        tap(app, "Save logged sets")
        tap(app, "dismissWorkoutSummary")
        func watchPushUp() {
            tap(app, "watch.pushUp")
            XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 5))
            XCTAssertEqual(app.staticTexts["previewTitle"].label, "Push-up")
            XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
            tap(app, "closePreview")
        }
        tap(app, "Muscles")
        tap(app, "muscle.Chest")
        watchPushUp()
        tap(app, "Done")
        tap(app, "Week")
        let day = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'day.' AND value CONTAINS 'Push 1'"))
            .firstMatch
        XCTAssertTrue(day.waitForExistence(timeout: 6))
        day.tap()
        watchPushUp()
        XCTAssertTrue(app.staticTexts["1 of 36 sets"].exists)
        tap(app, "Journal")
        tap(app, "history.0")
        watchPushUp()
        tap(app, "useAgain")
        tap(app, "previewRoutine")
        XCTAssertTrue(app.buttons["restartPreview"].waitForExistence(timeout: 6))
        XCTAssertEqual(app.staticTexts["previewSets"].label, "3 × 10 reps")
        XCTAssertFalse(app.buttons["nextPreview"].exists)
        tap(app, "closePreview")
        XCTAssertTrue(app.buttons["start"].waitForExistence(timeout: 6))
    }

    func testPausedRepSurvivesBackgroundAndCameraChange() {
        let app = launch()
        tap(app, "previewRoutine")
        tap(app, "playPreview")
        let seek = app.otherElements["previewSeek"]
        let position = seek.value as? String
        XCTAssertNotNil(position)
        XCUIDevice.shared.press(.home)
        app.activate()
        XCTAssertTrue(app.buttons["viewAngle"].wait(for: \.isHittable, toEqual: true, timeout: 8))
        tap(app, "viewAngle")
        XCTAssertEqual(app.buttons["playPreview"].label, "Play")
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Overhead")
        XCTAssertEqual(seek.value as? String, position)
        tap(app, "closePreview")
    }

    func testRepeatRewindsTheSameLiftAtHalfSpeed() {
        let app = launch()
        tap(app, "previewRoutine")
        tap(app, "playPreview")
        tap(app, "demo.dumbbellRow")
        tap(app, "repeatPreview")
        tap(app, "speedToggle")
        let seek = app.otherElements["previewSeek"]
        seek.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: 0.5)).tap()
        XCTAssertTrue((seek.value as? String)?.hasPrefix("Lower,") == true)
        tap(app, "playPreview")
        let rewound = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "value BEGINSWITH 'Pull,'"), object: seek)
        XCTAssertEqual(XCTWaiter.wait(for: [rewound], timeout: 6), .completed)
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell row")
        XCTAssertEqual(app.buttons["speedToggle"].value as? String, "Half speed")
        XCTAssertEqual(app.buttons["playPreview"].label, "Pause")
        tap(app, "closePreview")
    }

    func testLongRoutineScrollsToTheSelectedLiftAndWraps() {
        let app = launch()
        tap(app, "duration")
        tap(app, "45 min")
        tap(app, "previewRoutine")
        tap(app, "playPreview")
        XCTAssertTrue(app.staticTexts["45 min · 8 lifts · 24 work sets"].exists)
        tap(app, "previousPreview")
        let last = app.buttons["demo.plankUpDown"]
        XCTAssertTrue(last.wait(for: \.isHittable, toEqual: true, timeout: 5))
        XCTAssertTrue(last.isSelected)
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Plank up-down")
        XCTAssertEqual(app.buttons["playPreview"].label, "Play")
        photo("LastOfEight")
        tap(app, "nextPreview")
        let first = app.buttons["demo.benchPress"]
        XCTAssertTrue(first.wait(for: \.isHittable, toEqual: true, timeout: 5))
        XCTAssertTrue(first.isSelected)
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Bench press")
        tap(app, "closePreview")
        tap(app, "sessionMode")
        tap(app, "Light day")
        tap(app, "previewRoutine")
        XCTAssertTrue(app.staticTexts["previewSets"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewSets"].label, "2 × 6 reps")
        tap(app, "closePreview")
    }

    #if compiler(>=6.4) && targetEnvironment(simulator)
        func testDuoKeepsTheSelectedAngleAndPositionWhenOpened() throws {
            guard let hinge = XCUIDevice.shared.hinge else { throw XCTSkip("Requires iPhone Duo") }
            let original = hinge.angle
            defer { hinge.angle = original }
            hinge.angle = 0
            let app = launch()
            tap(app, "previewRoutine")
            tap(app, "playPreview")
            tap(app, "viewAngle")
            let position = app.otherElements["previewSeek"].value as? String
            XCTAssertNotNil(position)
            for (angle, name) in [(CGFloat.pi, "OpenPreview"), (0, "ClosedPreview")] {
                hinge.angle = angle
                XCTAssertTrue(app.windows.firstMatch.wait(for: \.previewWide, toEqual: angle == .pi, timeout: 8))
                XCTAssertTrue(app.buttons["playPreview"].wait(for: \.isHittable, toEqual: true, timeout: 6))
                XCTAssertEqual(app.buttons["playPreview"].label, "Play")
                XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Overhead")
                XCTAssertEqual(app.otherElements["previewSeek"].value as? String, position)
                // The filmstrip cell also includes a progress stripe and padding.
                let thumbnail = app.buttons["demo.benchPress"].frame
                XCTAssertGreaterThan(thumbnail.width, 0)
                XCTAssertEqual(thumbnail.height, thumbnail.width / 1.2 + 9, accuracy: 3)
                photo(name)
            }
            tap(app, "closePreview")
        }
    #endif

    func testLandscapeAndReturnToPortrait() {
        let app = launch()
        tap(app, "previewRoutine")
        XCTAssertTrue(app.buttons["playPreview"].waitForExistence(timeout: 6))
        tap(app, "playPreview")
        defer { XCUIDevice.shared.orientation = .portrait }
        XCUIDevice.shared.orientation = .landscapeRight
        XCTAssertTrue(app.buttons["nextPreview"].wait(for: \.isHittable, toEqual: true, timeout: 5))
        tap(app, "nextPreview")
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Dumbbell row")
        photo("Landscape")
        XCUIDevice.shared.orientation = .portrait
        XCTAssertTrue(app.buttons["viewAngle"].wait(for: \.isHittable, toEqual: true, timeout: 5))
        XCTAssertEqual(app.buttons["playPreview"].label, "Play")
        tap(app, "closePreview")
    }

    func testInlinePlaybackControlsAndUndoAcrossLifts() {
        let app = launch(gym: "Bodyweight")
        tap(app, "start")
        let pushUp = app.descendants(matching: .any)["inlineGuide.pushUp"].firstMatch
        let pronePull = app.descendants(matching: .any)["inlineGuide.pronePull"].firstMatch
        XCTAssertTrue(pushUp.waitForExistence(timeout: 6))
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        let play = app.buttons["inlinePlay"]
        let speed = app.buttons["inlineSpeed"]
        let angle = app.buttons["inlineAngle"]
        XCTAssertTrue(play.waitForExistence(timeout: 5))
        XCTAssertEqual(play.label, "Pause demo")
        play.tap()
        XCTAssertEqual(play.label, "Play demo")
        speed.tap()
        XCTAssertEqual(speed.value as? String, "Half speed")
        XCTAssertEqual(angle.value as? String, "Side")
        angle.tap()
        XCTAssertEqual(angle.value as? String, "Front")
        photo("InlinePaused")
        for _ in 0..<3 {
            XCTAssertTrue(app.buttons["logSet"].isHittable)
            app.buttons["logSet"].tap()
        }
        XCTAssertTrue(pronePull.waitForExistence(timeout: 5))
        XCTAssertFalse(pushUp.exists)
        XCTAssertEqual(play.label, "Play demo")
        XCTAssertEqual(speed.value as? String, "Half speed")
        XCTAssertEqual(angle.value as? String, "Overhead")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        photo("InlineNextLift")
        tap(app, "Undo last set")
        XCTAssertTrue(pushUp.waitForExistence(timeout: 5))
        XCTAssertFalse(pronePull.exists)
        XCTAssertEqual(app.staticTexts["sessionProgress"].label, "2 of 18 sets")
        XCTAssertEqual(play.label, "Play demo")
        XCTAssertEqual(speed.value as? String, "Half speed")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
    }

    func testInlineExpandPreservesPlaybackStateAndSyncsBack() {
        let app = launch(gym: "Bodyweight")
        tap(app, "start")
        let play = app.buttons["inlinePlay"]
        let speed = app.buttons["inlineSpeed"]
        let angle = app.buttons["inlineAngle"]
        XCTAssertTrue(play.waitForExistence(timeout: 6))
        Thread.sleep(forTimeInterval: 0.9)
        play.tap()
        XCTAssertEqual(play.label, "Play demo")
        speed.tap()
        XCTAssertEqual(speed.value as? String, "Half speed")
        XCTAssertEqual(angle.value as? String, "Side")
        angle.tap()
        XCTAssertEqual(angle.value as? String, "Front")
        tap(app, "previewActive")
        XCTAssertTrue(app.staticTexts["previewTitle"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["previewTitle"].label, "Push-up")
        XCTAssertEqual(app.buttons["playPreview"].label, "Play")
        XCTAssertEqual(app.buttons["speedToggle"].value as? String, "Half speed")
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Front")
        let seek = app.otherElements["previewSeek"]
        XCTAssertTrue(seek.waitForExistence(timeout: 5))
        func percent() -> Int {
            (seek.value as? String)?.split(separator: " ").compactMap { Int($0) }.first ?? -1
        }
        let initialPercent = percent()
        XCTAssertGreaterThan(initialPercent, 0, "Expected nonzero inline position after playback: \(seek.value ?? "nil")")
        seek.coordinate(withNormalizedOffset: CGVector(dx: 0.65, dy: 0.5)).tap()
        Thread.sleep(forTimeInterval: 0.35)
        let scrubbedPercent = percent()
        XCTAssertTrue((58...72).contains(scrubbedPercent), "Unexpected scrubbed percent: \(scrubbedPercent)")
        app.buttons["speedToggle"].tap()
        XCTAssertEqual(app.buttons["speedToggle"].value as? String, "Normal speed")
        app.buttons["viewAngle"].tap()
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Side")
        tap(app, "closePreview")
        XCTAssertTrue(play.waitForExistence(timeout: 5))
        XCTAssertEqual(play.label, "Play demo")
        XCTAssertEqual(speed.value as? String, "Normal speed")
        XCTAssertEqual(angle.value as? String, "Side")
        XCTAssertTrue(app.buttons["logSet"].isHittable)
        tap(app, "previewActive")
        XCTAssertTrue(seek.waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["playPreview"].label, "Play")
        XCTAssertEqual(app.buttons["speedToggle"].value as? String, "Normal speed")
        XCTAssertEqual(app.buttons["viewAngle"].value as? String, "Side")
        let roundTripPercent = percent()
        XCTAssertLessThanOrEqual(abs(roundTripPercent - scrubbedPercent), 3,
                                 "Expected scrubbed \(scrubbedPercent)% to round-trip, got \(roundTripPercent)%")
        tap(app, "closePreview")
    }
}

private extension XCUIElement {
    var previewWide: Bool { frame.width >= 720 }
}
