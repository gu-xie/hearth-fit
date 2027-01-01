import SwiftUI
import UIKit

/// Presentation mode when opening `AccountVaultSheet` from an unpaired connection banner
/// on Today or Health (on both compact iPhone and wide iPhone Duo).
enum AccountConnectionSheetMode: String, Identifiable {
    case automatic
    case automaticAutoSignIn

    var id: String { rawValue }
}

/// Modal wrapper for presenting `AccountVaultView` from the unpaired connection banner
/// (never shown automatically at launch).
struct AccountVaultSheet: View {
    @Environment(\.dismiss) private var dismiss
    let initialMode: AccountConnectionSheetMode

    init(initialMode: AccountConnectionSheetMode = .automatic) {
        self.initialMode = initialMode
    }

    var body: some View {
        NavigationStack {
            AccountVaultView(
                autoStartSignIn: initialMode == .automaticAutoSignIn
            )
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { dismiss() }
                            .accessibilityIdentifier("account.sheet.done")
                    }
                }
        }
    }
}

/// Full Account & Mac Vault connection screen shared across Settings and the unpaired
/// connection screen on both iPhone and iPhone Duo.
struct AccountVaultView: View {
    @Environment(AccountVaultController.self) private var account
    @Environment(TrainingSyncController.self) private var trainingSync
    @Environment(LiveAccess.self) private var liveAccess
    @Environment(OnboardingV2Store.self) private var onboarding
    @Environment(AppleHealthImport.self) private var healthImport

    var autoStartSignIn: Bool = false

    @State private var didAutoStartSignIn = false
    @State private var alsoSyncOfflineHealth = false
    @State private var confirmSignOut = false
    @State private var confirmSignOutEverywhere = false
    @State private var confirmUnlinkVault = false
    @State private var confirmDisconnectManual = false

    var body: some View {
        Form {
            if let error = account.errorMessage, !error.isEmpty {
                Section {
                    Label(error, systemImage: "exclamationmark.triangle.fill")
                        .font(.subheadline)
                        .foregroundStyle(Brand.danger)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("account.errorBanner")
                }
            }

            if let status = account.statusMessage, !status.isEmpty {
                Section {
                    Label(status, systemImage: "info.circle")
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("account.statusBanner")
                }
            }

            if let aiNotice = liveAccess.linkNotice, !aiNotice.isEmpty {
                Section {
                    Text(aiNotice)
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("account.aiKeyVaultWinsNotice")
                }
            }

            googleAccountSection
            vaultStatusSection

            if account.isSignedIn, !account.linkedDevices.isEmpty {
                linkedDevicesSection
            }
        }
        #if DEBUG && targetEnvironment(simulator)
        .overlay(alignment: .top) { StagingLinkResult() }
        #endif
        .formSurface()
        .navigationTitle("Account & Mac Vault")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Brand.canvas, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .task {
            if autoStartSignIn && !didAutoStartSignIn && !account.isSignedIn && !account.isBusy {
                didAutoStartSignIn = true
                _ = await account.signInWithGoogle()
            } else {
                await account.refreshOnOpen()
            }
        }
        .confirmationDialog(
            "Sign out of Hearth Fit?",
            isPresented: $confirmSignOut,
            titleVisibility: .visible
        ) {
            Button("Sign out", role: .destructive) {
                Task {
                    await account.signOut()
                    onboarding.enterOfflineModeAfterSignOut()
                }
            }
            .accessibilityIdentifier("account.confirmSignOut")
            Button("Cancel", role: .cancel) {}
        } message: {
            if account.hasUnsyncedLocalChanges {
                let count = account.unsyncedChangeCount
                Text("You have \(count) unsynced local \(count == 1 ? "change" : "changes"). Signing out stops sync, revokes this phone when reachable, and deletes local account and vault credentials. Your workouts and unsynced changes stay on this iPhone and won't be uploaded to another account or vault without your confirmation.")
            } else {
                Text("Signing out stops sync, asks your Mac vault to revoke this phone when reachable, and removes local account and vault credentials. Your local workouts stay on this iPhone.")
            }
        }
        .confirmationDialog(
            "Sign out everywhere?",
            isPresented: $confirmSignOutEverywhere,
            titleVisibility: .visible
        ) {
            Button("Sign out everywhere", role: .destructive) {
                Task { _ = await account.signOutEverywhere() }
            }
            .accessibilityIdentifier("account.confirmSignOutEverywhere")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This ends all web and phone sessions for your account and marks all account-linked phones for revocation at your Mac vault. Manually paired phones are unaffected, and local phone data stays on each device.")
        }
        .confirmationDialog(
            "Unlink your Mac vault?",
            isPresented: $confirmUnlinkVault,
            titleVisibility: .visible
        ) {
            Button("Unlink vault", role: .destructive) {
                Task { _ = await account.unlinkPrimaryVault() }
            }
            .accessibilityIdentifier("account.confirmUnlinkVault")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Automatic vault discovery and web dashboard access will stop. Account-linked phones will stop syncing and need to pair again. Existing data on your Mac and phones stays where it is.")
        }
        .confirmationDialog(
            "Disconnect this iPhone from Mac vault?",
            isPresented: $confirmDisconnectManual,
            titleVisibility: .visible
        ) {
            Button("Disconnect", role: .destructive) {
                account.disconnectManualPairing()
            }
            .accessibilityIdentifier("account.confirmDisconnectManual")
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This stops syncing and removes local vault credentials. Your workouts stay on this iPhone.")
        }
    }

