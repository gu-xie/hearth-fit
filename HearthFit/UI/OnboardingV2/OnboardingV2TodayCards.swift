import SwiftUI

/// Reusable Onboarding v2 cards for mounting into the #91 Today timeline without
/// modifying the existing TodayDayRailView layout ahead of #91 merging.

/// 2-tap Day 1 bodyweight quick-log card (`+ Log a set` -> `Save set`).
/// Never invents lifting weights (spec §9 criterion 5, §15 decision #2).
struct OnboardingV2BodyweightQuickLogCard: View {
    let candidate: WorkoutStore.QuickLogSetCandidate
    let onSaveSet: (Int) -> Void

    @State private var expanded = false
    @State private var reps: Int

    init(
        candidate: WorkoutStore.QuickLogSetCandidate,
        onSaveSet: @escaping (Int) -> Void
    ) {
        self.candidate = candidate
        self.onSaveSet = onSaveSet
        _reps = State(initialValue: candidate.reps)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                Text("\(candidate.exercise.title) · Quick start")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                Text("Bodyweight first set — Hearth Fit never invents starter weights.")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if expanded {
                HStack(spacing: 10) {
                    Text("\(candidate.exercise.title) · Bodyweight")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(Brand.text)
                    Spacer(minLength: 4)
                    HStack(spacing: 6) {
                        Button {
                            reps = max(1, reps - 1)
                        } label: {
                            Image(systemName: "minus")
                                .font(.caption.weight(.bold))
                                .frame(width: 32, height: 32)
                                .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8))
                                .foregroundStyle(Brand.text)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Decrease reps")

                        Text("× \(reps)")
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                            .foregroundStyle(Brand.text)
                            .frame(minWidth: 36)

                        Button {
                            reps = min(100, reps + 1)
                        } label: {
                            Image(systemName: "plus")
                                .font(.caption.weight(.bold))
                                .frame(width: 32, height: 32)
                                .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8))
                                .foregroundStyle(Brand.text)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Increase reps")
                    }
                }
                .padding(10)
                .background(Brand.canvas, in: RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(Brand.separator, lineWidth: 1))

                Button {
                    let chosen = reps
                    expanded = false
                    onSaveSet(chosen)
                } label: {
                    Text("Save set")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(MainActionStyle())
                .accessibilityIdentifier("today.quickLog.saveSet")
            } else {
                Button {
                    reps = candidate.reps
                    expanded = true
                } label: {
                    Text("+ Log a set")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(MainActionStyle())
                .accessibilityLabel("Log a bodyweight set of \(candidate.exercise.title)")
                .accessibilityIdentifier("today.quickLog.open")
            }
        }
        .padding(14)
        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Brand.separator, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.quickLog.card")
    }
}

/// Dismissible pending-approval card meant to sit strictly AFTER Wake & Workout on Today.
struct OnboardingV2PendingApprovalCard: View {
    let vaultName: String
    let matchCode: String
    let onDismiss: () -> Void
    let onManualPair: () -> Void

    private var formattedCode: String {
        let digits = matchCode.filter(\.isNumber)
        return digits.count == 6 ? "\(digits.prefix(3))  \(digits.suffix(3))" : matchCode
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 8) {
                Text("Approve this phone on \(vaultName)")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 8)
                Button("Hide", action: onDismiss)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Brand.secondary)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 32)
                    .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8))
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.pendingApproval.dismiss")
            }

            HStack {
                Text("Matching code")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                Spacer()
                Text(formattedCode)
                    .font(.subheadline.weight(.bold).monospaced())
                    .monospacedDigit()
                    .foregroundStyle(Brand.text)
                    .accessibilityIdentifier("today.pendingApproval.code")
            }

            Text("Retrying silently in the background. You can keep logging workouts locally until approved.")
                .font(.caption)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)

            Button(action: onManualPair) {
                Text("Pair with QR or code")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .padding(.horizontal, 12)
                    .frame(minHeight: 36)
                    .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8))
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(Brand.separator, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("today.pendingApproval.manualPair")
        }
        .padding(14)
        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Brand.caution.opacity(0.45), lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.stop.pendingApproval")
    }
}

/// One-time dismissible upgrade card for existing manually paired users only (criteria 22 & 23).
struct OnboardingV2UpgradeLinkGoogleCard: View {
    let onLinkGoogle: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 8) {
                Text("Link Google to find your vault from other devices.")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 8)
                Button("Dismiss", action: onDismiss)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(Brand.secondary)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 32)
                    .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8))
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("today.upgradeLinkGoogle.dismiss")
            }

            Text("Your existing manual pairing still works. Link Google anytime to discover your Mac vault across devices.")
                .font(.caption)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)

            Button(action: onLinkGoogle) {
                Text("Link Google")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 40)
                    .background(Brand.raised, in: Plate(cut: 6))
                    .overlay(Plate(cut: 6).stroke(Brand.separator, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("today.upgradeLinkGoogle.action")
        }
        .padding(14)
        .background(Brand.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(Brand.separator, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.stop.upgradeLinkGoogle")
    }
}
