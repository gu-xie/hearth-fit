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
        case .repeatLoad:
            if let step = suggestion.cappedStep, let load = suggestion.load, load > 0 {
                let percent = (step / load - 1).formatted(.percent.precision(.fractionLength(1)))
                details.append("Two sessions qualified. The next step is \(step.loadLabel), a \(percent) increase. The planner caps increases at 10%.")
            }
        }
        if suggestion.light { details.append("Reduced for a light day.") }
        if suggestion.roundedDown { details.append("Rounded down to fit this gym.") }
        return details.joined(separator: " ")
    }
}

struct ExerciseView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @State private var showingSwaps = false
    @State private var edited: String?
    @State private var preview: MovementRoutine?
    @State private var previewPlayback: MovementPlaybackState?
    @State private var pendingPlayback: MovementPlaybackState?
    @State private var preferenceNote = ""
    @State private var loadedPreferenceNote = false
    let gym: Gym
    let exercise: Exercise
    var startInSwaps = false

    private var initial: String {
        (store.loads[exercise] ?? store.suggestions[exercise]?.load)?.loadLabel ?? ""
    }
    private var currentScheme: LoadingScheme {
        store.log.loadingScheme(for: exercise)
    }
    private var replacements: [Exercise] {
        store.planner?.replacements(for: exercise, in: store.exercises) ?? []
    }
    private var groupTint: Color {
        Brand.color(for: exercise.muscle.group)
    }
    private var currentAmount: Double? {
        guard let range = gym.range(for: exercise),
              let amount = (edited ?? initial).number,
              range.contains(amount) else { return nil }
        return amount
    }
    private var showsRamp: Bool {
        currentAmount != nil && (exercise.heavy || currentScheme != .straight || (store.preview(exercise)?.warmups ?? 0) > 0)
    }
    private var bodyweightSummary: String? {
        guard gym.range(for: exercise) == nil,
              let plan = store.preview(exercise),
              let first = plan.sets.first else { return nil }
        let repList = plan.sets.filter { !$0.isWarmup }.map(\.reps)
        return repList.allSatisfy({ $0 == first.reps })
            ? "\(plan.workingSets) sets of \(first.reps) reps"
            : "\(repList.map(String.init).joined(separator: ", ")) reps"
    }

    var body: some View {
        let stack = NavigationStack {
            Group {
                if startInSwaps {
                    swapPickerContent
                        .navigationTitle("Replace for today")
                        .navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Close", systemImage: "xmark") { dismiss() }
                                    .labelStyle(.iconOnly)
                                    .tint(Brand.text)
                            }
                        }
                        .toolbarBackground(Brand.canvas, for: .navigationBar)
                        .toolbarBackground(.visible, for: .navigationBar)
                } else {
                    detailContent
                        .background(Brand.canvas.ignoresSafeArea())
                        .navigationTitle(exercise.title)
                        .navigationBarTitleDisplayMode(.inline)
                        .scrollDismissesKeyboard(.interactively)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Close", systemImage: "xmark") { dismiss() }
                                    .labelStyle(.iconOnly)
                                    .tint(Brand.text)
                            }
                            ToolbarItem(placement: .principal) {
                                Text(exercise.title).font(.headline)
                                    .lineLimit(2).minimumScaleFactor(0.8)
                                    .multilineTextAlignment(.center)
                                    .accessibilityAddTraits(.isHeader)
                            }
                            ToolbarItem(placement: .primaryAction) {
                                Button { showingSwaps = true } label: {
                                    HStack(spacing: 5) {
                                        Image(systemName: "arrow.left.arrow.right")
                                        Text("Swap")
                                    }
                                }
                                .accessibilityLabel("Swap")
                                .accessibilityIdentifier("swapExercise")
                            }
                        }
                        .toolbarBackground(Brand.canvas, for: .navigationBar)
                        .toolbarBackground(.visible, for: .navigationBar)
                        .navigationDestination(isPresented: $showingSwaps) {
                            swapPickerContent
                                .navigationTitle("Replace for today")
                                .navigationBarTitleDisplayMode(.inline)
                        }
                }
            }
            .onAppear {
                if !loadedPreferenceNote {
                    preferenceNote = store.log.preferenceNotes?[exercise] ?? ""
                    loadedPreferenceNote = true
                }
            }
            .fullScreenCover(item: $preview) { routine in
                RoutinePreview(routine: routine, initialPlayback: previewPlayback, onClose: { state in
                    previewPlayback = nil
                    if state.exercise == exercise {
                        pendingPlayback = state
                    }
                })
            }
        }
        if #available(iOS 18.0, *) {
            stack.presentationSizing(.page)
        } else {
            stack
        }
    }

    private var swapPickerContent: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text("Alternatives to \(exercise.title.lowercased()) at \(gym.name). Your exercise preferences stay the same.")
                    .font(.subheadline).foregroundStyle(Brand.secondary)
                replacementsCard
            }
            .frame(maxWidth: 640)
            .padding(18)
        }
        .pageSurface()
    }

    private var detailContent: some View {
        GeometryReader { geo in
            let wide = geo.size.width >= 580 && type <= .xxLarge
            if wide {
                let horizontalPadding: CGFloat = 18
                let contentWidth = max(0, min(geo.size.width, 1040) - horizontalPadding * 2)
                let usable = max(0, contentWidth - 22)
                let leadingWidth = max(0, (usable * 0.47).rounded(.down))
                HStack(alignment: .top, spacing: 22) {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            heroStage(maxWidth: 460)
                            metadataChipStrip
                            if let amount = currentAmount, showsRamp {
                                diagramCard(top: amount)
                            } else if let summary = bodyweightSummary {
                                planSummaryCard(summary)
                            }
                        }
                        .padding(.top, 8)
                        .padding(.bottom, 24)
                    }
                    .frame(width: leadingWidth)
                    .frame(maxHeight: .infinity, alignment: .top)

                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            weightAndSchemeCard(includeDiagram: false)
                            ExercisePreferenceCard(exercise: exercise, note: $preferenceNote) { dismiss() }
                            removeFromTodayCard
                        }
                        .padding(.top, 8)
                        .padding(.bottom, 24)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                }
                .padding(.horizontal, horizontalPadding)
                .frame(maxWidth: 1040, maxHeight: .infinity, alignment: .top)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        heroStage(maxWidth: .infinity)
                        metadataChipStrip
                        weightAndSchemeCard(includeDiagram: true)
                        ExercisePreferenceCard(exercise: exercise, note: $preferenceNote) { dismiss() }
                        removeFromTodayCard
                    }
                    .padding(.horizontal, 18)
                    .padding(.top, 8)
                    .padding(.bottom, 24)
                    .frame(maxWidth: 640)
                    .frame(maxWidth: .infinity)
                }
            }
        }
    }

    private func heroStage(maxWidth: CGFloat) -> some View {
        ActiveMovement(
            exercise: exercise,
            covered: preview != nil || showingSwaps,
            syncedPlayback: $pendingPlayback,
            maxStageWidth: maxWidth,
            expandIdentifier: "previewExercise",
            onDisappearState: { state in
                if preview == nil {
                    pendingPlayback = state
                }
            }
        ) { playback in
            previewPlayback = playback
            preview = store.movementRoutine(focus: exercise) ?? MovementRoutine(exercise: exercise)
        }
    }

    private var metadataChipStrip: some View {
        WrapLayout(spacing: 8, lineSpacing: 8) {
            metadataChip(exercise.muscle.rawValue, symbol: "figure.strengthtraining.traditional", tint: groupTint)
            metadataChip(exercise.tier.rawValue, symbol: "chart.bar.fill", tint: Brand.accent, id: "exerciseTierBadge")
            metadataChip(exercise.equipmentLabel, symbol: "dumbbell.fill", tint: Brand.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func metadataChip(_ title: String, symbol: String, tint: Color, id: String? = nil) -> some View {
        HStack(spacing: 6) {
            Image(systemName: symbol)
                .font(.caption2.weight(.semibold))
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            Group {
                if let id {
                    Text(title).accessibilityIdentifier(id)
                } else {
                    Text(title)
                }
            }
            .font(.caption.weight(.semibold))
            .foregroundStyle(Brand.text)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(Brand.surface, in: Plate(cut: 5))
        .overlay {
            Plate(cut: 5).stroke(tint.opacity(0.45), lineWidth: 0.9)
        }
    }

    private func diagramCard(top: Double) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            IndexLabel("Planned sets", tint: groupTint)
            RampPreview(exercise: exercise, gym: gym, top: top)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
    }

    private func planSummaryCard(_ summary: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            IndexLabel("Plan", tint: groupTint)
            Text(summary)
                .font(.subheadline.weight(.semibold).monospacedDigit())
                .foregroundStyle(Brand.text)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
    }

    private func weightAndSchemeCard(includeDiagram: Bool) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if let range = gym.range(for: exercise) {
                IndexLabel("Today’s weight & sets", tint: Brand.accent)
                if let suggestion = store.suggestions[exercise], store.loads[exercise] == nil {
                    SuggestionDetail(suggestion: suggestion, lift: exercise)
                }
                WeightInput(
                    input: Binding(get: { edited ?? initial }, set: { edited = $0 }),
                    range: range,
                    unit: gym.unit,
                    exercise: exercise
                )
                if includeDiagram, let amount = currentAmount, showsRamp {
                    Rule()
                    RampPreview(exercise: exercise, gym: gym, top: amount)
                }
                if let amount = currentAmount {
                    Button {
                        store.useWeights([exercise: amount])
                        dismiss()
                    } label: {
                        Text("Use \(amount.loadLabel) \(gym.unit.rawValue)")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(MainActionStyle())
                }
                Rule()
            } else {
                if includeDiagram, let summary = bodyweightSummary {
                    IndexLabel("Today’s plan", tint: Brand.accent)
                    LabeledContent("Plan", value: summary)
                        .font(.subheadline.weight(.semibold).monospacedDigit())
                    Rule()
                }
                if exercise.offersAddedWeight || (store.loads[exercise] ?? 0) > 1e-7 {
                    addedWeightControls
                    Rule()
                }
            }

            VStack(alignment: .leading, spacing: 8) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) {
                        Text("Loading scheme")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                            .fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 8)
                        loadingSchemeMenu
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Loading scheme")
                            .font(.subheadline.weight(.medium))
                            .foregroundStyle(Brand.text)
                        loadingSchemeMenu
                    }
                }
                Text(currentScheme.summary + "." + (exercise.heavy ? " Heavy compounds always keep ascending warm-up ramps." : ""))
                    .font(.footnote)
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
    }

    private var loadingSchemeMenu: some View {
        Picker("Loading scheme", selection: Binding(
            get: { currentScheme },
            set: { store.setLoadingScheme($0, for: exercise) }
        )) {
            ForEach(LoadingScheme.allCases) { scheme in
                Text(scheme.label).tag(scheme)
            }
        }
        .pickerStyle(.menu)
        .labelsHidden()
        .tint(Brand.accent)
        .lineLimit(1)
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .frame(minHeight: 40)
        .background(Brand.raised, in: Plate(cut: 6))
        .accessibilityIdentifier("loadingSchemePicker")
    }

    @ViewBuilder
    private var addedWeightControls: some View {
        let currentLoad = store.loads[exercise] ?? 0
        let step = gym.addedWeightStep
        VStack(alignment: .leading, spacing: 8) {
            IndexLabel("Added weight · Optional", tint: Brand.accent)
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
                        .background(Brand.raised, in: Plate(cut: 6))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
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
                        .background(Brand.raised, in: Plate(cut: 6))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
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
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("acceptAddedWeightSuggestion")
                }
            }
            Text("Bodyweight workouts start immediately without setting added weight.")
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
        }
    }

    private var replacementsCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            if replacements.isEmpty {
                Text("No other movement in this group fits your equipment and preferences.")
                    .font(.footnote)
                    .foregroundStyle(Brand.secondary)
            } else {
                VStack(spacing: 0) {
                    ForEach(Array(replacements.enumerated()), id: \.element.id) { index, replacement in
                        if index > 0 { Rule() }
                        HStack(spacing: 12) {
                            WatchExerciseButton(exercise: replacement) {
                                previewPlayback = nil
                                preview = MovementRoutine(exercise: replacement)
                            }
                            Button {
                                store.replace(exercise, with: replacement)
                                dismiss()
                            } label: {
                                HStack(spacing: 8) {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(replacement.title)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(Brand.text)
                                        Text(replacement.equipmentLabel)
                                            .font(.footnote)
                                            .foregroundStyle(Brand.secondary)
                                    }
                                    Spacer(minLength: 4)
                                    Image(systemName: "arrow.left.arrow.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(Brand.accent)
                                        .accessibilityHidden(true)
                                }
                                .multilineTextAlignment(.leading)
                                .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("replace.\(replacement.rawValue)")
                        }
                        .padding(.vertical, 8)
                    }
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
    }

    @ViewBuilder
    private var removeFromTodayCard: some View {
        if store.exercises.contains(exercise) && store.exercises.count > 1 {
            Button(role: .destructive) {
                if store.removeDraftExercise(exercise) {
                    dismiss()
                }
            } label: {
                Label("Remove from today’s workout", systemImage: "trash")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.danger)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .background(Brand.surface, in: Plate(cut: 10))
            .accessibilityIdentifier("removeDraftExercise")
        }
    }
}

struct ExercisePreferenceCard: View {
    @Environment(WorkoutStore.self) private var store
    let exercise: Exercise
    @Binding var note: String
    let onSave: () -> Void

    private var current: Preference { store.log.preferences[exercise] ?? .neutral }
    private var original: String { store.log.preferenceNotes?[exercise] ?? "" }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                IndexLabel("Preference · \(current.label)", tint: Brand.secondary)
                Spacer(minLength: 0)
            }
            RatingControls(exercise: exercise, current: current, labeled: true) { save($0) }
                .disabled(note.count > TrainingLog.noteLimit)
            TextField("Note (optional)", text: $note, axis: .vertical)
                .lineLimit(1...4)
                .font(.subheadline)
                .padding(.horizontal, 11)
                .padding(.vertical, 9)
                .background(Brand.raised, in: Plate(cut: 7))
                .overlay {
                    Plate(cut: 7).stroke(Brand.separator, lineWidth: 0.7)
                }
                .accessibilityIdentifier("preferenceNote")
            if note.count > TrainingLog.noteLimit {
                Text(TrainingError.noteTooLong.localizedDescription)
                    .font(.footnote).foregroundStyle(Brand.danger)
            } else if note != original {
                Button("Save note") { save(current) }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .frame(minHeight: 44)
            }
            Text(current == .excluded ? "Excluded from all new plans. Tap Exclude again to restore."
                 : "Tap again to clear. Exclude keeps it out of future plans.")
                .font(.footnote)
                .foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface, in: Plate(cut: 10))
    }

    private func save(_ preference: Preference) {
        if store.setPreference(preference, for: exercise, note: note, keepOrder: true) { onSave() }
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
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(Brand.secondary)
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .frame(minWidth: 44, minHeight: 44)
                        .buttonStyle(.plain)
                        .accessibilityLabel("Clear weight for \(exercise.title)")
                        .accessibilityIdentifier("clearWeight.\(exercise.rawValue)")
                    }
                    Text(unit.rawValue + (exercise.perHand ? " each" : ""))
                        .font(.subheadline).foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: true, vertical: false)
                }
                Stepper("Weight", onIncrement: { shift(1) }, onDecrement: { shift(-1) })
                    .labelsHidden()
                    .accessibilityIdentifier("weightStepper.\(exercise.rawValue)")
            }
            Text(weightHint)
                .font(.footnote)
                .foregroundStyle(!input.isEmpty && !range.contains(input.number ?? -1) ? Brand.danger : Brand.secondary)
        }
    }

    private var weightHint: String {
        guard exercise.gear.contains(.barbell) else { return range.summary(in: unit) }
        guard let value = input.number, !range.contains(value) else {
            if let available = range.available, available.count > 10 {
                return "\(range.shortSummary(in: unit)) · \(available.count) weights"
            }
            return range.summary(in: unit)
        }
        let index = range.index(atOrBelow: value)
        let lower = range.load(at: index)
        if value < lower || index == range.lastIndex {
            return "Try \(lower.loadLabel) \(unit.rawValue) with this bar."
        }
        return "Try \(lower.loadLabel) or \(range.load(at: index + 1).loadLabel) \(unit.rawValue) with this bar."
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
