import SwiftUI

/// Full-screen root Onboarding v2 flow for fresh installs on iPhone and iPhone Duo.
/// Never presented as a modal; existing installations skip this flow completely (0 screens).
struct OnboardingV2FlowView: View {
    @Environment(OnboardingV2Store.self) private var onboarding
    @Environment(WorkoutStore.self) private var store
    @Environment(AccountVaultController.self) private var accountVault
    @Environment(AppleHealthImport.self) private var healthImport
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass

    @State private var activeLegalSheet: LegalSheet?
    @State private var isRequestingHealth = false

    private enum LegalSheet: String, Identifiable {
        case privacy, terms
        var id: String { rawValue }
    }

    private var isWideLayout: Bool {
        horizontalSizeClass == .regular
    }

    var body: some View {
        ZStack {
            Brand.canvas.ignoresSafeArea()

            switch onboarding.step {
            case .choice:
                OnboardingV2ChoiceScreen(
                    isWideLayout: isWideLayout,
                    isSigningIn: accountVault.isBusy,
                    notice: onboarding.screen1Notice,
                    onContinueWithGoogle: startGoogleSignIn,
                    onUseOffline: { onboarding.chooseOffline() },
                    onOpenPrivacy: { activeLegalSheet = .privacy },
                    onOpenTerms: { activeLegalSheet = .terms }
                )
            case .vaultConnection:
                OnboardingV2VaultConnectionScreen(
                    isWideLayout: isWideLayout,
                    stepPill: onboarding.stepPillText,
                    phase: accountVault.phase,
                    primaryVault: accountVault.primaryVault,
                    statusMessage: accountVault.statusMessage,
                    errorMessage: accountVault.errorMessage,
                    onBack: { onboarding.goBack() },
                    onContinue: { onboarding.advanceFromVaultConnection() },
                    onRetry: {
                        Task {
                            if !accountVault.isSignedIn || accountVault.accountSessionExpired {
                                _ = await accountVault.signInWithGoogle()
                            } else {
                                await accountVault.discoverVaultAndReconcile()
                            }
                        }
                    }
                )
            case .healthPermissions:
                OnboardingV2HealthScreen(
                    isWideLayout: isWideLayout,
                    path: onboarding.chosenPath ?? .offline,
                    stepPill: onboarding.stepPillText,
                    isRequesting: isRequestingHealth,
                    onBack: { onboarding.goBack() },
                    onContinue: requestHealthAndFinish,
                    onNotNow: skipHealthAndFinish
                )
            }
        }
        .sheet(item: $activeLegalSheet) { sheet in
            OnboardingV2LegalSheet(isPrivacy: sheet == .privacy)
        }
        .onChange(of: accountVault.isPaired, initial: true) { _, paired in
            if paired && onboarding.step == .vaultConnection {
                onboarding.advanceFromVaultConnection()
            }
        }
    }

    private func startGoogleSignIn() {
        onboarding.prepareForGoogleSignIn()
        Task {
            let signedIn = await accountVault.signInWithGoogle()
            if signedIn {
                onboarding.handleGoogleSignInSucceeded()
                if accountVault.isPaired { onboarding.advanceFromVaultConnection() }
            } else if let message = accountVault.errorMessage {
                onboarding.handleGoogleSignInError(nil, message: message)
            } else {
                onboarding.handleGoogleSignInCancelled()
            }
        }
    }

    private func requestHealthAndFinish() {
        guard !isRequestingHealth else { return }
        isRequestingHealth = true
        let isGooglePath = onboarding.chosenPath == .google
        let expectedPubkeyHex = accountVault.primaryVault.flatMap {
            try? AccountKeyMatching.canonicalHexPublicKey($0.vaultPubkeyX25519)
        }
        Task {
            defer { isRequestingHealth = false }
            await healthImport.connectLocal(
                pendingAccountVaultUpload: isGooglePath,
                expectedVaultPubkeyHex: expectedPubkeyHex
            )
            _ = store.applyFreshInstallDefaults()
            onboarding.completeOnboarding()
        }
    }

    private func skipHealthAndFinish() {
        _ = store.applyFreshInstallDefaults()
        onboarding.completeOnboarding()
    }
}

// MARK: - Screen 1: Account Choice

