import SwiftUI

enum TodaySplitChoice: String, CaseIterable, Identifiable, Sendable {
    case push = "Push"
    case pull = "Pull"
    case legs = "Legs"
    case upper = "Upper"
    case lower = "Lower"
    case fullBody = "Full Body"
    case cardio = "Cardio"
    case rest = "Rest"

    var id: String { rawValue }

    var storeSplit: Split? {
        switch self {
        case .push: .push
        case .pull: .pull
        case .legs: .legs
        case .upper: .upper
        case .lower: .lower
        case .fullBody: .full
        case .cardio, .rest: nil
        }
    }

    static func from(split: Split) -> TodaySplitChoice {
        switch split {
        case .push: .push
        case .pull: .pull
        case .legs: .legs
        case .upper: .upper
        case .lower: .lower
        case .full, .fresh, .light: .fullBody
        }
    }
}

enum TodaySessionMode: String, CaseIterable, Identifiable, Sendable {
    case normal = "Normal"
    case quick = "Quick"
    case light = "Light"

    var id: String { rawValue }
}

/// Reusable 1-tap Old-Today workout controls embedded both inline on the Today
/// Day Rail (iPhone compact) and inside Duo Wide's 55% trailing inspector.
struct TodayWorkoutControlsView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let gym: Gym
    var wide: Bool = false
    var onInlineToast: ((String, (() -> Void)?) -> Void)? = nil

    @State private var railSplitOverride: TodaySplitChoice? = nil
    @State private var activeMode: TodaySessionMode = .normal
    @State private var showWarmupsGlobal: Bool = true
    @State private var warmupExpanded: [Exercise: Bool] = [:]
    @State private var completedWarmupSets: Set<String> = []
    @State private var completedWorkingSets: Set<String> = []
    @State private var swapTarget: Exercise? = nil
    @State private var prefTarget: Exercise? = nil
    @State private var localToast: LocalWorkoutToast? = nil

    private struct LocalWorkoutToast: Identifiable {
        let id = UUID()
        let message: String
        let undoAction: (() -> Void)?
    }

    private var selectedSplit: TodaySplitChoice {
        if let override = railSplitOverride {
            return override
        }
        if let rail = healthV5.snapshot.railWorkout {
            if rail.isRestDay { return .rest }
            if rail.modeLabel.lowercased() == "cardio" { return .cardio }
        }
        if store.split == .light {
            return .push
        }
        return TodaySplitChoice.from(split: store.split)
    }

    private var isRestSelected: Bool {
        selectedSplit == .rest
    }

    private var isCardioSelected: Bool {
        selectedSplit == .cardio
    }

    private var canMix: Bool {
        !isRestSelected && !isCardioSelected && store.canMixUnpinnedLifts
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if wide {
                wideHeaderBar
            }

            if let localToast {
                inlineUndoBanner(localToast)
            }

            splitSelectorSection

            if !isRestSelected {
                modeAndMixSection
            }

            if isRestSelected {
                restDayInlineCard
            } else if isCardioSelected {
                cardioInlineList
            } else {
                exerciseCardsList
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onAppear {
            syncInitialModeFromStore()
        }
        .onChange(of: store.split) { _, newSplit in
            if newSplit == .light {
                activeMode = .light
            } else if activeMode == .light {
                activeMode = store.minutes <= 20 ? .quick : .normal
            }
        }
        .sheet(item: $swapTarget) { exercise in
            TodayExerciseSwapSheet(
                exercise: exercise,
                replacements: replacementCandidates(for: exercise)
            ) { replacement in
                applySwap(from: exercise, to: replacement)
                swapTarget = nil
            }
        }
        .sheet(item: $prefTarget) { exercise in
            TodayExercisePreferenceSheet(
                exercise: exercise,
                currentPreference: store.log.preferences[exercise] ?? .neutral,
                currentNote: store.log.preferenceNotes?[exercise],
                onSave: { pref, note in
                    _ = store.setPreference(pref, for: exercise, note: note ?? "", keepOrder: true)
                    prefTarget = nil
                },
                onClear: {
                    _ = store.setPreference(.neutral, for: exercise, note: "", keepOrder: true)
                    prefTarget = nil
                },
                onSwapNow: { note in
                    let candidate = replacementCandidates(for: exercise).first
                    _ = store.setPreference(.excluded, for: exercise, note: note ?? "", keepOrder: true)
                    if let candidate, store.exercises.contains(exercise) {
                        applySwap(from: exercise, to: candidate)
                    } else if let candidate {
                        emitToast("Exercise changed · \(candidate.title)", undo: { store.undoLineupChange() })
                    }
                    prefTarget = nil
                }
            )
        }
    }

    // MARK: - Wide Inspector Header (Duo 55% Trailing Pane)

    private var wideHeaderBar: some View {
        HealthV5ChamferCard(cut: 8, padding: 12) {
            HealthV5AdaptiveRow(spacing: 8) {
                Text("\(gym.name) · Warm-up ramps \(showWarmupsGlobal ? "On" : "Off")")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(HealthV5Colors.secondary)
            } trailing: {
                Button(showWarmupsGlobal ? "Hide warm-ups" : "Show warm-ups") {
                    withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                        showWarmupsGlobal.toggle()
                    }
                }
                .font(.footnote.weight(.semibold))
                .foregroundStyle(HealthV5Colors.accent)
                .buttonStyle(.plain)
                .accessibilityIdentifier("today.controls.toggleWarmups")
            }
        }
    }

    // MARK: - 1. Split Pills (8 Splits)

    private var splitSelectorSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Workout type")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)

            WrapLayout(spacing: 6, lineSpacing: 6) {
                ForEach(TodaySplitChoice.allCases) { choice in
                    let isSelected = selectedSplit == choice
                    Button {
                        selectSplit(choice)
                    } label: {
                        Text(choice.rawValue)
                            .font(.subheadline.weight(isSelected ? .semibold : .medium))
                            .foregroundStyle(isSelected ? HealthV5Colors.accent : HealthV5Colors.text)
                            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                            .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .frame(minHeight: 36)
                            .background(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .fill(isSelected ? HealthV5Colors.accentSubtle : HealthV5Colors.canvas)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(isSelected ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .accessibilityIdentifier("today.controls.split.\(choice.rawValue)")
                }
            }
        }
    }

    // MARK: - 2. Mode Pills + Mix Unpinned Lifts

    private var modeAndMixSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Session pace & mix")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)

            WrapLayout(spacing: 6, lineSpacing: 6) {
                ForEach(TodaySessionMode.allCases) { mode in
                    let isSelected = activeMode == mode
                    Button {
                        selectMode(mode)
                    } label: {
                        Text(mode.rawValue)
                            .font(.subheadline.weight(isSelected ? .semibold : .medium))
                            .foregroundStyle(isSelected ? HealthV5Colors.accent : HealthV5Colors.text)
                            .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                            .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .frame(minHeight: 36)
                            .background(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .fill(isSelected ? HealthV5Colors.accentSubtle : HealthV5Colors.canvas)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .stroke(isSelected ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                    .accessibilityIdentifier("today.controls.mode.\(mode.rawValue)")
                }

                Button {
                    mixUnpinnedLifts()
                } label: {
                    Text(canMix ? "Mix unpinned lifts" : "No exercises to mix")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(canMix ? HealthV5Colors.text : HealthV5Colors.secondary)
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .frame(minHeight: 36)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(HealthV5Colors.canvas)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .stroke(HealthV5Colors.separator.opacity(canMix ? 1 : 0.55), lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
                .disabled(!canMix)
                .accessibilityIdentifier("today.controls.mix")
            }
        }
    }

    // MARK: - 3. Exercise Rows (Pin, Swap, Like/Avoid, Warm-Up Ramp, Working Sets)

    private var exerciseCardsList: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(store.exercises) { exercise in
                exerciseCard(exercise)
            }
        }
    }

    private func exerciseCard(_ exercise: Exercise) -> some View {
        let isPinned = store.held.contains(exercise)
        let pref = store.log.preferences[exercise] ?? .neutral
        let prefNote = store.log.preferenceNotes?[exercise]
        let planned = resolvedPreview(for: exercise)
        let warmups = planned?.sets.filter(\.isWarmup) ?? []
        let workingSets = planned?.sets.filter { !$0.isWarmup } ?? []
        let isWarmupOpen = warmupExpanded[exercise] ?? (exercise.tier == .heavyCompound)

        return VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                Text(exercise.title)
                    .font(.callout.weight(.bold))
                    .foregroundStyle(HealthV5Colors.text)
                    .fixedSize(horizontal: false, vertical: true)

                Text(plannedSetsSummary(for: exercise, workingSets: workingSets))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(HealthV5Colors.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                if pref != .neutral, let prefNote, !prefNote.isEmpty {
                    Text("Reason: \(prefNote)")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            // 1-tap action chips: Pin, Swap, Like / Avoid
            WrapLayout(spacing: 6, lineSpacing: 6) {
                Button {
                    withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion, duration: HealthV5Motion.microDuration)) {
                        store.toggleHold(exercise)
                    }
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: isPinned ? "pin.fill" : "pin")
                            .font(.caption.weight(.semibold))
                        Text(isPinned ? "Pinned" : "Pin")
                            .font(.caption.weight(.semibold))
                    }
                    .foregroundStyle(isPinned ? HealthV5Colors.accent : HealthV5Colors.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .frame(minHeight: 34)
                    .background(
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .fill(isPinned ? HealthV5Colors.accentSubtle : HealthV5Colors.surface)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .stroke(isPinned ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
                    )
                }
                .buttonStyle(.plain)
                .accessibilityLabel(isPinned ? "Pinned \(exercise.title)" : "Pin \(exercise.title)")
                .accessibilityAddTraits(isPinned ? .isSelected : [])
                .accessibilityIdentifier("today.controls.pin.\(exercise.rawValue)")

                Button {
                    swapTarget = exercise
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "arrow.left.arrow.right")
                            .font(.caption.weight(.semibold))
                        Text("Swap")
                            .font(.caption.weight(.semibold))
                    }
                    .foregroundStyle(HealthV5Colors.text)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                    .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .frame(minHeight: 34)
                    .background(
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .fill(HealthV5Colors.surface)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .stroke(HealthV5Colors.separator, lineWidth: 1)
                    )
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Swap \(exercise.title)")
                .accessibilityIdentifier("today.controls.swap.\(exercise.rawValue)")

                Button {
                    prefTarget = exercise
                } label: {
                    Text(preferenceChipTitle(for: pref))
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(preferenceChipForeground(for: pref))
                        .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 1)
                        .fixedSize(horizontal: !dynamicTypeSize.isAccessibilitySize, vertical: true)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .frame(minHeight: 34)
                        .background(
                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                .fill(preferenceChipBackground(for: pref))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 7, style: .continuous)
                                .stroke(preferenceChipBorder(for: pref), lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(preferenceChipTitle(for: pref)) \(exercise.title)")
                .accessibilityIdentifier("today.controls.pref.\(exercise.rawValue)")
            }

            // 4. Auto-expanded collapsible ascending Warm-up ramp for heavy compounds
            if showWarmupsGlobal && !warmups.isEmpty {
                warmupRampBox(for: exercise, warmups: warmups, isExpanded: isWarmupOpen)
            }

            // Working sets (separate checkmarks from warm-ups)
            if !workingSets.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(workingSets.enumerated()), id: \.offset) { index, setTarget in
                        let key = "\(exercise.rawValue):work:\(index)"
                        let isDone = completedWorkingSets.contains(key)
                        HStack(spacing: 8) {
                            Text("Set \(index + 1) of \(workingSets.count) · \(formatSet(setTarget, exercise: exercise))")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.text)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 4)
                            setCheckbox(
                                isDone: isDone,
                                accessibilityLabel: "Complete \(exercise.title) set \(index + 1)",
                                identifier: "today.controls.workSet.\(exercise.rawValue).\(index)"
                            ) {
                                toggleSetKey(key, in: &completedWorkingSets)
                            }
                        }
                    }
                }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(HealthV5Colors.canvas)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .stroke(isPinned ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("today.controls.exercise.\(exercise.rawValue)")
    }

    private func warmupRampBox(for exercise: Exercise, warmups: [SetTarget], isExpanded: Bool) -> some View {
        let rampText = warmups.enumerated().map { idx, set in
            let prefix = (idx == 0 && exercise.tier == .heavyCompound && abs(set.load - gym.bar.minimum) < 1e-6) ? "Bar " : ""
            return "\(prefix)\(formatSet(set, exercise: exercise))"
        }.joined(separator: " → ")

        return VStack(alignment: .leading, spacing: 8) {
            Button {
                withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion, duration: HealthV5Motion.microDuration)) {
                    warmupExpanded[exercise] = !isExpanded
                }
            } label: {
                HStack(spacing: 8) {
                    Text("Warm-up · \(warmups.count) sets · 30s rest")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(HealthV5Colors.text)
                    Spacer(minLength: 4)
                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Warm-up, \(warmups.count) sets, 30 seconds rest")
            .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")
            .accessibilityIdentifier("today.controls.warmupToggle.\(exercise.rawValue)")

            if isExpanded {
                Text(rampText)
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(HealthV5Colors.text)
                    .fixedSize(horizontal: false, vertical: true)

                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(warmups.enumerated()), id: \.offset) { index, set in
                        let key = "\(exercise.rawValue):warmup:\(index)"
                        let isDone = completedWarmupSets.contains(key)
                        let prefix = (index == 0 && exercise.tier == .heavyCompound && abs(set.load - gym.bar.minimum) < 1e-6) ? "Bar " : ""
                        HStack(spacing: 8) {
                            Text("Warm-up \(index + 1) · \(prefix)\(formatSet(set, exercise: exercise))")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(HealthV5Colors.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 4)
                            setCheckbox(
                                isDone: isDone,
                                accessibilityLabel: "Complete \(exercise.title) warm-up set \(index + 1)",
                                identifier: "today.controls.warmupSet.\(exercise.rawValue).\(index)"
                            ) {
                                toggleSetKey(key, in: &completedWarmupSets)
                            }
                        }
                    }
                }
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(HealthV5Colors.surface)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.separator, style: StrokeStyle(lineWidth: 1, dash: [4, 3]))
        )
    }

    private func setCheckbox(
        isDone: Bool,
        accessibilityLabel: String,
        identifier: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            RoundedRectangle(cornerRadius: 5, style: .continuous)
                .fill(isDone ? HealthV5Colors.successSubtle : HealthV5Colors.surface)
                .overlay(
                    RoundedRectangle(cornerRadius: 5, style: .continuous)
                        .stroke(isDone ? HealthV5Colors.success : HealthV5Colors.control, lineWidth: 1.4)
                )
                .overlay {
                    if isDone {
                        Image(systemName: "checkmark")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(HealthV5Colors.success)
                    }
                }
                .frame(width: 24, height: 24)
                .frame(minWidth: 36, minHeight: 36)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabel)
        .accessibilityValue(isDone ? "Completed" : "Not completed")
        .accessibilityIdentifier(identifier)
    }

    private var restDayInlineCard: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Rest Day · Active recovery")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
            Text("No planned lifts today. Tap any split above if you decide to train anyway.")
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(HealthV5Colors.canvas)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.separator, lineWidth: 1)
        )
    }

    private var cardioInlineList: some View {
        let blocks: [(id: String, title: String, detail: String)] = {
            switch activeMode {
            case .quick:
                return [
                    ("warmup", "Easy Warm-up Jog", "5 min · conversational pace"),
                    ("main", "Tempo Block", "10 min · steady threshold"),
                    ("cool", "Cool-down Walk", "5 min · easy stride")
                ]
            case .light:
                return [
                    ("warmup", "Easy Walk", "10 min · relaxed pace"),
                    ("main", "Zone 2 Stride", "10 min · nose breathing")
                ]
            case .normal:
                return [
                    ("warmup", "Easy Warm-up Jog", "10 min · conversational pace"),
                    ("main", "Tempo Block", "15 min · steady effort"),
                    ("cool", "Cool-down Walk", "5 min · recovery")
                ]
            }
        }()

        return VStack(alignment: .leading, spacing: 8) {
            ForEach(blocks, id: \.id) { block in
                let key = "cardio:\(block.id)"
                let done = completedWorkingSets.contains(key)
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(block.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.text)
                        Text(block.detail)
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                    Spacer(minLength: 4)
                    setCheckbox(
                        isDone: done,
                        accessibilityLabel: "Complete \(block.title)",
                        identifier: "today.controls.cardio.\(block.id)"
                    ) {
                        toggleSetKey(key, in: &completedWorkingSets)
                    }
                }
                .padding(10)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(HealthV5Colors.canvas)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(HealthV5Colors.separator, lineWidth: 1)
                )
            }
        }
    }

    private func inlineUndoBanner(_ toast: LocalWorkoutToast) -> some View {
        HStack(spacing: 10) {
            Text(toast.message)
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 4)
            if let undo = toast.undoAction {
                Button("Undo") {
                    undo()
                    localToast = nil
                }
                .font(.caption.weight(.bold))
                .foregroundStyle(HealthV5Colors.accent)
                .frame(minWidth: 44, minHeight: 36)
                .buttonStyle(.plain)
                .accessibilityIdentifier("today.controls.undoSwap")
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(HealthV5Colors.raised)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.accentBorder, lineWidth: 1)
        )
    }

    // MARK: - Actions & Helpers

    private func syncInitialModeFromStore() {
        if store.split == .light || healthV5.snapshot.lighterSwap.isApplied {
            activeMode = .light
        } else if store.minutes <= 20 {
            activeMode = .quick
        } else {
            activeMode = .normal
        }
    }

    private func selectSplit(_ choice: TodaySplitChoice) {
        withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion, duration: HealthV5Motion.microDuration)) {
            if let split = choice.storeSplit {
                railSplitOverride = nil
                store.switchTo(split)
                if activeMode == .light { activeMode = .normal }
                syncRailSummary(title: "\(choice.rawValue) A", mode: activeMode.rawValue, isRest: false)
            } else if choice == .rest {
                railSplitOverride = .rest
                syncRailSummary(title: "Rest Day", mode: "Active recovery", isRest: true)
            } else if choice == .cardio {
                railSplitOverride = .cardio
                syncRailSummary(title: "30-min Tempo Run", mode: "Cardio", isRest: false)
            }
        }
    }

    private func selectMode(_ mode: TodaySessionMode) {
        withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion, duration: HealthV5Motion.microDuration)) {
            activeMode = mode
            if !isCardioSelected && !isRestSelected {
                switch mode {
                case .normal:
                    if store.split == .light {
                        store.switchTo(selectedSplit.storeSplit ?? .push)
                    }
                    store.setDuration(45)
                case .quick:
                    if store.split == .light {
                        store.switchTo(selectedSplit.storeSplit ?? .push)
                    }
                    store.setDuration(20)
                case .light:
                    store.switchTo(.light)
                }
            }
            if healthV5.snapshot.railWorkout != nil {
                healthV5.snapshot.railWorkout?.modeLabel = mode.rawValue
            }
        }
    }

    private func mixUnpinnedLifts() {
        guard canMix else { return }
        store.shuffle()
        emitToast(store.held.isEmpty ? "Mixed lifts for today" : "Mixed unpinned lifts", undo: {
            store.undoLineupChange()
        })
    }

    private func replacementCandidates(for exercise: Exercise) -> [Exercise] {
        let fromPlanner = store.planner?.replacements(for: exercise, in: store.exercises) ?? []
        if !fromPlanner.isEmpty { return fromPlanner }
        return store.eligibleDraftAdditions.filter { $0.muscle.group == exercise.muscle.group }
    }

    private func applySwap(from old: Exercise, to replacement: Exercise) {
        store.replace(old, with: replacement)
        emitToast("Exercise changed · \(replacement.title)") {
            store.undoLineupChange()
        }
    }

    private func emitToast(_ message: String, undo: (() -> Void)? = nil) {
        if let onInlineToast {
            onInlineToast(message, undo)
        } else {
            localToast = LocalWorkoutToast(message: message, undoAction: undo)
        }
    }

    private func syncRailSummary(title: String, mode: String, isRest: Bool) {
        guard var rail = healthV5.snapshot.railWorkout else { return }
        rail.title = title
        rail.modeLabel = mode
        rail.isRestDay = isRest
        if isRest {
            rail.durationMinutes = 0
            rail.totalSets = 0
            rail.volumeText = "Active recovery"
        } else if title.contains("Tempo Run") {
            rail.durationMinutes = 30
            rail.totalSets = 3
            rail.volumeText = "30 min steady effort"
        } else {
            let estimatedMin = store.timing?.estimatedMinutes ?? store.minutes
            let workingCount = store.exercises.reduce(0) { sum, ex in
                let sets = resolvedPreview(for: ex)?.workingSets ?? 3
                return sum + sets
            }
            rail.durationMinutes = estimatedMin
            rail.totalSets = workingCount
            rail.volumeText = "\(store.exercises.count) exercises"
        }
        healthV5.snapshot.railWorkout = rail
    }

    private func resolvedPreview(for exercise: Exercise) -> PlannedLift? {
        if let exact = store.preview(exercise) {
            return exact
        }
        if let range = gym.range(for: exercise) {
            let base = store.suggestions[exercise]?.load ?? defaultDisplayTopLoad(for: exercise, in: range)
            let adjusted = activeMode == .light ? max(range.minimum, (base * 0.85)) : base
            if let built = store.preview(exercise, topLoad: adjusted) {
                return built
            }
            return try? PlannedLift.build(
                exercise,
                in: gym,
                topLoad: adjusted,
                light: activeMode == .light,
                scheme: store.log.loadingScheme(for: exercise),
                history: store.log.history,
                goal: store.log.effectiveGoal
            )
        }
        return try? PlannedLift.build(
            exercise,
            in: gym,
            topLoad: nil,
            light: activeMode == .light,
            scheme: store.log.loadingScheme(for: exercise),
            history: store.log.history,
            goal: store.log.effectiveGoal
        )
    }

    private func defaultDisplayTopLoad(for exercise: Exercise, in range: LoadRange) -> Double {
        if exercise.tier == .heavyCompound {
            return min(range.maximum, max(range.minimum, gym.unit == .lb ? 185 : 85))
        }
        return range.minimum
    }

    private func plannedSetsSummary(for exercise: Exercise, workingSets: [SetTarget]) -> String {
        guard !workingSets.isEmpty else { return "Planned sets" }
        let repsList = workingSets.map(\.reps)
        let topLoad = workingSets.map(\.load).max() ?? 0
        let repPart: String
        if let first = repsList.first, repsList.allSatisfy({ $0 == first }) {
            repPart = "\(workingSets.count)×\(first)"
        } else {
            repPart = "\(workingSets.count) sets (\(repsList.map(String.init).joined(separator: "/")))"
        }
        if topLoad > 0 {
            let unit = gym.unit.rawValue + (exercise.perHand ? " each" : "")
            return "Planned sets · \(repPart) @ \(topLoad.loadLabel) \(unit)"
        }
        return "Planned sets · \(repPart) · Bodyweight"
    }

    private func formatSet(_ set: SetTarget, exercise: Exercise) -> String {
        if set.load > 0 {
            let unit = gym.unit.rawValue + (exercise.perHand ? " each" : "")
            return "\(set.load.loadLabel) \(unit) × \(set.reps)"
        }
        return "Bodyweight × \(set.reps)"
    }

    private func toggleSetKey(_ key: String, in set: inout Set<String>) {
        if !set.insert(key).inserted {
            set.remove(key)
        }
    }

    private func preferenceChipTitle(for preference: Preference) -> String {
        switch preference {
        case .preferred: "More often"
        case .less: "Less often"
        case .excluded: "Excluded"
        case .neutral: "Like / Avoid"
        }
    }

    private func preferenceChipForeground(for preference: Preference) -> Color {
        switch preference {
        case .preferred: HealthV5Colors.success
        case .less: HealthV5Colors.caution
        case .excluded: HealthV5Colors.danger
        case .neutral: HealthV5Colors.text
        }
    }

    private func preferenceChipBackground(for preference: Preference) -> Color {
        switch preference {
        case .preferred: HealthV5Colors.successSubtle
        case .less: HealthV5Colors.cautionSubtle
        case .excluded: HealthV5Colors.dangerSubtle
        case .neutral: HealthV5Colors.surface
        }
    }

    private func preferenceChipBorder(for preference: Preference) -> Color {
        switch preference {
        case .preferred: HealthV5Colors.successBorder
        case .less: HealthV5Colors.cautionBorder
        case .excluded: HealthV5Colors.dangerBorder
        case .neutral: HealthV5Colors.separator
        }
    }
}

