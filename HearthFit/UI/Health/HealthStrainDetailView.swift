import SwiftUI

/// Strength-Aware Strain Detail: raw linear additive load
/// `Load = (Active min × Effort / 5) + (Steps / 1,000)` vs 7-day average
/// (never rescaled, explicit non-WHOOP note), segmented Strength / Cardio /
/// Steps bar, and quiet 1-10 Effort Review entry points.
struct HealthStrainDetailView: View {
    @Binding var dashboard: HealthDashboard
    let wide: Bool
    let onOpenWhy: (HealthDashboard.WhyTopic) -> Void
    let onOpenEffort: (String) -> Void
    let onOpenWorkout: (String) -> Void

    private var available: Bool {
        dashboard.strain != nil
    }

    private var averageChipText: String {
        guard available else { return "—" }
        if let avg = dashboard.strainAverage {
            return String(format: "7d avg %.1f", avg)
        }
        return "Building 7d avg"
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: "Strain",
                    subtitle: "Strength-aware linear load",
                    wide: wide,
                    whyTopic: dashboard.canExplain(.strain) ? .strain : nil,
                    onOpenWhy: onOpenWhy
                )

                // Hero Linear Load Plate
                HealthPlate(cut: 9, tone: .accent, padding: 14) {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(dashboard.strain.map { String(format: "%.1f", $0) } ?? "—")
                                .font(.system(size: 42, weight: .semibold))
                                .monospacedDigit()
                                .tracking(-1.0)
                                .foregroundStyle(available ? Brand.accent : Brand.control)
                                .accessibilityIdentifier("health.strain.total")

                            Text(available ? "daily load" : "No activity")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)

                            Spacer(minLength: 8)

                            HealthChip(text: averageChipText, tone: .neutral)
                        }

                        HealthStrainSegmentedBar(
                            strength: dashboard.strengthLoad ?? 0,
                            cardio: dashboard.cardioLoad ?? 0,
                            steps: dashboard.stepsLoad ?? 0,
                            average7d: dashboard.strainAverage,
                            available: available
                        )

                        if available {
                            HStack(spacing: 8) {
                                strainComponentTile(
                                    label: "Strength",
                                    color: HealthTheme.strainStrength,
                                    value: dashboard.strengthLoad ?? 0
                                )
                                strainComponentTile(
                                    label: "Cardio",
                                    color: HealthTheme.strainCardio,
                                    value: dashboard.cardioLoad ?? 0
                                )
                                strainComponentTile(
                                    label: "Steps",
                                    color: HealthTheme.strainSteps,
                                    value: dashboard.stepsLoad ?? 0
                                )
                            }
                        }

                        Text("Linear additive scale · Explicitly NOT WHOOP 0–21 · Training estimate · Not medical advice")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                // Transparent Formula Card
                HealthCard(padding: 14) {
                    VStack(alignment: .leading, spacing: 6) {
                        IndexLabel("TRANSPARENT FORMULA")
                        Text("Load = (Active min × Effort / 5) + (Steps / 1,000)")
                            .font(.caption.monospaced().weight(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(Brand.accent)
                            .fixedSize(horizontal: false, vertical: true)
                        Text("Strength sessions link directly to your Hearth Fit completed sets & volume and default to Effort 5/10 until reviewed.")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                // Additive Breakdown Card
                if available {
                    HealthCard(padding: 14) {
                        VStack(alignment: .leading, spacing: 12) {
                            IndexLabel("ADDITIVE BREAKDOWN")

                            ForEach(dashboard.contributors) { contributor in
                                contributorRow(contributor)
                                Rule()
                            }

                            if let stepsFormatted = dashboard.stepsFormatted,
                               let stepsLoad = dashboard.stepsLoad {
                                HStack(alignment: .center, spacing: 10) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text("Daily Steps (\(stepsFormatted))")
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(Brand.text)
                                        Text(
                                            dashboard.activity.stepsSource.map { "\(stepsFormatted) / 1,000 · \($0)" }
                                                ?? "\(stepsFormatted) / 1,000"
                                        )
                                            .font(.caption)
                                            .monospacedDigit()
                                            .foregroundStyle(Brand.secondary)
                                    }
                                    Spacer(minLength: 8)
                                    Text(String(format: "+%.1f", stepsLoad))
                                        .font(.subheadline.weight(.semibold))
                                        .monospacedDigit()
                                        .foregroundStyle(HealthTheme.strainSteps)
                                }
                                Rule()
                            }

                            HStack {
                                Text("Daily Total")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.text)
                                Spacer()
                                Text(dashboard.strain.map { String(format: "%.1f load", $0) } ?? "—")
                                    .font(.subheadline.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(Brand.text)
                            }
                        }
                    }
                } else {
                    HealthCard(padding: 14) {
                        Text("No workouts or daily steps synced yet — strain stays empty rather than showing 0.")
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, HealthTheme.bottomClearance)
        }
        .pageSurface()
        .modifier(CompactInlineNavModifier(wide: wide))
        .accessibilityIdentifier("health.detail.strain")
    }

    private func strainComponentTile(label: String, color: Color, value: Double) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 5) {
                HealthLegendDot(color: color)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                    .lineLimit(1)
            }
            Text(String(format: "+%.1f", value))
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(Brand.text)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private func contributorRow(_ contributor: HealthDashboard.StrainContributor) -> some View {
        let tint = contributor.category == .strength ? HealthTheme.strainStrength : HealthTheme.strainCardio
        let categoryLabel = contributor.category == .strength ? "Strength" : "Cardio"

        return VStack(alignment: .leading, spacing: 5) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                if let workoutID = contributor.workoutID {
                    Button {
                        onOpenWorkout(workoutID)
                    } label: {
                        Text("\(contributor.title) · \(categoryLabel)")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.text)
                    }
                    .buttonStyle(.plain)
                } else {
                    Text("\(contributor.title) · \(categoryLabel)")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                }
                Spacer(minLength: 8)
                Text(contributor.load.map { String(format: "+%.1f", $0) } ?? "—")
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle(contributor.load == nil ? Brand.control : tint)
            }

            if let mins = contributor.activeMinutes, let load = contributor.load {
                Text("\(contributor.subtitle) · \(mins)m × \(contributor.effort) / 5 = +\(String(format: "%.1f", load))")
                    .font(.caption)
                    .monospacedDigit()
                    .foregroundStyle(Brand.secondary)
            } else {
                Text("\(contributor.subtitle) · Active minutes unavailable")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
            }

            Button {
                onOpenEffort(contributor.id)
            } label: {
                HStack(spacing: 4) {
                    if contributor.isReviewed {
                        Text("Effort \(contributor.effort)/10 (reviewed) ·")
                            .foregroundStyle(Brand.secondary)
                        Text("Edit review")
                            .fontWeight(.semibold)
                            .foregroundStyle(Brand.accent)
                    } else {
                        Text("Effort 5/10 (default) ·")
                            .foregroundStyle(Brand.secondary)
                        Text("Add review")
                            .fontWeight(.semibold)
                            .foregroundStyle(Brand.accent)
                    }
                }
                .font(.caption)
                .monospacedDigit()
                .padding(.vertical, 2)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("health.strain.effort.\(contributor.id)")
        }
    }
}

