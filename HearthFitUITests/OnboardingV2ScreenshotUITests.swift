import UIKit
import XCTest

/// Key-state dark & light theme UI and screenshot verification for Onboarding v2 (#84).
@MainActor
final class OnboardingV2ScreenshotUITests: XCTestCase {
    private func launchFresh(
        appearance: String,
        storeID: String = UUID().uuidString,
        extraArgs: [String] = []
    ) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = storeID
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = appearance
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    private func scrollTo(_ element: XCUIElement, in app: XCUIApplication, maxSwipes: Int = 8) {
        for _ in 0..<maxSwipes where !element.exists || !element.isHittable {
            app.swipeUp()
        }
        XCTAssertTrue(element.isHittable, "Could not reach \(element.identifier) by scrolling vertically")
    }

    private func checkWidth(_ elements: [XCUIElement], in app: XCUIApplication) {
        for element in elements {
            XCTAssertGreaterThanOrEqual(element.frame.minX, app.windows.firstMatch.frame.minX - 1)
            XCTAssertLessThanOrEqual(element.frame.maxX, app.windows.firstMatch.frame.maxX + 1)
        }
    }

    private func attachScreenshot(_ app: XCUIApplication, named name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testOnboardingChoiceAndOfflineFlowInDarkAndLightThemes() {
        #if compiler(>=6.4) && targetEnvironment(simulator)
        let hinge = XCUIDevice.shared.hinge
        let original = hinge?.angle
        defer { if let original { hinge?.angle = original } }
        #endif
        for appearance in ["dark", "light"] {
            #if compiler(>=6.4) && targetEnvironment(simulator)
            hinge?.angle = 0
            #endif
            let storeID = UUID().uuidString
            let app = launchFresh(appearance: appearance, storeID: storeID)

            // Screen 1: Full-screen root choice with two strictly equal-sized buttons, zero modals
            let headline = app.staticTexts["onboarding.choice.headline"]
            let preview = app.descendants(matching: .any)["onboarding.choice.dayRailPreview"]
            let googleButton = app.buttons["onboarding.choice.google"]
            let offlineButton = app.buttons["onboarding.choice.offline"]
            XCTAssertTrue(headline.waitForExistence(timeout: 8))
            XCTAssertTrue(preview.exists)
            XCTAssertTrue(googleButton.waitForExistence(timeout: 4))
            XCTAssertTrue(offlineButton.waitForExistence(timeout: 4))
            XCTAssertFalse(app.sheets.firstMatch.exists)
            XCTAssertFalse(app.alerts.firstMatch.exists)

            // Verify equal-weight geometry (matching width and height) and no horizontal overflow
            XCTAssertEqual(googleButton.frame.width, offlineButton.frame.width, accuracy: 2.0)
            XCTAssertEqual(googleButton.frame.height, offlineButton.frame.height, accuracy: 2.0)
            checkWidth([headline, preview, googleButton, offlineButton], in: app)
            XCTAssertTrue(googleButton.isHittable && offlineButton.isHittable)
            XCTAssertLessThanOrEqual(offlineButton.frame.maxY, app.windows.firstMatch.frame.maxY)
            XCTAssertLessThanOrEqual(preview.frame.maxY, app.windows.firstMatch.frame.maxY)
            if app.windows.firstMatch.frame.width < 720 {
                XCTAssertEqual(googleButton.frame.minY - preview.frame.maxY, 24, accuracy: 1)
            } else {
                XCTAssertLessThan(preview.frame.maxX, googleButton.frame.minX)
            }
            attachScreenshot(app, named: "onboarding-01-choice-\(appearance)")

            #if compiler(>=6.4) && targetEnvironment(simulator)
            if let hinge {
                hinge.angle = .pi
                XCTAssertTrue(app.windows.firstMatch.wait(for: \.isWideOnboarding, toEqual: true, timeout: 8))
                XCTAssertTrue(googleButton.isHittable && offlineButton.isHittable)
                XCTAssertLessThan(preview.frame.maxX, googleButton.frame.minX)
                XCTAssertLessThanOrEqual(preview.frame.maxY, app.windows.firstMatch.frame.maxY)
                XCTAssertEqual(googleButton.frame.width, offlineButton.frame.width, accuracy: 0.5)
                XCTAssertEqual(googleButton.frame.height, offlineButton.frame.height, accuracy: 0.5)
                attachScreenshot(app, named: "onboarding-wide-choice-\(appearance)")
            }
            #endif

            // Tap Use offline -> Screen 2 of 2 (Health Permissions)
            offlineButton.tap()
            let healthHeadline = app.staticTexts["onboarding.health.headline"]
            XCTAssertTrue(healthHeadline.waitForExistence(timeout: 5))
            XCTAssertEqual(app.staticTexts["onboarding.stepPill"].label, "Step 2 of 2 · Skippable")
            attachScreenshot(app, named: "onboarding-02-health-offline-\(appearance)")

            #if compiler(>=6.4) && targetEnvironment(simulator)
            if let hinge {
                hinge.angle = 0
                XCTAssertTrue(app.windows.firstMatch.wait(for: \.isWideOnboarding, toEqual: false, timeout: 8))
                XCTAssertTrue(healthHeadline.waitForExistence(timeout: 5))
            }
            #endif

            // Skip Health -> Today entry point with zero modals
            let notNow = app.buttons["onboarding.health.notNow"]
            XCTAssertTrue(notNow.waitForExistence(timeout: 4))
            notNow.tap()

            let todayTitle = app.staticTexts["today.title"]
            if !todayTitle.waitForExistence(timeout: 8) {
                attachScreenshot(app, named: "onboarding-after-skip-\(appearance)")
                XCTFail("Today did not open after skipping Health")
            }
            for tabName in ["Today", "Week", "Muscles", "Journal", "Health"] {
                XCTAssertTrue(app.buttons[tabName].exists, "Expected \(tabName) tab after onboarding")
            }
            XCTAssertFalse(app.sheets.firstMatch.exists)
            XCTAssertFalse(app.alerts.firstMatch.exists)
            attachScreenshot(app, named: "onboarding-03-today-offline-\(appearance)")

            app.terminate()
        }
    }

    func testResumedGooglePathCanSkipVaultAndHealthAndLandOnToday() {
        // Resume after the external sign-in callback using an isolated defaults domain.
        let app = launchFresh(appearance: "light", extraArgs: [
            "-hearthfit.onboarding_v2.chosen_path", "google",
            "-hearthfit.onboarding_v2.step", "vaultConnection"
        ])
        let proceed = app.buttons["onboarding.vault.continue"]
        XCTAssertTrue(proceed.waitForExistence(timeout: 8))
        XCTAssertTrue(proceed.isEnabled)
        proceed.tap()
        let skip = app.buttons["onboarding.health.notNow"]
        XCTAssertTrue(skip.waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["onboarding.stepPill"].label, "Step 3 of 3 · Skippable")
        skip.tap()
        XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 8))
        XCTAssertFalse(app.alerts.firstMatch.exists)
        app.terminate()
    }

    func testOnboardingChoiceAtAX3DarkAndLightScrollsVerticallyWithNoHorizontalOverflow() {
        for appearance in ["dark", "light"] {
            let app = launchFresh(
                appearance: appearance,
                extraArgs: ["-UIPreferredContentSizeCategoryName", UIContentSizeCategory.accessibilityExtraLarge.rawValue]
            )

            let headline = app.staticTexts["onboarding.choice.headline"]
            XCTAssertTrue(headline.waitForExistence(timeout: 8))
            let preview = app.descendants(matching: .any)["onboarding.choice.dayRailPreview"]
            XCTAssertGreaterThan(headline.frame.height, 130)
            XCTAssertGreaterThan(preview.frame.height, 450)
            checkWidth([headline, preview], in: app)
            attachScreenshot(app, named: "onboarding-ax3-choice-top-\(appearance)")

            // Scroll vertically to reach both equal-weight choice buttons and Privacy/Terms footer
            let googleButton = app.buttons["onboarding.choice.google"]
            let offlineButton = app.buttons["onboarding.choice.offline"]
            let privacyButton = app.buttons["onboarding.choice.privacy"]
            XCTAssertFalse(privacyButton.isHittable)
            scrollTo(googleButton, in: app)
            XCTAssertEqual(googleButton.frame.minY - preview.frame.maxY, 20, accuracy: 1)
            scrollTo(offlineButton, in: app)
            XCTAssertTrue(googleButton.exists)
            XCTAssertTrue(offlineButton.waitForExistence(timeout: 4))
            XCTAssertEqual(googleButton.frame.width, offlineButton.frame.width, accuracy: 2.0)
            XCTAssertEqual(googleButton.frame.height, offlineButton.frame.height, accuracy: 2.0)
            XCTAssertLessThanOrEqual(googleButton.frame.maxX, app.windows.firstMatch.frame.maxX + 1.0)
            XCTAssertLessThanOrEqual(offlineButton.frame.maxX, app.windows.firstMatch.frame.maxX + 1.0)

            scrollTo(privacyButton, in: app, maxSwipes: 4)
            let terms = app.buttons["onboarding.choice.terms"]
            XCTAssertTrue(terms.isHittable)
            checkWidth([googleButton, offlineButton, privacyButton, terms], in: app)
            attachScreenshot(app, named: "onboarding-ax3-choice-bottom-\(appearance)")

            app.terminate()
        }
    }
}

private extension XCUIElement {
    var isWideOnboarding: Bool { frame.width >= 720 }
}
