import XCTest

@MainActor
final class InterruptionChecks: XCTestCase {
    func testTwentyRestarts() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        for trial in 0..<2 {
            app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
            app.launch()
            app.buttons["setup.Bodyweight"].tap()
            app.buttons["duration"].tap()
            app.buttons["45 min"].tap()
            app.buttons["start"].tap()
            for done in 1...10 {
                let logSet = app.buttons["logSet"]
                XCTAssertTrue(logSet.waitForExistence(timeout: 5))
                logSet.tap()
                app.terminate()
                app.launch()
                let progress = app.staticTexts["sessionProgress"]
                XCTAssertTrue(progress.waitForExistence(timeout: 7))
                XCTAssertEqual(progress.label, "\(done) of 24 sets")
                XCTAssertTrue(app.buttons["skipRest"].exists)
                print("Verified restart \(10 * trial + done) of 20, set count and rest restored")
            }
            app.terminate()
        }
    }
}
