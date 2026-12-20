import SwiftUI

struct SettingsView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var methodPicker = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Training") {
                    Button { methodPicker = true } label: {
                        HStack(spacing: 11) {
                            SplitMark(method: store.log.method)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(store.log.method.rawValue).foregroundStyle(Brand.text)
                                Text("Training split · Next up is \(store.log.nextDay.shortTitle.lowercased())")
                                    .font(.footnote).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.secondary)
                        }
                    }
                    .accessibilityIdentifier("settingsMethod")
                    .sheet(isPresented: $methodPicker) { MethodPickerView() }
                    StrengthProfileLink()
                    NavigationLink {
                        PreferencesView { dismiss() }
                    } label: {
                        Label("Exercise preferences", systemImage: "hand.thumbsup")
                    }
                }
                Section("Gym profiles") {
                    ForEach(store.log.gyms) { gym in
                        NavigationLink {
                            EditGymView(gym: gym)
                        } label: {
                            HStack {
                                Text(gym.name)
                                if gym.id == store.log.selectedGymID {
                                    Image(systemName: "checkmark").foregroundStyle(Brand.accent)
                                }
                            }
                        }
                    }
                    NavigationLink("Add gym") { EditGymView(gym: Gym(name: "", equipment: [])) }
                }
                Section("Your data") {
                    Label("Saved on this iPhone", systemImage: "lock.fill")
                    if FileManager.default.fileExists(atPath: store.logURL.path) {
                        ShareLink(item: store.logURL) {
                            Label("Export training log as JSON", systemImage: "square.and.arrow.up")
                        }
                    }
                }
            }
            .formSurface()
            .navigationTitle("Training settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}

struct PreferencesView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var search = ""
    @State private var selected: Exercise?
    @State private var preview: MovementRoutine?
    @State private var filter: Preference?
    let closeSettings: () -> Void

    private var matches: [Exercise] {
        Exercise.allCases.filter { lift in
            let preference = store.log.preferences[lift] ?? .neutral
            return (filter == nil || filter == preference) && lift.matchesLibrarySearch(search)
        }
    }

    var body: some View {
        List {
            Section {
                Picker("Show", selection: $filter) {
                    Text("All exercises").tag(nil as Preference?)
                    ForEach([Preference.preferred, .less, .excluded, .neutral], id: \.self) { preference in
                        Text(preference == .excluded ? "Excluded" : preference.label).tag(Optional(preference))
                    }
                }.accessibilityIdentifier("filterRatings")
            } footer: {
                Text("Tap a picture to watch a rep. Thumbs change how often a lift appears. Tap the name to add a note or exclude it.")
            }
            if matches.isEmpty {
                Text("No exercises match this search or filter.").foregroundStyle(.secondary)
            }
            ForEach(TrainingGroup.allCases, id: \.self) { group in
                let lifts = matches.filter { $0.muscle.group == group }
                if !lifts.isEmpty {
                    Section(group.rawValue) {
                        ForEach(lifts) { lift in
                            row(lift)
                        }
                    }
                }
            }
        }
        .formSurface()
        .searchable(text: $search, prompt: "Exercise, muscle or equipment")
        .navigationTitle("Exercise preferences")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { Button("Done", action: closeSettings) }
        .sheet(item: $selected) { PreferenceEditor(exercise: $0) }
        .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
    }

    private func row(_ lift: Exercise) -> some View {
        let current = store.log.preferences[lift] ?? .neutral
        let layout = type > .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
            : AnyLayout(HStackLayout(spacing: 6))
        return layout {
            WatchExerciseButton(exercise: lift) {
                preview = MovementRoutine(exercise: lift)
            }
            Button { selected = lift } label: {
                VStack(alignment: .leading, spacing: 4) {
                    Text(lift.title).font(.subheadline.weight(.medium))
                    if let note = store.log.preferenceNotes?[lift] {
                        Text(note).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .multilineTextAlignment(.leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("preferenceEditor.\(lift.rawValue)")
            .accessibilityValue(current.label)
            if current == .excluded {
                Button("Restore") { store.setPreference(.neutral, for: lift) }
                    .font(.subheadline.weight(.semibold))
                    .buttonStyle(.borderless)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("restore.\(lift.rawValue)")
            } else {
                RatingControls(exercise: lift, current: current) { preference in
                    store.setPreference(preference, for: lift)
                }
            }
        }
    }
}

private struct PreferenceEditor: View {
    @Environment(\.dismiss) private var dismiss
    let exercise: Exercise

    var body: some View {
        NavigationStack {
            Form { ExercisePreferenceSection(exercise: exercise) { dismiss() } }
                .formSurface()
                .navigationTitle(exercise.title)
                .navigationBarTitleDisplayMode(.inline)
                .scrollDismissesKeyboard(.interactively)
                .toolbar { Button("Close") { dismiss() } }
        }
        .presentationDetents([.medium, .large])
    }
}

private struct EditGymView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State var gym: Gym

    var body: some View {
        Form {
            Section {
                TextField("Gym name", text: $gym.name)
                Picker("Units", selection: $gym.unit) {
                    ForEach(WeightUnit.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented)
            } footer: {
                Text("Saving selects this gym. Changing units resets the ranges below. Past sessions keep their original units.")
            }
            Section("Available equipment") {
                ForEach(Equipment.allCases, id: \.self) { item in
                    Toggle(item.label, isOn: Binding(
                        get: { gym.equipment.contains(item) },
                        set: { selected in
                            if selected { gym.equipment.insert(item) } else { gym.equipment.remove(item) }
                        }
                    ))
                }
            }
            if gym.equipment.contains(.barbell) {
                rangeEditor("Barbell · \(gym.unit.rawValue)", range: $gym.bar, minimum: "Empty bar")
            }
            if gym.equipment.contains(.dumbbells) {
                rangeEditor("Dumbbells · \(gym.unit.rawValue) each", range: $gym.dumbbell, minimum: "Lightest")
            }
        }
        .formSurface()
        .navigationTitle("Equipment")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") {
                    if store.choose(gym) { dismiss() }
                }
                .disabled(!gym.isValid)
                .accessibilityIdentifier("saveGym")
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .onChange(of: gym.unit) { _, unit in
            gym.bar = Gym.defaultBar(unit)
            gym.dumbbell = Gym.defaultDumbbell(unit)
        }
    }

    private func rangeEditor(_ title: String, range: Binding<LoadRange>, minimum: String) -> some View {
        Section(title) {
            numberField(minimum, value: range.minimum)
            numberField("Increment", value: range.increment)
            numberField("Maximum", value: range.maximum)
            if !range.wrappedValue.isValid {
                Text("Use 0.25 to 2,000 with up to two decimal places. The maximum must cover the lightest weight.")
                    .font(.footnote).foregroundStyle(Brand.danger)
            }
        }
    }

    private func numberField(_ title: String, value: Binding<Double>) -> some View {
        LabeledContent(title) {
            TextField(title, value: value, format: .number.grouping(.never).precision(.fractionLength(0...2)))
                .multilineTextAlignment(.trailing)
                .numberInput()
        }
    }
}