struct OnboardingV2ChoiceScreen: View {
    let isWideLayout: Bool
    let isSigningIn: Bool
    let notice: OnboardingV2Screen1Notice?
    let onContinueWithGoogle: () -> Void
    let onUseOffline: () -> Void
    let onOpenPrivacy: () -> Void
    let onOpenTerms: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var maxChoiceButtonHeight: CGFloat = 0

    private var isAccessibilityText: Bool {
        dynamicTypeSize.isAccessibilitySize
    }

    private var previewToChoicesGap: CGFloat {
        isAccessibilityText ? 20 : 24
    }

    var body: some View {
        Group {
            if isWideLayout && !isAccessibilityText {
                wideTwoPaneLayout
            } else {
                compactSingleColumnLayout
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("onboarding.screen.choice")
    }

    private var compactSingleColumnLayout: some View {
        GeometryReader { proxy in
            ScrollView(.vertical, showsIndicators: isAccessibilityText) {
                VStack(alignment: .leading, spacing: 0) {
                    OnboardingV2ChoiceHeader(isWideLayout: false)
                        .padding(.bottom, 16)

                    OnboardingV2DayRailPreview()
                        .padding(.bottom, previewToChoicesGap)

                    if let notice {
                        OnboardingV2Screen1NoticeCard(
                            notice: notice,
                            onRetryGoogle: onContinueWithGoogle,
                            onUseOffline: onUseOffline
                        )
                        .padding(.bottom, 16)
                    }

                    equalChoiceButtons
                        .padding(.bottom, 16)

                    OnboardingV2ChoiceFooter(
                        onOpenPrivacy: onOpenPrivacy,
                        onOpenTerms: onOpenTerms
                    )
                }
                .padding(.horizontal, 20)
                .padding(.top, 10)
                .padding(.bottom, 8)
                .frame(maxWidth: 520, minHeight: proxy.size.height, alignment: .topLeading)
                .frame(maxWidth: .infinity)
            }
        }
    }

    private var wideTwoPaneLayout: some View {
        GeometryReader { proxy in
            let totalWidth = min(proxy.size.width, 1180)
            let leadingWidth = totalWidth * 0.45

            HStack(spacing: 0) {
                ScrollView(.vertical, showsIndicators: isAccessibilityText) {
                    VStack(alignment: .leading, spacing: 20) {
                        Spacer(minLength: 16)
                        OnboardingV2ChoiceHeader(isWideLayout: true)
                        OnboardingV2DayRailPreview()
                        Spacer(minLength: 16)
                    }
                    .padding(28)
                    .frame(maxWidth: .infinity, minHeight: proxy.size.height, alignment: .leading)
                }
                .frame(width: leadingWidth)

                Rectangle()
                    .fill(Brand.separator)
                    .frame(width: 0.7)
                    .ignoresSafeArea()

                ScrollView(.vertical, showsIndicators: isAccessibilityText) {
                    VStack(alignment: .leading, spacing: 18) {
                        Spacer(minLength: 16)
                        if let notice {
                            OnboardingV2Screen1NoticeCard(
                                notice: notice,
                                onRetryGoogle: onContinueWithGoogle,
                                onUseOffline: onUseOffline
                            )
                        }
                        equalChoiceButtons
                        OnboardingV2ChoiceFooter(
                            onOpenPrivacy: onOpenPrivacy,
                            onOpenTerms: onOpenTerms
                        )
                        Spacer(minLength: 16)
                    }
                    .padding(32)
                    .frame(maxWidth: 460, minHeight: proxy.size.height, alignment: .center)
                    .frame(maxWidth: .infinity)
                }
            }
            .frame(maxWidth: 1180)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private var equalChoiceButtons: some View {
        VStack(spacing: 12) {
            OnboardingV2EqualChoiceButton(
                title: "Continue with Google",
                subtitle: "Connect to your Mac vault and sync across your devices.",
                minHeight: maxChoiceButtonHeight,
                isBusy: isSigningIn,
                hideDecorativeIcons: isAccessibilityText,
                identifier: "onboarding.choice.google",
                action: onContinueWithGoogle
            ) {
                Image("GoogleG")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 20, height: 20)
                    .accessibilityHidden(true)
            }

            OnboardingV2EqualChoiceButton(
                title: "Use offline",
                subtitle: "Keep your workouts on this phone. No account needed.",
                minHeight: maxChoiceButtonHeight,
                isBusy: false,
                hideDecorativeIcons: isAccessibilityText,
                identifier: "onboarding.choice.offline",
                action: onUseOffline
            ) {
                Image(systemName: "iphone")
                    .font(.headline.weight(.medium))
                    .foregroundStyle(Brand.text)
                    .accessibilityHidden(true)
            }
        }
        .onPreferenceChange(ChoiceButtonHeightKey.self) { measured in
            if measured > 0 {
                maxChoiceButtonHeight = measured
            }
        }
    }

    fileprivate static var heightReader: some View {
        GeometryReader { geo in
            Color.clear.preference(key: ChoiceButtonHeightKey.self, value: geo.size.height)
        }
    }
}

private struct ChoiceButtonHeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

/// Brand lockup & 44pt/40pt display headline on Screen 1 (scales with Dynamic Type).
struct OnboardingV2ChoiceHeader: View {
    var isWideLayout: Bool = false
    @ScaledMetric(relativeTo: .largeTitle) private var phoneHeadlineSize: CGFloat = 44
    @ScaledMetric(relativeTo: .largeTitle) private var wideHeadlineSize: CGFloat = 40
    @ScaledMetric(relativeTo: .headline) private var badgeSize: CGFloat = 28

    private var resolvedHeadlineSize: CGFloat {
        isWideLayout ? min(wideHeadlineSize, 60) : min(phoneHeadlineSize, 66)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                ZStack {
                    Plate(cut: 5)
                        .fill(Brand.accent)
                    Text("HF")
                        .font(.caption.weight(.bold).monospaced())
                        .lineLimit(1)
                        .foregroundStyle(Brand.onAccent)
                        .minimumScaleFactor(0.75)
                }
                .frame(width: min(badgeSize, 42), height: min(badgeSize, 42))
                .accessibilityHidden(true)

                Text("Hearth Fit")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            VStack(alignment: .leading, spacing: isWideLayout ? -4 : -6) {
                Text("Your day")
                Text("starts here")
            }
                .accessibilityElement(children: .combine)
                .accessibilityLabel("Your day starts here")
                .font(.system(size: resolvedHeadlineSize, weight: .bold))
                .tracking(-0.8)
                .foregroundStyle(Brand.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("onboarding.choice.headline")
        }
    }
}

/// Polished Screen 1 preview leading with Push-Ups, followed by the 7-night baseline builder
/// with 7 decorative segments, and each evening's bedtime & tomorrow's workout.
struct OnboardingV2DayRailPreview: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            previewStop(
                label: "Today · Your first workout",
                labelColor: Brand.accent,
                title: "Start with Push-Ups",
                detail: "A 30-minute workout. Log 10 bodyweight reps.",
                nodeColor: Brand.accent,
                showSevenNightSegments: false
            )
            Spacer(minLength: 16)
            previewStop(
                label: "Your first week",
                labelColor: Brand.accent,
                title: "Your baseline builds over 7 nights",
                detail: "Log workouts and sleep each day to get your first training estimate.",
                nodeColor: Brand.accent,
                showSevenNightSegments: true
            )
            Spacer(minLength: 16)
            previewStop(
                label: "Each evening",
                labelColor: Brand.color(for: .pull),
                title: nil,
                detail: "See tonight’s bedtime and tomorrow’s workout.",
                nodeColor: Brand.color(for: .pull),
                showSevenNightSegments: false
            )
        }
        .background(alignment: .leading) {
            Rectangle()
                .fill(Brand.control.opacity(0.65))
                .frame(width: 1.5)
                .padding(.leading, 5.25)
                .padding(.top, 10)
                .accessibilityHidden(true)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Brand.separator, lineWidth: 1)
        )
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("onboarding.choice.dayRailPreview")
    }

    private func previewStop(
        label: String,
        labelColor: Color,
        title: String?,
        detail: String,
        nodeColor: Color,
        showSevenNightSegments: Bool
    ) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Circle()
                .strokeBorder(nodeColor, lineWidth: 2)
                .background(Circle().fill(Brand.surface))
                .frame(width: 10, height: 10)
                .padding(.top, 5)
                .frame(width: 12)
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 5) {
                Text(label)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(labelColor)
                    .fixedSize(horizontal: false, vertical: true)

                if let title {
                    Text(title)
                        .font(.headline.weight(.bold))
                        .foregroundStyle(Brand.text)
                        .fixedSize(horizontal: false, vertical: true)
                }

                if showSevenNightSegments {
                    HStack(spacing: 5) {
                        ForEach(0..<7, id: \.self) { _ in
                            Capsule()
                                .fill(Brand.raised)
                                .overlay(Capsule().stroke(Brand.control, lineWidth: 1))
                                .frame(height: 5)
                        }
                    }
                    .padding(.vertical, 3)
                    .accessibilityHidden(true)
                    .accessibilityIdentifier("onboarding.choice.sevenNightSegments")
                }

                Text(detail)
                    .font(.footnote)
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Strictly equal-weight choice button shared by both Screen 1 options (zero visual bias).
/// At accessibility text sizes (AX3+), hides decorative icons equally on both buttons so labels
/// get the full width.
private struct OnboardingV2EqualChoiceButton<Icon: View>: View {
    let title: String
    let subtitle: String
    let minHeight: CGFloat
    let isBusy: Bool
    let hideDecorativeIcons: Bool
    let identifier: String
    let action: () -> Void
    @ViewBuilder let icon: () -> Icon

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                if !hideDecorativeIcons || isBusy {
                    ZStack {
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(Brand.raised)
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(Brand.separator, lineWidth: 1)
                        if isBusy {
                            ProgressView()
                                .controlSize(.small)
                        } else {
                            icon()
                        }
                    }
                    .frame(width: 36, height: 36)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(title)
                        .font(.headline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(subtitle)
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                if !hideDecorativeIcons {
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.control)
                        .accessibilityHidden(true)
                }
            }
            .padding(14)
            .background(OnboardingV2ChoiceScreen.heightReader)
            .frame(maxWidth: .infinity, minHeight: max(minHeight, 76), alignment: .leading)
            .background(Brand.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(Brand.control, lineWidth: 1)
            )
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(isBusy)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(title). \(subtitle)")
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier(identifier)
    }
}

