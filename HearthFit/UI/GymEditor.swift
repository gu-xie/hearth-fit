import SwiftUI

struct GymEditorSheet: View {
    @Environment(\.dismiss) private var dismiss
    let gym: Gym
    var onUse: ((Gym) -> Void)?

    var body: some View {
        NavigationStack {
            EditGymView(gym: gym, onUse: onUse)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                }
        }
    }
}

struct EditGymView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var type
    @State var gym: Gym
    var onUse: ((Gym) -> Void)?
    @State private var change: GymChange?
    @State private var editing: Equipment?
    @State private var otherUnits: Gym?
    @FocusState private var naming: Bool

    private var available: Int {
        Exercise.allCases.filter { gym.supports($0) && store.log.preferences[$0] != .excluded }.count
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 21) {
                identity
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("\(available) exercises")
                            .font(.title2.bold()).monospacedDigit().contentTransition(.numericText())
                            .accessibilityIdentifier("availableExercises")
                        Text(gym.equipment.isEmpty ? "Bodyweight only" : "\(gym.equipment.count) selected + bodyweight")
                            .font(.footnote).foregroundStyle(Brand.secondary)
                    }
                    Spacer()
                    Menu {
                        Button("Full gym") { select(Set(Equipment.allCases)) }
                        Button("Home gym") { select([.dumbbells, .bench, .kettlebell, .resistanceBand]) }
                        Button("Barbell setup") { select([.barbell, .rack, .bench, .pullUpBar]) }
                        Button("Bodyweight only") { select([]) }
                    } label: {
                        Label("Presets", systemImage: "rectangle.stack")
                            .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("gymPresets")
                }
                group("Free weights", items: [.dumbbells, .barbell, .kettlebell, .bench, .rack, .pullUpBar, .dipBar])
                if gym.equipment.contains(.barbell) {
                    PlateInventoryPrompt(gym: gym) { editing = .barbell }
                }
                group("Bands & cables", items: [.resistanceBand, .lowCable, .highCable],
                      note: "Choose both cables for an adjustable pulley with a straight bar.")
                group("Upper body machines", items: [.chestPressMachine, .latPulldownMachine, .rowMachine])
                group("Lower body machines", items: [.legPressMachine, .legExtensionMachine, .legCurlMachine])
                Text(onUse == nil ? "Saving selects this gym. Your past workouts keep their equipment and weights." : "You can keep adjusting this gym until you finish setup.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
            }
            .padding(18)
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .pageSurface()
        .navigationTitle("Equipment")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button(onUse == nil ? "Save" : "Use gym") {
                    gym.name = gym.name.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let onUse {
                        onUse(gym)
                        dismiss()
                    } else if let review = store.gymChange(to: gym) {
                        change = review
                    } else if store.choose(gym) { dismiss() }
                }
                .disabled(!gym.isValid)
                .accessibilityIdentifier("saveGym")
            }
        }
        .sheet(item: $change) { review in
            RoutineAdaptSheet(change: review) { dismiss() }
        }
        .sheet(item: $editing) { item in
            InventoryEditor(item: item, gym: gym) { updated in
                gym = updated
                editing = nil
            }
        }
    }

    private var identity: some View {
        VStack(alignment: .leading, spacing: 10) {
            let layout = type.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading))
                : AnyLayout(HStackLayout(spacing: 12))
            layout {
                TextField("Gym name", text: $gym.name)
                    .focused($naming)
                    .submitLabel(.done)
                    .font(.headline)
                    .padding(.horizontal, 12)
                    .frame(minHeight: 46)
                    .background(Brand.surface, in: Plate())
                Picker("Units", selection: Binding(get: { gym.unit }, set: { changeUnits($0) })) {
                    ForEach(WeightUnit.allCases, id: \.self) { unit in
                        Text(unit.rawValue).tag(unit)
                    }
                }.pickerStyle(.segmented)
                    .frame(maxWidth: type.isAccessibilitySize ? .infinity : 120)
            }
            Text(otherUnits == nil
                 ? "Select what you have. Tap the weights on a selected item to fine-tune them."
                 : "Check the weights in \(gym.unit.rawValue) before saving. Switch back to restore your previous values.")
                .font(.footnote).foregroundStyle(Brand.secondary)
        }
    }

    private func changeUnits(_ unit: WeightUnit) {
        guard unit != gym.unit else { return }
        naming = false
        let previous = gym
        gym.switchUnit(to: unit)
        if let saved = otherUnits, saved.unit == unit {
            gym.restoreRanges(from: saved)
        }
        otherUnits = previous
    }

    private func select(_ items: Set<Equipment>) {
        naming = false
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.18)) {
            gym.equipment = items
        }
    }

    private func group(_ name: String, items: [Equipment], note: String? = nil) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                SectionHeading(name)
                Spacer()
                IndexLabel("\(items.filter(gym.equipment.contains).count) / \(items.count)")
            }
            if let note { Text(note).font(.footnote).foregroundStyle(Brand.secondary) }
            let columns = [GridItem(.adaptive(minimum: type.isAccessibilitySize ? 300 : 144), spacing: 10)]
            LazyVGrid(columns: columns, alignment: .leading, spacing: 10) {
                ForEach(items) { item in
                    tile(item)
                }
            }
        }
    }

    private func tile(_ item: Equipment) -> some View {
        let on = gym.equipment.contains(item)
        let selected = Binding(get: { gym.equipment.contains(item) }, set: { value in
            select(value ? gym.equipment.union([item]) : gym.equipment.subtracting([item]))
        })
        let tint = on ? Brand.accent : Brand.secondary
        return VStack(alignment: .leading, spacing: 0) {
            Button { selected.wrappedValue.toggle() } label: {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .top) {
                        EquipmentGlyph(item: item)
                            .stroke(tint, style: StrokeStyle(lineWidth: 1.65, lineCap: .round, lineJoin: .round))
                            .frame(width: 32, height: 32)
                        Spacer()
                        Image(systemName: on ? "checkmark.circle.fill" : "circle")
                            .font(.title3).foregroundStyle(tint)
                            .contentTransition(.symbolEffect(.replace))
                    }
                    Text(item.label)
                        .font(.subheadline.weight(.semibold)).multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .foregroundStyle(Brand.text)
                }
                .padding(12)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityRepresentation { Toggle(item.label, isOn: selected) }
            if on, let raw = gym.inventory(for: item) {
                let range = item == .barbell ? gym.barbellRange : raw
                Rule()
                Button {
                    naming = false
                    editing = item
                } label: {
                    HStack(spacing: 4) {
                        Text(item == .dumbbells && gym.singleDumbbell == true
                             ? "1 · \(range.shortSummary(in: gym.unit))"
                             : range.shortSummary(in: gym.unit))
                            .font(.footnote.weight(.semibold)).monospacedDigit()
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.right").font(.caption2.bold())
                    }
                    .foregroundStyle(Brand.accent)
                    .padding(.horizontal, 12)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .accessibilityLabel("Edit weights for \(item.label)")
                .accessibilityValue(range.shortSummary(in: gym.unit))
                .accessibilityIdentifier("inventory.\(item.rawValue)")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(on ? Brand.accent.opacity(0.085) : Brand.surface, in: Plate())
        .overlay { Plate().stroke(on ? Brand.accent.opacity(0.65) : Brand.separator, lineWidth: 1).allowsHitTesting(false) }
        .sensoryFeedback(.selection, trigger: on)
    }
}

extension LoadRange {
    func shortSummary(in unit: WeightUnit) -> String {
        let upper = load(at: lastIndex)
        let label = lastIndex == 0 ? minimum.loadLabel : "\(minimum.loadLabel)–\(upper.loadLabel)"
        return "\(label) \(unit.rawValue)"
    }

    func summary(in unit: WeightUnit) -> String {
        if let available {
            return available.map(\.loadLabel).joined(separator: " · ") + " " + unit.rawValue
        }
        return "\(shortSummary(in: unit)) in \(increment.loadLabel) \(unit.rawValue) steps"
    }
}

struct PlateInventoryPrompt: View {
    let gym: Gym
    let edit: () -> Void

    var body: some View {
        Button(action: edit) {
            HStack(spacing: 10) {
                Image(systemName: "circle.circle")
                VStack(alignment: .leading, spacing: 3) {
                    Text(gym.barPlates == nil ? "Which plates do you have?" : "Barbell plates")
                        .font(.subheadline.weight(.semibold))
                    Text(gym.effectiveBarPlates.map(\.loadLabel).joined(separator: " · ") + " " + gym.unit.rawValue)
                        .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 2)
                Image(systemName: "chevron.right").font(.caption.bold())
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .accessibilityIdentifier("configurePlates")
    }
}
