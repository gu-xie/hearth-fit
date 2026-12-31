import SwiftUI

/// Hearth Fit Health v5 — Post-Workout Summary.
/// Matches screenshot `05-v5-post-workout.png`:
/// - Saved session volume / active duration / raw activity load
/// - Interactive 1–10 Workout effort rating ("How hard did it feel?") recalculating Daily activity load live
/// - Non-wrapping `5/10` effort badge
/// - Combined-source explanation with collapsed `Why this source?` (§10.4 factors only)
/// - Working `Undo merge (keep separate)` / `Combine again`
struct PostWorkoutSummaryView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var workoutID: String? = nil
    var wide: Bool = false
    var backLabel: String = "Today"
    var onSelectRoute: ((HealthV5DetailRoute) -> Void)? = nil
    var onDone: (() -> Void)? = nil

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    private var effortItem: HealthV5WorkoutEffortItem? {
        if let workoutID {
            return snapshot.activityLoad.workouts.first { $0.id == workoutID }
        }
        return snapshot.activityLoad.workouts.first
    }

    private var canonicalWorkout: HealthV5CanonicalWorkout? {
        if let workoutID {
            return snapshot.canonicalWorkouts.first { $0.id == workoutID }
        }
        if let effortID = effortItem?.id,
           let match = snapshot.canonicalWorkouts.first(where: { $0.id == effortID }) {
            return match
        }
        return snapshot.canonicalWorkouts.first
    }

    private var localCompletedWorkout: TrainingSession? {
        guard workoutID == nil else { return nil }
        return store.lastCompletedWorkout
    }

    private var hasCompletedWorkout: Bool {
        effortItem != nil || canonicalWorkout != nil || localCompletedWorkout != nil
    }

    private var showsBackControl: Bool {
        !wide || onDone != nil
    }

    private var workoutTitle: String {
        effortItem?.title
            ?? canonicalWorkout?.title
            ?? localCompletedWorkout?.plan.split.rawValue
            ?? "Workout"
    }

    private var durationMinutes: Int {
        if let mins = effortItem?.activeMinutes { return mins }
        if let local = localCompletedWorkout {
            let end = local.finishedAt ?? local.startedAt
            return max(1, Int(round(end.timeIntervalSince(local.startedAt) / 60)))
        }
        return 0
    }

    private var detailSummary: String {
        if let summary = effortItem?.detailSummary, !summary.isEmpty {
            return "\(durationMinutes) min · \(summary)"
        }
        if let local = localCompletedWorkout {
            let sets = local.workingSets.count
            if sets > 0 {
                return "\(durationMinutes) min · \(sets) sets"
            }
            return "\(durationMinutes) min"
        }
        return durationMinutes > 0 ? "\(durationMinutes) min" : "Session saved"
    }

    var body: some View {
        Group {
            if wide {
                summaryContent
            } else {
                ScrollView {
                    summaryContent
                        .padding(.horizontal, 16)
                        .padding(.top, 8)
                        .padding(.bottom, HealthV5Layout.bottomClearanceTarget)
                        .frame(maxWidth: 640)
                        .frame(maxWidth: .infinity)
                }
                .background(HealthV5Colors.canvas.ignoresSafeArea())
                .toolbar(.hidden, for: .navigationBar)
            }
        }
    }

    @ViewBuilder
    private var summaryContent: some View {
        if hasCompletedWorkout {
            VStack(alignment: .leading, spacing: 14) {
                headerSection
                savedPlateCard
                if effortItem != nil {
                    effortRatingCard
                }
                combinedSourcesCard

                if showsBackControl {
                    doneButton
                }
            }
        } else {
            emptySummaryContent
        }
    }

    private var emptySummaryContent: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 10) {
                    if showsBackControl {
                        backButton
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        Text("Post-workout summary")
                            .font(.headline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .accessibilityAddTraits(.isHeader)
                        Text("No completed workout yet")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                }
                Rule()
            }

            HealthV5ChamferCard(
                cut: 9,
                borderColor: HealthV5Colors.separator,
                background: HealthV5Colors.surface
            ) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("No completed workout to review")
                        .font(.subheadline.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                    Text("Complete a workout to review your session and rate effort.")
                        .font(.subheadline)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("healthv5.postWorkout.empty")

            if showsBackControl {
                doneButton
            }
        }
    }

    private var backButton: some View {
        Button {
            closeSummary()
        } label: {
            HStack(spacing: 4) {
                Image(systemName: "chevron.left")
                    .font(.subheadline.weight(.semibold))
                Text(wide ? "Back to \(backLabel)" : backLabel)
                    .font(.subheadline.weight(.semibold))
            }
            .foregroundStyle(HealthV5Colors.accent)
            .frame(minHeight: 36)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("healthv5.postWorkout.back")
    }

    private var doneButton: some View {
        Button {
            closeSummary()
        } label: {
            Text("Done · Back to \(backLabel)")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(HealthV5Colors.onAccent)
                .frame(maxWidth: .infinity, minHeight: 46)
                .background(HealthV5Colors.accent, in: Plate(cut: 8))
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("healthv5.postWorkout.done")
    }

    private var headerSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                if showsBackControl {
                    backButton
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text("Post-workout summary")
                        .font(.headline.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                        .accessibilityAddTraits(.isHeader)
                    Text("\(workoutTitle) · Finished")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }
            Rule()
        }
    }

    private var savedPlateCard: some View {
        let workoutLoadText = effortItem?.load.map { String(format: "+%.1f activity load", $0) }

        return HealthV5ChamferCard(
            cut: 9,
            borderColor: HealthV5Colors.successBorder,
            background: HealthV5Colors.surface
        ) {
            VStack(alignment: .leading, spacing: 6) {
                HealthV5AdaptiveRow(spacing: 8) {
                    Text("Workout saved")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(HealthV5Colors.success)
                } trailing: {
                    if let workoutLoadText {
                        Text(workoutLoadText)
                            .font(.subheadline.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.accent)
                            .accessibilityIdentifier("healthv5.postWorkout.savedLoad")
                    }
                }

                Text(workoutTitle)
                    .font(.title2.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)

                Text(detailSummary)
                    .font(.subheadline.monospacedDigit())
                    .foregroundStyle(HealthV5Colors.secondary)
            }
        }
    }

    private var effortRatingCard: some View {
        let currentEffort = effortItem?.effectiveEffort ?? 5
        let isDefault = effortItem?.isDefaultEffort ?? true
        let workoutLoad = effortItem?.load ?? (Double(durationMinutes) * Double(currentEffort) / 5.0)
        let dailyTotal = snapshot.activityLoad.totalLoad
        let beforeThisWorkout: Double? = {
            guard let dailyTotal else { return nil }
            let diff = ((dailyTotal - workoutLoad) * 10).rounded() / 10
            return diff > 0 ? diff : nil
        }()
        let gridColumns = Array(
            repeating: GridItem(.flexible(), spacing: 8),
            count: dynamicTypeSize.isAccessibilitySize ? 2 : 5
        )

        return HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
            VStack(alignment: .leading, spacing: 12) {
                HealthV5AdaptiveRow(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("How hard did it feel?")
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                        Text("Workout effort rating (1–10). Default is 5/10 until rated.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                } trailing: {
                    HealthV5EffortBadge(text: "\(currentEffort)/10", isDefault: isDefault)
                        .accessibilityIdentifier("healthv5.postWorkout.effortBadge")
                }

                LazyVGrid(columns: gridColumns, spacing: 8) {
                    ForEach(1...10, id: \.self) { value in
                        let selected = currentEffort == value
                        Button {
                            if let id = effortItem?.id {
                                healthV5.setEffortRating(value, for: id)
                            }
                        } label: {
                            Text("\(value)")
                                .font(.callout.weight(.bold).monospacedDigit())
                                .foregroundStyle(selected ? HealthV5Colors.onAccent : HealthV5Colors.text)
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .background(
                                    selected ? HealthV5Colors.accent : HealthV5Colors.raised,
                                    in: Plate(cut: 6)
                                )
                                .overlay(
                                    Plate(cut: 6)
                                        .stroke(
                                            selected ? HealthV5Colors.accent : HealthV5Colors.separator,
                                            lineWidth: 1
                                        )
                                )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Workout effort \(value) out of 10")
                        .accessibilityAddTraits(selected ? .isSelected : [])
                        .accessibilityIdentifier("healthv5.postWorkout.effort.\(value)")
                    }
                }

                // Live recalculated readout box
                VStack(alignment: .leading, spacing: 4) {
                    HealthV5AdaptiveRow(spacing: 8) {
                        Text("\(currentEffort)/10 · \(HealthV5EffortCopy.label(for: currentEffort))")
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.text)
                    } trailing: {
                        Text(String(format: "+%.1f load", workoutLoad))
                            .font(.subheadline.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.accent)
                            .accessibilityIdentifier("healthv5.postWorkout.workoutLoad")
                    }

                    let dailyText = dailyTotal.map { String(format: "%.1f", $0) } ?? "—"
                    let beforeText = beforeThisWorkout.map { String(format: " (was %.1f before %@)", $0, workoutTitle) } ?? ""
                    Text("\(durationMinutes) min × \(currentEffort) ÷ 5 = +\(String(format: "%.1f", workoutLoad)) · Daily activity load: \(dailyText)\(beforeText)")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("healthv5.postWorkout.dailyLoadReadout")
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))

                if snapshot.activityLoad.totalLoad != nil {
                    HealthV5ActivityLoadBar(load: snapshot.activityLoad)
                }
            }
        }
    }

    @ViewBuilder
    private var combinedSourcesCard: some View {
        if let canonical = canonicalWorkout, canonical.recordings.count >= 2 {
            let isSplit = canonical.decision == .separate
            let primaryName = canonical.primaryRecording?.sourceName ?? canonical.recordings[0].sourceName

            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 10) {
                    Text(
                        isSplit
                            ? "Kept as \(canonical.recordings.count) separate recordings"
                            : "Combined from \(canonical.recordings.count) recordings"
                    )
                    .font(.subheadline.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)
                    .accessibilityIdentifier("healthv5.postWorkout.mergeHeading")

                    Text(
                        isSplit
                            ? "Your recordings now appear as separate entries. Both originals stay saved."
                            : "Used \(primaryName) as the main recording and kept your other recorded details attached. Both originals stay saved."
                    )
                    .font(.subheadline)
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                    HealthV5RichnessDisclosure(
                        recordings: canonical.recordings,
                        identifier: "healthv5.postWorkout.whyThisSource"
                    )

                    WrapLayout(spacing: 10, lineSpacing: 8) {
                        HealthV5CompactActionButton(
                            title: isSplit ? "Combine again" : "Undo merge (keep separate)",
                            emphasis: .secondary,
                            minHeight: 44
                        ) {
                            if isSplit {
                                healthV5.mergeCanonicalWorkout(id: canonical.id)
                            } else {
                                healthV5.splitCanonicalWorkout(id: canonical.id)
                            }
                        }
                        .accessibilityIdentifier("healthv5.postWorkout.undoMerge")

                        Button {
                            if let onSelectRoute {
                                onSelectRoute(.workout(canonical.id))
                            } else {
                                healthV5.showingPostWorkoutSummary = false
                                healthV5.openDetail(.workout(canonical.id))
                            }
                        } label: {
                            HStack(spacing: 4) {
                                Text("Pick main source")
                                Image(systemName: "chevron.right")
                                    .font(.caption2.weight(.semibold))
                            }
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .frame(minHeight: 38)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthv5.postWorkout.pickMainSource")
                    }
                }
            }
        } else {
            HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Recorded in Hearth Fit only")
                        .font(.subheadline.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                    Text("No additional watch or external recording is linked for this session.")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    private func closeSummary() {
        if let onDone {
            onDone()
        } else {
            healthV5.showingPostWorkoutSummary = false
        }
    }
}
