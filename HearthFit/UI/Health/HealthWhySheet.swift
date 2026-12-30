import SwiftUI

/// Instant local (<180ms) transparency sheet explaining exact inputs, 28-day
/// medians, deltas, weights, and source devices without cloud processing.
struct HealthWhySheet: View {
    let breakdown: HealthDashboard.WhyBreakdown
    let onDismiss: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .top, spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        IndexLabel("WHY? · LOCAL BREAKDOWN", tint: Brand.accent)
                        Text(breakdown.title)
                            .font(.title3.weight(.semibold))
                            .tracking(-0.3)
                            .foregroundStyle(Brand.text)
                            .accessibilityAddTraits(.isHeader)
                        Text(breakdown.subtitle)
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                    Spacer(minLength: 8)
                    Button(action: onDismiss) {
                        Image(systemName: "xmark")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                            .frame(width: 34, height: 34)
                            .background(Brand.raised, in: Circle())
                            .overlay {
                                Circle().stroke(Brand.separator, lineWidth: 1)
                            }
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close")
                    .accessibilityIdentifier("health.why.close")
                }

                VStack(spacing: 0) {
                    ForEach(Array(breakdown.rows.enumerated()), id: \.element.id) { index, row in
                        HStack(alignment: .top, spacing: 12) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(row.title)
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.text)
                                Text(row.detail)
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            Spacer(minLength: 10)
                            Text(row.value)
                                .font(.subheadline.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(row.value == "—" ? Brand.control : Brand.text)
                                .multilineTextAlignment(.trailing)
                        }
                        .padding(.vertical, 10)

                        if index < breakdown.rows.count - 1 {
                            Rule()
                        }
                    }
                }

                Rule()

                HStack(alignment: .center, spacing: 12) {
                    Text(breakdown.footer)
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 8)
                    Button("Done", action: onDismiss)
                        .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7, compact: true))
                        .accessibilityIdentifier("health.why.done")
                }
            }
            .padding(.horizontal, 18)
            .padding(.top, 18)
            .padding(.bottom, 22)
        }
        .background(Brand.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationBackground(Brand.surface)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.why.sheet")
    }
}

/// Calm, dismissible 3-line Morning Brief chamfered plate rendered inline from
/// the Health header without blocking top navigation.
struct HealthMorningBriefCard: View {
    let lines: [HealthDashboard.MorningBriefLine]
    let tone: HealthTone
    let ctaTitle: String
    let onDismiss: () -> Void
    let onPrimaryAction: () -> Void

    var body: some View {
        HealthPlate(cut: 8, tone: tone, padding: 14) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 8) {
                    IndexLabel("MORNING BRIEF · 3-LINE SUMMARY", tint: Brand.accent)
                    Spacer(minLength: 8)
                    Button("Dismiss", action: onDismiss)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("health.brief.dismiss")
                }

                VStack(spacing: 0) {
                    ForEach(Array(lines.enumerated()), id: \.element.id) { index, line in
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            IndexLabel(line.code, tint: Brand.secondary)
                                .frame(width: 82, alignment: .leading)
                            Text(line.text)
                                .font(.subheadline)
                                .foregroundStyle(Brand.text)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .padding(.vertical, 8)

                        if index < lines.count - 1 {
                            Rule()
                        }
                    }
                }

                Rule()

                HStack(alignment: .center, spacing: 10) {
                    Text("Local summary · Zero cloud AI · Not medical advice")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 8)
                    Button(action: onPrimaryAction) {
                        HStack(spacing: 4) {
                            Text(ctaTitle)
                            Image(systemName: "arrow.right")
                                .font(.caption2.weight(.semibold))
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                    }
                    .buttonStyle(.plain)
                    .fixedSize(horizontal: true, vertical: false)
                    .accessibilityIdentifier("health.brief.cta")
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("health.brief.card")
    }
}
