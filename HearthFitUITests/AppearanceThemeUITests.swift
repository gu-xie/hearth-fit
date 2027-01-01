import XCTest

/// Per-theme screenshot and persistence tests for Issue #86:
/// - Captures Today, Health, Train (Full Workout), and Settings in both Light and Dark themes.
/// - Verifies the Settings Appearance picker (System / Light / Dark) applies live and persists across relaunch.
@MainActor
final class AppearanceThemeUITests: XCTestCase {
    private func launchApp(
        storeID: String,
        appearanceEnv: String? = nil,
        extraArgs: [String] = []
    ) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = storeID
        if let appearanceEnv {
            app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearanceEnv
        }
        app.launchArguments += [
            "-AppleLanguages", "(en)",
            "-AppleLocale", "en_US",
            "-healthv5-skip-setup",
            "-healthv5-tab", "today",
            "-healthv5-state", "normal",
            "-healthv5-clock", "2026-06-16T08:15",
        ]
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    private func attachScreenshot(_ app: XCUIApplication, name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func openSettings(from app: XCUIApplication) {
        let fullView = app.buttons["today.workout.fullView"]
        if fullView.waitForExistence(timeout: 3) {
            fullView.tap()
        }
        let settingsButton = app.buttons["settings"]
        XCTAssertTrue(settingsButton.waitForExistence(timeout: 5), "Expected Settings button on Train screen")
        settingsButton.tap()
        XCTAssertTrue(app.segmentedControls["appearancePicker"].waitForExistence(timeout: 5))
    }

    func testCaptureScreensPerThemeLightAndDark() {
        for theme in ["light", "dark"] {
            let app = launchApp(storeID: UUID().uuidString, appearanceEnv: theme)

            // 1. Today
            XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 8))
            attachScreenshot(app, name: "theme-\(theme)-today")

            // 2. Health
            let wideTabs = app.otherElements["wideTabs"]
            if wideTabs.exists {
                wideTabs.buttons["Health"].tap()
            } else {
                app.tabBars.buttons["Health"].tap()
            }
            XCTAssertTrue(app.staticTexts["Health"].waitForExistence(timeout: 5))
            attachScreenshot(app, name: "theme-\(theme)-health")

            // 3. Train (Today -> Full Workout view)
            if wideTabs.exists {
                wideTabs.buttons["Today"].tap()
            } else {
                app.tabBars.buttons["Today"].tap()
            }
            let fullView = app.buttons["today.workout.fullView"]
            if fullView.waitForExistence(timeout: 4) {
                fullView.tap()
            }
            XCTAssertTrue(app.buttons["settings"].waitForExistence(timeout: 5))
            attachScreenshot(app, name: "theme-\(theme)-train")

            // 4. Settings
            app.buttons["settings"].tap()
            XCTAssertTrue(app.segmentedControls["appearancePicker"].waitForExistence(timeout: 5))
            attachScreenshot(app, name: "theme-\(theme)-settings")

            app.terminate()
        }
    }

    func testAppearanceSettingPersistsAcrossRelaunch() {
        let storeID = UUID().uuidString

        let firstLaunch = launchApp(storeID: storeID)
        XCTAssertTrue(firstLaunch.staticTexts["today.title"].waitForExistence(timeout: 8))
        openSettings(from: firstLaunch)

        let picker = firstLaunch.segmentedControls["appearancePicker"]
        XCTAssertTrue(picker.buttons["System"].isSelected)

        picker.buttons["Light"].tap()
        XCTAssertTrue(picker.buttons["Light"].isSelected)
        firstLaunch.terminate()

        let relaunched = launchApp(storeID: storeID)
        XCTAssertTrue(relaunched.staticTexts["today.title"].waitForExistence(timeout: 8))
        openSettings(from: relaunched)

        let persistedPicker = relaunched.segmentedControls["appearancePicker"]
        XCTAssertTrue(persistedPicker.buttons["Light"].isSelected)

        persistedPicker.buttons["Dark"].tap()
        XCTAssertTrue(persistedPicker.buttons["Dark"].isSelected)
        relaunched.terminate()

        let thirdLaunch = launchApp(storeID: storeID)
        XCTAssertTrue(thirdLaunch.staticTexts["today.title"].waitForExistence(timeout: 8))
        openSettings(from: thirdLaunch)
        XCTAssertTrue(thirdLaunch.segmentedControls["appearancePicker"].buttons["Dark"].isSelected)
        thirdLaunch.terminate()
    }
}
