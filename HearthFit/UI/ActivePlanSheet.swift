import SwiftUI

struct ActivePlanSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var adding = false
    @State private var swapTarget: Exercise?
    @State private var actionError: String?

    var body: some View {
        NavigationStack {
            Group {
                if let session = store.log.active {
                    let lifts = session.plan.lifts
                    let firstUnstarted = session.firstUnstartedLiftIndex
                    List {
                        Section {
                            ForEach(Array(lifts.enumerated()), id: \.element.exercise) { index, lift in
                                let locked = index < firstUnstarted
                                let done = session.completed.filter { $0.exercise == lift.exercise }.count >= lift.sets.count
                                let canSwap = session.canSwapLift(at: index)
                                    && !store.eligibleActiveReplacements(for: lift.exercise).isEmpty
                                VStack(alignment: .leading, spacing: 6) {
                                    HStack(alignment: .center, spacing: 8) {
                                        Plate(cut: 2)
                                            .fill(Brand.color(for: lift.exercise.muscle.group))
                                            .frame(width: 4, height: 28)
                                        VStack(alignment: .leading, spacing: 2) {
                                            HStack(spacing: 6) {
                                                Text(lift.exercise.title)
                                                    .font(.subheadline.weight(.semibold))
                                                    .foregroundStyle(Brand.text)
                                                if lift.supersetID != nil {
                                                    Text("Superset")
                                                        .font(.caption2.weight(.semibold))
                                                        .foregroundStyle(Brand.onAccent)
                                                        .padding(.horizontal, 6)
                                                        .padding(.vertical, 2)
                                                        .background(Brand.accent, in: Plate(cut: 3))
                                                }
                                            }
                                            Text("\(lift.exercise.equipmentLabel) · \(lift.workingSets) work sets")
                                                .font(.caption)
                                                .foregroundStyle(Brand.secondary)
                                        }
                                        Spacer(minLength: 4)
                                        if locked {
                                            Text(done ? "Done" : "In progress")
                                                .font(.caption.weight(.semibold))
                                                .foregroundStyle(done ? Brand.success : Brand.accent)
                                        } else {
                                            HStack(spacing: 0) {
                                                Button {
                                                    if !store.moveActiveLift(from: index, to: index - 1) {
                                                        actionError = store.message ?? "Couldn’t reorder this lift."
                                                        store.message = nil
                                                    }
                                                } label: {
                                                    Image(systemName: "arrow.up")
                                                        .font(.caption.bold())
                                                        .frame(width: 44, height: 44)
                                                        .contentShape(Rectangle())
                                                }
                                                .buttonStyle(.borderless)
                                                .disabled(index <= firstUnstarted)
                                                .accessibilityLabel("Move \(lift.exercise.title) up")
                                                .accessibilityIdentifier("moveLiftUp.\(lift.exercise.rawValue)")

                                                Button {
                                                    if !store.moveActiveLift(from: index, to: index + 1) {
                                                        actionError = store.message ?? "Couldn’t reorder this lift."
                                                        store.message = nil
                                                    }
                                                } label: {
                                                    Image(systemName: "arrow.down")
                                                        .font(.caption.bold())
                                                        .frame(width: 44, height: 44)
                                                        .contentShape(Rectangle())
                                                }
                                                .buttonStyle(.borderless)
                                                .disabled(index + 1 >= lifts.count)
                                                .accessibilityLabel("Move \(lift.exercise.title) down")
                                                .accessibilityIdentifier("moveLiftDown.\(lift.exercise.rawValue)")

                                                if lifts.count > 1 {
                                                    Button(role: .destructive) {
                                                        if !store.removeActiveLift(at: index) {
                                                            actionError = store.message ?? "Couldn’t remove this lift."
                                                            store.message = nil
                                                        }
                                                    } label: {
                                                        Image(systemName: "trash")
                                                            .font(.caption.bold())
                                                            .foregroundStyle(Brand.danger)
                                                            .frame(width: 44, height: 44)
                                                            .contentShape(Rectangle())
                                                    }
                                                    .buttonStyle(.borderless)
                                                    .accessibilityLabel("Remove \(lift.exercise.title)")
                                                    .accessibilityIdentifier("removeLift.\(lift.exercise.rawValue)")
                                                }
                                            }
                                        }
                                    }

                                    if canSwap {
                                        Button {
                                            swapTarget = lift.exercise
                                        } label: {
                                            Label("Swap", systemImage: "arrow.left.arrow.right")
                                                .font(.caption.weight(.semibold))
                                                .foregroundStyle(Brand.accent)
                                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                                .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.borderless)
                                        .accessibilityLabel("Swap \(lift.exercise.title)")
                                        .accessibilityIdentifier("active.swap.\(lift.exercise.rawValue)")
                                    }

                                    if !locked && index + 1 < lifts.count {
                                        let next = lifts[index + 1]
                                        let paired = lift.supersetID != nil && next.supersetID == lift.supersetID
                                        Button {
                                            if !store.toggleActiveSuperset(at: index) {
                                                actionError = store.message ?? "Couldn’t update this superset."
                                                store.message = nil
                                            }
                                        } label: {
                                            Label(
                                                paired
                                                    ? "Unpair superset with \(next.exercise.title)"
                                                    : "Superset with \(next.exercise.title)",
                                                systemImage: paired ? "link.badge.plus" : "link"
                                            )
                                            .font(.caption.weight(.semibold))
                                            .foregroundStyle(paired ? Brand.accent : Brand.secondary)
                                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.borderless)
                                        .accessibilityIdentifier("toggleSuperset.\(lift.exercise.rawValue)")
                                    }
                                }
                                .padding(.vertical, 2)
                                .listRowBackground(Brand.surface)
                            }
                        } header: {
                            Text("Session lifts").foregroundStyle(Brand.secondary)
                        } footer: {
                            Text("Completed sets stay with their original lift, and started supersets stay locked to preserve round order. Pair two adjacent upcoming lifts to alternate working sets round by round.")
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }

                        Section {
                            Button {
                                adding = true
                            } label: {
                                Label("Add exercise", systemImage: "plus.circle.fill")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                                    .frame(minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .disabled(store.eligibleActiveAdditions.isEmpty)
                            .accessibilityIdentifier("addActiveLift")
                        } footer: {
                            if store.eligibleActiveAdditions.isEmpty {
                                Text("Every eligible lift for \(session.plan.gym.name) is already in this workout.")
                                    .foregroundStyle(Brand.secondary)
                            }
                        }
                    }
                    .formSurface()
                    .sheet(isPresented: $adding) {
                        ActiveLiftPickerSheet(gym: session.plan.gym, light: session.plan.split == .light)
                    }
                    .sheet(item: $swapTarget) { exercise in
                        ActiveLiftPickerSheet(
                            gym: session.plan.gym,
                            light: session.plan.split == .light,
                            replacing: exercise
                        )
                    }
                } else {
                    ContentUnavailableView(
                        "No active workout",
                        systemImage: "dumbbell",
                        description: Text("Start a workout to adjust its lineup.")
                    )
                    .background(Brand.canvas.ignoresSafeArea())
                }
            }
            .navigationTitle("Workout plan")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(Brand.canvas, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .accessibilityIdentifier("closeActivePlan")
                }
            }
            .alert("Hearth Fit", isPresented: Binding(
                get: { actionError != nil },
                set: { if !$0 { actionError = nil } }
            )) {
                Button("OK") { actionError = nil }
            } message: {
                Text(actionError ?? "")
            }
        }
    }
}

