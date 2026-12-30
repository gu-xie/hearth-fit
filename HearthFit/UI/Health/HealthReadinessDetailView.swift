import SwiftUI

/// Readiness Detail screen & Duo inspector: Chamfered Horizon Band, 40/30/30
/// weighted input breakdown, no-partial-scoring notice, and single global
/// editable Sleep goal (6.0h-10.0h in 0.25h steps, default 8.0h).
struct HealthReadinessDetailView: View {
    @Binding var dashboard: HealthDashboard
    let wide: Bool
    let onOpenWhy: (HealthDashboard.WhyTopic) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var buildingNights: Int? {
        if case .buildingBaseline(let days) = dashboard.status {
            return days
        }
        return nil
    }

    private var sleepGoalHoursBinding: Binding<Double> {
        Binding(
            get: { dashboard.sleepGoalHours },
            set: { newHours in
                let minutes = Int((newHours * 60).rounded())
                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                    dashboard.setSleepGoal(minutes: minutes)
                }
            }
        )
    }

    var body: some View {
        let readiness = dashboard.readiness
        let heroTone: HealthTone = readiness.tone == .low ? .caution : .accent

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: "Readiness",
                    subtitle: "28-day personal baseline",
                    wide: wide,
                    whyTopic: dashboard.canExplain(.readiness) ? .readiness : nil,
                    onOpenWhy: onOpenWhy
                )

                // Hero Chamfered Horizon Band Plate
                HealthPlate(cut: 9, tone: heroTone, padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .center, spacing: 10) {
                            Text(readiness.score.map(String.init) ?? "—")
                                .font(.system(size: 42, weight: .semibold))
                                .monospacedDigit()
                                .tracking(-1.0)
                                .foregroundStyle(HealthTheme.readinessColor(for: readiness.tone))
                                .accessibilityIdentifier("health.readiness.score")
                            Spacer(minLength: 8)
                            HealthChip(
                                text: readiness.bandLabel,
                                tone: HealthTone(readiness: readiness.tone)
                            )
                        }

                        Text(readiness.deltaLabel)
                            .font(.caption)
                            .monospacedDigit()
                            .foregroundStyle(Brand.secondary)

                        HealthHorizonBand(
                            score: readiness.score,
                            iqrLow: readiness.iqrLow,
                            iqrHigh: readiness.iqrHigh,
                            median: readiness.median28d,
                            tone: readiness.tone,
                            buildingNights: buildingNights
                        )

                        Text("No partial readiness scoring: if any of HRV, RHR, or Sleep is missing or under 7 nights, Readiness shows — while available signals remain visible.")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                // Weighted Inputs Card (40% HRV / 30% RHR / 30% Sleep)
                HealthCard(padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        IndexLabel("WEIGHTED INPUTS (LOCAL FORMULA)")

                        weightedInputRow(
                            title: "Overnight HRV (SDNN)",
                            subtitle: dashboard.vitals.hrvSDNNSource.map { "40% weight · \($0)" } ?? "40% weight",
                            value: readiness.hrvText
                        )
                        Rule()
                        weightedInputRow(
                            title: "Overnight Resting HR",
                            subtitle: dashboard.vitals.rhrSource.map { "30% weight · \($0)" } ?? "30% weight",
                            value: readiness.rhrText
                        )
                        Rule()
                        weightedInputRow(
                            title: "Main Sleep Duration",
                            subtitle: "30% weight · vs \(dashboard.sleepGoalFormatted) global goal",
                            value: readiness.sleepText
                        )
                    }
                }

                // Single Global Editable Sleep Goal (6.0h-10.0h in 0.25h steps)
                HealthCard(padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .top, spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                IndexLabel("GLOBAL SLEEP GOAL")
                                Text("One target across all days (no weekday/weekend split)")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                            Spacer(minLength: 8)
                            Text(dashboard.sleepGoalFormatted)
                                .font(.title3.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(Brand.accent)
                                .accessibilityIdentifier("health.readiness.sleepGoalValue")
                        }

                        Slider(value: sleepGoalHoursBinding, in: 6.0...10.0, step: 0.25)
                            .tint(Brand.accent)
                            .accessibilityLabel("Global sleep goal hours")
                            .accessibilityValue(dashboard.sleepGoalFormatted)
                            .accessibilityIdentifier("health.readiness.sleepGoalSlider")

                        HStack(spacing: 8) {
                            Button("-15m") {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    dashboard.setSleepGoal(minutes: dashboard.sleepGoalMinutes - 15)
                                }
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 6, compact: true))
                            .disabled(dashboard.sleepGoalMinutes <= 360)
                            .accessibilityLabel("Decrease sleep goal by 15 minutes")
                            .accessibilityIdentifier("health.readiness.sleepGoalMinus")

                            Button("+15m") {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    dashboard.setSleepGoal(minutes: dashboard.sleepGoalMinutes + 15)
                                }
                            }
                            .buttonStyle(HealthPlateButtonStyle(variant: .secondary, cut: 6, compact: true))
                            .disabled(dashboard.sleepGoalMinutes >= 600)
                            .accessibilityLabel("Increase sleep goal by 15 minutes")
                            .accessibilityIdentifier("health.readiness.sleepGoalPlus")

                            Spacer(minLength: 8)

                            Button("Reset 8.0h") {
                                withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                    dashboard.resetSleepGoal()
                                }
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(Brand.accent)
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("health.readiness.sleepGoalReset")
                        }
                    }
                }

                Text("Training estimate · Not medical advice")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.top, 2)
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, HealthTheme.bottomClearance)
        }
        .pageSurface()
        .modifier(CompactInlineNavModifier(wide: wide))
        .accessibilityIdentifier("health.detail.readiness")
    }

    private func weightedInputRow(title: String, subtitle: String, value: String?) -> some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
            }
            Spacer(minLength: 8)
            Text(value ?? "—")
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(value == nil ? Brand.control : Brand.text)
        }
    }
}

struct CompactInlineNavModifier: ViewModifier {
    let wide: Bool

    func body(content: Content) -> some View {
        if wide {
            content
        } else {
            content
                .navigationBarTitleDisplayMode(.inline)
        }
    }
}
