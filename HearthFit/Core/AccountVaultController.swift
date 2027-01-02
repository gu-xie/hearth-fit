import CryptoKit
import Foundation
import Observation
import PulseBridgeKit

// MARK: - ASWebAuthenticationSession Abstraction

@MainActor
protocol WebAuthenticationLaunching {
    func authenticate(url: URL, callbackScheme: String) async throws -> URL
}

// MARK: - Pairing & Account State Models

struct PendingApprovalState: Equatable, Sendable {
    let requestId: String
    let vault: AccountVaultSummary
    let deviceId: String
    let matchCode: String
    let expiresAt: Date?
    let expiresAtISO: String
    let pollIntervalSeconds: Int
    let vaultOnline: Bool
}

struct VaultSwitchPrompt: Equatable, Sendable {
    let previousVaultPubkeyHex: String
    let previousVaultFingerprint: String
    let newVault: AccountVaultSummary
    let unsyncedChangeCount: Int
}

enum AccountPairingPhase: Equatable, Sendable {
    case idle
    case signingIn
    case discoveringVault
    case noVaultLinked
    case awaitingApproval(PendingApprovalState)
    case approvalDenied(vaultName: String)
    case approvalExpired(vaultName: String)
    case keyMismatch(detail: String)
    case vaultChanged(VaultSwitchPrompt)
    case paired(vaultName: String?, vaultFingerprint: String, accountLinked: Bool)
    case revoked(message: String)
}

// MARK: - Discovery & Polling Backoff Policy (Onboarding v2 §8, §9 criteria 13-15)

enum AccountDiscoveryRetryPolicy {
    static let initialBackoffSeconds: Int = 2
    static let maxBackoffSeconds: Int = 60
    static let maxAutomaticRenewals: Int = 3

    static func backoffSeconds(attempt: Int, baseSeconds: Int = initialBackoffSeconds) -> Int {
        let clampedBase = max(1, baseSeconds)
        let exponent = min(max(attempt - 1, 0), 5)
        let scaled = clampedBase * (1 << exponent)
        return min(maxBackoffSeconds, scaled)
    }
}

// MARK: - Account & Automatic Vault Linking Controller

/// Owns Google account sign-in (`ASWebAuthenticationSession` + PKCE S256), automatic vault
/// discovery, approval-request polling with locally computed matching key codes, sealed E2EE v2
/// enrollment completion, device revocation, sign-out (with unsynced-data
/// warning), vault switching, and unlinking.
///
/// Offline-first invariants:
/// - Never presents a modal at launch.
/// - Performs zero network calls to the control plane when signed out.
/// - Expiry of the 14-day Google account session never stops an already-paired phone's E2EE sync.
/// - Preserves local workout/health data on sign-out, revocation, unlink, or vault switch.
@MainActor @Observable
final class AccountVaultController {
    private let controlPlane: AccountControlPlaneClient
    private let pairedVaultClient: PairedVaultAccountClient
    private let sessionStore: any AccountSessionStoring
    private let credentialsStore: any VaultCredentialsStoring
    private let identityStore: any DeviceIdentityStoring
    private let webAuthLauncher: any WebAuthenticationLaunching
    private weak var trainingSync: TrainingSyncController?
    private let pathMonitor: (any ReplicaPathMonitoring)?
    private let deviceDisplayNameProvider: @Sendable () -> String
    private let now: @Sendable () -> Date
    private let sleepSeconds: @Sendable (Int) async throws -> Void
    private let redirectURI: String
    private let callbackScheme: String
    private let triggerSyncOnPairing: Bool

    private(set) var session: StoredAccountSession?
    private(set) var primaryVault: AccountVaultSummary?
    private(set) var phase: AccountPairingPhase = .idle
    private(set) var accountSessionExpired: Bool = false
    private(set) var isBusy: Bool = false
    private(set) var statusMessage: String?
    private(set) var errorMessage: String?

    // Service payloads and transport exceptions can contain addresses or identifiers.
    private static func accountMessage(_ error: Error) -> String {
        if let auth = error as? AccountAuthError { return auth.localizedDescription }
        if let key = error as? AccountKeyError { return key.localizedDescription }
        return "The account request couldn’t be completed. Try again."
    }

    private(set) var linkedDevices: [AccountDeviceView] = []
    private(set) var consecutiveDiscoveryFailures: Int = 0
    private(set) var consecutivePollFailures: Int = 0
    private(set) var automaticRenewalCount: Int = 0

    private var approvalPollTask: Task<Void, Never>?
    private var discoveryRetryTask: Task<Void, Never>?
    private var activeDiscoveryTask: Task<Void, Never>?
    private var monitorContinuation: AsyncStream<ReplicaNetworkReachability>.Continuation?
    private var monitorTask: Task<Void, Never>?
    private var isMonitorStarted: Bool = false
    private var isAppActive: Bool = false
    private var lastReachability: ReplicaNetworkReachability?
    private var activeCredentials: SyncCredentials?

    /// Hook invoked when this phone completes linking or pairing (Google sign-in,
    /// existing-device attachment, or onboarding v2 #84). Used to reconcile AI provider keys.
    var onVaultLinked: ((SyncCredentials) async -> Void)?
    /// Hook invoked immediately when this phone is revoked, signed out, unlinked, or disconnected.
    var onVaultUnlinked: (() -> Void)?

    /// Entry point for onboarding v2 (#84) or external link flows to trigger post-link hooks.
    func notifyVaultLinked(credentials: SyncCredentials) async {
        await onVaultLinked?(credentials)
    }

    /// Alias entry point for onboarding v2 (#84).
    func onPaired(credentials: SyncCredentials) async {
        await onVaultLinked?(credentials)
    }

    var isSignedIn: Bool { session != nil }
    var isPaired: Bool { activeCredentials != nil }
    var currentDeviceId: String? { activeCredentials?.deviceId ?? session?.linkedDeviceId }
    var unsyncedChangeCount: Int {
        guard let trainingSync else { return 0 }
        let count = trainingSync.pendingMutationCount
        if count > 0 { return count }
        return trainingSync.hasQueuedWork ? 1 : 0
    }
    var hasUnsyncedLocalChanges: Bool { unsyncedChangeCount > 0 }

    var needsVaultSwitchConfirmation: Bool {
        if case .vaultChanged = phase { return true }
        return false
    }

    var isRevoked: Bool {
        if case .revoked = phase { return true }
        return false
    }

    var activeVaultFingerprint: String? {
        guard let creds = activeCredentials else { return nil }
        return try? AccountKeyMatching.publicKeyFingerprint(creds.vaultPubkeyHex)
    }

