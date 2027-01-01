import Foundation
import Observation
import PulseBridgeKit

/// A personal key never enters app configuration, preferences, workout files
/// or an exported backup. Look up only metadata until the user taps Start.
///
/// When paired to a Mac vault, the vault is the source of truth and this phone
/// keeps a device-only 7-day cache synced over E2EE v2. When unpaired (offline
/// mode), the key stays local in this iPhone's Keychain.
@MainActor @Observable
final class LiveAccess {
    let coordinator: VaultAIKeyCoordinator

    var configured: Bool { coordinator.configured }
    var isCacheExpired: Bool { coordinator.isCacheExpired }
    var hasKeyOrExpiredCache: Bool { coordinator.hasKeyOrExpiredCache }
    var metadata: AIProviderKeyMetadata { coordinator.metadata }
    var isPaired: Bool { coordinator.isPaired }
    var linkNotice: String? { coordinator.linkNotice }
    var lastError: String? { coordinator.lastError }

    init(
        credentialsProvider: @escaping @Sendable () -> SyncCredentials? = { nil },
        client: any VaultAIKeysTransporting = VaultAIKeysClient(),
        now: @escaping @Sendable () -> Date = { .now }
    ) {
        let account: String
        #if DEBUG
        if let key = ProcessInfo.processInfo.environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil {
            account = "uitest-" + key
        } else {
            account = "personal"
        }
        #else
        account = "personal"
        #endif
        self.coordinator = VaultAIKeyCoordinator(
            storage: KeychainAIKeyStore(account: account),
            client: client,
            credentialsProvider: credentialsProvider,
            now: now
        )
    }

    func updateCredentialsProvider(_ provider: @escaping @Sendable () -> SyncCredentials?) {
        coordinator.updateCredentialsProvider(provider)
    }

    func refresh() {
        coordinator.refresh()
    }

    /// Synchronous offline save (used when unpaired or in legacy call sites).
    func save(_ raw: String) -> Bool {
        coordinator.saveLocalOffline(raw)
    }

    /// Async save: uploads to Mac vault over E2EE v2 when paired, or saves locally when offline.
    @discardableResult
    func saveKey(_ raw: String) async -> Bool {
        await coordinator.saveKey(raw)
    }

    /// The only caller is the authenticated, fixed-host socket.
    func credential() throws -> String {
        try coordinator.credential()
    }

    /// Synchronous local forget (used when offline or resetting all local data).
    func forget() -> Bool {
        coordinator.forgetLocalOnly()
    }

    /// Async remove: deletes from Mac vault over E2EE v2 when paired, or deletes locally when offline.
    @discardableResult
    func forgetKey() async -> Bool {
        await coordinator.forgetKey()
    }

    /// Hook called on link or pair (Google approval, manual pairing, or onboarding v2 #84).
    @discardableResult
    func onVaultLinked(credentials: SyncCredentials) async -> AIKeyLinkOutcome {
        await coordinator.onVaultLinked(credentials: credentials)
    }

    /// Alias hook for onboarding v2 (#84).
    @discardableResult
    func onPaired(credentials: SyncCredentials) async -> AIKeyLinkOutcome {
        await coordinator.onPaired(credentials: credentials)
    }

    /// Refreshes the 7-day cache and picks up key rotations or removals from the vault.
    func syncIfPaired(credentials: SyncCredentials? = nil) async {
        _ = await coordinator.syncWithVault(credentials: credentials)
    }

    /// Immediately clears the phone's cached vault key on revoke, sign-out, or unlink.
    func clearVaultCache() {
        coordinator.clearVaultCache()
    }

    func dismissLinkNotice() {
        coordinator.dismissLinkNotice()
    }
}
