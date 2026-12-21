import SwiftUI

struct WeightSetupView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @State private var edits: [Exercise: String] = [:]
    @State private var preview: MovementRoutine?
    @State private var swaps: [Exercise: Exercise] = [:]
    @FocusState private var editing: Exercise?
    let gym: Gym

    private var draft: [Exercise] { store.exercises.map { swaps[$0] ?? $0 } }
    private var lifts: [Exercise] { draft.filter { gym.range(for: $0) != nil } }

    private func initial(_ lift: Exercise) -> String {
        (store.loads[lift] ?? store.suggestions[lift]?.load)?.loadLabel ?? ""
    }

    private var values: [Exercise: Double] {
        var result = [Exercise: Double]()
        for lift in lifts {
            if let range = gym.range(for: lift),
               let amount = (edits[lift] ?? initial(lift)).number, range.contains(amount) {
                result[lift] = amount
            }
        }
        return result
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Button("Cancel") { dismiss() }
                    .frame(minWidth: 58, minHeight: 44, alignment: .leading)
                Spacer(minLength: 0)
                if !type.isAccessibilitySize {
                    Text("Top weights").font(.headline)
                        .accessibilityAddTraits(.isHeader)
                }
                Spacer(minLength: 0)
                Button("Apply") {
                    let chosen = values
                    for exercise in store.exercises {
                        if let replacement = swaps[exercise] { store.replace(exercise, with: replacement) }
                    }
                    store.useWeights(chosen)
                    dismiss()
                }
                .fontWeight(.semibold)
                .frame(minWidth: 58, minHeight: 44, alignment: .trailing)
                .disabled(values.count != lifts.count)
                .accessibilityIdentifier("reviewWeights")
            }
            .font(.subheadline)
            .padding(.horizontal, 18)
            .padding(.top, 10)
            Rule()
            Form {
                Section {
                    StrengthProfileLink()
                } footer: {
                    Text("Check each top weight. Start lighter or swap a lift if you’re unsure. You can edit every set.")
                }
                if !swaps.isEmpty {
                    Section("Swaps for today") {
                        ForEach(store.exercises) { lift in
                            if let alternative = swaps[lift] {
                                HStack {
                                    Text("\(lift.title) → \(alternative.title)").font(.subheadline)
                                    Spacer()
                                    Button("Undo") { swaps[lift] = nil }
                                        .buttonStyle(.borderless)
                                        .accessibilityIdentifier("undoWeightSwap.\(lift.rawValue)")
                                }
                            }
                        }
                    }
                }
                ForEach(lifts) { lift in
                    if let range = gym.range(for: lift) {
                        Section {
                            VStack(alignment: .leading, spacing: 6) {
                                HStack(spacing: 8) {
                                    Text(lift.title).font(.headline)
                                    Spacer(minLength: 0)
                                    WatchExerciseButton(exercise: lift, compact: true) {
                                        editing = nil
                                        preview = MovementRoutine(exercise: lift)
                                    }
                                }
                                if let suggestion = store.suggestions[lift], store.loads[lift] == nil {
                                    SuggestionDetail(suggestion: suggestion, lift: lift)
                                } else {
                                    Text(store.isReplay ? "From this journal entry" : "Chosen for today")
                                        .font(.footnote).foregroundStyle(.secondary)
                                }
                            }
                            WeightInput(input: Binding(
                                get: { edits[lift] ?? initial(lift) },
                                set: { edits[lift] = $0 }
                            ), range: range, unit: gym.unit, exercise: lift, sharedFocus: $editing)
                            if let value = values[lift], lift.heavy {
                                RampPreview(exercise: lift, gym: gym, top: value)
                            }
                            if let edit = edits[lift], edit != initial(lift), !initial(lift).isEmpty {
                                Button("Restore \(initial(lift)) \(gym.unit.rawValue)") { edits[lift] = nil }
                            }
                            if values[lift] == nil, let replacement = swap(for: lift) {
                                Button {
                                    editing = nil
                                    swaps[lift] = replacement
                                } label: {
                                    Label("Swap for \(replacement.title.lowercased())", systemImage: "arrow.left.arrow.right")
                                }.accessibilityIdentifier("weightSwap.\(lift.rawValue)")
                            }
                        }
                    }
                }
            }
            .formSurface()
            .scrollDismissesKeyboard(.interactively)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let lift = editing {
                    HStack(spacing: 12) {
                        Text(lift.title)
                            .font(.footnote.weight(.medium))
                            .lineLimit(2)
                            .foregroundStyle(Brand.secondary)
                        Spacer(minLength: 0)
                        Button("Done") { editing = nil }
                            .font(.subheadline.weight(.semibold))
                            .frame(minWidth: 52, minHeight: 44)
                            .accessibilityIdentifier("doneEditingWeights")
                    }
                    .padding(.horizontal, 18)
                    .background(Brand.surface)
                }
            }
        }
        .background(Brand.canvas.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
    }

    private func swap(for lift: Exercise) -> Exercise? {
        store.planner?.weightReviewReplacement(for: lift, in: draft)
    }
}