    var settingsSummary: String { settingsSummary(vaultSeparator: " · ") }

    func settingsSummary(vaultSeparator: String) -> String {
        if case .vaultChanged = phase {
            return "Vault changed · Confirm"
        }
        if case .revoked = phase {
            return "Removed · Connect again"
        }
        if case .keyMismatch = phase { return "Sync stopped · Check vault" }
        if case .awaitingApproval(let pending) = phase {
            return pending.vaultOnline ? "Connecting to Mac vault…" : SyncCopy.vault
        }
        if case .noVaultLinked = phase, !accountSessionExpired { return "Waiting for Mac vault" }
        if let session {
            if accountSessionExpired {
                return "\(session.user.email) · Sign in again"
            }
            if let vaultName = primaryVault?.deviceName ?? session.linkedVaultName, isPaired {
                return "\(session.user.email)\(vaultSeparator)\(vaultName)"
            }
            return session.user.email
        }
        if isPaired {
            return "Connected"
        }
        return "Not linked · Offline"
    }

    init(
        controlPlane: AccountControlPlaneClient = AccountControlPlaneClient(),
        pairedVaultClient: PairedVaultAccountClient = PairedVaultAccountClient(),
        sessionStore: any AccountSessionStoring = KeychainAccountSessionStore(),
        credentialsStore: any VaultCredentialsStoring = VaultCredentialsStore(),
        identityStore: any DeviceIdentityStoring = KeychainDeviceIdentityStore(),
        webAuthLauncher: any WebAuthenticationLaunching,
        trainingSync: TrainingSyncController? = nil,
        pathMonitor: (any ReplicaPathMonitoring)? = nil,
        triggerSyncOnPairing: Bool = true,
        redirectURI: String = AccountControlPlaneConfig.defaultRedirectURI,
        callbackScheme: String = AccountControlPlaneConfig.defaultCallbackScheme,
        deviceDisplayNameProvider: @escaping @Sendable () -> String = { "iPhone" },
        now: @escaping @Sendable () -> Date = { .now },
        sleepSeconds: @escaping @Sendable (Int) async throws -> Void = { seconds in
            try await Task.sleep(for: .seconds(max(1, seconds)))
        }
    ) {
        self.controlPlane = controlPlane
        self.pairedVaultClient = pairedVaultClient
        self.sessionStore = sessionStore
        self.credentialsStore = credentialsStore
        self.identityStore = identityStore
        self.webAuthLauncher = webAuthLauncher
        self.trainingSync = trainingSync
        self.pathMonitor = pathMonitor
        self.triggerSyncOnPairing = triggerSyncOnPairing
        self.redirectURI = redirectURI
        self.callbackScheme = callbackScheme
        self.deviceDisplayNameProvider = deviceDisplayNameProvider
        self.now = now
        self.sleepSeconds = sleepSeconds

        self.session = sessionStore.load()
        self.activeCredentials = credentialsStore.load()
        syncInitialPhase()

        trainingSync?.onAccountRouteChanged = { [weak self] change in
            self?.handleAccountRouteChange(change)
        }
        trainingSync?.onDeviceRevoked = { [weak self] in
            self?.handleLocalDeviceRevoked()
        }
    }

    private static let changedKey = "Your vault’s security key changed. Sync has stopped."
    private static let removed = "This phone was removed from your account. Your local workouts stay on this iPhone."

    private func syncInitialPhase() {
        switch credentialsStore.syncHold {
        case .revoked:
            phase = .revoked(message: Self.removed)
            return
        case .changedKey:
            phase = .keyMismatch(detail: Self.changedKey)
            return
        case .changedVault:
            phase = .keyMismatch(detail: "Your account now uses a different vault. Review it in Settings.")
            return
        case nil:
            break
        }
        if let creds = activeCredentials {
            let fp = (try? AccountKeyMatching.publicKeyFingerprint(creds.vaultPubkeyHex)) ?? ""
            let isAccountLinked = session?.isAccountLinkedPairing == true
                && session?.linkedVaultPubkeyHex?.lowercased() == creds.vaultPubkeyHex.lowercased()
            phase = .paired(
                vaultName: session?.linkedVaultName,
                vaultFingerprint: fp,
                accountLinked: isAccountLinked
            )
        } else {
            phase = .idle
        }
    }

    // MARK: - 1. Brokered Google Sign-In via ASWebAuthenticationSession (Spec §8.2)

    @discardableResult
    func signInWithGoogle() async -> Bool {
        guard !isBusy else { return false }
        stopApprovalPolling()
        stopAllDiscoveryWork()
        automaticRenewalCount = 0
        consecutiveDiscoveryFailures = 0
        consecutivePollFailures = 0
        errorMessage = nil
        statusMessage = nil
        isBusy = true
        phase = .signingIn
        defer { isBusy = false }

        let pkce = AccountPKCE.generate()
        let deviceName = deviceDisplayNameProvider()
        let startURL: URL
        do {
            startURL = try AccountPKCE.buildMobileStartURL(
                baseURL: controlPlane.baseURL,
                redirectURI: redirectURI,
                pkce: pkce,
                deviceName: deviceName
            )
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            restoreNonBusyPhase()
            return false
        } catch {
            errorMessage = Self.accountMessage(error)
            restoreNonBusyPhase()
            return false
        }

        let callbackURL: URL
        do {
            callbackURL = try await webAuthLauncher.authenticate(url: startURL, callbackScheme: callbackScheme)
        } catch let authError as AccountAuthError {
            if authError != .cancelled {
                errorMessage = authError.localizedDescription
            }
            restoreNonBusyPhase()
            return false
        } catch {
            errorMessage = Self.accountMessage(error)
            restoreNonBusyPhase()
            return false
        }

        let code: String
        switch AccountPKCE.parseCallbackURL(callbackURL, expectedRedirectURI: redirectURI, expectedState: pkce.state) {
        case .success(let authCode):
            code = authCode
        case .failure(let authError):
            if authError != .cancelled {
                errorMessage = authError.localizedDescription
            }
            restoreNonBusyPhase()
            return false
        }

        let identity = resolveDeviceIdentity()
        do {
            let exchanged = try await controlPlane.exchangeMobileCode(
                MobileExchangeRequest(
                    code: code,
                    codeVerifier: pkce.verifier,
                    redirectUri: redirectURI,
                    deviceId: identity.deviceId,
                    platform: "ios",
                    deviceName: deviceName
                )
            )
            let stored = StoredAccountSession(
                baseURL: controlPlane.baseURL.absoluteString,
                sessionToken: exchanged.sessionToken,
                sessionId: exchanged.sessionId,
                expiresAt: exchanged.expiresAt,
                user: exchanged.user,
                linkedVaultId: session?.linkedVaultId,
                linkedVaultName: session?.linkedVaultName,
                linkedVaultPubkeyHex: session?.linkedVaultPubkeyHex,
                linkedDeviceId: identity.deviceId,
                isAccountLinkedPairing: session?.isAccountLinkedPairing ?? false
            )
            guard sessionStore.save(stored) else {
                errorMessage = "Couldn't store your account session in Keychain. Unlock this iPhone and try again."
                restoreNonBusyPhase()
                return false
            }
            session = stored
            accountSessionExpired = false
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            restoreNonBusyPhase()
            return false
        } catch {
            errorMessage = Self.accountMessage(error)
            restoreNonBusyPhase()
            return false
        }

        guard credentialsStore.syncHold != .revoked else {
            phase = .revoked(message: Self.removed)
            return true
        }
        if isAppActive { startPathMonitorIfNeeded() }
        await discoverVaultAndReconcile()
        return true
    }

