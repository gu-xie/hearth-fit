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
    case relayRequired(vault: AccountVaultSummary)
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
/// enrollment completion, paired-phone peer approvals/revocations, sign-out (with unsynced-data
/// warning), vault switching, unlinking, and manual QR/code fallback.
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
    private let manualPairingClient: ManualVaultPairingClient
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
    private(set) var linkedDevices: [AccountDeviceView] = []
    private(set) var pendingPeerApprovals: [VerifiedPendingPeerApproval] = []
    private(set) var isLoadingPeerApprovals: Bool = false
    private(set) var manualPairingState = PairingStateMachine()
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

    /// Hook invoked when this phone completes linking or pairing (Google approval, manual pairing,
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

    var settingsSummary: String {
        if case .vaultChanged = phase {
            return "Vault changed · Confirm"
        }
        if case .revoked = phase {
            return "Revoked · Pair again"
        }
        if case .awaitingApproval(let pending) = phase {
            return "Waiting · \(pending.matchCode)"
        }
        if !pendingPeerApprovals.isEmpty {
            let n = pendingPeerApprovals.count
            return n == 1 ? "1 phone waiting" : "\(n) phones waiting"
        }
        if let session {
            if accountSessionExpired {
                return "\(session.user.email) · Sign in again"
            }
            if let vaultName = primaryVault?.deviceName ?? session.linkedVaultName, isPaired {
                return "\(session.user.email) · \(vaultName)"
            }
            return session.user.email
        }
        if isPaired {
            return "Paired manually"
        }
        return "Not linked · Offline"
    }

    init(
        controlPlane: AccountControlPlaneClient = AccountControlPlaneClient(),
        pairedVaultClient: PairedVaultAccountClient = PairedVaultAccountClient(),
        manualPairingClient: ManualVaultPairingClient = ManualVaultPairingClient(),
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
        self.manualPairingClient = manualPairingClient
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

        trainingSync?.onDeviceRevoked = { [weak self] in
            self?.handleLocalDeviceRevoked()
        }
    }

    private func syncInitialPhase() {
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
        stopApprovalPolling()
        stopDiscoveryRetries()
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
            errorMessage = error.localizedDescription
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
            errorMessage = error.localizedDescription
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
            errorMessage = error.localizedDescription
            restoreNonBusyPhase()
            return false
        }

        await discoverVaultAndReconcile(autoRequestApproval: true)
        return true
    }

    // MARK: - 2. Automatic Vault Discovery & Reconciliation (Spec §8.3, §8.5)

    private var isAutoRetryBlockedPhase: Bool {
        switch phase {
        case .approvalDenied, .revoked, .keyMismatch, .vaultChanged, .relayRequired, .paired:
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
        let delaySecs = AccountDiscoveryRetryPolicy.backoffSeconds(attempt: attempt)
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
        guard isSignedIn, !isPaired else { return }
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

        if case .approvalExpired = phase {
            guard automaticRenewalCount < AccountDiscoveryRetryPolicy.maxAutomaticRenewals else {
                return
            }
            triggerForegroundDiscovery { controller in
                if let vault = controller.primaryVault {
                    await controller.handleExpiredApprovalForRenewal(vault: vault)
                } else {
                    await controller.discoverVaultAndReconcile(autoRequestApproval: true)
                }
            }
            return
        }

        // Signed in & unpaired in .idle / .noVaultLinked / .discoveringVault: retry discovery immediately.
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
            guard shouldRetry, isAppActive, !accountSessionExpired, !isAutoRetryBlockedPhase else {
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
            } else if case .approvalExpired = phase {
                guard automaticRenewalCount < AccountDiscoveryRetryPolicy.maxAutomaticRenewals else { return }
                triggerForegroundDiscovery { controller in
                    if let vault = controller.primaryVault {
                        await controller.handleExpiredApprovalForRenewal(vault: vault)
                    } else {
                        await controller.discoverVaultAndReconcile(autoRequestApproval: true)
                    }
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
            statusMessage = "Approval request expired. Request approval from Settings when ready."
            return
        }
        automaticRenewalCount += 1
        await requestApproval(for: vault, isAutomaticRenewal: true)
    }

    /// Refreshes account/vault state when the user opens Account & Vault settings.
    /// Performs zero network calls when both signed out and unpaired (offline-first).
    func refreshOnOpen() async {
        if isSignedIn {
            if case .awaitingApproval = phase {
                // Keep active approval polling undisturbed
            } else {
                await discoverVaultAndReconcile(autoRequestApproval: false)
            }
        }
        if isPaired {
            await refreshPendingPeerApprovals()
        }
    }

    func discoverVaultAndReconcile(autoRequestApproval: Bool = true) async {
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
        if !isPaired {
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
            errorMessage = error.localizedDescription
            restoreNonBusyPhase()
            if !isPaired {
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            return
        }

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
                statusMessage = "Link your Mac vault first to use automatic discovery. Your manual pairing stays active."
            } else {
                phase = .noVaultLinked
                consecutiveDiscoveryFailures += 1
                scheduleDiscoveryRetryIfEligible()
            }
            await refreshDevicesList()
            return
        }

        consecutiveDiscoveryFailures = 0
        stopDiscoveryRetries()

        guard let vaultPubkeyHex = try? AccountKeyMatching.canonicalHexPublicKey(vault.vaultPubkeyX25519) else {
            phase = .keyMismatch(detail: "The account service returned an invalid vault public key.")
            return
        }

        // Case B & C: Phone is already paired
        if let creds = activeCredentials {
            if creds.vaultPubkeyHex.lowercased() == vaultPubkeyHex {
                // Case B: Same vault & pinned key -> attach existing device with 0 duplicate devices (Spec §8.3 step 2, §13 criterion 10)
                await attachExistingPairedPhone(session: currentSession, vault: vault, credentials: creds)
                await refreshDevicesList()
                await refreshPendingPeerApprovals()
                return
            } else {
                // Case C: Account switched to a DIFFERENT vault -> stop syncing, NEVER switch automatically (Spec §8.5 step 4, §13 criterion 14)
                stopApprovalPolling()
                trainingSync?.unpair()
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
        await refreshDevicesList()
        guard autoRequestApproval else { return }

        // Spec §9: If vault has no relay configured (LAN/Tailscale-only), do not auto-enable relay.
        if vault.relayUrl == nil || vault.relayUrl?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == true {
            phase = .relayRequired(vault: vault)
            statusMessage = "Automatic pairing needs the relay enabled on your Mac vault. You can still pair manually over LAN or Tailscale."
            return
        }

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
            errorMessage = error.localizedDescription
        }
    }

    // MARK: - 3. Approval Request, Local Matching Code & Polling (Spec §8.3 steps 3-8)

    func requestApproval(for vault: AccountVaultSummary, isAutomaticRenewal: Bool = false) async {
        guard let currentSession = session else { return }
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
        } catch let authError as AccountAuthError {
            errorMessage = authError.localizedDescription
            restoreNonBusyPhase()
            return
        } catch {
            errorMessage = error.localizedDescription
            restoreNonBusyPhase()
            return
        }

        // Security invariant (Spec §8.3 step 4 & §13 criterion 8):
        // Compute match_code locally from our own device key and the discovered vault key;
        // never trust the control plane's match_code alone!
        let localMatchCode: String
        do {
            let discoveredHex = try AccountKeyMatching.canonicalHexPublicKey(vault.vaultPubkeyX25519)
            let returnedHex = try AccountKeyMatching.canonicalHexPublicKey(created.vaultPubkeyX25519)
            guard discoveredHex == returnedHex else {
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
            phase = .keyMismatch(detail: error.localizedDescription)
            return
        }

        guard AccountKeyMatching.constantTimeEqual(localMatchCode, created.matchCode) else {
            phase = .keyMismatch(detail: "Matching key code verification failed. Do not approve this request.")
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
        phase = .awaitingApproval(pending)
        if !vault.online {
            statusMessage = "Can't reach your Mac vault right now. Your request stays pending until it expires."
        }

        startApprovalPolling(pending: pending, identity: identity)
    }

    func cancelApprovalRequest() {
        stopApprovalPolling()
        stopDiscoveryRetries()
        statusMessage = nil
        errorMessage = nil
        restoreNonBusyPhase()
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
            statusMessage = "Approval request expired. No data was sent."
            if isAppActive && automaticRenewalCount < AccountDiscoveryRetryPolicy.maxAutomaticRenewals {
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

        switch polled.status {
        case .pending:
            return false
        case .denied:
            stopDiscoveryRetries()
            phase = .approvalDenied(vaultName: pending.vault.deviceName)
            statusMessage = "Approval was denied. No device was enrolled and no data was sent."
            return true
        case .expired:
            // Detach before renewal so requestApproval's stopApprovalPolling() doesn't self-cancel.
            approvalPollTask = nil
            phase = .approvalExpired(vaultName: pending.vault.deviceName)
            statusMessage = "Approval request expired. No device was enrolled and no data was sent."
            if isAppActive && automaticRenewalCount < AccountDiscoveryRetryPolicy.maxAutomaticRenewals {
                await handleExpiredApprovalForRenewal(vault: pending.vault)
            }
            return true
        case .completed:
            if isPaired {
                return true
            }
            phase = .approvalExpired(vaultName: pending.vault.deviceName)
            statusMessage = "Enrollment window closed before credentials were saved. Request a new approval."
            return true
        case .approved:
            guard let sealed = polled.sealedEnrollment else {
                // Spec §8.3 step 7 & §13 criterion 8: Never enroll without a vault-sealed v2 E2EE payload.
                phase = .keyMismatch(detail: "Approval did not include a vault-sealed enrollment payload.")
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
                let relayString = decrypted.relayUrl?.trimmingCharacters(in: .whitespacesAndNewlines)
                    ?? pending.vault.relayUrl?.trimmingCharacters(in: .whitespacesAndNewlines)
                guard let relayString, !relayString.isEmpty,
                      let baseURL = URL(string: relayString),
                      VaultEndpointPolicy.isAllowedBaseURL(baseURL)
                else {
                    phase = .relayRequired(vault: pending.vault)
                    errorMessage = "Vault enrollment did not provide a valid HTTPS relay address."
                    return true
                }

                let credentials = SyncCredentials(
                    baseURL: baseURL,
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

                // Acknowledge receipt so control plane scrubs sealed_enrollment from D1.
                _ = try? await controlPlane.ackApprovalRequest(
                    sessionToken: currentSession.sessionToken,
                    requestId: pending.requestId
                )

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
                await onVaultLinked?(credentials)
                await refreshDevicesList()
                return true
            } catch let keyError as AccountKeyError {
                phase = .keyMismatch(detail: keyError.localizedDescription)
                errorMessage = keyError.localizedDescription
                return true
            } catch {
                phase = .keyMismatch(detail: error.localizedDescription)
                errorMessage = error.localizedDescription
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

        if prompt.newVault.relayUrl == nil || prompt.newVault.relayUrl?.isEmpty == true {
            phase = .relayRequired(vault: prompt.newVault)
            statusMessage = "Automatic pairing needs the relay enabled on your new Mac vault."
            return
        }

        await requestApproval(for: prompt.newVault)
    }

    // MARK: - 5. Approving / Denying Another Phone (From an Already Paired Phone — Spec §8.3 step 5)

    func refreshPendingPeerApprovals() async {
        guard let creds = activeCredentials else {
            pendingPeerApprovals = []
            return
        }
        isLoadingPeerApprovals = true
        defer { isLoadingPeerApprovals = false }
        do {
            pendingPeerApprovals = try await pairedVaultClient.fetchPendingEnrollments(credentials: creds)
        } catch SyncClientError.deviceRevoked {
            handleLocalDeviceRevoked()
        } catch {
            // Vault may be offline or not running account routes yet; keep existing list clean.
        }
    }

    @discardableResult
    func decidePeerApproval(_ approval: VerifiedPendingPeerApproval, approve: Bool) async -> Bool {
        guard let creds = activeCredentials else {
            errorMessage = "Only an already paired phone can approve another phone."
            return false
        }
        isBusy = true
        errorMessage = nil
        defer { isBusy = false }

        do {
            try await pairedVaultClient.decideEnrollment(
                credentials: creds,
                requestId: approval.requestId,
                approve: approve,
                matchingCode: approve ? approval.localMatchCode : nil
            )
            pendingPeerApprovals.removeAll { $0.requestId == approval.requestId }
            statusMessage = approve
                ? "Approved \(approval.displayName) with matching code \(approval.localMatchCode)."
                : "Denied pairing request from \(approval.displayName)."
            await refreshDevicesList()
            return true
        } catch SyncClientError.deviceRevoked {
            handleLocalDeviceRevoked()
            return false
        } catch {
            errorMessage = "Couldn't send your decision to the Mac vault. Check that your vault is online."
            return false
        }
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
            statusMessage = "Revoked \(device.displayName). Its next sync will fail and it will require a new approval to pair again."
            await refreshDevicesList()
            return true
        }

        errorMessage = "Couldn't revoke \(device.displayName) while offline. Try again when connected."
        return false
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
        pendingPeerApprovals = []

        if var currentSession = session {
            currentSession.linkedVaultId = nil
            currentSession.linkedVaultName = nil
            currentSession.linkedVaultPubkeyHex = nil
            currentSession.isAccountLinkedPairing = false
            _ = sessionStore.save(currentSession)
            session = currentSession
        }

        let msg = "This phone was revoked on your Mac vault. Your local workouts stay on this iPhone. Sign in and request approval to pair again."
        phase = .revoked(message: msg)
        statusMessage = msg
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
        pendingPeerApprovals = []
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
            pendingPeerApprovals = []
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
            errorMessage = error.localizedDescription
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
                pendingPeerApprovals = []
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
            errorMessage = error.localizedDescription
            return false
        }
    }

    // MARK: - 9. Manual QR / Code Pairing Fallback (Spec §6, §8.1, §13 criterion 11)

    /// Completes manual pairing directly against the Mac vault over LAN/Tailscale/relay with
    /// zero Google account and zero control-plane calls.
    @discardableResult
    func pairManually(payload: ManualPairingPayload) async -> Bool {
        stopApprovalPolling()
        errorMessage = nil
        statusMessage = nil
        isBusy = true
        defer { isBusy = false }

        manualPairingState.enterCode()
        guard let token = manualPairingState.beginExchange() else {
            errorMessage = "A pairing exchange is already in progress."
            return false
        }

        let identity = resolveDeviceIdentity()
        do {
            let credentials = try await manualPairingClient.pairComplete(
                payload: payload,
                deviceId: identity.deviceId,
                displayName: deviceDisplayNameProvider(),
                devicePrivateKey: identity.privateKey
            )
            guard manualPairingState.completeExchange(generation: token) else {
                errorMessage = "Pairing expired or was superseded. Please retry with a fresh code."
                return false
            }
            guard credentialsStore.save(credentials) else {
                errorMessage = "Couldn't store your vault credentials in Keychain."
                return false
            }
            activeCredentials = credentials

            if var currentSession = session {
                currentSession.isAccountLinkedPairing = false
                _ = sessionStore.save(currentSession)
                session = currentSession
            }

            trainingSync?.configurePairing(credentials: credentials, triggerSync: triggerSyncOnPairing)
            phase = .paired(
                vaultName: nil,
                vaultFingerprint: payload.vaultPubkeyFingerprint,
                accountLinked: false
            )
            statusMessage = "Paired manually with end-to-end encryption."
            await onVaultLinked?(credentials)
            return true
        } catch SyncClientError.vaultPubkeyMismatch {
            manualPairingState.markFingerprintMismatch()
            phase = .keyMismatch(detail: "The vault's public key did not match the scanned code.")
            errorMessage = "Vault public key mismatch. Do not trust this pairing."
            return false
        } catch SyncClientError.httpError(410) {
            manualPairingState.markExpired()
            errorMessage = "That pairing code expired. Generate a fresh code on your Mac vault."
            return false
        } catch {
            errorMessage = "Couldn't complete manual pairing. Check the URL, code, and network connection."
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
        pendingPeerApprovals = []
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
        pendingPeerApprovals = []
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