private struct OnboardingV2Screen1NoticeCard: View {
    let notice: OnboardingV2Screen1Notice
    let onRetryGoogle: () -> Void
    let onUseOffline: () -> Void

    private var tint: Color {
        switch notice {
        case .cancelled: Brand.secondary
        case .accountNotAllowed, .error: Brand.danger
        case .noNetwork: Brand.caution
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(notice.title)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Brand.text)
                .fixedSize(horizontal: false, vertical: true)

            Text(notice.body)
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)

            WrapLayout(spacing: 8, lineSpacing: 8) {
                Button(notice.primaryRetryLabel, action: onRetryGoogle)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(notice == .noNetwork ? Brand.onAccent : Brand.text)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 40)
                    .background(
                        notice == .noNetwork ? Brand.accent : Brand.raised,
                        in: Plate(cut: 6)
                    )
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("onboarding.choice.notice.retry")

                Button("Use offline", action: onUseOffline)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 40)
                    .background(Brand.raised, in: Plate(cut: 6))
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("onboarding.choice.notice.offline")
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(tint.opacity(0.10), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(tint.opacity(0.35), lineWidth: 1)
        )
        .accessibilityIdentifier("onboarding.choice.notice")
    }
}

private struct OnboardingV2ChoiceFooter: View {
    let onOpenPrivacy: () -> Void
    let onOpenTerms: () -> Void

