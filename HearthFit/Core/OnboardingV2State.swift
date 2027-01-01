import Foundation
import Observation

/// Path chosen on Onboarding v2 Screen 1.
enum OnboardingV2Path: String, Codable, Equatable, Sendable {
    case google
    case offline
}

/// Persisted step within the Onboarding v2 root flow.
/// Screen counts (excluding OS system sheets):
/// - Google path: 3 screens (`.choice` -> `.vaultConnection` -> `.healthPermissions`)
/// - Offline path: 2 screens (`.choice` -> `.healthPermissions`)
enum OnboardingV2Step: String, Codable, Equatable, Sendable {
    case choice
    case vaultConnection
    case healthPermissions
}

/// Inline recovery notice shown on Screen 1 without blocking "Use offline".
enum OnboardingV2Screen1Notice: Equatable, Sendable {
    case cancelled
    case accountNotAllowed
    case noNetwork
    case error(String)

    var title: String {
        switch self {
        case .cancelled:
            return "Sign-in cancelled."
        case .accountNotAllowed:
            return "This Google account doesn’t have access to Hearth Fit."
        case .noNetwork:
            return "Sign-in needs a connection."
        case .error:
            return "Couldn’t complete Google sign-in."
        }
    }

    var body: String {
        switch self {
        case .cancelled:
            return "You can try Google again or use offline with no account."
        case .accountNotAllowed:
            return "Try another account or use offline."
        case .noNetwork:
            return "Reconnect and retry, or start offline now and link Google later in Settings."
        case .error(let detail):
            return detail
        }
    }

    var primaryRetryLabel: String {
        switch self {
        case .cancelled: "Try Google again"
        case .accountNotAllowed: "Try another account"
        case .noNetwork, .error: "Retry"
        }
    }
}

/// Persisted Onboarding v2 state machine shared across iPhone and iPhone Duo.
///
/// Guarantees:
/// - Existing installations (saved gym, workouts, active workout, or vault pairing)
///   skip straight to Today with 0 onboarding screens.
/// - Manually paired existing users who aren't linked to Google see 1 dismissible
///   "Link Google" card on Today; existing offline and already-linked users see 0.
/// - Offline users see 0 Google/vault prompts on Today or Health across relaunches.
/// - Active onboarding step persists across app kill, rotation, and Duo fold/unfold.
@MainActor
@Observable
final class OnboardingV2Store {
    private enum Keys {
        static let completed = "hearthfit.onboarding_v2.completed"
        static let chosenPath = "hearthfit.onboarding_v2.chosen_path"
        static let step = "hearthfit.onboarding_v2.step"
        static let isExistingUpgrade = "hearthfit.onboarding_v2.is_existing_upgrade"
        static let upgradeCardDismissed = "hearthfit.onboarding_v2.upgrade_card_dismissed"
        static let pendingApprovalDismissed = "hearthfit.onboarding_v2.pending_approval_dismissed"
        static let lastPendingRequestId = "hearthfit.onboarding_v2.last_pending_request_id"
    }

    private let defaults: UserDefaults

    private(set) var hasCompletedOnboarding: Bool
    private(set) var chosenPath: OnboardingV2Path?
    private(set) var step: OnboardingV2Step
    private(set) var isExistingUserUpgrade: Bool
    private(set) var upgradeLinkCardDismissed: Bool
    private(set) var pendingApprovalCardDismissed: Bool
    private(set) var lastPendingRequestId: String?
    var screen1Notice: OnboardingV2Screen1Notice?