    // MARK: - 2. Automatic Vault Discovery & Reconciliation (Spec §8.3, §8.5)

    private var isAutoRetryBlockedPhase: Bool {
        switch phase {
        case .approvalDenied, .revoked, .keyMismatch, .vaultChanged, .paired:
            return true
        case .idle, .signingIn, .discoveringVault, .noVaultLinked, .awaitingApproval, .approvalExpired:
            return false
        }
    }

    private func startPathMonitorIfNeeded() {
        guard !isMonitorStarted, let pathMonitor, isSignedIn, !isPaired else { return }
        isMonitorStarted = true
        let (stream, continuation) = AsyncStream<ReplicaNetworkReachability>.makeStream()
        monitorContinuation = continuation
        monitorTask = Task { @MainActor [weak self] in
            for await state in stream {
                guard !Task.isCancelled else { break }
                self?.handleReachabilityChange(state)
            }
        }
        pathMonitor.start { state in
            continuation.yield(state)
        }
    }

    private func stopPathMonitor() {
        monitorTask?.cancel()
        monitorTask = nil
        monitorContinuation?.finish()
        monitorContinuation = nil
        if isMonitorStarted {
            pathMonitor?.stop()
            isMonitorStarted = false
        }
    }

    func stopDiscoveryRetries() {
        discoveryRetryTask?.cancel()
        discoveryRetryTask = nil
    }

    private func stopAllDiscoveryWork() {
        stopDiscoveryRetries()
        activeDiscoveryTask?.cancel()
        activeDiscoveryTask = nil
    }

    func waitForDiscoveryRetry() async {
        await activeDiscoveryTask?.value
        await discoveryRetryTask?.value
    }

    private func triggerForegroundDiscovery(_ operation: @escaping @MainActor (AccountVaultController) async -> Void) {
        stopDiscoveryRetries()
        activeDiscoveryTask?.cancel()
        activeDiscoveryTask = Task { @MainActor [weak self] in
            guard let self else { return }
            await operation(self)
        }
    }

    private func scheduleDiscoveryRetryIfEligible() {
        guard isAppActive,
              isSignedIn,
              !isPaired,
              !accountSessionExpired,
              !isAutoRetryBlockedPhase,
              lastReachability != .unsatisfied else {
            return
        }
        if case .awaitingApproval = phase { return }
        stopDiscoveryRetries()
        let attempt = max(1, consecutiveDiscoveryFailures)
        let delaySecs = min(30, AccountDiscoveryRetryPolicy.backoffSeconds(attempt: attempt))
        discoveryRetryTask = Task { @MainActor [weak self] in
            guard let self else { return }
            do {
                try await self.sleepSeconds(delaySecs)
            } catch {
                return
            }
            // Clear the scheduled backoff handle before executing discovery so
            // `stopDiscoveryRetries()` inside discovery/approval never self-cancels.
            self.discoveryRetryTask = nil
            guard !Task.isCancelled,
                  self.isAppActive,
                  self.isSignedIn,
                  !self.isPaired,
                  !self.accountSessionExpired,
                  !self.isAutoRetryBlockedPhase,
                  self.lastReachability != .unsatisfied else {
                return
            }
            await self.discoverVaultAndReconcile(autoRequestApproval: true)
        }
    }

    /// Invoked when the app enters the foreground. Performs zero network calls when signed out
    /// or paired. When signed in and unpaired, reuses any unexpired pending approval request (same
    /// matching code), automatically renews expired requests up to 3 times, or retries discovery
    /// immediately (within 5 seconds) if no vault was found or a prior discovery failed offline.
    func handleScenePhaseActive() {
        isAppActive = true
        guard isSignedIn, !isPaired, !isBusy else { return }
        startPathMonitorIfNeeded()
        guard !accountSessionExpired, !isAutoRetryBlockedPhase else { return }
        if lastReachability == .unsatisfied { return }

        if case .awaitingApproval(let pending) = phase {
            if let expiresAt = pending.expiresAt, now() >= expiresAt {
                triggerForegroundDiscovery { controller in
                    await controller.handleExpiredApprovalForRenewal(vault: pending.vault)
                }
            } else if approvalPollTask == nil {
                startApprovalPolling(pending: pending, identity: resolveDeviceIdentity())
            }
            return
        }

        // After an expired enrollment, re-discover the primary before the next attempt.
        triggerForegroundDiscovery { controller in
            await controller.discoverVaultAndReconcile(autoRequestApproval: true)
        }
    }

    /// Invoked when the app moves to the background/inactive state. Suspends polling and discovery
    /// retry timers without dropping any unexpired approval request or its matching code.
    func handleScenePhaseInactive() {
        isAppActive = false
        stopAllDiscoveryWork()
        stopApprovalPolling()
    }

    /// Invoked on network reachability transitions. On reconnect while signed in & unpaired in
    /// foreground, resets backoff and retries discovery (or immediately polls an unexpired request).
    func handleReachabilityChange(_ state: ReplicaNetworkReachability) {
        let previous = lastReachability
        lastReachability = state
        guard isSignedIn, !isPaired else { return }

        switch state {
        case .unsatisfied:
            stopAllDiscoveryWork()
        case .satisfied:
            let shouldRetry = (previous == .unsatisfied)
                || consecutiveDiscoveryFailures > 0
                || consecutivePollFailures > 0
                || phase == .noVaultLinked
                || phase == .idle
            guard shouldRetry, isAppActive, !isBusy, !accountSessionExpired, !isAutoRetryBlockedPhase else {
                return
            }
            consecutiveDiscoveryFailures = 0
            consecutivePollFailures = 0
            if case .awaitingApproval(let pending) = phase {
                if let expiresAt = pending.expiresAt, now() >= expiresAt {
                    triggerForegroundDiscovery { controller in
                        await controller.handleExpiredApprovalForRenewal(vault: pending.vault)
                    }
                } else {
                    // Reuse existing unexpired request & matching code; restart polling immediately.
                    startApprovalPolling(pending: pending, identity: resolveDeviceIdentity())
                }
            } else {
                triggerForegroundDiscovery { controller in
                    await controller.discoverVaultAndReconcile(autoRequestApproval: true)
                }
            }
        }
    }