// MARK: - Swap Sheet ("Choose a replacement")

struct TodayExerciseSwapSheet: View {
    @Environment(\.dismiss) private var dismiss

    let exercise: Exercise
    let replacements: [Exercise]
    let onSelect: (Exercise) -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Replacing \(exercise.title)")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)

                    Text("Keeps your pin on this slot. Includes 1-tap Undo after replacing.")
                        .font(.footnote)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    if replacements.isEmpty {
                        HealthV5ChamferCard(cut: 8) {
                            Text("No other compatible exercises match this slot for your gym equipment.")
                                .font(.subheadline)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    } else {
                        VStack(spacing: 8) {
                            ForEach(replacements) { candidate in
                                Button {
                                    onSelect(candidate)
                                } label: {
                                    HealthV5ChamferCard(cut: 8, padding: 12) {
                                        HStack(spacing: 10) {
                                            VStack(alignment: .leading, spacing: 3) {
                                                Text(candidate.title)
                                                    .font(.callout.weight(.semibold))
                                                    .foregroundStyle(HealthV5Colors.text)
                                                Text("\(candidate.muscle.rawValue) · \(candidate.equipmentLabel)")
                                                    .font(.caption)
                                                    .foregroundStyle(HealthV5Colors.secondary)
                                            }
                                            Spacer(minLength: 4)
                                            Text("Use")
                                                .font(.footnote.weight(.semibold))
                                                .foregroundStyle(HealthV5Colors.accent)
                                        }
                                    }
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("today.swap.option.\(candidate.rawValue)")
                            }
                        }
                    }
                }
                .padding(16)
            }
            .background(HealthV5Colors.canvas.ignoresSafeArea())
            .navigationTitle("Choose a replacement")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}

