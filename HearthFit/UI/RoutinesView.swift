import SwiftUI

struct SaveRoutineSheet: View {
    @Environment(\.dismiss) private var dismiss
    let initialName: String
    let lifts: [Exercise]
    let initialPinned: Set<Exercise>
    let onSave: (String, Set<Exercise>, RoutineReloadMode) -> Bool

    @State private var name: String
    @State private var pinned: Set<Exercise>
    @State private var defaultMode: RoutineReloadMode = .adapt

    init(
        initialName: String,
        lifts: [Exercise],
        initialPinned: Set<Exercise> = [],
        onSave: @escaping (String, Set<Exercise>, RoutineReloadMode) -> Bool
    ) {
        self.initialName = initialName
        self.lifts = lifts
        self.initialPinned = initialPinned
        self.onSave = onSave
        _name = State(initialValue: String(initialName.prefix(SavedRoutine.nameLimit)))
        _pinned = State(initialValue: initialPinned.intersection(Set(lifts)))
    }

    private var trimmedName: String {
        name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var canSave: Bool {
        (1...SavedRoutine.nameLimit).contains(trimmedName.count) && !lifts.isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Routine name", text: $name, axis: .vertical)
                        .lineLimit(1...3)
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("routineNameField")
                        .onChange(of: name) { _, updated in
                            let singleLine = updated.replacingOccurrences(of: "\n", with: "")
                            let capped = String(singleLine.prefix(SavedRoutine.nameLimit))
                            if capped != updated {
                                name = capped
                            }
                        }
                } header: {
                    Text("Name").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Saved routines stay local and are never overwritten when you adapt them to another gym.")
                        .foregroundStyle(Brand.secondary)
                }

                Section {
                    Picker("Default reload", selection: $defaultMode) {
                        ForEach(RoutineReloadMode.allCases) { mode in
                            Text(mode.label).tag(mode)
                        }
                    }
                    Text(defaultMode.subtitle)
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                } header: {
                    Text("When reusing").foregroundStyle(Brand.secondary)
                }

                Section {
                    ForEach(lifts, id: \.self) { exercise in
                        let isPinned = pinned.contains(exercise)
                        Toggle(isOn: Binding(
                            get: { isPinned },
                            set: { on in
                                if on { pinned.insert(exercise) } else { pinned.remove(exercise) }
                            }
                        )) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(exercise.title)
                                    .font(.subheadline.weight(.semibold))
                                Text("\(exercise.muscle.rawValue) · \(exercise.equipmentLabel)")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                            }
                        }
                        .tint(Brand.accent)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("routinePin.\(exercise.rawValue)")
                    }
                } header: {
                    Text("Pin priority lifts").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Pinned lifts keep priority when adapting this routine to a different gym.")
                        .foregroundStyle(Brand.secondary)
                }
            }
            .formSurface()
            .navigationTitle("Save routine")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .accessibilityIdentifier("routineSaveCancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        if onSave(trimmedName, pinned, defaultMode) {
                            dismiss()
                        }
                    }
                    .disabled(!canSave)
                    .accessibilityIdentifier("routineSaveConfirm")
                }
            }
        }
    }
}