struct SuggestionDetail: View {
    let suggestion: WeightSuggestion
    let lift: Exercise

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(source).font(.footnote.weight(.medium)).foregroundStyle(Brand.accent)
                .accessibilityIdentifier("source.\(lift.rawValue)")
            if !reason.isEmpty {
                Text(reason).font(.footnote)
                    .foregroundStyle(suggestion.load == nil ? Brand.caution : Brand.secondary)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    private var source: String {
        switch suggestion.basis {
        case .history(let value, let date):
            return "\(date.formatted(.dateTime.month(.abbreviated).day())) · \(value.description(perHand: lift.perHand))"
        case .reference(let value): return "Familiar set · \(value.description(perHand: lift.perHand))"
        case .related(let other, let value):
            return "From \(other.title.lowercased()) · \(value.description(perHand: other.perHand))"
        case .profile: return "Estimate from your strength profile"
        case .starter: return "Starter estimate"
        }
    }

    private var reason: String {
        if suggestion.load == nil { return "Below this gym’s minimum. Swap the lift or choose a weight yourself." }
        var details: [String] = []
        switch suggestion.change {
        case .progress: details.append("One step up after two full sessions with reps to spare.")
        case .missedReps: details.append("Lighter to allow for the target reps.")
        case .highEffort: details.append("Lighter after a set with no reps left.")
        case .returning: details.append("Lighter after eight weeks away.")
        case .repeatLoad: break
        }
        if suggestion.light { details.append("Reduced for a light day.") }
        if suggestion.roundedDown { details.append("Rounded down to fit this gym.") }
        return details.joined(separator: " ")
    }
}

struct ExerciseView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var edited: String?
    @State private var preview: MovementRoutine?
    let gym: Gym
    let exercise: Exercise

    private var initial: String {
        (store.loads[exercise] ?? store.suggestions[exercise]?.load)?.loadLabel ?? ""
    }
    private var currentScheme: LoadingScheme {
        store.log.loadingScheme(for: exercise)
    }
    private var replacements: [Exercise] {
        store.planner?.replacements(for: exercise, in: store.exercises) ?? []
    }

