import SwiftUI

struct ActivePlanSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var adding = false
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
                            Text("Started lifts stay locked so your logged sets stay intact. Pair two adjacent upcoming lifts to alternate working sets round by round.")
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
                        AddActiveLiftSheet(gym: session.plan.gym, light: session.plan.split == .light)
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

private struct AddActiveLiftSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let gym: Gym
    let light: Bool
    @State private var search = ""
    @State private var selectedWeighted: Exercise?
    @State private var addError: String?

    private var matches: [Exercise] {
        store.eligibleActiveAdditions.filter { $0.matchesLibrarySearch(search) }
    }

    var body: some View {
        NavigationStack {
            List {
                if matches.isEmpty {
                    Text("No eligible exercises match this search.")
                        .foregroundStyle(Brand.secondary)
                }
                ForEach(matches) { exercise in
                    Button {
                        if gym.range(for: exercise) != nil {
                            selectedWeighted = exercise
                        } else if store.addActiveLift(exercise) {
                            dismiss()
                        } else {
                            addError = store.message ?? "Couldn’t add this exercise."
                            store.message = nil
                        }
                    } label: {
                        HStack(spacing: 10) {
                            Plate(cut: 2)
                                .fill(Brand.color(for: exercise.muscle.group))
                                .frame(width: 4, height: 24)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(exercise.title)
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.text)
                                Text("\(exercise.muscle.rawValue) · \(exercise.equipmentLabel)")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                            }
                            Spacer(minLength: 4)
                            Image(systemName: "plus")
                                .font(.footnote.bold())
                                .foregroundStyle(Brand.accent)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(Brand.surface)
                    .accessibilityIdentifier("pickActiveLift.\(exercise.rawValue)")
                }
            }
            .formSurface()
            .searchable(text: $search, prompt: "Exercise, muscle or equipment")
            .navigationTitle("Add exercise")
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
                        initial: store.log.suggestion(for: exercise, in: gym, light: light)?.load ?? range.minimum
                    ) { load in
                        if store.addActiveLift(exercise, topLoad: load) {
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
    let onConfirm: (Double) -> Bool
    @State private var input: String
    @State private var confirmError: String?

    init(exercise: Exercise, gym: Gym, range: LoadRange, initial: Double, onConfirm: @escaping (Double) -> Bool) {
        self.exercise = exercise
        self.gym = gym
        self.range = range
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
                    Button("Add") {
                        guard let value = input.number, range.contains(value) else { return }
                        if onConfirm(value) {
                            dismiss()
                        } else {
                            confirmError = store.message ?? "Couldn’t add this exercise."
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