    var body: some View {
        VStack(spacing: 8) {
            Text("End-to-end encrypted Mac vault sync, or phone-only with JSON export.")
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)

            HStack(spacing: 12) {
                Button("Privacy", action: onOpenPrivacy)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("onboarding.choice.privacy")

                Text("·")
                    .font(.footnote)
                    .foregroundStyle(Brand.secondary)
                    .accessibilityHidden(true)

                Button("Terms", action: onOpenTerms)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("onboarding.choice.terms")
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 4)
    }
}

// MARK: - Screen 2 of 3 (Google Path Only): Vault Connection

struct OnboardingV2VaultConnectionScreen: View {
    let isWideLayout: Bool
    let stepPill: String
    let phase: AccountPairingPhase
    let primaryVault: AccountVaultSummary?
    let statusMessage: String?
    let errorMessage: String?
    let onBack: () -> Void
    let onContinue: () -> Void
    let onRetry: () -> Void

    private var vaultName: String {
        switch phase {
        case .awaitingApproval(let pending):
            return pending.vault.deviceName
        case .paired(let name, _, _):
            return name ?? primaryVault?.deviceName ?? "Mac Vault"
        case .approvalDenied(let name), .approvalExpired(let name):
            return name
        default:
            return primaryVault?.deviceName ?? "Mac Vault"
        }
    }