    var body: some View {
        NavigationStack {
            Form {
                ExercisePreferenceSection(exercise: exercise) { dismiss() }
                Section {
                    Button {
                        preview = store.movementRoutine(focus: exercise) ?? MovementRoutine(exercise: exercise)
                    } label: {
                        Label("Preview movement", systemImage: "play.circle.fill")
                            .frame(minHeight: 32)
                    }
                    .accessibilityIdentifier("previewExercise")
                    LabeledContent("Primary muscle", value: exercise.muscle.rawValue)
                    LabeledContent("Tier") {
                        Text(exercise.tier.rawValue)
                            .foregroundStyle(Brand.secondary)
                            .accessibilityIdentifier("exerciseTierBadge")
                    }
                    LabeledContent("Equipment", value: exercise.equipmentLabel)
                    if let range = gym.range(for: exercise) {
                        if let suggestion = store.suggestions[exercise], store.loads[exercise] == nil {
                            SuggestionDetail(suggestion: suggestion, lift: exercise)
                        }
                        WeightInput(input: Binding(get: { edited ?? initial }, set: { edited = $0 }),
                                    range: range, unit: gym.unit, exercise: exercise)
                        if let amount = (edited ?? initial).number, range.contains(amount) {
                            if exercise.heavy || currentScheme != .straight {
                                RampPreview(exercise: exercise, gym: gym, top: amount)
                            }
                            Button("Use \(amount.loadLabel) \(gym.unit.rawValue)") {
                                store.useWeights([exercise: amount])
                                dismiss()
                            }
                        }
                    } else if let plan = store.preview(exercise), let first = plan.sets.first {
                        let repList = plan.sets.filter { !$0.isWarmup }.map(\.reps)
                        let repSummary = repList.allSatisfy({ $0 == first.reps })
                            ? "\(plan.workingSets) sets of \(first.reps) reps"
                            : "\(repList.map(String.init).joined(separator: ", ")) reps"
                        LabeledContent("Plan", value: repSummary)
                    }
                }
                if gym.range(for: exercise) == nil && (exercise.offersAddedWeight || (store.loads[exercise] ?? 0) > 1e-7) {
                    let currentLoad = store.loads[exercise] ?? 0
                    let step = gym.addedWeightStep
                    Section {
                        HStack(spacing: 12) {
                            Text(exercise.loadDisplay(currentLoad, unit: gym.unit))
                                .font(.body.weight(.semibold).monospacedDigit())
                                .accessibilityIdentifier("exerciseAddedWeight")
                            Spacer(minLength: 0)
                            Button {
                                let next = max(0, ((currentLoad / step).rounded() - 1) * step)
                                store.useWeights([exercise: next])
                            } label: {
                                Image(systemName: "minus")
                                    .font(.subheadline.bold())
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.borderless)
                            .disabled(currentLoad <= 1e-7)
                            .accessibilityLabel("Decrease added weight")
                            .accessibilityIdentifier("decreaseAddedWeight")
                            Button {
                                let next = min(gym.addedWeightMaximum, ((currentLoad / step).rounded() + 1) * step)
                                store.useWeights([exercise: next])
                            } label: {
                                Image(systemName: "plus")
                                    .font(.subheadline.bold())
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.borderless)
                            .disabled(currentLoad + step > gym.addedWeightMaximum + 1e-7)
                            .accessibilityLabel("Increase added weight")
                            .accessibilityIdentifier("increaseAddedWeight")
                        }
                        if let suggestion = store.suggestions[exercise],
                           let suggestedLoad = suggestion.load,
                           suggestedLoad > 0 {
                            SuggestionDetail(suggestion: suggestion, lift: exercise)
                            if abs(currentLoad - suggestedLoad) > 1e-6 {
                                Button("Use \(exercise.loadDisplay(suggestedLoad, unit: gym.unit))") {
                                    store.useWeights([exercise: suggestedLoad])
                                }
                                .accessibilityIdentifier("acceptAddedWeightSuggestion")
                            }
                        }
                    } header: {
                        Text("Added weight · Optional").foregroundStyle(Brand.secondary)
                    } footer: {
                        Text("Bodyweight workouts start immediately without setting added weight.")
                            .foregroundStyle(Brand.secondary)
                    }
                }
                Section {
                    Picker("Loading scheme", selection: Binding(
                        get: { currentScheme },
                        set: { store.setLoadingScheme($0, for: exercise) }
                    )) {
                        ForEach(LoadingScheme.allCases) { scheme in
                            Text(scheme.label).tag(scheme)
                        }
                    }
                    .accessibilityIdentifier("loadingSchemePicker")
                } header: {
                    Text("Loading scheme").foregroundStyle(Brand.secondary)
                } footer: {
                    Text(currentScheme.summary + (exercise.heavy ? " Heavy compounds always keep ascending warm-up ramps." : ""))
                        .foregroundStyle(Brand.secondary)
                }
                Section("Replace for today") {
                    if replacements.isEmpty {
                        Text("No other movement in this group fits your equipment and preferences.")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(replacements) { replacement in
                        HStack(spacing: 12) {
                            WatchExerciseButton(exercise: replacement) {
                                preview = MovementRoutine(exercise: replacement)
                            }
                            Button {
                                store.replace(exercise, with: replacement)
                                dismiss()
                            } label: {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(replacement.title)
                                    Text(replacement.equipmentLabel).font(.footnote).foregroundStyle(.secondary)
                                }
                                .multilineTextAlignment(.leading)
                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.borderless)
                            .accessibilityIdentifier("replace.\(replacement.rawValue)")
                        }
                    }
                }
            }
            .formSurface()
            .navigationTitle(exercise.title)
            .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .toolbar { Button("Close") { dismiss() } }
        }
    }
}

struct ExercisePreferenceSection: View {
    @Environment(WorkoutStore.self) private var store
    let exercise: Exercise
    let onSave: () -> Void
    @State private var note = ""

    private var current: Preference { store.log.preferences[exercise] ?? .neutral }
    private var original: String { store.log.preferenceNotes?[exercise] ?? "" }

