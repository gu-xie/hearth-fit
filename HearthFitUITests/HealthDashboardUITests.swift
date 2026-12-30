import XCTest

@MainActor
final class HealthDashboardUITests: XCTestCase {
    func testFiveTabsAndEmptyHealth() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.finishSetup("Full gym")
        for name in ["Week", "Muscles", "Journal", "Health", "Today"] {
            let tab = app.buttons[name].firstMatch
            XCTAssertTrue(tab.waitForExistence(timeout: 5))
            XCTAssertTrue(tab.isHittable)
            tab.tap()
            if name == "Health" {
                XCTAssertTrue(app.staticTexts["No health data yet"].waitForExistence(timeout: 5))
            }
        }
        XCTAssertTrue(app.buttons["settings"].waitForExistence(timeout: 5))
    }
}
