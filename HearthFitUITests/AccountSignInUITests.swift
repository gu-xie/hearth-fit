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

    /// Spec §8.2(1), §13(11): Zero modal at launch; offline workouts work without signing in;
    /// unpaired Health & Today screens and Settings expose "Sign in with Google" and manual QR/code fallback
    /// cleanly on both compact iPhone and wide iPhone Duo.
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

        // 2. Unpaired Today banner shows inline Sign in with Google + Pair with code actions.
        let todaySignIn = app.buttons["today.banner.signInWithGoogle"]
        let todayManual = app.buttons["today.banner.manualPair"]
        XCTAssertTrue(todaySignIn.waitForExistence(timeout: 5))
        XCTAssertTrue(todayManual.waitForExistence(timeout: 5))

        // 3. Unpaired Health screen shows inline Sign in with Google + Pair with code, and opens the connection sheet.
        let healthTab = app.buttons["Health"].firstMatch
        XCTAssertTrue(healthTab.waitForExistence(timeout: 5))
        healthTab.tap()

        let healthSignIn = app.buttons["healthv5.unpaired.signInWithGoogle"]
        let healthManual = app.buttons["healthv5.unpaired.manualPair"]
        XCTAssertTrue(healthSignIn.waitForExistence(timeout: 5))
        XCTAssertTrue(healthManual.waitForExistence(timeout: 5))

        // Tap "Pair with code" to inspect the connection sheet without launching external browser prompt.
        healthManual.tap()
        XCTAssertTrue(app.buttons["account.signInWithGoogle"].waitForExistence(timeout: 5))

        // Scroll the Form to reveal the already-expanded manual QR/code fallback form.
        let qrInput = app.textFields["account.manual.qrInput"]
        let form = app.collectionViews.firstMatch
        for _ in 0..<4 where !qrInput.isHittable {
            form.swipeUp()
        }
        XCTAssertTrue(qrInput.waitForExistence(timeout: 5))
        qrInput.tap()
        let testKeyHex = String(repeating: "11", count: 32)
        qrInput.typeText("hearthfit://pair?url=https://relay.hearthfit.app&code=TESTCODE&pubkey=\(testKeyHex)")
        let parseButton = app.buttons["account.manual.parseQR"]
        XCTAssertTrue(parseButton.waitForExistence(timeout: 3))
        parseButton.tap()

        let fingerprintLabel = app.staticTexts["account.manual.fingerprint"]
        for _ in 0..<3 where !fingerprintLabel.exists {
            form.swipeUp()
        }
        XCTAssertTrue(fingerprintLabel.waitForExistence(timeout: 4))
        XCTAssertTrue(fingerprintLabel.label.contains("0230-5F7B"), "Unexpected fingerprint label: \(fingerprintLabel.label)")

        let doneButton = app.buttons["account.sheet.done"]
        // XCTest can lose the folded sheet’s Done button while the QR field is focused.
        if !doneButton.exists {
            if app.keyboards.firstMatch.exists { qrInput.typeText("\n") }
            if !doneButton.exists { form.swipeDown() }
        }
        XCTAssertTrue(doneButton.waitForExistence(timeout: 4))
        doneButton.tap()
        XCTAssertFalse(doneButton.waitForExistence(timeout: 2))

        // 4. Settings exposes Account & Mac Vault + Sign in with Google.
        let todayTab = app.buttons["Today"].firstMatch
        todayTab.tap()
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
        XCTAssertTrue(app.buttons["account.signInWithGoogle"].waitForExistence(timeout: 5))
    }
}
