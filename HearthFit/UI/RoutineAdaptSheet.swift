import SwiftUI

struct RoutineAdaptSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type

    let routine: SavedRoutine
    var onApplied: (() -> Void)? = nil

    @State private var mode: RoutineReloadMode
    @State private var overrides: [UUID: Exercise] = [:]
    @State private var recoverySnapshot: [Muscle: Int]?
    @State private var preview: Guide?
    @State private var applyError: String?

    /// Keep the guide and the Start action on exactly the same set of
    /// proposed changes, even if a background refresh arrives during playback.
    private struct Guide: Identifiable {
        let routine: MovementRoutine
        let adaptation: RoutineAdaptation
        var id: UUID { routine.id }
        var firstLift: Exercise? {
            WorkoutPlan(
                gym: adaptation.targetGym, split: adaptation.routine.split,
                minutes: adaptation.routine.minutes, lifts: adaptation.plannedLifts
            ).firstGuidedLift
        }
    }

    init(routine: SavedRoutine, onApplied: (() -> Void)? = nil) {
        self.routine = routine
        self.onApplied = onApplied
        _mode = State(initialValue: routine.defaultMode)
    }

    private var adaptation: RoutineAdaptation? {
        store.adaptRoutine(routine, mode: mode, overrides: overrides, recovery: recoverySnapshot)
    }

    var body: some View {
        NavigationStack {
            Group {
                if let adaptation {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            headerCard(adaptation)
                            if !adaptation.plannedLifts.isEmpty {
                                WorkoutExportActions(
                                    plan: WorkoutPlan(
                                        gym: adaptation.targetGym,
                                        split: adaptation.routine.split,
                                        minutes: adaptation.routine.minutes,
                                        lifts: adaptation.plannedLifts
                                    ),
                                    title: routine.name,
                                    unresolved: adaptation.unconfirmedExercises
                                )
                            } else {
                                WorkoutExportActions(routine: routine, gym: store.log.gym)
                            }
                            modeSection
                            summaryBanner(adaptation)
                            liftsSection(adaptation)
                        }
                        .padding(.horizontal, 18)
                        .padding(.vertical, 12)
                        .frame(maxWidth: 640)
                        .frame(maxWidth: .infinity)
                    }
                    .background(Brand.canvas.ignoresSafeArea())
                    .safeAreaInset(edge: .bottom, spacing: 0) {
                        bottomBar(adaptation)
                    }
                } else {
                    ContentUnavailableView(
                        "No gym selected",
                        systemImage: "dumbbell",
                        description: Text("Select a gym before loading this routine.")
                    )
                    .background(Brand.canvas.ignoresSafeArea())
                }
            }
            .navigationTitle(routine.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .accessibilityIdentifier("cancelAdaptRoutine")
                }
            }
            .fullScreenCover(item: $preview) { guide in
                RoutinePreview(
                    routine: guide.routine,
                    firstLift: guide.firstLift,
                    onStart: guide.adaptation.readyToStart && store.log.active == nil
                        ? { apply(guide.adaptation, start: true) } : nil
                )
            }
            .alert("Hearth Fit", isPresented: Binding(
                get: { applyError != nil },
                set: { if !$0 { applyError = nil } }
            )) {
                Button("OK") { applyError = nil }
            } message: {
                Text(applyError ?? "")
            }
            .onAppear {
                if recoverySnapshot == nil {
                    recoverySnapshot = store.recoverySnapshot()
                }
            }
        }
    }

    private func showGuide(_ adaptation: RoutineAdaptation, focus: Exercise? = nil) {
        guard let routine = MovementRoutine(
            lifts: adaptation.plannedLifts,
            split: adaptation.routine.split,
            minutes: adaptation.routine.minutes,
            focus: focus,
            unit: adaptation.targetGym.unit,
            unresolved: adaptation.unconfirmedExercises
        ) else { return }
        preview = Guide(routine: routine, adaptation: adaptation)
    }

    private func headerCard(_ adaptation: RoutineAdaptation) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                if let source = routine.sourceGymName, !source.isEmpty, source != adaptation.targetGym.name {
                    Text(source)
                        .foregroundStyle(Brand.secondary)
                    Image(systemName: "arrow.right")
                        .font(.caption2.bold())
                        .foregroundStyle(Brand.secondary)
                        .accessibilityHidden(true)
                }
                Text(adaptation.targetGym.name)
                    .fontWeight(.semibold)
                    .foregroundStyle(Brand.text)
            }
            .font(.subheadline)
            Text("Original routine stays unchanged.")
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
                .accessibilityAddTraits(.isStaticText)
                .accessibilityIdentifier("routineOriginalIntactNote")
        }
        .panel()
    }

    private var modeSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            IndexLabel("Reload mode")
            Picker("Reload mode", selection: $mode) {
                ForEach(RoutineReloadMode.allCases) { option in
                    Text(option.label).tag(option)
                }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("routineModePicker")
            Text(mode.subtitle)
                .font(.caption)
                .foregroundStyle(Brand.secondary)
        }
    }

    private func summaryBanner(_ adaptation: RoutineAdaptation) -> some View {
        let icon: String = adaptation.canApply
            ? (adaptation.hasChanges ? "arrow.triangle.2.circlepath" : "checkmark.circle.fill")
            : "exclamationmark.triangle.fill"
        let tint: Color = adaptation.canApply
            ? (adaptation.hasChanges ? Brand.accent : Brand.success)
            : Brand.danger
        return HStack(spacing: 8) {
            Image(systemName: icon)
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            Text(adaptation.summary)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Brand.text)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(Brand.surface, in: Plate(cut: 7))
        .overlay(Plate(cut: 7).stroke(Brand.separator, lineWidth: 0.7))
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isStaticText)
        .accessibilityIdentifier("routineAdaptSummary")
    }

    private func liftsSection(_ adaptation: RoutineAdaptation) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if adaptation.canApply {
                Button {
                    showGuide(adaptation)
                } label: {
                    Label("Preview routine", systemImage: "play.circle.fill")
                        .font(.subheadline.weight(.semibold))
                        .frame(minHeight: 44)
                }
                .accessibilityIdentifier("previewSavedRoutine")
            }
            Rule()
            ForEach(adaptation.lifts) { lift in
                liftRow(lift, adaptation: adaptation)
                Rule()
            }
        }
    }

    private func liftRow(_ lift: AdaptedLift, adaptation: RoutineAdaptation) -> some View {
        let group = (lift.exercise ?? lift.original.exercise).muscle.group
        let tint = lift.exercise == nil ? Brand.secondary : Brand.color(for: group)
        let hasOverride = overrides[lift.original.id] != nil
        return VStack(alignment: .leading, spacing: 6) {
            let layout = type.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
                : AnyLayout(HStackLayout(alignment: .top, spacing: 8))
            layout {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        if lift.original.pinned {
                            Image(systemName: "pin.fill")
                                .font(.caption2)
                                .foregroundStyle(Brand.accent)
                                .accessibilityLabel("Pinned")
                        }
                        titleText(lift)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(lift.exercise == nil ? Brand.secondary : Brand.text)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let target = lift.exercise {
                        HStack(spacing: 8) {
                            Text(setSummary(lift, gym: adaptation.targetGym))
                                .font(.footnote.monospacedDigit())
                                .foregroundStyle(Brand.secondary)
                            if lift.needsWeightReview {
                                Text("Review weight")
                                    .font(.caption2.weight(.semibold))
                                    .foregroundStyle(Brand.caution)
                            }
                        }
                        .accessibilityElement(children: .combine)
                        Text(target.equipmentLabel)
                            .font(.caption)
                            .foregroundStyle(Brand.secondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                if !type.isAccessibilitySize {
                    rowControls(lift, adaptation: adaptation, hasOverride: hasOverride, tint: tint)
                }
            }
            if type.isAccessibilitySize {
                rowControls(lift, adaptation: adaptation, hasOverride: hasOverride, tint: tint)
            }
            if let reason = lift.change.reason {
                Text(reason)
                    .font(.caption)
                    .foregroundStyle(reasonColor(lift.change))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isStaticText)
                    .accessibilityIdentifier("adaptReason.\(lift.original.exercise.rawValue)")
            }
        }
        .padding(.vertical, 10)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("adaptedLift.\(lift.original.exercise.rawValue)")
    }

    @ViewBuilder
    private func rowControls(_ lift: AdaptedLift, adaptation: RoutineAdaptation, hasOverride: Bool, tint: Color) -> some View {
        HStack(spacing: 4) {
            if let target = lift.exercise {
                WatchExerciseButton(exercise: target, compact: true) {
                    showGuide(adaptation, focus: target)
                }
            }
            if !lift.alternatives.isEmpty || hasOverride {
                Menu {
                    if hasOverride {
                        Button("Reset to automatic", systemImage: "arrow.uturn.backward") {
                            overrides[lift.original.id] = nil
                        }
                        Divider()
                    }
                    ForEach(lift.alternatives, id: \.self) { option in
                        Button("\(option.title) · \(option.equipmentLabel)") {
                            overrides[lift.original.id] = option
                        }
                    }
                } label: {
                    Image(systemName: "arrow.left.arrow.right")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(tint)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Swap \(lift.original.exercise.title)")
                .accessibilityIdentifier("adaptSwap.\(lift.original.exercise.rawValue)")
            }
        }
    }

    private func titleText(_ lift: AdaptedLift) -> Text {
        switch lift.change {
        case .substituted(let replacement, _):
            Text("\(lift.original.exercise.title) → \(replacement.title)")
        case .omitted:
            Text("\(lift.original.exercise.title) · Skipped")
        case .kept, .keptWeightUpdated:
            Text(lift.original.exercise.title)
        }
    }

    private func reasonColor(_ change: AdaptationChange) -> Color {
        switch change {
        case .omitted: Brand.danger
        case .substituted: Brand.caution
        case .keptWeightUpdated: Brand.accent
        case .kept: Brand.secondary
        }
    }

    private func setSummary(_ lift: AdaptedLift, gym: Gym) -> String {
        let working = lift.sets.filter { !$0.isWarmup }
        let warmups = lift.sets.count - working.count
        let repsList = working.map(\.reps)
        let repsText: String
        if let first = repsList.first, repsList.allSatisfy({ $0 == first }) {
            repsText = "\(working.count) × \(first)"
        } else {
            repsText = repsList.map(String.init).joined(separator: ", ") + " reps"
        }
        let structureText = warmups > 0
            ? "\(warmups) warm-up\(warmups == 1 ? "" : "s") + \(repsText)"
            : repsText
        guard let exercise = lift.exercise, let topLoad = lift.topLoad else {
            return structureText
        }
        if exercise.offersAddedWeight || (exercise.allowsAddedWeight && topLoad > 1e-7) {
            return "\(structureText) · \(exercise.loadDisplay(topLoad, unit: gym.unit))"
        }
        let unit = gym.unit.rawValue + (exercise.perHand ? " each" : "")
        let workLoads = working.map(\.load)
        if let firstLoad = workLoads.first,
           workLoads.count > 1,
           !workLoads.allSatisfy({ abs($0 - firstLoad) < 1e-6 }) {
            let loadSequence = workLoads.map(\.loadLabel).joined(separator: ", ")
            return "\(structureText) · \(loadSequence) \(unit)"
        }
        return "\(structureText) · \(topLoad.loadLabel) \(unit)"
    }

    private func bottomBar(_ adaptation: RoutineAdaptation) -> some View {
        ActionBar {
            if store.log.active != nil {
                Text("Finish your active workout first.")
                    .font(.footnote)
                    .foregroundStyle(Brand.caution)
            } else {
                Text("\(adaptation.plannedLifts.count) \(adaptation.plannedLifts.count == 1 ? "lift" : "lifts") · \(routine.minutes) min")
                    .font(.subheadline.monospacedDigit())
                    .foregroundStyle(Brand.text)
            }
        } action: {
            let actions = type > .large
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                : AnyLayout(HStackLayout(spacing: 12))
            actions {
                if adaptation.readyToStart {
                    Button { apply(adaptation, start: false) } label: {
                        Text("Load")
                            .font(.subheadline.weight(.semibold)).foregroundStyle(Brand.accent)
                            .frame(minWidth: 48, minHeight: 46)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Load into Today")
                    .accessibilityIdentifier("applyRoutine")
                    Button("Start workout") { apply(adaptation, start: true) }
                        .accessibilityIdentifier("startRoutine")
                } else {
                    Button("Load into Today") { apply(adaptation, start: false) }
                        .accessibilityIdentifier("applyRoutine")
                        .accessibilityHint("Review weights on Today before starting")
                }
            }
            .disabled(!adaptation.canApply || store.log.active != nil)
        }
    }

    private func apply(_ adaptation: RoutineAdaptation, start: Bool) {
        guard store.applyRoutine(adaptation) else {
            applyError = "Couldn’t load this routine for \(adaptation.targetGym.name). Review your equipment or exclusions and try again."
            return
        }
        if start {
            store.start()
            guard store.log.active != nil else {
                applyError = store.message ?? "Check the weights for this gym."
                store.message = nil
                return
            }
        }
        onApplied?()
        dismiss()
    }
}

private extension RoutineAdaptation {
    var unconfirmedExercises: Set<Exercise> {
        Set(lifts.compactMap { lift in
            guard let exercise = lift.exercise else { return nil }
            if lift.needsWeightReview || (targetGym.range(for: exercise) != nil && lift.topLoad == nil) {
                return exercise
            }
            return nil
        })
    }

    var readyToStart: Bool { canApply && unconfirmedExercises.isEmpty }
}
