import SwiftUI

struct StrengthProfileView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var profile: StrengthProfile
    @State private var editing: Exercise?
    @State private var confirmClear = false
    let unit: WeightUnit

    init(profile: StrengthProfile?, unit: WeightUnit) {
        _profile = State(initialValue: profile ?? StrengthProfile())
        self.unit = unit
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Experience", selection: $profile.experience) {
                        ForEach(StrengthProfile.Experience.allCases, id: \.self) { level in
                            Text(level.rawValue).tag(level)
                        }
                    }.accessibilityIdentifier("profile.experience")
                    Picker("Age range", selection: $profile.age) {
                        Text("Skip").tag(nil as StrengthProfile.AgeBand?)
                        ForEach(StrengthProfile.AgeBand.allCases, id: \.self) { age in
                            Text(age.rawValue).tag(Optional(age))
                        }
                    }.accessibilityIdentifier("profile.age")
                    Picker("Sex", selection: $profile.sex) {
                        Text("Skip").tag(nil as StrengthProfile.Sex?)
                        ForEach(StrengthProfile.Sex.allCases, id: \.self) { sex in
                            Text(sex.rawValue).tag(Optional(sex))
                        }
                    }.accessibilityIdentifier("profile.sex")
                } header: {
                    Text("Starting weights")
                } footer: {
                    Text(profile.age == .under18
                         ? "Enter familiar weights or choose them yourself. First-time estimates are for adults."
                         : "These details only adjust first-time estimates. Your own lifting history takes priority.")
                }
                Section {
                    ForEach(Exercise.allCases.filter { profile.references[$0] != nil }) { lift in
                        if let value = profile.references[lift] {
                            Button { editing = lift } label: {
                                LabeledContent(lift.title, value: value.description(perHand: lift.perHand))
                            }
                            .accessibilityIdentifier("reference.\(lift.rawValue)")
                            .swipeActions {
                                Button("Remove", role: .destructive) { profile.references[lift] = nil }
                            }
                        }
                    }
                    if let next = Exercise.allCases.first(where: {
                        $0.trialWeight(in: unit) != nil && profile.references[$0] == nil
                    }) {
                        Button { editing = next } label: {
                            Label("Add a familiar lift", systemImage: "plus")
                        }.accessibilityIdentifier("addReference")
                    }
                } header: {
                    Text("What you’ve lifted before")
                } footer: {
                    Text("Add a recent, comfortable set. We’ll use it for that lift and estimate a few close variations. No max test needed.")
                }
                Section {
                    Label("Saved on this iPhone. Your JSON export includes these details.", systemImage: "lock")
                        .font(.footnote).foregroundStyle(.secondary)
                    if store.log.strengthProfile != nil {
                        Button("Clear strength profile", role: .destructive) { confirmClear = true }
                    }
                }
            }
            .formSurface()
            .navigationTitle("Strength profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { if store.setStrengthProfile(profile) { dismiss() } }
                        .accessibilityIdentifier("saveProfile")
                }
            }
            .confirmationDialog("Remove the profile and familiar lifts? Logged workouts will stay.",
                                isPresented: $confirmClear, titleVisibility: .visible) {
                Button("Clear profile", role: .destructive) {
                    if store.setStrengthProfile(nil) { dismiss() }
                }
                Button("Cancel", role: .cancel) {}
            }
            .sheet(item: $editing) { lift in
                ReferenceEditor(lift: lift, profile: $profile, unit: unit)
            }
        }
    }
}

private struct ReferenceEditor: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var profile: StrengthProfile
    @State private var lift: Exercise
    @State private var input: String
    @State private var unit: WeightUnit
    @State private var reps: Int
    private let updating: Bool

    init(lift: Exercise, profile: Binding<StrengthProfile>, unit: WeightUnit) {
        _profile = profile
        let original = profile.wrappedValue.references[lift]
        updating = original != nil
        _lift = State(initialValue: lift)
        _input = State(initialValue: original?.load.loadLabel ?? "")
        _unit = State(initialValue: original?.unit ?? unit)
        _reps = State(initialValue: original?.reps ?? (lift.heavy ? 5 : 10))
    }

    private var reference: StrengthReference {
        StrengthReference(load: input.number ?? 0, unit: unit, reps: reps)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if updating {
                        Text(lift.title).font(.headline)
                    } else {
                        Picker("Exercise", selection: $lift) {
                            ForEach(Exercise.allCases.filter {
                                $0.trialWeight(in: unit) != nil && profile.references[$0] == nil
                            }) { item in
                                Text(item.title).tag(item)
                            }
                        }
                        .pickerStyle(.navigationLink)
                        .accessibilityIdentifier("referenceLift")
                        .onChange(of: lift) {
                            input = ""
                            reps = lift.heavy ? 5 : 10
                        }
                    }
                    Picker("Unit", selection: $unit) {
                        ForEach(WeightUnit.allCases, id: \.self) { value in Text(value.rawValue).tag(value) }
                    }.pickerStyle(.segmented)
                    LabeledContent(lift.perHand ? "Per hand" : "Total weight") {
                        TextField("Weight", text: $input)
                            .numberInput().multilineTextAlignment(.trailing)
                            .accessibilityIdentifier("referenceWeight")
                        Text(unit.rawValue).foregroundStyle(.secondary)
                    }
                    Stepper("\(reps) reps", value: $reps, in: 1...50)
                        .accessibilityIdentifier("referenceReps")
                } footer: {
                    Text(lift.heavy ? "Include the bar in the total." :
                            lift.perHand ? "Enter the weight of one dumbbell." : "Enter the single dumbbell’s weight.")
                }
                if updating {
                    Button("Remove lift", role: .destructive) {
                        profile.references[lift] = nil
                        dismiss()
                    }
                }
            }
            .formSurface()
            .navigationTitle("Familiar set")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(updating ? "Update" : "Add") {
                        profile.references[lift] = reference
                        dismiss()
                    }
                    .disabled(!reference.isValid)
                    .accessibilityIdentifier("saveReference")
                }
            }
        }
    }
}

extension StrengthReference {
    func description(perHand: Bool) -> String {
        "\(load.loadLabel) \(unit.rawValue)\(perHand ? " each" : "") × \(reps)"
    }
}

struct StrengthProfileLink: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var showing = false

    var body: some View {
        Button { showing = true } label: {
            HStack(spacing: 10) {
                if type.isAccessibilitySize {
                    Text("Strength profile").fixedSize(horizontal: false, vertical: true)
                } else {
                    Label("Strength profile", systemImage: "figure.strengthtraining.traditional")
                }
                Spacer(minLength: 0)
                if store.log.strengthProfile == nil && type <= .large {
                    Text("Optional").font(.footnote).foregroundStyle(.secondary)
                }
                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("strengthProfile")
        .sheet(isPresented: $showing) {
            StrengthProfileView(profile: store.log.strengthProfile, unit: store.log.gym?.unit ?? .lb)
        }
    }
}