// MARK: - Like / Avoid Sheet ("How often should this exercise appear?")

struct TodayExercisePreferenceSheet: View {
    @Environment(\.dismiss) private var dismiss

    let exercise: Exercise
    let currentPreference: Preference
    let currentNote: String?
    let onSave: (Preference, String?) -> Void
    let onClear: () -> Void
    let onSwapNow: (String?) -> Void

    @State private var selectedPreference: Preference
    @State private var selectedReasons: Set<String>

    private let reasonChoices = ["Joint discomfort", "No equipment", "Don't enjoy"]

    init(
        exercise: Exercise,
        currentPreference: Preference,
        currentNote: String?,
        onSave: @escaping (Preference, String?) -> Void,
        onClear: @escaping () -> Void,
        onSwapNow: @escaping (String?) -> Void
    ) {
        self.exercise = exercise
        self.currentPreference = currentPreference
        self.currentNote = currentNote
        self.onSave = onSave
        self.onClear = onClear
        self.onSwapNow = onSwapNow
        _selectedPreference = State(initialValue: currentPreference == .neutral ? .preferred : currentPreference)
        let parsed = (currentNote ?? "")
            .split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        _selectedReasons = State(initialValue: Set(parsed))
    }

    private var formattedReasonsNote: String? {
        let ordered = reasonChoices.filter { selectedReasons.contains($0) }
        return ordered.isEmpty ? nil : ordered.joined(separator: ", ")
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(exercise.title)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                        Text("How often should this exercise appear?")
                            .font(.headline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    WrapLayout(spacing: 8, lineSpacing: 8) {
                        frequencyPill(title: "More often", preference: .preferred)
                        frequencyPill(title: "Less often", preference: .less)
                        frequencyPill(title: "Exclude", preference: .excluded)
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        Text("Optional reason")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)

                        WrapLayout(spacing: 8, lineSpacing: 8) {
                            ForEach(reasonChoices, id: \.self) { reason in
                                let active = selectedReasons.contains(reason)
                                Button {
                                    if !selectedReasons.insert(reason).inserted {
                                        selectedReasons.remove(reason)
                                    }
                                } label: {
                                    Text(reason)
                                        .font(.footnote.weight(.semibold))
                                        .foregroundStyle(active ? HealthV5Colors.accent : HealthV5Colors.text)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 8)
                                        .frame(minHeight: 36)
                                        .background(
                                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                                .fill(active ? HealthV5Colors.accentSubtle : HealthV5Colors.surface)
                                        )
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                                .stroke(active ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
                                        )
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(active ? .isSelected : [])
                                .accessibilityIdentifier("today.pref.reason.\(reason)")
                            }
                        }
                    }

                    if selectedPreference == .excluded {
                        HealthV5ChamferCard(cut: 8, background: HealthV5Colors.raised, padding: 12) {
                            HealthV5AdaptiveRow(spacing: 10) {
                                Text("Want to replace it in today’s workout too?")
                                    .font(.footnote)
                                    .foregroundStyle(HealthV5Colors.text)
                                    .fixedSize(horizontal: false, vertical: true)
                            } trailing: {
                                HealthV5CompactActionButton(title: "Swap now", emphasis: .secondary) {
                                    onSwapNow(formattedReasonsNote)
                                }
                                .accessibilityIdentifier("today.pref.swapNow")
                            }
                        }
                    }

                    HealthV5AdaptiveRow(spacing: 10) {
                        if currentPreference != .neutral {
                            Button("Clear preference") {
                                onClear()
                            }
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                            .frame(minHeight: 44)
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("today.pref.clear")
                        } else {
                            Button("Cancel") { dismiss() }
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.secondary)
                                .frame(minHeight: 44)
                                .buttonStyle(.plain)
                        }
                    } trailing: {
                        HealthV5CompactActionButton(title: "Save", emphasis: .primary) {
                            onSave(selectedPreference, formattedReasonsNote)
                        }
                        .accessibilityIdentifier("today.pref.save")
                    }
                }
                .padding(16)
            }
            .background(HealthV5Colors.canvas.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func frequencyPill(title: String, preference: Preference) -> some View {
        let active = selectedPreference == preference
        return Button {
            selectedPreference = preference
        } label: {
            Text(title)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(active ? HealthV5Colors.accent : HealthV5Colors.text)
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .frame(minHeight: 40)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(active ? HealthV5Colors.accentSubtle : HealthV5Colors.surface)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(active ? HealthV5Colors.accentBorder : HealthV5Colors.separator, lineWidth: 1)
                )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(active ? .isSelected : [])
        .accessibilityIdentifier("today.pref.choice.\(title)")
    }
}
