import XCTest

@MainActor
final class AccountSignInUITests: XCTestCase {
    private func launchApp(extraArgs: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = "dark"
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launchArguments += extraArgs
        app.launch()
        return app
    }

    /// Paired and offline installs remain usable without a sign-in prompt.
    func testNoLaunchModalAndAccountConnectionScreensOnPhoneAndDuo() {
        // An existing offline user intentionally has no Health sign-in actions.
        let app = launchApp(extraArgs: [
            "-healthv5-skip-setup", "-hearthfit.onboarding_v2.completed", "YES",
            "-hearthfit.onboarding_v2.chosen_path", "google"
        ])
        let wide = app.isWideWindow

        // 1. Calm launch: lands directly on Today with ZERO sign-in modal.
        XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 8))
        XCTAssertEqual(app.otherElements["duo.today.split"].exists, wide)
        XCTAssertFalse(app.buttons["account.sheet.done"].exists, "Must never present a sign-in modal at launch")

        // 2. Unpaired Today banner shows inline Sign in with Google only.
        let todaySignIn = app.buttons["today.banner.signInWithGoogle"]
        let todayManual = app.buttons["today.banner.manualPair"]
        XCTAssertTrue(todaySignIn.waitForExistence(timeout: 5))
        XCTAssertFalse(todayManual.exists)

        // 3. Unpaired Health screen shows inline Sign in with Google only.
        let healthTab = app.buttons["Health"].firstMatch
        XCTAssertTrue(healthTab.waitForExistence(timeout: 5))
        healthTab.tap()

        let healthSignIn = app.buttons["healthv5.unpaired.signInWithGoogle"]
        let healthManual = app.buttons["healthv5.unpaired.manualPair"]
        XCTAssertTrue(healthSignIn.waitForExistence(timeout: 5))
        XCTAssertFalse(healthManual.exists)

        // 4. Settings exposes Account & Mac Vault + Sign in with Google.
        let todayTab = app.buttons["Today"].firstMatch
        todayTab.tap()
        openAccountSettings(app)
        XCTAssertTrue(app.buttons["account.signInWithGoogle"].waitForExistence(timeout: 5))
        assertNoPairingFields(app)
    }

    private func openAccountSettings(_ app: XCUIApplication) {
        let fullView = app.buttons["today.workout.fullView"]
        XCTAssertTrue(fullView.waitForExistence(timeout: 5))
        fullView.tap()

        let settingsButton = app.buttons["settings"]
        XCTAssertTrue(settingsButton.waitForExistence(timeout: 5))
        settingsButton.tap()

        XCTAssertTrue(app.buttons["settingsMethod"].waitForExistence(timeout: 5))
        let accountLink = app.buttons["settingsAccountVault"]
        let signIn = app.buttons["settingsSignInWithGoogle"]
        let table = app.collectionViews.firstMatch
        // The shorter window can materialize the first row before the next one.
        for _ in 0..<4 where !accountLink.exists || !accountLink.isHittable || !signIn.exists {
            let start = table.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.75))
            let end = table.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.42))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTAssertTrue(accountLink.waitForExistence(timeout: 5))
        XCTAssertTrue(signIn.exists)
        accountLink.tap()
    }

    private func assertNoPairingFields(_ app: XCUIApplication) {
        XCTAssertFalse(app.buttons["account.manualPairingToggle"].exists)
        XCTAssertFalse(app.buttons["onboarding.vault.manualPair"].exists)
        XCTAssertFalse(app.staticTexts["onboarding.vault.matchCode"].exists)
        XCTAssertFalse(app.staticTexts["account.matchCode"].exists)
        XCTAssertEqual(app.textFields.count, 0)
    }

    private func stagingApp(returning: Bool = false) throws -> XCUIApplication {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["HEARTH_STAGING_AUTOLINK"] == "1",
                          "Run with the isolated staging QA helper")
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_ACCOUNT_URL"] = "https://staging-app.hearthfit.app"
        app.launchEnvironment["HEARTH_STAGING_AUTOLINK"] = "1"
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        if returning { app.launchArguments.append("-healthv5-skip-setup") }
        app.launch()
        return app
    }

    private func returningPhoneSignIn() throws -> XCUIApplication {
        let app = try stagingApp(returning: true)
        XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 10))
        openAccountSettings(app)
        assertNoPairingFields(app)
        let google = app.buttons["account.signInWithGoogle"]
        XCTAssertTrue(google.waitForExistence(timeout: 5))
        google.tap()
        return app
    }

    /// O1 A. Vault first, then the fresh phone. The second launch must sync
    /// through the saved Keychain identity without another Google action.
    func testStagingAutoLinkAndPreviouslyPairedSync() throws {
        let app = try stagingApp()
        let google = app.buttons["onboarding.choice.google"]
        XCTAssertTrue(google.waitForExistence(timeout: 10))
        assertNoPairingFields(app)
        google.tap()
        XCTAssertTrue(app.staticTexts["qa.autolink.synced"].waitForExistence(timeout: 60))
        assertNoPairingFields(app)
        let skip = app.buttons["onboarding.health.notNow"]
        XCTAssertTrue(skip.waitForExistence(timeout: 5))
        skip.tap()
        XCTAssertTrue(app.staticTexts["today.title"].waitForExistence(timeout: 10))
        app.terminate()
        app.launchEnvironment["HEARTH_STAGING_UPGRADE"] = "1"
        app.launch()
        XCTAssertTrue(app.staticTexts["qa.autolink.synced"].waitForExistence(timeout: 60))
        XCTAssertFalse(app.buttons["onboarding.choice.google"].exists)
        assertNoPairingFields(app)
    }

    /// O1 B. The phone has a local gym before it signs in. Start the Mac only
    /// after the phone observes the absence of a vault. No manual retry.
    func testStagingOfflineBeforeVault() async throws {
        let app = try returningPhoneSignIn()
        XCTAssertTrue(app.descendants(matching: .any)["account.noVaultLinked"].waitForExistence(timeout: 25))
        assertNoPairingFields(app)
        var request = URLRequest(url: URL(string: "http://127.0.0.1:8766/register-vault")!)
        request.httpMethod = "POST"
        let (_, response) = try await URLSession.shared.data(for: request)
        XCTAssertTrue((200..<300).contains((response as? HTTPURLResponse)?.statusCode ?? 0))
        let result = app.staticTexts["qa.autolink.synced"].firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 60))
        XCTAssertEqual(result.label, "Merged")
    }

    /// O1 C/E. Returning installation with training data, existing Mac, Google only.
    func testStagingReturningOfflineAfterVault() throws {
        let app = try returningPhoneSignIn()
        let result = app.staticTexts["qa.autolink.synced"].firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 60))
        XCTAssertEqual(result.label, "Merged")
        assertNoPairingFields(app)
    }
}