    private var statusChip: (label: String, tint: Color) {
        switch phase {
        case .awaitingApproval(let pending):
            return pending.vaultOnline
                ? ("Connecting…", Brand.accent)
                : ("Mac offline", Brand.caution)
        case .discoveringVault, .signingIn:
            return ("Finding vault…", Brand.accent)
        case .noVaultLinked:
            return ("Waiting for Mac", Brand.secondary)
        case .paired:
            return ("Connected", Brand.success)
        case .approvalDenied:
            return ("Denied", Brand.danger)
        case .approvalExpired:
            return ("Expired", Brand.caution)
        case .keyMismatch:
            return ("Key mismatch", Brand.danger)
        default:
            return ("Waiting for vault", Brand.secondary)
        }
    }

    private var detailMessage: String {
        if let errorMessage, !errorMessage.isEmpty { return errorMessage }
        switch phase {
        case .awaitingApproval(let pending):
            if let statusMessage { return statusMessage }
            return pending.vaultOnline
                ? "Setting up end-to-end encrypted sync. Your history will appear automatically."
                : "Your Mac vault is offline. Open Hearth Fit Vault on your Mac and this phone will reconnect automatically."
        case .noVaultLinked:
            return "Waiting for your Mac vault. Set it up at app.hearthfit.app with the same Google account."
        case .approvalDenied:
            return "The Mac declined the connection. No data was sent."
        case .approvalExpired:
            return "Open Hearth Fit Vault on your Mac. This phone will keep trying automatically."
        case .keyMismatch(let detail):
            return detail
        case .paired:
            return "Connected. End-to-end encrypted sync is ready."
        default:
            return statusMessage ?? "Checking for your Mac vault. You can continue without waiting."
        }
    }

    private var canRetry: Bool {
        if errorMessage != nil { return true }
        switch phase {
        case .approvalDenied, .approvalExpired, .keyMismatch, .idle, .revoked: return true
        default: return false
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            OnboardingV2TopBar(stepPill: stepPill, onBack: onBack)
                .padding(.horizontal, 20)
                .padding(.top, 12)

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("Connect your Mac vault")
                        .font(.title2.weight(.bold))
                        .tracking(-0.4)
                        .foregroundStyle(Brand.text)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("onboarding.vault.headline")

                    Text("Your Google account connects this phone to your Mac. You can keep logging workouts while we connect.")
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    vaultCard
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
                .frame(maxWidth: isWideLayout ? 560 : .infinity, alignment: .leading)
                .frame(maxWidth: .infinity)
            }

            VStack(spacing: 10) {
                Button(action: onContinue) {
                    Text("Continue")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(MainActionStyle())
                .accessibilityHint("Opens health permissions while Hearth Fit keeps checking for your vault.")
                .accessibilityIdentifier("onboarding.vault.continue")

                if canRetry {
                    Button("Try again", action: onRetry)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("onboarding.vault.retry")
                }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .frame(maxWidth: isWideLayout ? 560 : .infinity)
            .frame(maxWidth: .infinity)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("onboarding.screen.vault")
    }

    private var vaultCard: some View {
        let chip = statusChip
        return VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .center, spacing: 10) {
                Text(vaultName)
                    .font(.headline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .fixedSize(horizontal: false, vertical: true)

                Spacer(minLength: 8)

                Text(chip.label)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(chip.tint)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(chip.tint.opacity(0.14), in: Capsule())
                    .overlay(Capsule().stroke(chip.tint.opacity(0.35), lineWidth: 1))
                    .accessibilityIdentifier("onboarding.vault.statusChip")
            }

            Text(detailMessage)
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("onboarding.vault.detail")
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Brand.separator, lineWidth: 1)
        )
    }

}