    private func handleExpiredApprovalForRenewal(vault: AccountVaultSummary) async {
        guard isSignedIn, !isPaired, !accountSessionExpired else { return }
        guard automaticRenewalCount < AccountDiscoveryRetryPolicy.maxAutomaticRenewals else {
            phase = .approvalExpired(vaultName: vault.deviceName)
            // The Mac may be asleep for hours. Limit immediate retries, then resume
            // discovery with backoff so connecting never needs a manual retry.
            consecutiveDiscoveryFailures += 1
            statusMessage = "Waiting for your Mac vault. Retrying automatically."
            scheduleDiscoveryRetryIfEligible()
            return
        }
        automaticRenewalCount += 1
        await requestApproval(for: vault, isAutomaticRenewal: true)
    }

    /// Refreshes account/vault state when the user opens Account & Vault settings.
    /// Performs zero network calls when both signed out and unpaired (offline-first).
    func refreshOnOpen() async {
        guard isSignedIn, !isBusy, !accountSessionExpired, !isRevoked else { return }
        if case .awaitingApproval = phase { return }
        await discoverVaultAndReconcile()
    }

    func connectAgain() async {
        guard isRevoked else { return }
        if !isSignedIn || accountSessionExpired {
            guard await signInWithGoogle() else { return }
        }
        credentialsStore.syncHold = nil
        phase = .idle
        statusMessage = nil
        await discoverVaultAndReconcile()
    }

