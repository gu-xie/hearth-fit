import SwiftUI
import UIKit

/// Presentation mode when opening `AccountVaultSheet` from an unpaired connection banner
/// on Today or Health (on both compact iPhone and wide iPhone Duo).
enum AccountConnectionSheetMode: String, Identifiable {
    case automatic
    case automaticAutoSignIn
    case manual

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
                expandManualFallbackInitially: initialMode == .manual,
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

    var expandManualFallbackInitially: Bool = false
    var autoStartSignIn: Bool = false

    @State private var didAutoStartSignIn = false
    @State private var showManualPairing: Bool
    @State private var alsoSyncOfflineHealth = false
    @State private var confirmSignOut = false
    @State private var confirmSignOutEverywhere = false
    @State private var confirmUnlinkVault = false
    @State private var confirmDisconnectManual = false
    @State private var pendingDeviceToRevoke: AccountDeviceView?

    init(expandManualFallbackInitially: Bool = false, autoStartSignIn: Bool = false) {
        self.expandManualFallbackInitially = expandManualFallbackInitially
        self.autoStartSignIn = autoStartSignIn
        _showManualPairing = State(initialValue: expandManualFallbackInitially)
    }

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

            if account.isPaired {
                peerApprovalSection
            }

            if account.isSignedIn, !account.linkedDevices.isEmpty {
                linkedDevicesSection
            }