    var body: some View {
        Section {
            RatingControls(exercise: exercise, current: current, labeled: true) { save($0) }
                .disabled(note.count > TrainingLog.noteLimit)
                .listRowInsets(EdgeInsets(top: 9, leading: 9, bottom: 9, trailing: 9))
            TextField("Note (optional)", text: $note, axis: .vertical)
                .lineLimit(1...4)
                .accessibilityIdentifier("preferenceNote")
            if note.count > TrainingLog.noteLimit {
                Text(TrainingError.noteTooLong.localizedDescription)
                    .font(.footnote).foregroundStyle(Brand.danger)
            } else if note != original {
                Button("Save note") { save(current) }
            }
        } header: {
            Text("Preference · \(current.label)")
        } footer: {
            Text(current == .excluded ? "Excluded from all new plans. Tap Exclude again to restore."
                 : "Tap again to clear. Exclude keeps it out of future plans.")
        }
        .onAppear { note = original }
    }

    private func save(_ preference: Preference) {
        if store.setPreference(preference, for: exercise, note: note) { onSave() }
    }
}

private struct RampPreview: View {
    @Environment(WorkoutStore.self) private var store
    let exercise: Exercise
    let gym: Gym
    let top: Double

    var body: some View {
        if let lift = store.preview(exercise, topLoad: top) {
            let scheme = store.log.loadingScheme(for: exercise)
            let workingLoads = lift.sets.filter { !$0.isWarmup }.map(\.load)
            let showShortfall = (exercise.tier == .heavyCompound && lift.warmups < 3)
                || (scheme == .rampPyramid && Set(workingLoads).count < 2)
                || (scheme == .topSetBackOff && Set(workingLoads).count < 2)
            VStack(alignment: .leading, spacing: 7) {
                SetDiagram(sets: lift.sets, unit: gym.unit, tint: Brand.color(for: exercise.muscle.group), exercise: exercise)
                if showShortfall {
                    Text("There aren’t enough lower weights for a full ramp. Some loads repeat so you stay within your limit.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
            }
            .font(.subheadline.monospacedDigit())
            .padding(.vertical, 4)
        }
    }
}

struct WeightInput: View {
    @Binding var input: String
    let range: LoadRange
    let unit: WeightUnit
    let exercise: Exercise
    var sharedFocus: FocusState<Exercise?>.Binding?
    @Environment(\.dynamicTypeSize) private var type
    @FocusState private var localFocus: Exercise?
    private var focus: FocusState<Exercise?>.Binding { sharedFocus ?? $localFocus }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            let layout = type > .xLarge
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 5))
                : AnyLayout(HStackLayout(spacing: 8))
            layout {
                HStack(spacing: 5) {
                    TextField("Weight", text: $input)
                        .numberInput()
                        .font(.title2.weight(.semibold).monospacedDigit())
                        .focused(focus, equals: exercise)
                        .accessibilityLabel("Weight in \(unit.rawValue)")
                        .accessibilityIdentifier("weight.\(exercise.rawValue)")
                    if !input.isEmpty {
                        Button {
                            input = ""
                            focus.wrappedValue = exercise
                        } label: {
                            Image(systemName: "xmark.circle.fill").foregroundStyle(Brand.secondary)
                                .frame(width: 44, height: 44)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Clear weight for \(exercise.title)")
                        .accessibilityIdentifier("clearWeight.\(exercise.rawValue)")
                    }
                    Text(unit.rawValue + (exercise.perHand ? " each" : ""))
                        .font(.subheadline).foregroundStyle(.secondary)
                        .fixedSize(horizontal: true, vertical: false)
                }
                Stepper("Weight", onIncrement: { shift(1) }, onDecrement: { shift(-1) })
                    .labelsHidden()
                    .accessibilityIdentifier("weightStepper.\(exercise.rawValue)")
            }
            Text(range.summary(in: unit))
                .font(.footnote)
                .foregroundStyle(!input.isEmpty && !range.contains(input.number ?? -1) ? Brand.danger : Brand.secondary)
        }
    }

    private func shift(_ offset: Int) {
        guard let value = input.number else {
            input = range.minimum.loadLabel
            return
        }
        let index = range.index(atOrBelow: value)
        let delta = value < range.minimum || (offset < 0 && !range.contains(value)) ? 0 : offset
        input = range.load(at: index + delta).loadLabel
    }
}

extension String {
    var number: Double? {
        let normalized = trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: Locale.current.decimalSeparator ?? ".", with: ".")
        guard normalized.allSatisfy({ $0.isNumber || $0 == "." }),
              let amount = Double(normalized), amount.isFinite else { return nil }
        return amount
    }
}