struct RoutinesView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var selected: SavedRoutine?
    @State private var replacing: Split?
    @State private var renaming: SavedRoutine?
    @State private var renameText = ""
    @State private var creating = false

    var body: some View {
        NavigationStack {
            List {
                if !store.savedRoutines.isEmpty {
                    Section {
                        ForEach(store.savedRoutines) { routine in
                            Button {
                                selected = routine
                            } label: {
                                routineRowContent(routine)
                            }
                            .buttonStyle(.plain)
                            .listRowBackground(Brand.surface)
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(routine.name)
                            .accessibilityValue(routineSummaryText(routine))
                            .accessibilityHint("Preview and adapt for \(store.log.gym?.name ?? "this gym")")
                            .accessibilityAddTraits(.isButton)
                            .accessibilityIdentifier("routineRow.\(routine.name)")
                            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                Button(role: .destructive) {
                                    store.deleteRoutine(id: routine.id)
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                                Button {
                                    beginRename(routine)
                                } label: {
                                    Label("Rename", systemImage: "pencil")
                                }
                                .tint(Brand.accent)
                            }
                            .contextMenu {
                                Button("Rename", systemImage: "pencil") { beginRename(routine) }
                                Button("Delete", systemImage: "trash", role: .destructive) {
                                    store.deleteRoutine(id: routine.id)
                                }
                            }
                        }
                    } header: {
                        Text("Saved routines").foregroundStyle(Brand.secondary)
                    }
                }
                Section {
                    ForEach(planDays, id: \.self) { day in
                        dayRow(day)
                    }
                } header: {
                    Text("Your plan · \(store.log.minutes) min").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Choose a day to preview the lifts and start your workout on Today.")
                        .foregroundStyle(Brand.secondary)
                }
                Section {
                    dayRow(.fresh)
                    dayRow(.light)
                } header: {
                    Text("This workout only").foregroundStyle(Brand.secondary)
                } footer: {
                    if store.savedRoutines.isEmpty {
                        Text("Save a routine from Today or Journal to reuse it at any gym.")
                            .foregroundStyle(Brand.secondary)
                    }
                }
            }
            .formSurface()
            .navigationTitle("Routines")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        creating = true
                    } label: {
                        Label("New routine", systemImage: "plus")
                    }
                    .disabled(store.log.gym == nil)
                    .accessibilityIdentifier("createRoutine")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .accessibilityIdentifier("closeRoutines")
                }
            }
            .sheet(isPresented: $creating) {
                CustomRoutineBuilderSheet {
                    dismiss()
                }
            }
            .sheet(item: $selected) { routine in
                RoutineAdaptSheet(routine: routine) {
                    dismiss()
                }
            }
            // An alert keeps both choices visible on compact phones, where a
            // confirmation menu can replace its cancel button with tap-away.
            .alert("Change today’s workout?", isPresented: Binding(
                get: { replacing != nil },
                set: { if !$0 { replacing = nil } }
            ), presenting: replacing) { day in
                Button("Load \(day.rawValue)", role: .destructive) { load(day) }
                Button("Keep current workout", role: .cancel) { replacing = nil }
            } message: { day in
                Text("\(day.rawValue) will replace your current plan on Today. Your saved routines and history stay unchanged.")
            }
            .alert("Rename routine", isPresented: Binding(
                get: { renaming != nil },
                set: { if !$0 { renaming = nil } }
            )) {
                TextField("Routine name", text: $renameText)
                Button("Cancel", role: .cancel) { renaming = nil }
                Button("Save") {
                    guard var target = renaming else { return }
                    let trimmed = String(renameText.trimmingCharacters(in: .whitespacesAndNewlines).prefix(SavedRoutine.nameLimit))
                    guard !trimmed.isEmpty else { return }
                    target.name = trimmed
                    store.updateRoutine(target)
                    renaming = nil
                }
            }
        }
    }

    /// Put the next scheduled day first, independent of today's temporary
    /// selection. Opening the list never generates or replaces a draft.
    private var planDays: [Split] {
        let days = store.log.method.days
        guard let next = days.firstIndex(of: store.nextDay) else { return days }
        return Array(days[next...] + days[..<next])
    }

    private func dayRow(_ day: Split) -> some View {
        let current = store.split == day && !store.isReplay
        let title = day == store.nextDay ? "\(day.rawValue) · Up next" : day.rawValue
        let detail: String = switch day {
        case .full: "Push · Pull · Legs"
        case .upper: "Chest · Shoulders · Back · Arms"
        case .push, .pull, .legs, .lower:
            Muscle.allCases.filter { day.groups.contains($0.group) }.map(\.rawValue).joined(separator: " · ")
        case .fresh: "Prioritize the most recovered muscles."
        case .light: "Two shorter sets per lift, without heavy barbell work."
        }
        return Button {
            if current { dismiss() }
            else if store.hasCustomizedDraft { replacing = day }
            else { load(day) }
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.body.weight(.semibold))
                        .foregroundStyle(current ? Brand.accent : Brand.text)
                    Text(detail).font(.footnote).foregroundStyle(Brand.secondary)
                }
                .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Image(systemName: current ? "checkmark.circle.fill" : "chevron.right")
                    .font(current ? .body : .caption.bold())
                    .foregroundStyle(current ? Brand.accent : Brand.secondary)
                    .accessibilityHidden(true)
            }
            .padding(.vertical, 4)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Brand.surface)
        .accessibilityAddTraits(current ? .isSelected : [])
        .accessibilityHint(current ? "Return to your current workout" : "Load this workout into Today")
        .accessibilityIdentifier("routineDay.\(day.rawValue)")
    }

    private func load(_ day: Split) {
        store.switchTo(day)
        dismiss()
    }

    private func beginRename(_ routine: SavedRoutine) {
        renameText = routine.name
        renaming = routine
    }

    private func routineSummaryText(_ routine: SavedRoutine) -> String {
        let liftCount = routine.lifts.count
        let pinnedCount = routine.lifts.filter(\.pinned).count
        var parts = [
            "\(liftCount) \(liftCount == 1 ? "lift" : "lifts")",
            routine.split.shortTitle,
            "\(routine.minutes) min",
            routine.defaultMode.label
        ]
        if let source = routine.sourceGymName, !source.isEmpty {
            parts.append("from \(source)")
        }
        if pinnedCount > 0 {
            parts.append("\(pinnedCount) pinned")
        }
        return parts.joined(separator: ", ")
    }

    private func routineRowContent(_ routine: SavedRoutine) -> some View {
        let pinnedCount = routine.lifts.filter(\.pinned).count
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Text(routine.name)
                        .font(.body.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    if pinnedCount > 0 {
                        Image(systemName: "pin.fill")
                            .font(.caption2)
                            .foregroundStyle(Brand.accent)
                            .accessibilityHidden(true)
                    }
                }
                Text("\(routine.lifts.count) \(routine.lifts.count == 1 ? "lift" : "lifts") · \(routine.split.shortTitle) · \(routine.minutes) min")
                    .font(.footnote.monospacedDigit())
                    .foregroundStyle(Brand.secondary)
                Text([routine.sourceGymName.flatMap { $0.isEmpty ? nil : $0 }, routine.defaultMode.label]
                    .compactMap { $0 }
                    .joined(separator: " · "))
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
            }
            Spacer(minLength: 4)
            Image(systemName: "chevron.right")
                .font(.caption.bold())
                .foregroundStyle(Brand.secondary)
                .accessibilityHidden(true)
        }
        .padding(.vertical, 4)
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }
}

