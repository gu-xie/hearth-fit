import SwiftUI

/// Capture the exact set when the editor opens. A rest can expire, or the
/// next exercise can be a different half of a superset, while editing.
struct SetEdit: Identifiable {
    enum Action {
        case log(SetPosition, SetTarget)
        case prepare(SetPosition, SetTarget)
        case correct(UUID, LoggedSet)
    }

    let id = UUID()
    let action: Action
    let label: String

    var exercise: Exercise {
        switch action {
        case .log(let position, _), .prepare(let position, _): position.exercise
        case .correct(_, let last): last.exercise
        }
    }

    var entry: LoggedSet? {
        if case .correct(_, let last) = action { return last }
        return nil
    }

    var target: SetTarget {
        switch action {
        case .log(_, let set), .prepare(_, let set): set
        case .correct(_, let last): last.actual
        }
    }

    var preparing: Bool {
        if case .prepare = action { return true }
        return false
    }

    var title: String {
        switch action {
        case .log: "Edit set"
        case .prepare: "Adjust next set"
        case .correct: "Edit logged set"
        }
    }
}

struct LoggedSetButton: View {
    @Environment(\.dynamicTypeSize) private var type
    let set: LoggedSet
    let unit: WeightUnit
    let label: String
    let compact: Bool
    let edit: () -> Void

    private var amount: String {
        return set.actual.load == 0 ? set.actual.description(unit: unit)
            : set.actual.description(for: set.exercise, unit: unit)
    }

    private var effort: String {
        guard let count = set.repsInReserve else { return "" }
        return " · \(count == 4 ? "4+" : String(count)) in reserve"
    }

    var body: some View {
        Button(action: edit) {
            HStack(spacing: 8) {
                Image(systemName: "checkmark.circle.fill")
                    .foregroundStyle(Brand.success)
                    .accessibilityHidden(true)
                if compact && type.isAccessibilitySize {
                    Text("Edit last set")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Brand.accent)
                } else {
                    VStack(alignment: .leading, spacing: 2) {
                        ViewThatFits(in: .horizontal) {
                            Text("Logged \(amount)").fixedSize()
                            Text(amount)
                        }
                        .font(.subheadline.weight(.semibold).monospacedDigit())
                        .foregroundStyle(Brand.text)
                        Text(compact ? set.exercise.title : "\(set.exercise.title) · \(label)\(effort)")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                    Text("Edit")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(Brand.accent)
                        .fixedSize()
                        .padding(.trailing, compact ? 8 : 0)
                }
            }
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Edit last set")
        .accessibilityValue("\(set.exercise.title), \(label), \(amount)\(effort)")
        .accessibilityHint("Correct weight, reps or effort without logging another set.")
        .accessibilityIdentifier("editLastSet")
    }
}

struct EditSetView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    let edit: SetEdit
    let gym: Gym
    let onPrepared: () -> Void
    @State private var load: String
    @State private var reps: String
    @State private var effort: Int?
    @State private var error: String?

    init(edit: SetEdit, gym: Gym, onPrepared: @escaping () -> Void) {
        self.edit = edit
        self.gym = gym
        self.onPrepared = onPrepared
        _load = State(initialValue: edit.target.load.loadLabel)
        _reps = State(initialValue: String(edit.target.reps))
        _effort = State(initialValue: edit.entry?.repsInReserve)
    }