    // Live connection flags synchronized from `AccountVaultController`.
    private(set) var isVaultPaired: Bool = false
    private(set) var isGoogleAccountLinked: Bool = false
    private(set) var isGoogleSignedIn: Bool = false

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.hasCompletedOnboarding = defaults.bool(forKey: Keys.completed)
        self.chosenPath = defaults.string(forKey: Keys.chosenPath).flatMap(OnboardingV2Path.init(rawValue:))
        self.step = defaults.string(forKey: Keys.step).flatMap(OnboardingV2Step.init(rawValue:)) ?? .choice
        self.isExistingUserUpgrade = defaults.bool(forKey: Keys.isExistingUpgrade)
        self.upgradeLinkCardDismissed = defaults.bool(forKey: Keys.upgradeCardDismissed)
        self.pendingApprovalCardDismissed = defaults.bool(forKey: Keys.pendingApprovalDismissed)
        self.lastPendingRequestId = defaults.string(forKey: Keys.lastPendingRequestId)
    }

    /// Reconciles launch state against existing local training data and vault pairing.
    /// Existing installations NEVER see onboarding v2 screens (spec §7.1, §9 criteria 22-24).
    func reconcileLaunchState(
        hasExistingTrainingData: Bool,
        isPaired: Bool,
        isAccountLinked: Bool,
        isSignedIn: Bool
    ) {
        self.isVaultPaired = isPaired
        self.isGoogleAccountLinked = isAccountLinked
        self.isGoogleSignedIn = isSignedIn

        // A pairing or restore may finish while a fresh Google flow is suspended.
        if !hasCompletedOnboarding && chosenPath == nil && (hasExistingTrainingData || isPaired) {
            hasCompletedOnboarding = true
            isExistingUserUpgrade = true
            if isAccountLinked || isSignedIn {
                chosenPath = .google
            } else if !isPaired {
                // Existing offline user upgrading: keep offline quietly with 0 upgrade cards.
                chosenPath = .offline
            }
            persist()
        }

        if isAccountLinked && !upgradeLinkCardDismissed {
            // Once linked to Google, permanently clear any upgrade card.
            upgradeLinkCardDismissed = true
            persist()
        }
    }

    func updateConnectionState(
        isPaired: Bool,
        isAccountLinked: Bool,
        isSignedIn: Bool,
        pendingRequestId: String?
    ) {
        self.isVaultPaired = isPaired
        self.isGoogleAccountLinked = isAccountLinked
        self.isGoogleSignedIn = isSignedIn

        if isAccountLinked && !upgradeLinkCardDismissed {
            upgradeLinkCardDismissed = true
            persist()
        }

        if let pendingRequestId, !pendingRequestId.isEmpty, pendingRequestId != lastPendingRequestId {
            lastPendingRequestId = pendingRequestId
            pendingApprovalCardDismissed = false
            persist()
        } else if isPaired {
            pendingApprovalCardDismissed = false
            lastPendingRequestId = nil
            persist()
        }
    }

    /// Whether the full-screen root Onboarding v2 flow should be displayed.
    var shouldPresentOnboarding: Bool {
        !hasCompletedOnboarding
    }

    /// True when the user chose offline (or signed out to offline) and has not linked/paired.
    /// Suppresses all Google / Mac vault nagging banners on Today and Health (criterion 8).
    var shouldSuppressConnectionPrompts: Bool {
        chosenPath == .offline && !isVaultPaired && !isGoogleSignedIn
    }

    /// One-time inline "Link Google" card on Today for upgraded manually-paired users only
    /// (criteria 22 & 23). Existing offline, already-linked, and fresh v2 users see 0 cards.
    var shouldShowUpgradeLinkGoogleCard: Bool {
        hasCompletedOnboarding
            && isExistingUserUpgrade
            && isVaultPaired
            && !isGoogleAccountLinked
            && !isGoogleSignedIn
            && !upgradeLinkCardDismissed
    }

    /// Step counter label for onboarding screens 2 and 3.
    var stepPillText: String {
        switch (chosenPath, step) {
        case (.google, .vaultConnection):
            return "Step 2 of 3"
        case (.google, .healthPermissions):
            return "Step 3 of 3 · Skippable"
        case (.offline, .healthPermissions):
            return "Step 2 of 2 · Skippable"
        default:
            return ""
        }
    }

    func prepareForGoogleSignIn() {
        screen1Notice = nil
        chosenPath = .google
        step = .choice
        persist()
    }

    func handleGoogleSignInSucceeded() {
        screen1Notice = nil
        chosenPath = .google
        step = .vaultConnection
        persist()
    }

    func handleGoogleSignInCancelled() {
        screen1Notice = .cancelled
        step = .choice
        persist()
    }

    func handleGoogleSignInError(_ error: Error?, message: String?) {
        let raw = (message ?? error?.localizedDescription ?? "").lowercased()
        if raw.contains("not allowed") || raw.contains("account_not_allowed") || raw.contains("doesn't have access") {
            screen1Notice = .accountNotAllowed
        } else if raw.contains("cancel") {
            screen1Notice = .cancelled
        } else if raw.contains("offline") || raw.contains("internet") || raw.contains("network")
            || raw.contains("connect") || raw.contains("unreachable") {
            screen1Notice = .noNetwork
        } else {
            let detail = message?.trimmingCharacters(in: .whitespacesAndNewlines)
            screen1Notice = .error((detail?.isEmpty == false ? detail! : "Try another account or use offline."))
        }
        step = .choice
        persist()
    }

    func chooseOffline() {
        screen1Notice = nil
        chosenPath = .offline
        step = .healthPermissions
        persist()
    }

    func advanceFromVaultConnection() {
        step = .healthPermissions
        persist()
    }

    func goBack() {
        switch step {
        case .choice:
            break
        case .vaultConnection:
            step = .choice
            persist()
        case .healthPermissions:
            step = (chosenPath == .google) ? .vaultConnection : .choice
            persist()
        }
    }

    func completeOnboarding() {
        hasCompletedOnboarding = true
        screen1Notice = nil
        persist()
    }

    func dismissUpgradeLinkGoogleCard() {
        upgradeLinkCardDismissed = true
        persist()
    }

    func dismissPendingApprovalCard() {
        pendingApprovalCardDismissed = true
        persist()
    }

    /// Spec §8 Sign-out: go to Today in offline mode without repeating onboarding or showing prompts.
    func enterOfflineModeAfterSignOut() {
        hasCompletedOnboarding = true
        chosenPath = .offline
        isVaultPaired = false
        isGoogleAccountLinked = false
        isGoogleSignedIn = false
        pendingApprovalCardDismissed = false
        lastPendingRequestId = nil
        persist()
    }

    /// Called when the user explicitly chooses "Reset app & clear local data" in Settings.
    func resetForAppReset() {
        hasCompletedOnboarding = false
        chosenPath = nil
        step = .choice
        isExistingUserUpgrade = false
        upgradeLinkCardDismissed = false
        pendingApprovalCardDismissed = false
        lastPendingRequestId = nil
        screen1Notice = nil
        isVaultPaired = false
        isGoogleAccountLinked = false
        isGoogleSignedIn = false
        defaults.removeObject(forKey: Keys.completed)
        defaults.removeObject(forKey: Keys.chosenPath)
        defaults.removeObject(forKey: Keys.step)
        defaults.removeObject(forKey: Keys.isExistingUpgrade)
        defaults.removeObject(forKey: Keys.upgradeCardDismissed)
        defaults.removeObject(forKey: Keys.pendingApprovalDismissed)
        defaults.removeObject(forKey: Keys.lastPendingRequestId)
    }

    private func persist() {
        defaults.set(hasCompletedOnboarding, forKey: Keys.completed)
        if let chosenPath {
            defaults.set(chosenPath.rawValue, forKey: Keys.chosenPath)
        } else {
            defaults.removeObject(forKey: Keys.chosenPath)
        }
        defaults.set(step.rawValue, forKey: Keys.step)
        defaults.set(isExistingUserUpgrade, forKey: Keys.isExistingUpgrade)
        defaults.set(upgradeLinkCardDismissed, forKey: Keys.upgradeCardDismissed)
        defaults.set(pendingApprovalCardDismissed, forKey: Keys.pendingApprovalDismissed)
        if let lastPendingRequestId {
            defaults.set(lastPendingRequestId, forKey: Keys.lastPendingRequestId)
        } else {
            defaults.removeObject(forKey: Keys.lastPendingRequestId)
        }
    }
}
