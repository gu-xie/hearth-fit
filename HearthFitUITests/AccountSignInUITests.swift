import XCTest

@MainActor
final class AccountSignInUITests: XCTestCase {
    private func launchApp(extraArgs: [String] = [], theme: String = "dark", devices: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchEnvironment["HEARTH_UI_TEST_STORE"] = UUID().uuidString
        app.launchEnvironment["HEARTH_TEST_APPEARANCE"] = theme
        if devices { app.launchEnvironment["HEARTH_TEST_DEVICES"] = "1" }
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

    func testRevokeSameModelDevices() {
        for theme in ["light", "dark"] {
            let app = launchApp(extraArgs: ["-healthv5-skip-setup"], theme: theme, devices: true)
            let window = app.windows.firstMatch
            let layout = app.isWideWindow ? "wide" : "compact"
            if ProcessInfo.processInfo.environment["HEARTH_EXPECT_LAYOUT"] != nil {
                let expected = layout == "wide" ? CGSize(width: 951, height: 669) : CGSize(width: 466, height: 678)
                XCTAssertEqual(window.frame.size, expected)
            }
            let prefix = "\(layout)-\(theme)"
            func capture(_ step: String) {
                let name = "\(prefix)-\(step)"
                XCTContext.runActivity(named: name) { activity in
                    let attachment = XCTAttachment(screenshot: window.screenshot())
                    attachment.name = name
                    attachment.lifetime = .keepAlways
                    activity.add(attachment)
                    // Allow the bound driver to capture LCD-1 on runtimes where
                    // XCTest screenshots come from the inactive cover display.
                    if ProcessInfo.processInfo.environment["HEARTH_DUO_CAPTURE"] == "1" {
                        Thread.sleep(forTimeInterval: 4)
                    }
                }
            }

            openAccountSettings(app, signedIn: true) { link in
                XCTAssertTrue(link.label.contains("long.account.for.duplicate.phone.testing@example.com"), link.label)
                XCTAssertTrue(link.label.contains("Staging Vault"), link.label)
                XCTAssertGreaterThan(link.frame.height, 60, "The two summary lines need room below the title")
                XCTAssertTrue(window.frame.contains(link.frame), "Scroll the full account summary into view")
                capture("settings")
            }
            let first = app.buttons["account.revokeDevice.peer-A123"]
            let second = app.buttons["account.revokeDevice.peer-B456"]
            let current = app.buttons["account.revokeDevice.local-0000"]
            let table = app.collectionViews.firstMatch
            XCTAssertTrue(app.staticTexts["account.pairedVaultName"].waitForExistence(timeout: 5))
            for _ in 0..<5 where !second.exists || !second.isHittable { table.swipeUp() }
            XCTAssertTrue(first.isHittable && second.isHittable)
            XCTAssertFalse(current.exists)
            XCTAssertTrue(app.staticTexts["This phone"].exists)
            XCTAssertEqual(app.staticTexts.matching(identifier: "iPhone Duo").count, 3)
            capture("devices")

            let confirm = app.buttons["account.confirmRevokeDevice"]
            func checkTarget(_ button: XCUIElement, suffix: String, timestamp: String) {
                let anchor = button.frame
                button.tap()
                XCTAssertTrue(confirm.waitForExistence(timeout: 4))
                XCTAssertTrue(app.staticTexts["Revoke iPhone Duo?"].exists)
                XCTAssertTrue(app.staticTexts["Device ID …\(suffix)"].exists)
                let date = try! Date(timestamp, strategy: .iso8601)
                let seen = "Last seen \(date.formatted(date: .abbreviated, time: .shortened))"
                XCTAssertTrue(app.staticTexts[seen].exists, seen)
                let popover = app.popovers.firstMatch
                XCTAssertTrue(popover.exists)
                XCTAssertLessThan(popover.frame.width, window.frame.width)
                XCTAssertTrue(window.frame.contains(popover.frame), "Offscreen popover: \(popover.frame)")
                XCTAssertTrue(popover.frame.insetBy(dx: -20, dy: -20).intersects(anchor),
                              "Popover \(popover.frame) detached from \(anchor)")
                XCTAssertTrue(window.frame.contains(confirm.frame))
                capture("confirm-\(suffix)")
            }

            checkTarget(first, suffix: "A123", timestamp: "2026-12-27T16:32:00Z")
            app.buttons["Cancel"].tap()
            XCTAssertTrue(confirm.waitForNonExistence(timeout: 3))
            XCTAssertTrue(first.isHittable)
            checkTarget(second, suffix: "B456", timestamp: "2026-12-29T15:45:00Z")
            confirm.tap()
            XCTAssertTrue(second.waitForNonExistence(timeout: 5))
            XCTAssertTrue(first.isHittable)
            XCTAssertTrue(app.staticTexts["IOS · BBBB-2222 · Revoked"].exists)
            XCTAssertTrue(app.staticTexts["IOS · AAAA-1111 · Active"].exists)
            XCTAssertTrue(app.staticTexts["IOS · 0000-0000 · Active"].exists)
            XCTAssertFalse(current.exists)
            capture("revoked")
            app.terminate()
        }
    }

    private func openAccountSettings(
        _ app: XCUIApplication, signedIn: Bool = false, inspect: (XCUIElement) -> Void = { _ in }
    ) {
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
        for _ in 0..<4 {
            if accountLink.exists, accountLink.isHittable,
               signedIn ? table.frame.contains(accountLink.frame) : signIn.exists { break }
            let start = table.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.75))
            let end = table.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.42))
            start.press(forDuration: 0.05, thenDragTo: end)
        }
        XCTAssertTrue(accountLink.waitForExistence(timeout: 5))
        XCTAssertEqual(signIn.exists, !signedIn)
        inspect(accountLink)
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