    private var exercise: Exercise { edit.exercise }
    private var valid: Bool {
        guard let weight = load.number, let count = Int(reps), (1...999).contains(count) else { return false }
        return gym.allowsLoad(weight, for: exercise)
    }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    heading
                    if let range = gym.range(for: exercise) {
                        VStack(alignment: .leading, spacing: 2) {
                            IndexLabel("Weight")
                            WeightInput(input: $load, range: range, unit: gym.unit, exercise: exercise)
                        }
                        .panel(padding: 12)
                    } else if exercise.offersAddedWeight || edit.target.load > 0 {
                        addedWeight
                    }
                    repsEditor
                    if edit.preparing {
                        Text("This updates the target. Log the set after you lift.")
                            .font(.footnote).foregroundStyle(Brand.secondary)
                    } else {
                        reservePicker
                    }
                }
                .frame(maxWidth: 600, alignment: .leading)
                .padding(.horizontal, 18)
                .padding(.vertical, 24)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            ActionBar {
                Button("Cancel") { dismiss() }
                    .foregroundStyle(Brand.accent)
                    .frame(minHeight: 46)
                    .accessibilityIdentifier("cancelSetEdit")
            } action: {
                saveButton.disabled(!valid)
            }
            .frame(maxWidth: 636)
        }
        .pageSurface()
        .presentationDragIndicator(.visible)
        .presentationDetents(type > .xLarge ? [.large] : [.height(edit.preparing ? 420 : 480), .large])
        .alert("Couldn’t save set", isPresented: Binding(
            get: { error != nil }, set: { if !$0 { error = nil } }
        )) { Button("OK") { error = nil } } message: { Text(error ?? "") }
    }

    @ViewBuilder private var saveButton: some View {
        switch edit.action {
        case .prepare:
            Button("Use target", action: submit).accessibilityIdentifier("useNextTarget")
        case .correct:
            Button("Save changes", action: submit).accessibilityIdentifier("saveLastSet")
        case .log:
            Button("Log set", action: submit).accessibilityIdentifier("logEditedSet")
        }
    }

    private var heading: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack {
                IndexLabel(edit.title, tint: Brand.accent)
                Spacer(minLength: 0)
                if let deadline = store.log.active?.restUntil {
                    TimelineView(.periodic(from: .now, by: 1)) { tick in
                        let seconds = max(0, Int(ceil(deadline.timeIntervalSince(tick.date))))
                        Label(String(format: "%d:%02d", seconds / 60, seconds % 60), systemImage: "timer")
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                            .foregroundStyle(Brand.accent)
                            .accessibilityIdentifier("editingRestTime")
                    }
                }
            }
            Text(exercise.title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
            Text(edit.label).font(.subheadline).foregroundStyle(Brand.secondary)
        }
    }

    private var addedWeight: some View {
        let value = Binding<Double>(get: { load.number ?? 0 }, set: { load = $0.loadLabel })
        return Stepper(value: value, in: 0...gym.addedWeightMaximum, step: gym.addedWeightStep) {
            VStack(alignment: .leading, spacing: 4) {
                IndexLabel("Added weight")
                Text(exercise.loadDisplay(value.wrappedValue, unit: gym.unit))
                    .font(.headline.monospacedDigit())
            }
        }
        .accessibilityIdentifier("editAddedWeight")
        .panel(padding: 12)
    }

    private var repsEditor: some View {
        VStack(alignment: .leading, spacing: 2) {
            IndexLabel("Reps")
            HStack {
                TextField("Reps", text: $reps).numberInput(fractional: false)
                    .font(.title2.weight(.semibold).monospacedDigit())
                    .accessibilityIdentifier("editReps")
                    .frame(minHeight: 44)
                Stepper("Reps", value: Binding(get: { Int(reps) ?? 1 }, set: { reps = String($0) }), in: 1...999)
                    .labelsHidden()
                    .accessibilityIdentifier("editRepStepper")
            }
            if !(1...999).contains(Int(reps) ?? 0) {
                Text("Enter 1 to 999 reps.").font(.footnote).foregroundStyle(Brand.danger)
            }
        }
        .panel(padding: 12)
    }

    private var reservePicker: some View {
        VStack(alignment: .leading, spacing: 7) {
            Text("Reps in reserve · Optional").font(.subheadline.weight(.semibold))
            Picker("Reps in reserve", selection: $effort) {
                Text("–").tag(nil as Int?)
                ForEach(0...4, id: \.self) { count in
                    Text(count == 4 ? "4+" : String(count)).tag(count as Int?)
                }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("editReserve")
            Text("How many more reps could you have done?")
                .font(.footnote).foregroundStyle(Brand.secondary)
        }
    }

    private func submit() {
        guard valid, let count = Int(reps), let weight = load.number else { return }
        let saved: Bool
        switch edit.action {
        case .prepare(let position, _):
            saved = store.save { try $0.prepareNext(position, load: weight, reps: count) }
            if saved { onPrepared() }
        case .log(let position, _):
            saved = store.save { try $0.record(position, load: weight, reps: count, effort: effort) }
        case .correct(let workout, let last):
            saved = store.save {
                try $0.correctLastSet(workout: workout, expected: last, load: weight, reps: count, effort: effort)
            }
        }
        if saved { dismiss() }
        else {
            error = store.message
            store.message = nil
        }
    }
}