/// Accessible 1-10 Effort Review sheet that previews workout & daily load live
/// and saves non-destructively (with Undo handled by the caller).
struct HealthEffortReviewSheet: View {
    let contributor: HealthDashboard.StrainContributor
    let currentDailyLoad: Double
    let onSave: (Int) -> Void
    let onReset: () -> Void
    let onDismiss: () -> Void

    @State private var draftEffort: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(
        contributor: HealthDashboard.StrainContributor,
        currentDailyLoad: Double,
        onSave: @escaping (Int) -> Void,
        onReset: @escaping () -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.contributor = contributor
        self.currentDailyLoad = currentDailyLoad
        self.onSave = onSave
        self.onReset = onReset
        self.onDismiss = onDismiss
        _draftEffort = State(initialValue: contributor.effort)
    }

    private var activeMinutes: Int {
        contributor.activeMinutes ?? 0
    }

    private var previewWorkoutLoad: Double {
        guard activeMinutes > 0 else { return 0 }
        let raw = Double(activeMinutes) * Double(draftEffort) / 5.0
        return (raw * 10).rounded() / 10
    }

    private var previewDailyTotal: Double {
        let baseWithoutThis = max(0, currentDailyLoad - (contributor.load ?? 0))
        return ((baseWithoutThis + previewWorkoutLoad) * 10).rounded() / 10
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .top, spacing: 12) {
                    VStack(alignment: .leading, spacing: 3) {
                        IndexLabel("EFFORT REVIEW · 1–10 SCALE", tint: Brand.accent)
                        Text(contributor.title)
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(Brand.text)
                            .accessibilityAddTraits(.isHeader)
                        Text("\(activeMinutes)m active · \(contributor.subtitle)")
                            .font(.caption)
                            .monospacedDigit()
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
                    .accessibilityIdentifier("health.effort.close")
                }

                // Accessible 1-10 Effort Selector Grid
                LazyVGrid(
                    columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 5),
                    spacing: 8
                ) {
                    ForEach(1...10, id: \.self) { level in
                        let selected = draftEffort == level
                        Button {
                            withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                                draftEffort = level
                            }
                        } label: {
                            Text("\(level)")
                                .font(.subheadline.monospaced().weight(.semibold))
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .foregroundStyle(selected ? Brand.onAccent : Brand.text)
                                .background(selected ? Brand.accent : Brand.raised, in: Plate(cut: 5))
                                .overlay {
                                    Plate(cut: 5)
                                        .stroke(selected ? Brand.accent : Brand.separator, lineWidth: 1)
                                }
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Effort \(level) of 10, \(HealthDashboard.effortDescriptor(for: level))")
                        .accessibilityAddTraits(selected ? .isSelected : [])
                        .accessibilityIdentifier("health.effort.option.\(level)")
                    }
                }

                // Live Recalculation Preview Card
                HealthCard(padding: 12) {
                    VStack(alignment: .leading, spacing: 5) {
                        HStack(alignment: .firstTextBaseline) {
                            Text("Effort \(draftEffort)/10 · \(HealthDashboard.effortDescriptor(for: draftEffort))")
                                .font(.subheadline.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(Brand.text)
                            Spacer(minLength: 8)
                            Text(String(format: "+%.1f load", previewWorkoutLoad))
                                .font(.subheadline.weight(.semibold))
                                .monospacedDigit()
                                .foregroundStyle(Brand.accent)
                                .accessibilityIdentifier("health.effort.previewLoad")
                        }
                        Text("\(activeMinutes)m × \(draftEffort) / 5 = +\(String(format: "%.1f", previewWorkoutLoad)) · New daily total: \(String(format: "%.1f", previewDailyTotal)) load")
                            .font(.caption)
                            .monospacedDigit()
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                HStack(alignment: .center, spacing: 12) {
                    Button("Reset default (5/10)", action: onReset)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("health.effort.reset")

                    Spacer(minLength: 8)

                    Button("Save effort (\(draftEffort)/10)") {
                        onSave(draftEffort)
                    }
                    .buttonStyle(HealthPlateButtonStyle(variant: .accent, cut: 7, compact: true))
                    .accessibilityIdentifier("health.effort.save")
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
        .accessibilityIdentifier("health.effort.sheet")
    }
}
