import XCTest

/// Key-state dark & light theme UI and screenshot verification for Onboarding v2 (#84).
@MainActor
final class OnboardingV2ScreenshotUITests: XCTestCase {
    private func launchFresh(appearance: String, storeID: String = UUID().uuidString) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = storeID
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        return app
    }

    private func attachScreenshot(_ app: XCUIApplication, named name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testOnboardingChoiceAndOfflineFlowInDarkAndLightThemes() {
        for appearance in ["dark", "light"] {
            let storeID = UUID().uuidString
            let app = launchFresh(appearance: appearance, storeID: storeID)

            // Screen 1: Full-screen root choice with two strictly equal-sized buttons, zero modals
            let googleButton = app.buttons["onboarding.choice.google"]
            let offlineButton = app.buttons["onboarding.choice.offline"]
            XCTAssertTrue(googleButton.waitForExistence(timeout: 8))
            XCTAssertTrue(offlineButton.waitForExistence(timeout: 4))
            XCTAssertFalse(app.sheets.firstMatch.exists)
            XCTAssertFalse(app.alerts.firstMatch.exists)

            // Verify equal-weight geometry (matching width and height)
            XCTAssertEqual(googleButton.frame.width, offlineButton.frame.width, accuracy: 2.0)
            XCTAssertEqual(googleButton.frame.height, offlineButton.frame.height, accuracy: 2.0)
            attachScreenshot(app, named: "onboarding-01-choice-\(appearance)")

            // Tap Use offline -> Screen 2 of 2 (Health Permissions)
            offlineButton.tap()
            let healthHeadline = app.staticTexts["onboarding.health.headline"]
            XCTAssertTrue(healthHeadline.waitForExistence(timeout: 5))
            XCTAssertEqual(app.staticTexts["onboarding.stepPill"].label, "Step 2 of 2 · Skippable")
            attachScreenshot(app, named: "onboarding-02-health-offline-\(appearance)")

            // Skip Health -> Today Day 1 with 0 vault/Google prompts
            let notNow = app.buttons["onboarding.health.notNow"]
            XCTAssertTrue(notNow.waitForExistence(timeout: 4))
            notNow.tap()

            let todayTitle = app.staticTexts["today.title"]
            XCTAssertTrue(todayTitle.waitForExistence(timeout: 8))
            XCTAssertFalse(app.otherElements["today.banner.empty"].exists)
            XCTAssertFalse(app.buttons["today.banner.signInWithGoogle"].exists)
            attachScreenshot(app, named: "onboarding-03-today-offline-\(appearance)")

            app.terminate()
        }
    }
}
