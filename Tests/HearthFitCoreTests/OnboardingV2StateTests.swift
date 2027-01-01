import Foundation
import Testing
@testable import HearthFitCore

@Suite("Onboarding v2 UI State, Upgrade Rules & Source Guard (#84)")
struct OnboardingV2StateTests {

    private func makeDefaults() -> (UserDefaults, String) {
        let suite = "app.hearthfit.test.onboarding.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defaults.removePersistentDomain(forName: suite)
        return (defaults, suite)
    }

    @MainActor
    @Test("Fresh install follows 3-screen Google path and 2-screen Offline path with persisted steps")
    func freshInstallPathsAndStepPersistence() {
        let (defaults, suite) = makeDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }

        let store = OnboardingV2Store(defaults: defaults)
        store.reconcileLaunchState(
            hasExistingTrainingData: false,
            isPaired: false,
            isAccountLinked: false,
            isSignedIn: false
        )
        #expect(store.shouldPresentOnboarding)
        #expect(store.step == .choice)
        #expect(!store.shouldShowUpgradeLinkGoogleCard)

        // Google path: Choice -> Vault Connection (Step 2 of 3) -> Health (Step 3 of 3 · Skippable)
        store.prepareForGoogleSignIn()
        store.handleGoogleSignInSucceeded()
        #expect(store.chosenPath == .google)
        #expect(store.step == .vaultConnection)
        #expect(store.stepPillText == "Step 2 of 3")

        // Survives app kill / Duo fold-unfold
        let restoredAtVault = OnboardingV2Store(defaults: defaults)
        #expect(restoredAtVault.shouldPresentOnboarding)
        #expect(restoredAtVault.chosenPath == .google)
        #expect(restoredAtVault.step == .vaultConnection)

        restoredAtVault.reconcileLaunchState(
            hasExistingTrainingData: true, isPaired: true, isAccountLinked: true, isSignedIn: true
        )
        #expect(restoredAtVault.shouldPresentOnboarding)
        #expect(!restoredAtVault.isExistingUserUpgrade)
        restoredAtVault.advanceFromVaultConnection()
        #expect(restoredAtVault.step == .healthPermissions)
        #expect(restoredAtVault.stepPillText == "Step 3 of 3 · Skippable")

        // Back from Health returns to Vault Connection without losing path
        restoredAtVault.goBack()
        #expect(restoredAtVault.step == .vaultConnection)
        restoredAtVault.goBack()
        #expect(restoredAtVault.step == .choice)

        restoredAtVault.updateConnectionState(
            isPaired: false, isAccountLinked: false, isSignedIn: false, pendingRequestId: nil
        )
        // Offline path: Choice -> Health (Step 2 of 2 · Skippable) -> Today
        restoredAtVault.chooseOffline()
        #expect(restoredAtVault.chosenPath == .offline)
        #expect(restoredAtVault.step == .healthPermissions)
        #expect(restoredAtVault.stepPillText == "Step 2 of 2 · Skippable")
        restoredAtVault.completeOnboarding()
        #expect(!restoredAtVault.shouldPresentOnboarding)
        #expect(restoredAtVault.shouldSuppressConnectionPrompts)
        #expect(!restoredAtVault.shouldShowUpgradeLinkGoogleCard)