    func discoverVaultAndReconcile(autoRequestApproval: Bool = true) async {
        guard credentialsStore.syncHold != .revoked else { return }
        guard let currentSession = session else {
            restoreNonBusyPhase()
            return
        }

        // Preserve any existing unexpired pending approval request (at most 1 pending request per phone).
        if case .awaitingApproval(let existing) = phase,
           existing.expiresAt == nil || now() < existing.expiresAt! {
            if isAppActive && approvalPollTask == nil {
                startApprovalPolling(pending: existing, identity: resolveDeviceIdentity())
            }
            return
        }

        errorMessage = nil
        isBusy = true
        if !isPaired, phase != .noVaultLinked {
            phase = .discoveringVault
        }
        defer { isBusy = false }

        let response: PrimaryVaultResponse
        do {
            response = try await controlPlane.fetchPrimaryVault(sessionToken: currentSession.sessionToken)
            accountSessionExpired = false
        } catch AccountAuthError.sessionExpired {
            // Spec §8.4: 14-day account session expiry MUST NOT stop an approved phone's E2EE sync.
            accountSessionExpired = true
            stopDiscoveryRetries()
            statusMessage = "Your Google account session expired. Sign in again to manage your vault; paired sync keeps working."
            restoreNonBusyPhase()
            return
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            restoreNonBusyPhase()
            if !isPaired {
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            return
        } catch {
            errorMessage = Self.accountMessage(error)
            restoreNonBusyPhase()
            if !isPaired {
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            return
        }

        guard !Task.isCancelled, session?.sessionId == currentSession.sessionId else { return }
        primaryVault = response.vault
        activeCredentials = credentialsStore.load() ?? activeCredentials

        // Case A: No vault linked on the account (initial state or vault unlinked)
        guard let vault = response.vault else {
            stopApprovalPolling()
            if currentSession.isAccountLinkedPairing, activeCredentials != nil {
                // Account vault was unlinked: stop syncing to the old vault while preserving local data.
                credentialsStore.clear()
                activeCredentials = nil
                trainingSync?.unpair()
                onVaultUnlinked?()
                var updated = currentSession
                updated.linkedVaultId = nil
                updated.linkedVaultName = nil
                updated.linkedVaultPubkeyHex = nil
                updated.isAccountLinkedPairing = false
                _ = sessionStore.save(updated)
                session = updated
                statusMessage = "Your Mac vault was unlinked. Local data stays on this iPhone."
                phase = .noVaultLinked
            } else if let creds = activeCredentials {
                // Manually paired phone (never linked to account) remains unaffected.
                let fp = (try? AccountKeyMatching.publicKeyFingerprint(creds.vaultPubkeyHex)) ?? ""
                phase = .paired(vaultName: nil, vaultFingerprint: fp, accountLinked: false)
                statusMessage = "Link your Mac vault first to use automatic discovery. Your current connection stays active."
            } else {
                phase = .noVaultLinked
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            await refreshDevicesList()
            return
        }

        stopDiscoveryRetries()

        guard let vaultPubkeyHex = try? AccountKeyMatching.canonicalHexPublicKey(vault.vaultPubkeyX25519) else {
            phase = .keyMismatch(detail: "The account service returned an invalid vault public key.")
            return
        }

        // Case B & C: Phone is already paired
        if let creds = activeCredentials {
            if creds.vaultPubkeyHex.lowercased() == vaultPubkeyHex {
                if credentialsStore.syncHold != nil {
                    credentialsStore.syncHold = nil
                    trainingSync?.refreshCredentialsIfNeeded()
                }
                // Case B: Same vault & pinned key -> attach existing device with 0 duplicate devices (Spec §8.3 step 2, §13 criterion 10)
                await attachExistingPairedPhone(session: currentSession, vault: vault, credentials: creds)
                await refreshDevicesList()
                return
            } else {
                // Case C: Account switched to a DIFFERENT vault -> stop syncing, NEVER switch automatically (Spec §8.5 step 4, §13 criterion 14)
                stopApprovalPolling()
                credentialsStore.syncHold = currentSession.linkedVaultId == vault.id ? .changedKey : .changedVault
                trainingSync?.unpair()
                if currentSession.linkedVaultId == vault.id {
                    phase = .keyMismatch(detail: Self.changedKey)
                    return
                }
                let prevFp = (try? AccountKeyMatching.publicKeyFingerprint(creds.vaultPubkeyHex)) ?? "UNKNOWN"
                phase = .vaultChanged(
                    VaultSwitchPrompt(
                        previousVaultPubkeyHex: creds.vaultPubkeyHex,
                        previousVaultFingerprint: prevFp,
                        newVault: vault,
                        unsyncedChangeCount: unsyncedChangeCount
                    )
                )
                statusMessage = "Your account now uses a different vault."
                await refreshDevicesList()
                return
            }
        }

        // Case D: Unpaired phone discovered a linked primary vault
        guard autoRequestApproval else { return }
        await requestApproval(for: vault)
    }

    private func attachExistingPairedPhone(
        session currentSession: StoredAccountSession,
        vault: AccountVaultSummary,
        credentials: SyncCredentials
    ) async {
        let pubkeyB64 = credentials.devicePrivateKey.publicKey.rawRepresentation.base64EncodedString()
        let deviceName = deviceDisplayNameProvider()
        do {
            _ = try await controlPlane.attachExistingDevice(
                sessionToken: currentSession.sessionToken,
                body: AttachExistingDeviceRequest(
                    vaultId: vault.id,
                    deviceId: credentials.deviceId,
                    ecosystem: "ios",
                    displayName: deviceName,
                    devicePubkeyX25519: pubkeyB64
                )
            )
            // Best-effort v2 E2EE attach notification to the Mac vault itself.
            try? await pairedVaultClient.attachAccount(
                credentials: credentials,
                accountSub: currentSession.user.googleSub,
                sessionId: currentSession.sessionId
            )

            var updated = currentSession
            updated.linkedVaultId = vault.id
            updated.linkedVaultName = vault.deviceName
            updated.linkedVaultPubkeyHex = credentials.vaultPubkeyHex
            updated.linkedDeviceId = credentials.deviceId
            updated.isAccountLinkedPairing = true
            _ = sessionStore.save(updated)
            session = updated

            phase = .paired(
                vaultName: vault.deviceName,
                vaultFingerprint: vault.verifiedFingerprint,
                accountLinked: true
            )
            statusMessage = "Google account attached to your existing Mac vault pairing."
            await onVaultLinked?(credentials)
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            let fp = (try? AccountKeyMatching.publicKeyFingerprint(credentials.vaultPubkeyHex)) ?? vault.verifiedFingerprint
            phase = .paired(vaultName: vault.deviceName, vaultFingerprint: fp, accountLinked: currentSession.isAccountLinkedPairing)
        } catch {
            errorMessage = Self.accountMessage(error)
        }
    }

    // MARK: - 3. Approval Request, Local Matching Code & Polling (Spec §8.3 steps 3-8)

    func requestApproval(for vault: AccountVaultSummary, isAutomaticRenewal: Bool = false) async {
        guard let currentSession = session, credentialsStore.syncHold == nil else { return }
        // Never create a duplicate approval request if an unexpired one for this vault is already pending.
        if !isAutomaticRenewal,
           case .awaitingApproval(let existing) = phase,
           existing.vault.id == vault.id,
           existing.expiresAt == nil || now() < existing.expiresAt! {
            if approvalPollTask == nil {
                startApprovalPolling(pending: existing, identity: resolveDeviceIdentity())
            }
            return
        }
        if !isAutomaticRenewal {
            automaticRenewalCount = 0
        }
        stopApprovalPolling()
        stopDiscoveryRetries()
        consecutivePollFailures = 0
        errorMessage = nil
        statusMessage = nil

        let identity = resolveDeviceIdentity()
        let deviceName = deviceDisplayNameProvider()

        let created: CreateApprovalRequestResponse
        do {
            created = try await controlPlane.createApprovalRequest(
                sessionToken: currentSession.sessionToken,
                body: CreateApprovalRequestBody(
                    vaultId: vault.id,
                    deviceId: identity.deviceId,
                    ecosystem: "ios",
                    displayName: deviceName,
                    devicePubkeyX25519: identity.publicKeyBase64
                )
            )
        } catch AccountAuthError.sessionExpired {
            accountSessionExpired = true
            errorMessage = AccountAuthError.sessionExpired.localizedDescription
            restoreNonBusyPhase()
            return
        } catch {
            guard !Task.isCancelled, session?.sessionId == currentSession.sessionId else { return }
            errorMessage = Self.accountMessage(error)
            restoreNonBusyPhase()
            consecutiveDiscoveryFailures += 1
            scheduleDiscoveryRetryIfEligible()
            return
        }

        guard !Task.isCancelled, session?.sessionId == currentSession.sessionId else { return }
        // Security invariant (Spec §8.3 step 4 & §13 criterion 8):
        // Compute match_code locally from our own device key and the discovered vault key;
        // never trust the control plane's match_code alone!
        let localMatchCode: String
        do {
            let discoveredHex = try AccountKeyMatching.canonicalHexPublicKey(vault.vaultPubkeyX25519)
            let returnedHex = try AccountKeyMatching.canonicalHexPublicKey(created.vaultPubkeyX25519)
            guard created.vaultId == vault.id, discoveredHex == returnedHex else {
                phase = .keyMismatch(detail: "Vault public key changed between discovery and approval request.")
                return
            }
            localMatchCode = try AccountKeyMatching.matchingCode(
                requestId: created.requestId,
                deviceId: identity.deviceId,
                devicePubkey: identity.publicKeyBase64,
                vaultPubkey: vault.vaultPubkeyX25519
            )
        } catch {
            phase = .keyMismatch(detail: Self.accountMessage(error))
            return
        }

        guard AccountKeyMatching.constantTimeEqual(localMatchCode, created.matchCode) else {
            phase = .keyMismatch(detail: "The connection keys could not be verified.")
            return
        }

        let pending = PendingApprovalState(
            requestId: created.requestId,
            vault: vault,
            deviceId: identity.deviceId,
            matchCode: localMatchCode,
            expiresAt: TrainingSyncTimestamp.parse(created.expiresAt),
            expiresAtISO: created.expiresAt,
            pollIntervalSeconds: max(1, created.pollIntervalSeconds),
            vaultOnline: vault.online
        )
        consecutiveDiscoveryFailures = 0
        phase = .awaitingApproval(pending)
        statusMessage = nil

        startApprovalPolling(pending: pending, identity: identity)
    }

    func stopApprovalPolling() {
        approvalPollTask?.cancel()
        approvalPollTask = nil
    }

    func waitForApprovalPolling() async {
        await approvalPollTask?.value
    }

    private func startApprovalPolling(pending: PendingApprovalState, identity: LocalDeviceIdentity) {
        stopApprovalPolling()
        approvalPollTask = Task { @MainActor [weak self] in
            guard let self else { return }
            while !Task.isCancelled {
                let done = await self.pollApprovalOnce(pending: pending, identity: identity)
                if done || Task.isCancelled { break }
                let delaySeconds = self.consecutivePollFailures > 0
                    ? AccountDiscoveryRetryPolicy.backoffSeconds(
                        attempt: self.consecutivePollFailures,
                        baseSeconds: pending.pollIntervalSeconds
                    )
                    : pending.pollIntervalSeconds
                do {
                    try await self.sleepSeconds(delaySeconds)
                } catch {
                    break
                }
            }
        }
    }

    /// Executes a single poll step for an active pending approval request.
    /// Returns `true` when polling has reached a terminal state.
    @discardableResult
    func pollApprovalOnce(
        pending: PendingApprovalState,
        identity: LocalDeviceIdentity? = nil
    ) async -> Bool {
        guard let currentSession = session else { return true }
        // Ignore stale polls for a superseded approval request so concurrent polls can never double-renew.
        if case .awaitingApproval(let active) = phase, active.requestId != pending.requestId {
            return true
        }
        let resolvedIdentity = identity ?? resolveDeviceIdentity()

        if let expiresAt = pending.expiresAt, now() >= expiresAt {
            // Detach before renewal so requestApproval's stopApprovalPolling() doesn't self-cancel.
            approvalPollTask = nil
            phase = .approvalExpired(vaultName: pending.vault.deviceName)
            statusMessage = "Connection timed out. No data was sent."
            if isAppActive {
                await handleExpiredApprovalForRenewal(vault: pending.vault)
            }
            return true
        }

        let polled: PollApprovalRequestResponse
        do {
            polled = try await controlPlane.pollApprovalRequest(
                sessionToken: currentSession.sessionToken,
                requestId: pending.requestId
            )
            consecutivePollFailures = 0
        } catch AccountAuthError.sessionExpired {
            accountSessionExpired = true
            stopDiscoveryRetries()
            errorMessage = AccountAuthError.sessionExpired.localizedDescription
            return true
        } catch AccountAuthError.unreachable {
            // Transient network error while polling: back off and keep the same unexpired request
            // + matching code so dropped connections recover within the 5-minute claim window.
            consecutivePollFailures += 1
            statusMessage = "Can't reach the account service. Retrying while your request is pending…"
            return false
        } catch let authError as AccountAuthError {
            consecutivePollFailures += 1
            errorMessage = authError.localizedDescription
            return false
        } catch {
            consecutivePollFailures += 1
            statusMessage = "Connection interrupted. Retrying…"
            return false
        }

        // Re-verify after suspension that this task wasn't cancelled and this request wasn't
        // already superseded or handled by another poll.
        if Task.isCancelled { return true }
        switch phase {
        case .awaitingApproval(let active) where active.requestId != pending.requestId:
            return true
        case .approvalExpired, .approvalDenied, .paired:
            return true
        default:
            break
        }

        guard session?.sessionId == currentSession.sessionId else { return true }
        guard polled.requestId == pending.requestId, polled.vaultId == pending.vault.id else {
            phase = .keyMismatch(detail: "The connection response did not match this Mac vault.")
            return true
        }
        errorMessage = nil
        switch polled.status {
        case .pending:
            statusMessage = nil
            return false
        case .denied:
            stopDiscoveryRetries()
            phase = .approvalDenied(vaultName: pending.vault.deviceName)
            statusMessage = "The Mac declined the connection. No data was sent."
            return true
        case .expired:
            // Detach before renewal so requestApproval's stopApprovalPolling() doesn't self-cancel.
            approvalPollTask = nil
            phase = .approvalExpired(vaultName: pending.vault.deviceName)
            statusMessage = "Connection timed out. No data was sent."
            if isAppActive {
                await handleExpiredApprovalForRenewal(vault: pending.vault)
            }
            return true
        case .completed:
            if isPaired {
                return true
            }
            phase = .approvalExpired(vaultName: pending.vault.deviceName)
            statusMessage = "Connection timed out before credentials were saved. Retrying automatically."
            consecutiveDiscoveryFailures += 1
            scheduleDiscoveryRetryIfEligible()
            return true
        case .approved:
            guard let sealed = polled.sealedEnrollment else {
                // Spec §8.3 step 7 & §13 criterion 8: Never enroll without a vault-sealed v2 E2EE payload.
                phase = .keyMismatch(detail: "The Mac did not send encrypted credentials.")
                return true
            }
            do {
                let decrypted = try SealedEnrollmentCrypto.openOnPhone(
                    envelope: sealed,
                    devicePrivateKey: resolvedIdentity.privateKey,
                    expectedVaultPubkey: pending.vault.vaultPubkeyX25519,
                    requestId: pending.requestId,
                    deviceId: resolvedIdentity.deviceId,
                    expectedMatchCode: pending.matchCode
                )
                let vaultPubkeyHex = try AccountKeyMatching.canonicalHexPublicKey(decrypted.vaultPubkeyX25519)
                guard decrypted.vaultId == nil || decrypted.vaultId == pending.vault.id else {
                    phase = .keyMismatch(detail: "The encrypted response came from a different Mac vault.")
                    return true
                }

                let credentials = SyncCredentials(
                    baseURL: controlPlane.baseURL.appending(path: "phone"),
                    deviceId: resolvedIdentity.deviceId,
                    deviceToken: decrypted.deviceToken,
                    vaultPubkeyHex: vaultPubkeyHex,
                    devicePrivateKey: resolvedIdentity.privateKey
                )
                guard credentialsStore.save(credentials) else {
                    errorMessage = "Couldn't store your vault credentials in Keychain. Unlock this iPhone and retry."
                    return false
                }
                activeCredentials = credentials

                var updatedSession = currentSession
                updatedSession.linkedVaultId = pending.vault.id
                updatedSession.linkedVaultName = pending.vault.deviceName
                updatedSession.linkedVaultPubkeyHex = vaultPubkeyHex
                updatedSession.linkedDeviceId = resolvedIdentity.deviceId
                updatedSession.isAccountLinkedPairing = true
                _ = sessionStore.save(updatedSession)
                session = updatedSession

                // Start normal E2EE v2 sync and upload any offline edits queued before pairing.
                trainingSync?.configurePairing(credentials: credentials, triggerSync: triggerSyncOnPairing)

                phase = .paired(
                    vaultName: pending.vault.deviceName,
                    vaultFingerprint: pending.vault.verifiedFingerprint,
                    accountLinked: true
                )
                stopDiscoveryRetries()
                stopPathMonitor()
                consecutiveDiscoveryFailures = 0
                consecutivePollFailures = 0
                automaticRenewalCount = 0
                statusMessage = "Paired with \(pending.vault.deviceName) using end-to-end encryption."
                // Set the terminal phase before suspending. Sign-out or revocation can occur during ACK.
                _ = try? await controlPlane.ackApprovalRequest(
                    sessionToken: currentSession.sessionToken,
                    requestId: pending.requestId
                )
                guard isPaired, session?.sessionId == currentSession.sessionId else { return true }
                await onVaultLinked?(credentials)
                await refreshDevicesList()
                return true
            } catch let keyError as AccountKeyError {
                phase = .keyMismatch(detail: keyError.localizedDescription)
                errorMessage = keyError.localizedDescription
                return true
            } catch {
                phase = .keyMismatch(detail: Self.accountMessage(error))
                errorMessage = Self.accountMessage(error)
                return true
            }
        }
    }

    // MARK: - 4. Changing Primary Vault (Explicit Confirmation Required — Spec §8.5 step 4)

    func confirmSwitchToNewVault() async {
        guard case .vaultChanged(let prompt) = phase else { return }
        stopApprovalPolling()
        errorMessage = nil
        statusMessage = nil

        // Remove old pinned vault credentials (all local workouts & pending queue stay on device!).
        credentialsStore.clear()
        credentialsStore.syncHold = nil
        activeCredentials = nil
        trainingSync?.unpair()
        onVaultUnlinked?()

        if var currentSession = session {
            currentSession.linkedVaultId = nil
            currentSession.linkedVaultName = nil
            currentSession.linkedVaultPubkeyHex = nil
            currentSession.isAccountLinkedPairing = false
            _ = sessionStore.save(currentSession)
            session = currentSession
        }

        await requestApproval(for: prompt.newVault)
    }

    // MARK: - 6. Devices & Revocation (Spec §8.4, §13 criterion 12)

    func refreshDevicesList() async {
        guard let currentSession = session else {
            linkedDevices = []
            return
        }
        do {
            let response = try await controlPlane.listDevices(sessionToken: currentSession.sessionToken)
            linkedDevices = response.devices
            accountSessionExpired = false
        } catch AccountAuthError.sessionExpired {
            accountSessionExpired = true
        } catch {
            // Non-fatal while offline.
        }
    }

    /// Revokes another device using an E2EE request to the Mac Vault when paired, and/or via the
    /// account control plane (Spec §8.4).
    @discardableResult
    func revokeOtherDevice(_ device: AccountDeviceView) async -> Bool {
        guard device.isActive, !device.deviceId.isEmpty,
              device.deviceId != activeCredentials?.deviceId,
              device.deviceId != session?.linkedDeviceId else { return false }
        isBusy = true
        errorMessage = nil
        defer { isBusy = false }

        var vaultRevoked = false
        if let creds = activeCredentials {
            do {
                try await pairedVaultClient.revokeDevice(
                    credentials: creds,
                    targetDeviceId: device.deviceId,
                    reason: "revoked_by_paired_phone"
                )
                vaultRevoked = true
            } catch SyncClientError.deviceRevoked {
                handleLocalDeviceRevoked()
                return false
            } catch {
                // Fall through to control-plane revocation so the vault enforces it on reconnect.
            }
        }

        var controlPlaneRevoked = false
        if let currentSession = session {
            do {
                _ = try await controlPlane.revokeDevice(
                    sessionToken: currentSession.sessionToken,
                    deviceId: device.deviceId,
                    reason: "account_session"
                )
                controlPlaneRevoked = true
            } catch AccountAuthError.deviceNotFound {
                controlPlaneRevoked = vaultRevoked
            } catch AccountAuthError.sessionExpired {
                accountSessionExpired = true
            } catch {
                // Handled below
            }
        }

        if vaultRevoked || controlPlaneRevoked {
            statusMessage = "Revoked \(device.modelName) (…\(device.shortID)). It must sign in again to reconnect."
            await refreshDevicesList()
            return true
        }

        errorMessage = "Couldn't revoke \(device.displayName) while offline. Try again when connected."
        return false
    }

    private func handleAccountRouteChange(_ change: AccountRouteError) {
        stopApprovalPolling()
        stopAllDiscoveryWork()
        onVaultUnlinked?()
        if change == .replaced {
            // Preserve the pin until discovery identifies the replacement and
            // the user explicitly confirms switching to the new vault.
            credentialsStore.syncHold = .changedVault
            syncInitialPhase()
            if isSignedIn {
                triggerForegroundDiscovery { await $0.discoverVaultAndReconcile() }
            }
        } else {
            credentialsStore.clear()
            activeCredentials = nil
            primaryVault = nil
            if var current = session {
                current.linkedVaultId = nil
                current.linkedVaultName = nil
                current.linkedVaultPubkeyHex = nil
                current.isAccountLinkedPairing = false
                _ = sessionStore.save(current)
                session = current
            }
            phase = .noVaultLinked
            statusMessage = "Your Mac vault was unlinked. Your local workouts stay on this iPhone."
        }
    }

    /// Called when the Mac Vault rejects this phone's sync request with HTTP 401/403 (Spec §8.4, §13 criterion 12).
    func handleLocalDeviceRevoked() {
        stopApprovalPolling()
        stopAllDiscoveryWork()
        stopPathMonitor()
        credentialsStore.clear()
        activeCredentials = nil
        trainingSync?.unpair()
        onVaultUnlinked?()

        // A revoked phone must authenticate again. Never use a stale session to auto-enroll on launch.
        sessionStore.clear()
        session = nil
        primaryVault = nil
        linkedDevices = []
        credentialsStore.syncHold = .revoked
        phase = .revoked(message: Self.removed)
        statusMessage = nil
    }

    // MARK: - 7. Sign Out & Sign Out Everywhere (Spec §8.4, §13 criterion 13)

    /// Signs out on this phone: asks the vault & control plane to revoke this phone if reachable,
    /// deletes local account session and vault credentials, stops sync, and preserves all local data.
    func signOut() async {
        stopApprovalPolling()
        stopAllDiscoveryWork()
        stopPathMonitor()
        consecutiveDiscoveryFailures = 0
        consecutivePollFailures = 0
        automaticRenewalCount = 0
        isBusy = true
        errorMessage = nil
        defer { isBusy = false }

        var remoteUnreachable = false
        let existingCreds = activeCredentials ?? credentialsStore.load()
        let existingSession = session

        // 1. Best-effort encrypted revocation at the Mac Vault
        if let creds = existingCreds {
            do {
                try await pairedVaultClient.revokeDevice(
                    credentials: creds,
                    targetDeviceId: creds.deviceId,
                    reason: "phone_sign_out"
                )
            } catch {
                remoteUnreachable = true
            }
        }

        // 2. Best-effort control-plane device revocation + session logout
        if let existingSession {
            if let deviceId = existingCreds?.deviceId ?? existingSession.linkedDeviceId {
                do {
                    _ = try await controlPlane.revokeDevice(
                        sessionToken: existingSession.sessionToken,
                        deviceId: deviceId,
                        reason: "phone_sign_out"
                    )
                } catch AccountAuthError.deviceNotFound, AccountAuthError.sessionExpired {
                    // Already removed or expired
                } catch {
                    remoteUnreachable = true
                }
            }
            do {
                _ = try await controlPlane.logout(sessionToken: existingSession.sessionToken)
            } catch AccountAuthError.sessionExpired {
                // Already expired
            } catch {
                remoteUnreachable = true
            }
        }

        // 3. Always clear local account session and vault credentials, and stop sync (even offline!)
        sessionStore.clear()
        credentialsStore.clear()
        session = nil
        activeCredentials = nil
        primaryVault = nil
        linkedDevices = []
        accountSessionExpired = false
        trainingSync?.unpair()
        onVaultUnlinked?()
        phase = .idle

        if remoteUnreachable {
            statusMessage = "Signed out on this iPhone. Couldn't reach your Mac vault or account service — revoke this phone on your Mac if needed. Local workouts stay on this iPhone."
        } else {
            statusMessage = "Signed out and stopped sync. Your local workouts stay on this iPhone."
        }
    }

    /// Ends all account sessions (web + phones) and queues revocation of all account-linked phones.
    @discardableResult
    func signOutEverywhere() async -> Bool {
        guard let currentSession = session else { return false }
        stopApprovalPolling()
        stopAllDiscoveryWork()
        stopPathMonitor()
        isBusy = true
        errorMessage = nil
        defer { isBusy = false }

        do {
            let result = try await controlPlane.logoutEverywhere(sessionToken: currentSession.sessionToken)
            let wasAccountLinked = currentSession.isAccountLinkedPairing
            sessionStore.clear()
            session = nil
            primaryVault = nil
            linkedDevices = []
            accountSessionExpired = false

            if wasAccountLinked {
                credentialsStore.clear()
                activeCredentials = nil
                trainingSync?.unpair()
                onVaultUnlinked?()
                phase = .idle
            } else {
                // Manually paired phone that was never linked to the account stays unaffected.
                syncInitialPhase()
            }

            statusMessage = "Signed out everywhere (\(result.revokedSessions) session(s), \(result.revokedDevices) account-linked device(s) revoked). Local data stays on this iPhone."
            return true
        } catch AccountAuthError.sessionExpired {
            accountSessionExpired = true
            errorMessage = AccountAuthError.sessionExpired.localizedDescription
            return false
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            return false
        } catch {
            errorMessage = Self.accountMessage(error)
            return false
        }
    }

    // MARK: - 8. Unlink Primary Vault (Spec §8.5 step 6, §13 criterion 15)

    @discardableResult
    func unlinkPrimaryVault() async -> Bool {
        guard let currentSession = session, let vaultId = primaryVault?.id ?? currentSession.linkedVaultId else {
            return false
        }
        stopApprovalPolling()
        isBusy = true
        errorMessage = nil
        defer { isBusy = false }

        do {
            _ = try await controlPlane.unlinkVault(sessionToken: currentSession.sessionToken, vaultId: vaultId)
            primaryVault = nil

            var updatedSession = currentSession
            let wasAccountLinked = currentSession.isAccountLinkedPairing
            updatedSession.linkedVaultId = nil
            updatedSession.linkedVaultName = nil
            updatedSession.linkedVaultPubkeyHex = nil
            updatedSession.isAccountLinkedPairing = false
            _ = sessionStore.save(updatedSession)
            session = updatedSession

            if wasAccountLinked {
                credentialsStore.clear()
                activeCredentials = nil
                trainingSync?.unpair()
                onVaultUnlinked?()
                phase = .noVaultLinked
            } else {
                syncInitialPhase()
            }

            statusMessage = "Vault unlinked from your Google account. Link your Mac vault first to resume automatic discovery."
            await refreshDevicesList()
            return true
        } catch AccountAuthError.sessionExpired {
            accountSessionExpired = true
            errorMessage = AccountAuthError.sessionExpired.localizedDescription
            return false
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            return false
        } catch {
            errorMessage = Self.accountMessage(error)
            return false
        }
    }

    /// Disconnects a manual-only pairing locally while keeping all local workouts intact.
    func disconnectManualPairing() {
        stopApprovalPolling()
        credentialsStore.clear()
        activeCredentials = nil
        trainingSync?.unpair()
        onVaultUnlinked?()
        phase = session != nil && primaryVault == nil ? .noVaultLinked : .idle
        statusMessage = "Disconnected from Mac vault. Local workouts stay on this iPhone."
    }

    /// Clears all local account & pairing credentials during full app reset.
    func clearLocalCredentialsForAppReset() {
        stopApprovalPolling()
        stopAllDiscoveryWork()
        stopPathMonitor()
        consecutiveDiscoveryFailures = 0
        consecutivePollFailures = 0
        automaticRenewalCount = 0
        sessionStore.clear()
        credentialsStore.clear()
        identityStore.clear()
        session = nil
        activeCredentials = nil
        primaryVault = nil
        linkedDevices = []
        accountSessionExpired = false
        trainingSync?.unpair()
        onVaultUnlinked?()
        phase = .idle
        statusMessage = nil
        errorMessage = nil
    }

    // MARK: - Helpers

    private func resolveDeviceIdentity() -> LocalDeviceIdentity {
        if let existing = activeCredentials ?? credentialsStore.load() {
            return LocalDeviceIdentity(deviceId: existing.deviceId, privateKey: existing.devicePrivateKey)
        }
        return identityStore.loadOrCreate(defaultDeviceIdPrefix: "ios")
    }

    private func restoreNonBusyPhase() {
        if credentialsStore.syncHold != nil {
            syncInitialPhase()
            return
        }
        if let creds = activeCredentials {
            let fp = (try? AccountKeyMatching.publicKeyFingerprint(creds.vaultPubkeyHex)) ?? ""
            let isLinked = session?.isAccountLinkedPairing == true
                && session?.linkedVaultPubkeyHex?.lowercased() == creds.vaultPubkeyHex.lowercased()
            phase = .paired(
                vaultName: primaryVault?.deviceName ?? session?.linkedVaultName,
                vaultFingerprint: fp,
                accountLinked: isLinked
            )
        } else if session != nil && primaryVault == nil {
            phase = .noVaultLinked
        } else {
            phase = .idle
        }
    }
}