// MARK: - Screen 3 of 3 (Google) / Screen 2 of 2 (Offline): Health Permissions

struct OnboardingV2HealthScreen: View {
    let isWideLayout: Bool
    let path: OnboardingV2Path
    let stepPill: String
    let isRequesting: Bool
    let onBack: () -> Void
    let onContinue: () -> Void
    let onNotNow: () -> Void

    @State private var showTypesList = false

    private var bodyCopy: String {
        let base = "Choose which Apple Health data Hearth Fit can read, including sleep, heart rate and workouts. Hearth Fit never writes to Apple Health. GPS workout routes require separate permission each time you send them."
        switch path {
        case .google:
            return "\(base) Once connected, this phone syncs the full available history of each type you allow to your Mac vault with end-to-end encryption."
        case .offline:
            return "\(base) Data stays on this phone. Nothing is sent to a vault."
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            OnboardingV2TopBar(stepPill: stepPill, onBack: onBack)
                .padding(.horizontal, 20)
                .padding(.top, 12)

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("Let Hearth Fit read your health data.")
                        .font(.title2.weight(.bold))
                        .tracking(-0.4)
                        .foregroundStyle(Brand.text)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("onboarding.health.headline")

                    Text(bodyCopy)
                        .font(.subheadline)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("onboarding.health.body")

                    DisclosureGroup(isExpanded: $showTypesList) {
                        VStack(alignment: .leading, spacing: 8) {
                            ForEach(AppleReadType.allCases.filter { $0 != .route }, id: \.rawValue) { item in
                                HStack(alignment: .firstTextBaseline, spacing: 8) {
                                    Text("•")
                                        .foregroundStyle(Brand.accent)
                                        .accessibilityHidden(true)
                                    Text(item.onboardingDisplayTitle)
                                        .font(.footnote)
                                        .foregroundStyle(Brand.text)
                                    Spacer(minLength: 4)
                                    Text(item.onboardingCategory)
                                        .font(.caption2)
                                        .foregroundStyle(Brand.secondary)
                                }
                            }
                            Rule()
                                .padding(.vertical, 4)
                            Text("GPS workout routes are excluded here and require separate foreground consent.")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .padding(.top, 10)
                    } label: {
                        Text("View all 33 read-only Apple Health types")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.accent)
                    }
                    .tint(Brand.accent)
                    .padding(14)
                    .background(Brand.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .stroke(Brand.separator, lineWidth: 1)
                    )
                    .accessibilityIdentifier("onboarding.health.typesDisclosure")
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
                .frame(maxWidth: isWideLayout ? 560 : .infinity, alignment: .leading)
                .frame(maxWidth: .infinity)
            }

            VStack(spacing: 10) {
                Button(action: onContinue) {
                    if isRequesting {
                        ProgressView()
                            .tint(Brand.onAccent)
                            .frame(maxWidth: .infinity)
                    } else {
                        Text("Continue")
                            .frame(maxWidth: .infinity)
                    }
                }
                .buttonStyle(MainActionStyle())
                .disabled(isRequesting)
                .accessibilityIdentifier("onboarding.health.continue")

                Button(action: onNotNow) {
                    Text("Not now")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                        .frame(maxWidth: .infinity, minHeight: 46)
                        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(Brand.separator, lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
                .disabled(isRequesting)
                .accessibilityIdentifier("onboarding.health.notNow")
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 14)
            .frame(maxWidth: isWideLayout ? 560 : .infinity)
            .frame(maxWidth: .infinity)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("onboarding.screen.health")
    }
}

// MARK: - Shared Onboarding Chrome & Legal Summary Sheet

private struct OnboardingV2TopBar: View {
    let stepPill: String
    let onBack: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Button(action: onBack) {
                HStack(spacing: 5) {
                    Image(systemName: "arrow.left")
                        .font(.caption.weight(.semibold))
                    Text("Back")
                        .font(.subheadline.weight(.semibold))
                }
                .foregroundStyle(Brand.text)
                .padding(.horizontal, 12)
                .frame(minHeight: 38)
                .background(Brand.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .stroke(Brand.separator, lineWidth: 1)
                )
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("onboarding.back")

            Spacer(minLength: 8)

            if !stepPill.isEmpty {
                Text(stepPill)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Brand.secondary)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(Brand.surface, in: Capsule())
                    .overlay(Capsule().stroke(Brand.separator, lineWidth: 1))
                    .accessibilityIdentifier("onboarding.stepPill")
            }
        }
    }
}