            manualPairingSection
        }
        .formSurface()
        .navigationTitle("Account & Mac Vault")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(Brand.canvas, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .task {
            if expandManualFallbackInitially {
                showManualPairing = true
            }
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
        .confirmationDialog(
            "Revoke \(pendingDeviceToRevoke?.displayName ?? "device")?",
            isPresented: Binding(
                get: { pendingDeviceToRevoke != nil },
                set: { if !$0 { pendingDeviceToRevoke = nil } }
            ),
            titleVisibility: .visible
        ) {
            if let device = pendingDeviceToRevoke {
                Button("Revoke device", role: .destructive) {
                    Task { _ = await account.revokeOtherDevice(device) }
                    pendingDeviceToRevoke = nil
                }
                .accessibilityIdentifier("account.confirmRevokeDevice")
            }
            Button("Cancel", role: .cancel) { pendingDeviceToRevoke = nil }
        } message: {
            Text("Its next sync will fail and its account session will end. Signing in again on that phone will require a new approval.")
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
                        Text("Your workouts and settings on this phone will sync, end-to-end encrypted, to your Mac vault.")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("account.offlineLinkNotice")
                        if healthImport.localReadAuthorized {
                            Toggle("Also sync the health data you’ve allowed.", isOn: $alsoSyncOfflineHealth)
                                .font(.footnote)
                                .foregroundStyle(Brand.text)
                                .accessibilityIdentifier("account.alsoSyncOfflineHealth")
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
            Text("Uses system browser sign-in (ASWebAuthenticationSession). Your Google account only finds your linked Mac vault; phone health and workout sync stays end-to-end encrypted. Offline workouts work without signing in.")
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
                        Text("Sign in with Google to find your linked Mac vault automatically, or use manual QR / code pairing below.")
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
                    Label("Link your Mac vault first", systemImage: "desktopcomputer.trianglebadge.exclamationmark")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                        .accessibilityIdentifier("account.noVaultLinked")
                    Text("Open Hearth Fit Vault on your Mac, choose \"Link to Google account\", confirm in your browser, then check again. You can also pair manually over LAN or Tailscale below.")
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

            case .relayRequired(let vault):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Automatic pairing needs the relay", systemImage: "network.slash")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.caution)
                    Text("\(vault.deviceName) (\(vault.verifiedFingerprint)) is set to LAN/Tailscale only. Enable relay on your Mac vault for automatic pairing, or pair manually below.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    showManualPairing = true
                } label: {
                    Label("Pair manually over LAN / Tailscale", systemImage: "qrcode")
                        .frame(minHeight: 44)
                }
                .accessibilityIdentifier("account.openManualFromRelay")

            case .awaitingApproval(let pending):
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text("Waiting for approval on \(pending.vault.deviceName)")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        Text("MATCHING KEY CODE")
                            .font(.caption2.monospaced().weight(.semibold))
                            .foregroundStyle(Brand.secondary)
                        Text(pending.matchCode)
                            .font(.system(.largeTitle, design: .monospaced).weight(.bold))
                            .foregroundStyle(Brand.accent)
                            .accessibilityIdentifier("account.matchCode")
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Brand.raised, in: Plate(cut: 8))

                    Text("Compare this code on your Mac vault or an already paired phone before tapping Approve. No health data is sent until approved.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    if !pending.vaultOnline {
                        Label("Can't reach your Mac vault right now. Keeping your request pending until it comes online.", systemImage: "wifi.exclamationmark")
                            .font(.footnote)
                            .foregroundStyle(Brand.caution)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("account.vaultOfflineNotice")
                    }

                    Text("Vault key fingerprint: \(pending.vault.verifiedFingerprint)")
                        .font(.caption.monospaced())
                        .foregroundStyle(Brand.secondary)
                }
                .padding(.vertical, 4)

                Button("Cancel approval request", role: .destructive) {
                    account.cancelApprovalRequest()
                }
                .accessibilityIdentifier("account.cancelApproval")

            case .approvalDenied(let vaultName):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Approval denied", systemImage: "xmark.shield.fill")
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
                    Label("Request approval again", systemImage: "arrow.clockwise")
                        .frame(minHeight: 44)
                }
                .disabled(account.isBusy)
                .accessibilityIdentifier("account.retryApproval")

            case .approvalExpired(let vaultName):
                VStack(alignment: .leading, spacing: 6) {
                    Label("Approval request expired", systemImage: "clock.badge.exclamationmark")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.caution)
                        .accessibilityIdentifier("account.approvalExpired")
                    Text("The 10-minute approval window for \(vaultName) expired. Nothing was enrolled and no data was sent.")
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 2)

                Button {
                    Task { await account.discoverVaultAndReconcile(autoRequestApproval: true) }
                } label: {
                    Label("Send new approval request", systemImage: "arrow.clockwise")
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
                        Text("You have \(prompt.unsyncedChangeCount) unsynced local \(prompt.unsyncedChangeCount == 1 ? "change" : "changes"). Nothing will be sent to the new vault until you confirm and approve this phone on the new Mac vault.")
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
                        if account.isSignedIn && !account.accountSessionExpired {
                            await account.discoverVaultAndReconcile(autoRequestApproval: true)
                        } else {
                            _ = await account.signInWithGoogle()
                        }
                    }
                } label: {
                    Label("Sign in & request new approval", systemImage: "arrow.clockwise")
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
                    Text(accountLinked ? "End-to-end encrypted (v2) · Linked to Google account" : "End-to-end encrypted (v2) · Manual pairing")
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

    // MARK: - Section 3: Approve Another Phone (Paired Phone E2EE Delegation)

    private var peerApprovalSection: some View {
        Section {
            if account.pendingPeerApprovals.isEmpty {
                HStack {
                    Text("No phones waiting for approval")
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                    Spacer()
                    if account.isLoadingPeerApprovals {
                        ProgressView()
                    }
                }
            } else {
                ForEach(account.pendingPeerApprovals) { request in
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(request.displayName)
                                    .font(.headline)
                                    .foregroundStyle(Brand.text)
                                Text("\(request.ecosystem.uppercased()) · Key \(request.devicePubkeyFingerprint)")
                                    .font(.caption.monospaced())
                                    .foregroundStyle(Brand.secondary)
                            }
                            Spacer()
                            Text(request.localMatchCode)
                                .font(.title3.monospaced().weight(.bold))
                                .foregroundStyle(Brand.accent)
                                .accessibilityIdentifier("account.peerMatchCode.\(request.requestId)")
                        }
                        Text("Check that this matching code appears on the new phone before approving.")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        HStack(spacing: 12) {
                            Button {
                                Task { _ = await account.decidePeerApproval(request, approve: true) }
                            } label: {
                                Text("Approve")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity, minHeight: 44)
                            }
                            .buttonStyle(MainActionStyle())
                            .disabled(account.isBusy)
                            .accessibilityIdentifier("account.approvePeer.\(request.requestId)")

                            Button(role: .destructive) {
                                Task { _ = await account.decidePeerApproval(request, approve: false) }
                            } label: {
                                Text("Deny")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity, minHeight: 44)
                            }
                            .buttonStyle(.bordered)
                            .disabled(account.isBusy)
                            .accessibilityIdentifier("account.denyPeer.\(request.requestId)")
                        }
                    }
                    .padding(.vertical, 4)
                }
            }

            Button {
                Task { await account.refreshPendingPeerApprovals() }
            } label: {
                Label("Check for phone requests", systemImage: "arrow.clockwise")
                    .frame(minHeight: 44)
            }
            .disabled(account.isLoadingPeerApprovals)
            .accessibilityIdentifier("account.refreshPeerApprovals")
        } header: {
            Text("Approve another phone").foregroundStyle(Brand.secondary)
        } footer: {
            Text("Approvals from this paired phone are encrypted and authenticated directly to your Mac vault with E2EE v2.")
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    // MARK: - Section 4: Linked Devices & Revocation

    private var linkedDevicesSection: some View {
        Section {
            ForEach(account.linkedDevices) { device in
                let isCurrent = device.deviceId == account.currentDeviceId
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(device.displayName)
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
                        Text("\(device.ecosystem.uppercased()) · \(device.devicePubkeyFingerprint) · \(device.isActive ? "Active" : "Revoked")")
                            .font(.caption.monospaced())
                            .foregroundStyle(device.isActive ? Brand.secondary : Brand.danger)
                    }
                    Spacer()
                    if device.isActive && !isCurrent {
                        Button("Revoke", role: .destructive) {
                            pendingDeviceToRevoke = device
                        }
                        .font(.subheadline.weight(.semibold))
                        .buttonStyle(.borderless)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("account.revokeDevice.\(device.deviceId)")
                    }
                }
            }
        } header: {
            Text("Account-linked devices").foregroundStyle(Brand.secondary)
        }
    }

    // MARK: - Section 5: Manual QR / Code Pairing Fallback

    private var manualPairingSection: some View {
        Section {
            Button {
                showManualPairing.toggle()
            } label: {
                HStack {
                    Label("Manual QR or code pairing", systemImage: "qrcode")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(Brand.text)
                    Spacer()
                    Image(systemName: showManualPairing ? "chevron.up" : "chevron.down")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.secondary)
                }
                .frame(minHeight: 44)
            }
            .accessibilityIdentifier("account.manualPairingToggle")

            if showManualPairing {
                ManualPairingFormView()
            }
        } header: {
            Text("Fallback (no Google account needed)").foregroundStyle(Brand.secondary)
        } footer: {
            Text("Works over LAN or Tailscale even without a Google account or if the account service is offline.")
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

// MARK: - Manual QR / Code Pairing Form

private struct ManualPairingFormView: View {
    @Environment(AccountVaultController.self) private var account
    @State private var qrOrLinkInput = ""
    @State private var vaultURL = ""
    @State private var pairingCode = ""
    @State private var vaultPubkey = ""
    @State private var validationError: String?

    private var parsedPayload: ManualPairingPayload? {
        ManualPairingPayload.fromFields(urlString: vaultURL, code: pairingCode, vaultPubkey: vaultPubkey)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Paste QR payload or hearthfit://pair link")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Brand.secondary)
                HStack(spacing: 8) {
                    TextField("Paste QR text or link", text: $qrOrLinkInput)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("account.manual.qrInput")
                    Button("Parse") {
                        applyQRString(qrOrLinkInput)
                    }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .disabled(qrOrLinkInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("account.manual.parseQR")
                }
            }

            Rule()

            TextField("Vault HTTPS URL (e.g. https://relay.hearthfit.app)", text: $vaultURL)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .accessibilityIdentifier("account.manual.url")

            TextField("Pairing code (5-minute Mac code)", text: $pairingCode)
                .textInputAutocapitalization(.characters)
                .autocorrectionDisabled()
                .accessibilityIdentifier("account.manual.code")

            TextField("Vault public key (hex or base64)", text: $vaultPubkey)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .font(.caption.monospaced())
                .accessibilityIdentifier("account.manual.pubkey")

            if let payload = parsedPayload {
                Text("Vault key fingerprint: \(payload.vaultPubkeyFingerprint)")
                    .font(.caption.monospaced().weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .accessibilityIdentifier("account.manual.fingerprint")
            }

            if let validationError {
                Text(validationError)
                    .font(.footnote)
                    .foregroundStyle(Brand.danger)
            }

            Button {
                guard let payload = parsedPayload else {
                    validationError = "Enter a valid HTTPS vault URL, pairing code, and 32-byte X25519 vault public key."
                    return
                }
                validationError = nil
                Task { _ = await account.pairManually(payload: payload) }
            } label: {
                Text("Pair with code")
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(MainActionStyle())
            .disabled(account.isBusy || parsedPayload == nil)
            .accessibilityIdentifier("account.manual.submit")
        }
        .padding(.vertical, 6)
    }

    private func applyQRString(_ raw: String) {
        guard let payload = ManualPairingPayload.parse(qrString: raw) else {
            validationError = "Couldn't read a valid HTTPS vault URL, pairing code, and public key from that payload."
            return
        }
        validationError = nil
        vaultURL = payload.baseURL.absoluteString
        pairingCode = payload.pairingCode
        vaultPubkey = payload.vaultPubkeyHex
    }
}