struct CustomRoutineBuilderSheet: View {
    private static let splitOptions: [Split] = [.full, .push, .pull, .legs, .upper, .lower]
    private static let minuteOptions: [Int] = [20, 30, 45, 60]

    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let onLoadedToday: () -> Void

    @State private var name = ""
    @State private var split: Split = .full
    @State private var minutes = 30
    @State private var defaultMode: RoutineReloadMode = .adapt
    @State private var exercises: [Exercise] = []
    @State private var pinned: Set<Exercise> = []
    @State private var addingExercises = false

    private var trimmedName: String {
        name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var canSave: Bool {
        store.log.gym != nil
            && (1...SavedRoutine.nameLimit).contains(trimmedName.count)
            && !exercises.isEmpty
    }

    private var eligibleExercises: [Exercise] {
        guard let gym = store.log.gym else { return [] }
        return Exercise.allCases.filter {
            gym.supports($0)
                && store.log.preferences[$0] != .excluded
                && !(split == .light && $0.heavy)
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Routine name", text: $name)
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("customRoutineName")
                        .onChange(of: name) { _, updated in
                            let capped = String(updated.replacingOccurrences(of: "\n", with: "").prefix(SavedRoutine.nameLimit))
                            if capped != updated { name = capped }
                        }
                    Picker("Split", selection: $split) {
                        ForEach(Self.splitOptions, id: \.self) { option in
                            Text(option.rawValue).tag(option)
                        }
                    }
                    Picker("Duration", selection: $minutes) {
                        ForEach(Self.minuteOptions, id: \.self) { value in
                            Text("\(value) min").tag(value)
                        }
                    }
                    Picker("Default reload", selection: $defaultMode) {
                        ForEach(RoutineReloadMode.allCases) { mode in
                            Text(mode.label).tag(mode)
                        }
                    }
                } header: {
                    Text("Details").foregroundStyle(Brand.secondary)
                } footer: {
                    Text("Weighted lifts are saved without placeholder weights and reviewed when you start.")
                        .foregroundStyle(Brand.secondary)
                }

                Section {
                    if exercises.isEmpty {
                        Text("Add one or more exercises to build this routine.")
                            .font(.subheadline)
                            .foregroundStyle(Brand.secondary)
                    } else {
                        ForEach(Array(exercises.enumerated()), id: \.element) { index, lift in
                            selectedRow(lift, at: index)
                        }
                    }
                    Button {
                        addingExercises = true
                    } label: {
                        Label("Add exercises", systemImage: "plus.circle.fill")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.accent)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .disabled(store.log.gym == nil)
                    .accessibilityIdentifier("customRoutineAddExercises")
                } header: {
                    Text("Exercises (\(exercises.count))").foregroundStyle(Brand.secondary)
                }

                Section {
                    Button {
                        if save(loadToday: true) != nil {
                            dismiss()
                            onLoadedToday()
                        }
                    } label: {
                        Text("Save & Load Today")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .disabled(!canSave || store.log.active != nil)
                    .accessibilityIdentifier("saveAndLoadCustomRoutine")
                }
            }
            .formSurface()
            .navigationTitle("New routine")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .accessibilityIdentifier("cancelCustomRoutine")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        if save(loadToday: false) != nil {
                            dismiss()
                        }
                    }
                    .disabled(!canSave)
                    .accessibilityIdentifier("saveCustomRoutine")
                }
            }
            .sheet(isPresented: $addingExercises) {
                if let gym = store.log.gym {
                    AddExerciseSheet(
                        exercises: eligibleExercises,
                        selected: Set(exercises),
                        gym: gym,
                        light: split == .light,
                        canRemoveLast: true,
                        onAdd: { lift in
                            if !exercises.contains(lift) {
                                exercises.append(lift)
                            }
                        },
                        onRemove: { lift in
                            exercises.removeAll { $0 == lift }
                            pinned.remove(lift)
                        }
                    )
                }
            }
        }
    }

    private func selectedRow(_ lift: Exercise, at index: Int) -> some View {
        let isPinned = pinned.contains(lift)
        return VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 10) {
                Plate(cut: 2)
                    .fill(Brand.color(for: lift.muscle.group))
                    .frame(width: 4, height: 28)
                VStack(alignment: .leading, spacing: 2) {
                    Text(lift.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    Text("\(lift.muscle.rawValue) · \(lift.equipmentLabel)")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if isPinned {
                    Image(systemName: "pin.fill")
                        .font(.caption2)
                        .foregroundStyle(Brand.accent)
                        .accessibilityHidden(true)
                }
            }
            HStack(spacing: 4) {
                Button {
                    if isPinned { pinned.remove(lift) } else { pinned.insert(lift) }
                } label: {
                    Label(isPinned ? "Pinned" : "Pin", systemImage: isPinned ? "pin.fill" : "pin")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(isPinned ? Brand.accent : Brand.secondary)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(isPinned ? "Unpin \(lift.title)" : "Pin \(lift.title)")

                Spacer(minLength: 4)

                Button {
                    guard index > 0 else { return }
                    exercises.swapAt(index, index - 1)
                } label: {
                    Image(systemName: "arrow.up")
                        .font(.caption.bold())
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .disabled(index == 0)
                .accessibilityLabel("Move \(lift.title) up")

                Button {
                    guard index + 1 < exercises.count else { return }
                    exercises.swapAt(index, index + 1)
                } label: {
                    Image(systemName: "arrow.down")
                        .font(.caption.bold())
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .disabled(index + 1 >= exercises.count)
                .accessibilityLabel("Move \(lift.title) down")

                Button(role: .destructive) {
                    exercises.removeAll { $0 == lift }
                    pinned.remove(lift)
                } label: {
                    Image(systemName: "trash")
                        .font(.caption.bold())
                        .foregroundStyle(Brand.danger)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Remove \(lift.title)")
            }
        }
        .padding(.vertical, 2)
    }

    private func save(loadToday: Bool) -> SavedRoutine? {
        guard let saved = store.saveCustomRoutine(
            name: trimmedName,
            split: split,
            minutes: minutes,
            exercises: exercises,
            pinned: pinned,
            defaultMode: defaultMode
        ) else { return nil }
        if loadToday, let adaptation = store.adaptRoutine(saved, mode: saved.defaultMode) {
            store.applyRoutine(adaptation)
        }
        return saved
    }
}