        // Across 10 simulated relaunches, offline mode never shows onboarding or nagging prompts
        for _ in 0..<10 {
            let relaunched = OnboardingV2Store(defaults: defaults)
            relaunched.reconcileLaunchState(
                hasExistingTrainingData: true,
                isPaired: false,
                isAccountLinked: false,
                isSignedIn: false
            )
            #expect(!relaunched.shouldPresentOnboarding)
            #expect(relaunched.shouldSuppressConnectionPrompts)
            #expect(!relaunched.shouldShowUpgradeLinkGoogleCard)
        }
    }

    @MainActor
    @Test("Upgrading existing users: 0 onboarding screens, 1 dismissible card for manual pairing, 0 cards for offline or linked")
    func existingUserUpgradeRules() {
        // 1. Manually paired existing user -> 0 onboarding screens, 1 dismissible Link Google card
        let (manualDefaults, manualSuite) = makeDefaults()
        defer { manualDefaults.removePersistentDomain(forName: manualSuite) }

        let manual = OnboardingV2Store(defaults: manualDefaults)
        manual.reconcileLaunchState(
            hasExistingTrainingData: true,
            isPaired: true,
            isAccountLinked: false,
            isSignedIn: false
        )
        #expect(!manual.shouldPresentOnboarding)
        #expect(manual.isExistingUserUpgrade)
        #expect(manual.shouldShowUpgradeLinkGoogleCard)

        // Dismissing removes it permanently across relaunches
        manual.dismissUpgradeLinkGoogleCard()
        #expect(!manual.shouldShowUpgradeLinkGoogleCard)
        let manualRelaunched = OnboardingV2Store(defaults: manualDefaults)
        manualRelaunched.reconcileLaunchState(
            hasExistingTrainingData: true,
            isPaired: true,
            isAccountLinked: false,
            isSignedIn: false
        )
        #expect(!manualRelaunched.shouldShowUpgradeLinkGoogleCard)

        // 2. Existing offline user -> 0 onboarding screens, 0 upgrade cards, connection prompts suppressed
        let (offlineDefaults, offlineSuite) = makeDefaults()
        defer { offlineDefaults.removePersistentDomain(forName: offlineSuite) }

        let offline = OnboardingV2Store(defaults: offlineDefaults)
        offline.reconcileLaunchState(
            hasExistingTrainingData: true,
            isPaired: false,
            isAccountLinked: false,
            isSignedIn: false
        )
        #expect(!offline.shouldPresentOnboarding)
        #expect(!offline.shouldShowUpgradeLinkGoogleCard)
        #expect(offline.shouldSuppressConnectionPrompts)

        // 3. Existing Google-linked user -> 0 onboarding screens, 0 upgrade cards
        let (linkedDefaults, linkedSuite) = makeDefaults()
        defer { linkedDefaults.removePersistentDomain(forName: linkedSuite) }

        let linked = OnboardingV2Store(defaults: linkedDefaults)
        linked.reconcileLaunchState(
            hasExistingTrainingData: true,
            isPaired: true,
            isAccountLinked: true,
            isSignedIn: true
        )
        #expect(!linked.shouldPresentOnboarding)
        #expect(!linked.shouldShowUpgradeLinkGoogleCard)
    }

    @MainActor
    @Test("Screen 1 error notices, pending approval dismissal, and sign-out to offline mode")
    func errorNoticesPendingCardAndSignOut() {
        let (defaults, suite) = makeDefaults()
        defer { defaults.removePersistentDomain(forName: suite) }

        let store = OnboardingV2Store(defaults: defaults)
        store.handleGoogleSignInError(nil, message: "account_not_allowed")
        #expect(store.screen1Notice == .accountNotAllowed)
        #expect(store.screen1Notice?.title == "This Google account doesn’t have access to Hearth Fit.")

        store.handleGoogleSignInError(nil, message: "The Internet connection appears to be offline.")
        #expect(store.screen1Notice == .noNetwork)
        #expect(store.screen1Notice?.title == "Sign-in needs a connection.")

        store.handleGoogleSignInCancelled()
        #expect(store.screen1Notice == .cancelled)

        // Pending approval dismissal resets when a new requestId arrives
        store.completeOnboarding()
        store.updateConnectionState(isPaired: false, isAccountLinked: false, isSignedIn: true, pendingRequestId: "req-1")
        #expect(!store.pendingApprovalCardDismissed)
        store.dismissPendingApprovalCard()
        #expect(store.pendingApprovalCardDismissed)
        store.updateConnectionState(isPaired: false, isAccountLinked: false, isSignedIn: true, pendingRequestId: "req-2")
        #expect(!store.pendingApprovalCardDismissed)

        // Sign-out transitions cleanly to Today in offline mode without repeating onboarding
        store.enterOfflineModeAfterSignOut()
        #expect(!store.shouldPresentOnboarding)
        #expect(store.shouldSuppressConnectionPrompts)
    }

    @Test("Source audit: zero prototype simulator controls, official Google G logo present, no unpaired iCloud backup UI")
    func sourceAuditOnboardingV2Ui() throws {
        let repoRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()

        let iosFlow = try String(contentsOf: repoRoot.appendingPathComponent("HearthFit/UI/OnboardingV2/OnboardingV2FlowView.swift"), encoding: .utf8)
        let iosLogo = try Data(contentsOf: repoRoot.appendingPathComponent("HearthFit/Assets.xcassets/GoogleG.imageset/google-g.png"))
        let androidFlow = try String(contentsOf: repoRoot.appendingPathComponent("android/app/src/main/java/app/hearthfit/android/ui/onboarding/OnboardingV2FlowView.kt"), encoding: .utf8)
        let androidLogo = try Data(contentsOf: repoRoot.appendingPathComponent("android/app/src/main/res/drawable-nodpi/ic_google_g.png"))

        // Zero prototype simulator controls and zero unpaired iCloud backup UI
        for source in [iosFlow, androidFlow] {
            #expect(!source.contains("PROTOTYPE SIMULATOR"))
            #expect(!source.contains("Simulate Mac approval"))
            #expect(!source.contains("iCloud"))
            // Approved polish delta preview copy (leads with Push-Ups, then 7-night baseline)
            #expect(source.contains("Start with Push-Ups"))
            #expect(source.contains("Your baseline builds over 7 nights"))
            #expect(source.contains("Log workouts and sleep each day to get your first training estimate."))
            #expect(source.contains("onboarding.choice.sevenNightSegments"))
        }

        // Both native targets use the unmodified Google Identity asset.
        // https://developers.google.com/static/identity/images/g-logo.png
        #expect(iosLogo == androidLogo)
        #expect(iosFlow.contains(#"Image("GoogleG")"#))
        #expect(androidFlow.contains("R.drawable.ic_google_g"))

        // Semantic theme tokens only in onboarding views (no raw hex/RGB literals in flow views)
        #expect(!iosFlow.contains("Color(red:"))
        #expect(!androidFlow.contains("Color(0x"))
    }
}