private extension AppleReadType {
    var onboardingDisplayTitle: String {
        switch self {
        case .workout: "Workouts"
        case .heartRate: "Heart rate"
        case .activeEnergyBurned: "Active energy"
        case .workoutEffortScore: "Workout effort"
        case .estimatedWorkoutEffortScore: "Estimated workout effort"
        case .sleepAnalysis: "Sleep stages & duration"
        case .heartRateVariabilitySDNN: "HRV (SDNN)"
        case .heartRateVariabilityRMSSD: "HRV (RMSSD)"
        case .restingHeartRate: "Resting heart rate"
        case .respiratoryRate: "Respiratory rate"
        case .oxygenSaturation: "Blood oxygen"
        case .appleSleepingWristTemperature: "Wrist temperature"
        case .bodyTemperature: "Body temperature"
        case .vo2Max: "VO2 max"
        case .stepCount: "Steps"
        case .basalEnergyBurned: "Resting energy"
        case .distanceWalkingRunning: "Walking & running distance"
        case .distanceCycling: "Cycling distance"
        case .distanceSwimming: "Swimming distance"
        case .flightsClimbed: "Flights climbed"
        case .appleExerciseTime: "Exercise minutes"
        case .heartRateRecoveryOneMinute: "Heart rate recovery"
        case .runningSpeed: "Running speed"
        case .cyclingSpeed: "Cycling speed"
        case .runningPower: "Running power"
        case .cyclingPower: "Cycling power"
        case .cyclingCadence: "Cycling cadence"
        case .bodyMass: "Weight"
        case .bodyFatPercentage: "Body fat %"
        case .leanBodyMass: "Lean body mass"
        case .bloodPressureSystolic: "Blood pressure (systolic)"
        case .bloodPressureDiastolic: "Blood pressure (diastolic)"
        case .route: "Workout GPS routes"
        }
    }

    var onboardingCategory: String {
        switch self {
        case .sleepAnalysis: "Sleep"
        case .heartRate, .heartRateVariabilitySDNN, .heartRateVariabilityRMSSD, .restingHeartRate, .heartRateRecoveryOneMinute, .vo2Max: "Heart"
        case .respiratoryRate, .oxygenSaturation, .appleSleepingWristTemperature, .bodyTemperature: "Vitals"
        case .workout, .activeEnergyBurned, .workoutEffortScore, .estimatedWorkoutEffortScore, .runningSpeed, .cyclingSpeed, .runningPower, .cyclingPower, .cyclingCadence, .route: "Workouts"
        case .stepCount, .basalEnergyBurned, .distanceWalkingRunning, .distanceCycling, .distanceSwimming, .flightsClimbed, .appleExerciseTime: "Activity"
        case .bodyMass, .bodyFatPercentage, .leanBodyMass, .bloodPressureSystolic, .bloodPressureDiastolic: "Body"
        }
    }
}

private struct OnboardingV2LegalSheet: View {
    @Environment(\.dismiss) private var dismiss
    let isPrivacy: Bool

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if isPrivacy {
                        Text("Offline mode keeps your workouts and local Apple Health reads on this iPhone with zero network requests and manual JSON export.")
                        Text("If you continue with Google, your Mac vault and linked devices sync end-to-end encrypted. Hearth Fit never writes to Apple Health, never runs third-party analytics, and never sells your data.")
                    } else {
                        Text("Hearth Fit is a personal training and readiness tracker. Readiness estimates are informational and not medical advice.")
                        Text("You control your local training log, JSON backups, and which devices connect to your Mac vault.")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(Brand.secondary)
                .padding(20)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(Brand.canvas)
            .navigationTitle(isPrivacy ? "Privacy" : "Terms")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}