struct ActiveLiftPickerSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let gym: Gym
    let light: Bool
    var replacing: Exercise? = nil
    var emptyWorkoutStart: Date? = nil
    @State private var search = ""
    @State private var selectedWeighted: Exercise?
    @State private var addError: String?

    private var eligible: [Exercise] {
        if emptyWorkoutStart != nil { return store.fullBodyPlanner?.candidates ?? [] }
        if let replacing {
            return store.eligibleActiveReplacements(for: replacing)
        }
        return store.eligibleActiveAdditions
    }

    private func add(_ lift: Exercise, topLoad: Double? = nil) -> Bool {
        guard let emptyWorkoutStart else { return store.addActiveLift(lift, topLoad: topLoad) }
        guard store.log.active == nil, store.log.gym == gym else { return false }
        if store.activeDayPlanOverride != nil, !store.clearDayPlanOverride() { return false }
        store.startCustomWorkout([lift], weights: topLoad.map { [lift: $0] } ?? [:], startedAt: emptyWorkoutStart)
        return store.log.active != nil
    }

    private var matches: [Exercise] {
        eligible.filter { $0.matchesLibrarySearch(search) }
    }

    private func isSimilar(_ exercise: Exercise) -> Bool {
        guard let replacing else { return false }
        return exercise.isCore == replacing.isCore
            && (exercise.movement == replacing.movement || exercise.muscle == replacing.muscle)
    }

    var body: some View {
        NavigationStack {
            List {
                if matches.isEmpty {
                    Text(eligible.isEmpty
                        ? "No other exercises fit this gym and your preferences."
                        : "No eligible exercises match this search.")
                        .foregroundStyle(Brand.secondary)
                }
                ForEach(matches) { exercise in
                    Button {
                        if gym.range(for: exercise) != nil {
                            selectedWeighted = exercise
                        } else {
                            let ok = if let replacing {
                                store.swapActiveLift(replacing, with: exercise)
                            } else {
                                add(exercise)
                            }
                            if ok {
                                dismiss()
                            } else {
                                addError = store.message ?? (replacing == nil ? "Couldn’t add this exercise." : "Couldn’t swap this exercise.")
                                store.message = nil
                            }
                        }
                    } label: {
                        HStack(spacing: 10) {
                            Plate(cut: 2)
                                .fill(Brand.color(for: exercise.muscle.group))
                                .frame(width: 4, height: 24)
                            VStack(alignment: .leading, spacing: 2) {
                                HStack(spacing: 6) {
                                    Text(exercise.title)
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                    if isSimilar(exercise) {
                                        Text("Similar")
                                            .font(.caption2.weight(.semibold))
                                            .foregroundStyle(Brand.accent)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Brand.raised, in: Plate(cut: 3))
                                    }
                                }
                                Text("\(exercise.muscle.rawValue) · \(exercise.equipmentLabel)")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                            }
                            Spacer(minLength: 4)
                            Image(systemName: replacing == nil ? "plus" : "arrow.left.arrow.right")
                                .font(.footnote.bold())
                                .foregroundStyle(Brand.accent)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(Brand.surface)
                    .accessibilityLabel(replacing == nil ? "Add \(exercise.title)" : "Swap for \(exercise.title)")
                    .accessibilityIdentifier("pickActiveLift.\(exercise.rawValue)")
                }
            }
            .formSurface()
            .searchable(text: $search, prompt: "Exercise, muscle or equipment")
            .navigationTitle(replacing.map { "Swap \($0.title)" } ?? "Add exercise")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(Brand.canvas, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .sheet(item: $selectedWeighted) { exercise in
                if let range = gym.range(for: exercise) {
                    ConfirmActiveLiftLoadSheet(
                        exercise: exercise,
                        gym: gym,
                        range: range,
                        initial: store.log.suggestion(for: exercise, in: gym, light: light)?.load ?? range.minimum,
                        swapping: replacing != nil
                    ) { load in
                        let ok = if let replacing {
                            store.swapActiveLift(replacing, with: exercise, topLoad: load)
                        } else {
                            add(exercise, topLoad: load)
                        }
                        if ok {
                            dismiss()
                            return true
                        }
                        return false
                    }
                }
            }
            .alert("Hearth Fit", isPresented: Binding(
                get: { addError != nil },
                set: { if !$0 { addError = nil } }
            )) {
                Button("OK") { addError = nil }
            } message: {
                Text(addError ?? "")
            }
        }
    }
}

private struct ConfirmActiveLiftLoadSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let exercise: Exercise
    let gym: Gym
    let range: LoadRange
    let swapping: Bool
    let onConfirm: (Double) -> Bool
    @State private var input: String
    @State private var confirmError: String?

    init(
        exercise: Exercise,
        gym: Gym,
        range: LoadRange,
        initial: Double,
        swapping: Bool = false,
        onConfirm: @escaping (Double) -> Bool
    ) {
        self.exercise = exercise
        self.gym = gym
        self.range = range
        self.swapping = swapping
        self.onConfirm = onConfirm
        _input = State(initialValue: initial.loadLabel)
    }

    private var valid: Bool {
        guard let value = input.number else { return false }
        return range.contains(value)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    WeightInput(input: $input, range: range, unit: gym.unit, exercise: exercise)
                } header: {
                    Text("Starting weight").foregroundStyle(Brand.secondary)
                }
            }
            .formSurface()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(exercise.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(swapping ? "Swap" : "Add") {
                        guard let value = input.number, range.contains(value) else { return }
                        if onConfirm(value) {
                            dismiss()
                        } else {
                            confirmError = store.message ?? (swapping ? "Couldn’t swap this exercise." : "Couldn’t add this exercise.")
                            store.message = nil
                        }
                    }
                    .disabled(!valid)
                    .accessibilityIdentifier("confirmAddActiveLift")
                }
            }
            .alert("Hearth Fit", isPresented: Binding(
                get: { confirmError != nil },
                set: { if !$0 { confirmError = nil } }
            )) {
                Button("OK") { confirmError = nil }
            } message: {
                Text(confirmError ?? "")
            }
        }
    }
}

// The timer starts on the quick-start row. Persist only after a valid first
// lift exists, preserving the original start time and TrainingLog invariants.
struct EmptyWorkoutView: View {
    let gym: Gym
    let startedAt: Date
    let end: () -> Void
    @State private var adding = false

    var body: some View {
        TrainingPage {
            PageHeader("Empty workout") {
                Button("End", action: end).frame(minHeight: 44)
            }
            Text(startedAt, style: .timer)
                .font(.largeTitle.bold().monospacedDigit())
                .accessibilityIdentifier("emptyWorkout.timer")
            Button { adding = true } label: {
                Label("Add exercise", systemImage: "plus")
                    .frame(maxWidth: .infinity, minHeight: 52)
            }
            .buttonStyle(MainActionStyle())
            .accessibilityIdentifier("emptyWorkout.add")
        }
        .sheet(isPresented: $adding) {
            ActiveLiftPickerSheet(gym: gym, light: false, emptyWorkoutStart: startedAt)
        }
    }
}