    // MARK: - Section 1: Google Account

    private var googleAccountSection: some View {
        Section {
            if let session = account.session {
                VStack(alignment: .leading, spacing: 4) {
                    Text(session.user.displayName.isEmpty ? "Hearth Fit Account" : session.user.displayName)
                        .font(.headline)
                        .foregroundStyle(Brand.text)
                    Text(session.user.email)
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                        .accessibilityIdentifier("account.signedInEmail")
                    if account.accountSessionExpired {
                        Text("Account session expired · Paired sync keeps running")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(Brand.caution)
                            .accessibilityIdentifier("account.sessionExpiredBadge")
                    }
                }
                .padding(.vertical, 2)

                if account.accountSessionExpired {
                    Button {
                        Task { _ = await account.signInWithGoogle() }
                    } label: {
                        Label("Sign in with Google again", systemImage: "person.badge.key.fill")
                            .frame(minHeight: 44)
                    }
                    .disabled(account.isBusy)
                    .accessibilityIdentifier("account.reSignInWithGoogle")
                }

                Button(role: .destructive) {
                    confirmSignOut = true
                } label: {
                    Label("Sign out", systemImage: "rectangle.portrait.and.arrow.right")
                        .foregroundStyle(Brand.danger)
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.signOut")

                if !account.accountSessionExpired {
                    Button(role: .destructive) {
                        confirmSignOutEverywhere = true
                    } label: {
                        Label("Sign out everywhere", systemImage: "person.crop.circle.badge.xmark")
                            .foregroundStyle(Brand.danger)
                            .frame(minHeight: 44)
                    }
                    .disabled(account.isBusy)
                    .accessibilityIdentifier("account.signOutEverywhere")
                }
            } else {
                if onboarding.chosenPath == .offline {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Your workouts and settings sync to your Mac vault with end-to-end encryption. If two phones edit the same field, the latest edit wins. Your vault keeps the other value in history.")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("account.offlineLinkNotice")
                        if healthImport.localReadAuthorized {
                            Toggle("Also sync the full available history of the Apple Health types you’ve allowed.", isOn: $alsoSyncOfflineHealth)
                                .font(.footnote)
                                .foregroundStyle(Brand.text)
                                .accessibilityIdentifier("account.alsoSyncOfflineHealth")
                            Text("GPS workout routes require separate consent each time you send them.")
                                .font(.footnote)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                    .padding(.vertical, 2)
                }

                Button {
                    Task {
                        let signedIn = await account.signInWithGoogle()
                        if signedIn && alsoSyncOfflineHealth && healthImport.localReadAuthorized {
                            let pubkeyHex = account.primaryVault.flatMap {
                                try? AccountKeyMatching.canonicalHexPublicKey($0.vaultPubkeyX25519)
                            }
                            if let pubkeyHex, account.isPaired {
                                await healthImport.grantVaultUploadConsent(forVaultPubkeyHex: pubkeyHex)
                                await healthImport.flushLocalHealthToVaultIfConsented()
                            } else {
                                healthImport.setPendingAccountVaultUploadConsent(expectedVaultPubkeyHex: pubkeyHex)
                            }
                        }
                    }
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "person.badge.key.fill")
                            .foregroundStyle(Brand.onAccent)
                        Text(account.phase == .signingIn ? "Signing in…" : "Sign in with Google")
                            .font(.subheadline.weight(.semibold))
                        Spacer()
                        if account.phase == .signingIn {
                            ProgressView()
                                .tint(Brand.onAccent)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(MainActionStyle())
                .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.signInWithGoogle")
            }
        } header: {
            Text("Google account").foregroundStyle(Brand.secondary)
        } footer: {
            Text("Your Google account connects this phone to your Mac vault. Health and workout sync stays end-to-end encrypted. You can log workouts offline without signing in.")
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - Section 2: Mac Vault Discovery, Approval, Vault Change & Unlink

    @ViewBuilder
    private var vaultStatusSection: some View {
        Section {
            switch account.phase {
            case .idle:
                if account.isSignedIn {
                    Button {
                        Task { await account.discoverVaultAndReconcile(autoRequestApproval: true) }
                    } label: {
                        Label("Find linked Mac vault", systemImage: "desktopcomputer")
                            .frame(minHeight: 44)
                    }
                    .disabled(account.isBusy)
                    .accessibilityIdentifier("account.discoverVault")
                } else {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Not connected to a Mac vault")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                        Text("Sign in with the same Google account you use for Hearth Fit Vault on your Mac.")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(.vertical, 2)
                }

            case .signingIn:
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Completing Google sign-in…")
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                }

            case .discoveringVault:
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Looking for your linked Mac vault…")
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                }

            case .noVaultLinked:
                VStack(alignment: .leading, spacing: 6) {
                    Label("Waiting for your Mac vault", systemImage: "desktopcomputer.trianglebadge.exclamationmark")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                        .accessibilityIdentifier("account.noVaultLinked")
                    Text("Set it up at app.hearthfit.app with the same Google account. This phone will connect automatically.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    Task { await account.discoverVaultAndReconcile(autoRequestApproval: true) }
                } label: {
                    Label("Check for linked vault", systemImage: "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.retryDiscoverVault")

            case .awaitingApproval(let pending):
                HStack(spacing: 12) {
                    ProgressView()
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Connecting to \(pending.vault.deviceName)…")
                            .font(.subheadline.weight(.semibold))
                        Text(pending.vaultOnline
                            ? "Setting up end-to-end encrypted sync."
                            : "Your Mac is offline. Keep Hearth Fit Vault open on your Mac to connect automatically.")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .accessibilityIdentifier("account.connecting")

            case .approvalDenied(let vaultName):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Connection declined", systemImage: "xmark.shield.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.danger)
                        .accessibilityIdentifier("account.approvalDenied")
                    Text("The pairing request for \(vaultName) was denied. Nothing was enrolled and no data was sent.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    Task { await account.discoverVaultAndReconcile(autoRequestApproval: true) }
                } label: {
                    Label("Try connecting again", systemImage: "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.retryApproval")

            case .approvalExpired(let vaultName):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Connection timed out", systemImage: "clock.badge.exclamationmark")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.caution)
                        .accessibilityIdentifier("account.approvalExpired")
                    Text("Open Hearth Fit Vault on \(vaultName). This phone will keep trying automatically.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    Task { await account.discoverVaultAndReconcile(autoRequestApproval: true) }
                } label: {
                    Label("Try connecting again", systemImage: "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.retryApproval")

            case .keyMismatch(let detail):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Security verification failed", systemImage: "exclamationmark.shield.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.danger)
                        .accessibilityIdentifier("account.keyMismatch")
                    Text(detail)
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    Task { await account.discoverVaultAndReconcile(autoRequestApproval: true) }
                } label: {
                    Label("Retry verification", systemImage: "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)

            case .vaultChanged(let prompt):
                VStack(alignment: .leading, spacing: 8) {
                    Label("Your account now uses a different vault.", systemImage: "arrow.triangle.2.circlepath.circle.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.caution)
                        .accessibilityIdentifier("account.vaultChanged")
                    Text("Syncing to your previous vault (\(prompt.previousVaultFingerprint)) has stopped. New vault: \(prompt.newVault.deviceName) (\(prompt.newVault.verifiedFingerprint)).")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    if prompt.unsyncedChangeCount > 0 {
                        Text("You have \(prompt.unsyncedChangeCount) unsynced local \(prompt.unsyncedChangeCount == 1 ? "change" : "changes"). Nothing will be sent to the new vault until you confirm the change.")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(Brand.caution)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("account.vaultChangedUnsyncedWarning")
                    }
                }
                .padding(.vertical, 4)

                Button {
                    Task { await account.confirmSwitchToNewVault() }
                } label: {
                    Label("Confirm & enroll with \(prompt.newVault.deviceName)", systemImage: "checkmark.shield")
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(MainActionStyle())
                .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.confirmSwitchVault")

            case .revoked(let message):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Device access revoked", systemImage: "hand.raised.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.danger)
                        .accessibilityIdentifier("account.revoked")
                    Text(message)
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    Task {
                        await account.connectAgain()
                    }
                } label: {
                    Label("Connect again", systemImage: "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.reEnrollAfterRevoke")

            case .paired(let vaultName, let fingerprint, let accountLinked):
                VStack(alignment: .leading, spacing: 4) {
                    Label(vaultName ?? "Hearth Fit Vault", systemImage: "checkmark.shield.fill")
                        .font(.headline)
                        .foregroundStyle(Brand.success)
                        .accessibilityIdentifier("account.pairedVaultName")
                    Text(accountLinked ? "End-to-end encrypted (v2) · Linked to Google account" : "End-to-end encrypted (v2) · Existing connection")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                    if !fingerprint.isEmpty {
                        Text("Vault key: \(fingerprint)")
                            .font(.caption.monospaced())
                            .foregroundStyle(Brand.secondary)
                            .accessibilityIdentifier("account.pairedVaultFingerprint")
                    }
                    if account.hasUnsyncedLocalChanges {
                        Text("\(account.unsyncedChangeCount) local \(account.unsyncedChangeCount == 1 ? "change" : "changes") waiting to sync")
                            .font(.caption)
                            .foregroundStyle(Brand.caution)
                    }
                }
                .padding(.vertical, 2)

                Button {
                    Task {
                        _ = await trainingSync.syncNow(trigger: .manual)
                        await account.refreshOnOpen()
                    }
                } label: {
                    Label("Sync now", systemImage: "arrow.triangle.2.circlepath")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy || trainingSync.isSyncing)
                .accessibilityIdentifier("account.syncNow")

                if account.isSignedIn && !account.accountSessionExpired && (account.primaryVault != nil || accountLinked) {
                    Button(role: .destructive) {
                        confirmUnlinkVault = true
                    } label: {
                        Label("Unlink Mac vault from account", systemImage: "link.badge.minus")
                            .foregroundStyle(Brand.danger)
                            .frame(minHeight: 44)
                    }
                    .disabled(account.isBusy)
                    .accessibilityIdentifier("account.unlinkVault")
                } else {
                    Button(role: .destructive) {
                        confirmDisconnectManual = true
                    } label: {
                        Label("Disconnect this iPhone", systemImage: "link.badge.minus")
                            .foregroundStyle(Brand.danger)
                            .frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("account.disconnectManual")
                }
            }
        } header: {
            Text("Mac vault").foregroundStyle(Brand.secondary)
        }
    }

    // MARK: - Section 3: Linked Devices & Revocation

    private var linkedDevicesSection: some View {
        Section {
            ForEach(account.linkedDevices) { device in
                let isCurrent = device.deviceId == account.currentDeviceId
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(device.modelName)
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(Brand.text)
                            if isCurrent {
                                Text("This phone")
                                    .font(.caption2.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(Brand.accent.opacity(0.14), in: Plate(cut: 3))
                            }
                        }
                        Text("ID …\(device.shortID) · \(device.lastSeenLabel)")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        Text("\(device.ecosystem.uppercased()) · \(device.devicePubkeyFingerprint) · \(device.isActive ? "Active" : "Revoked")")
                            .font(.caption.monospaced())
                            .foregroundStyle(device.isActive ? Brand.secondary : Brand.danger)
                    }
                    Spacer()
                    if device.isActive && !isCurrent {
                        RevokeDeviceButton(device: device)
                    }
                }
            }
        } header: {
            Text("Account-linked devices").foregroundStyle(Brand.secondary)
        }
    }
}

/// Each stable enrollment row owns both the popover anchor and its action.
private struct RevokeDeviceButton: View {
    @Environment(AccountVaultController.self) private var account
    let device: AccountDeviceView
    @State private var confirming = false

    var body: some View {
        Button("Revoke", role: .destructive) { confirming = true }
            .font(.subheadline.weight(.semibold))
            .buttonStyle(.borderless)
            .frame(minHeight: 44)
            .padding(.leading, 12)
            .disabled(account.isBusy)
            .accessibilityIdentifier("account.revokeDevice.\(device.deviceId)")
            .popover(isPresented: $confirming, arrowEdge: .trailing) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Revoke \(device.modelName)?")
                        .font(.headline)
                    Text("Device ID …\(device.shortID)")
                        .font(.subheadline.monospaced())
                    Text(device.lastSeenLabel)
                        .font(.subheadline)
                    if !device.devicePubkeyFingerprint.isEmpty {
                        Text("Key \(device.devicePubkeyFingerprint)")
                            .font(.footnote.monospaced())
                    }
                    Text("The selected phone will stop syncing. Sign in again on that phone to reconnect.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Divider()
                    HStack {
                        Button("Cancel", role: .cancel) { confirming = false }
                        Spacer()
                        Button("Revoke device", role: .destructive) {
                            confirming = false
                            Task { _ = await account.revokeOtherDevice(device) }
                        }
                        .accessibilityIdentifier("account.confirmRevokeDevice")
                    }
                    .frame(minHeight: 44)
                }
                .buttonStyle(.borderless)
                .padding()
                .frame(width: 276)
                .presentationCompactAdaptation(.popover)
            }
    }
}

#if DEBUG && targetEnvironment(simulator)
/// This signal requires a successful training pull during this launch and a
/// decoded workout from the remote fixture. Cached records alone cannot pass.
struct StagingLinkResult: View {
    @Environment(TrainingSyncController.self) private var sync
    @Environment(WorkoutStore.self) private var store
    @Environment(AccountVaultController.self) private var account

    var body: some View {
        if StagingLinkGate.enabled, StagingLinkGate.migrationVerified, account.isPaired, sync.syncPassCount > 0,
           store.log.history.contains(where: {
               $0.id.uuidString == "00000000-0000-4000-8000-000000000025" && !$0.completed.isEmpty
           }) {
            Text(store.log.gyms.contains(where: { $0.name == "Home Gym" }) ? "Merged" : "Synced")
                .accessibilityIdentifier("qa.autolink.synced")
                .allowsHitTesting(false)
        }
    }
}
#endif
