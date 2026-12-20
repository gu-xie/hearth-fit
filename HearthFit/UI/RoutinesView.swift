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
    @State private var renaming: SavedRoutine?
    @State private var renameText = ""

    var body: some View {
        NavigationStack {
            Group {
                if store.savedRoutines.isEmpty {
                    ContentUnavailableView {
                        Label("No saved routines", systemImage: "bookmark")
                    } description: {
                        Text("Save a workout plan from Today or a finished session from Journal to reuse and adapt it at any gym.")
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Brand.canvas.ignoresSafeArea())
                } else {
                    List {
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
                    }
                    .formSurface()
                }
            }
            .navigationTitle("Saved routines")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .accessibilityIdentifier("closeRoutines")
                }
            }
            .sheet(item: $selected) { routine in
                RoutineAdaptSheet(routine: routine) {
                    dismiss()
                }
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
