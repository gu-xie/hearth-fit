import SwiftUI

struct InventoryEditor: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    let item: Equipment
    let gym: Gym
    let apply: (Gym) -> Void
    private var unit: WeightUnit { gym.unit }
    @State private var single: Bool
    @State private var exact: Bool
    @State private var minimum: String
    @State private var step: String
    @State private var maximum: String
    @State private var values: [Double]
    @State private var selectedPlates: Set<Double>
    @State private var limitPairs: Bool
    @State private var pairs: [Double: Int]
    @State private var usePlateIncrements: Bool
    @State private var customPlate = ""
    @State private var addition = ""
    @FocusState private var adding: Bool

    init?(item: Equipment, gym: Gym, apply: @escaping (Gym) -> Void) {
        guard let range = gym.inventory(for: item) else { return nil }
        self.item = item
        self.gym = gym
        self.apply = apply
        let unit = gym.unit
        _single = State(initialValue: gym.singleDumbbell == true)
        _exact = State(initialValue: range.available != nil)
        _minimum = State(initialValue: range.minimum.loadLabel)
        _maximum = State(initialValue: range.maximum.loadLabel)
        _step = State(initialValue: (range.available == nil ? range.increment : (unit == .lb ? 5.0 : 2.5)).loadLabel)
        _values = State(initialValue: range.available ?? [])
        _selectedPlates = State(initialValue: Set(gym.effectiveBarPlates))
        _limitPairs = State(initialValue: gym.barPlatePairs != nil)
        _pairs = State(initialValue: gym.barPlatePairs ?? [:])
        _usePlateIncrements = State(initialValue: gym.usePlateIncrements ?? (gym.bar == Gym.defaultBar(unit)))
    }

    private var plateSizes: [Double]? {
        var sizes = selectedPlates
        if !customPlate.isEmpty {
            guard let value = customPlate.number else { return nil }
            sizes.insert(value)
        }
        return Gym.normalizeBarPlates(Array(sizes))
    }

    private var updatedGym: Gym? {
        guard let result else { return nil }
        var updated = gym
        updated.setInventory(result, for: item)
        if item == .dumbbells { updated.singleDumbbell = single }
        if item == .barbell {
            guard let plateSizes else { return nil }
            updated.barPlates = plateSizes
            updated.barPlatePairs = limitPairs
                ? Dictionary(uniqueKeysWithValues: plateSizes.map { ($0, pairs[$0] ?? 1) }) : nil
            updated.usePlateIncrements = !exact && usePlateIncrements
        }
        return updated
    }

    private var pendingEntry: String {
        addition.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var result: LoadRange? {
        if exact {
            if !pendingEntry.isEmpty {
                guard let value = pendingEntry.number else { return nil }
                return LoadRange.exact(values + [value])
            }
            return LoadRange.exact(values)
        }
        let increment = item == .barbell && usePlateIncrements ? Gym.defaultBar(unit).increment : step.number
        guard let minimum = minimum.number, let maximum = maximum.number, let step = increment else { return nil }
        let range = LoadRange(minimum: minimum, increment: step, maximum: maximum)
        return range.isValid ? range : nil
    }

    private var explanation: String {
        switch item {
        case .barbell: exact
            ? "Include the empty bar first. Only totals you can load with these plates will be offered."
            : "Maximum includes the bar and both sides. Only totals you can load will be offered."
        case .dumbbells: single
            ? "Only exercises you can do with one dumbbell will appear. Enter its weight or adjustable settings."
            : "Enter the weight of one dumbbell at each size you own."
        case .kettlebell: "Enter each kettlebell size you own. One size is fine."
        default: "Enter the numbers on this station’s weight stack."
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                if item == .barbell { plateInventory }
                if item == .dumbbells {
                    Section("How many?") {
                        Picker("Dumbbells", selection: $single) {
                            Text("A pair").tag(false)
                            Text("Just one").tag(true)
                        }.pickerStyle(.segmented)
                    }
                }
                Section {
                    if item == .barbell {
                        Toggle("Use plate increments", isOn: $usePlateIncrements)
                            .accessibilityIdentifier("usePlateIncrements")
                            .onChange(of: usePlateIncrements) { if usePlateIncrements { exact = false } }
                    }
                    if item != .barbell || !usePlateIncrements {
                        Picker("Available weights", selection: $exact) {
                            Text("Even steps").tag(false)
                            Text("Exact weights").tag(true)
                        }
                        .pickerStyle(.segmented)
                    }
                    if exact {
                        exactEditor
                    } else {
                        field(item == .barbell ? "Empty bar" : "Lightest", text: $minimum)
                        if item != .barbell || !usePlateIncrements {
                            field(item == .barbell ? "Total increment" : "Increment", text: $step)
                        }
                        field("Maximum", text: $maximum)
                    }
                } header: {
                    Text("Weights in \(unit.rawValue)")
                } footer: {
                    Text(explanation)
                }
                if let updatedGym, let result {
                    let available = item == .barbell ? updatedGym.barbellRange : result
                    Section {
                        LabeledContent("Available weights", value: "\(available.lastIndex + 1)")
                            .accessibilityIdentifier("inventoryCount")
                        if item == .barbell {
                            let examples = (0...min(4, available.lastIndex)).map { available.load(at: $0).loadLabel }
                            Text(examples.joined(separator: " · ") + (available.lastIndex > 4 ? " … " : " ") + unit.rawValue)
                                .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                                .accessibilityIdentifier("platePreview")
                        } else if !exact {
                            Text(available.summary(in: unit)).font(.footnote).foregroundStyle(Brand.secondary)
                        }
                    }
                } else if item == .barbell && plateSizes == nil {
                    Text("Enter a plate from 0.25 to 100 with up to two decimal places.")
                        .foregroundStyle(Brand.danger).font(.footnote)
                } else {
                    Text(exact ? "Add at least one weight from 0.25 to 2,000 with up to two decimal places."
                         : "Use 0.25 to 2,000 with up to two decimal places. Check the lightest weight and maximum.")
                        .foregroundStyle(Brand.danger).font(.footnote)
                }
            }
            .formSurface()
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(item.label)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") {
                        if let updatedGym { apply(updatedGym) }
                    }
                    .disabled(updatedGym == nil)
                    .accessibilityIdentifier("applyInventory")
                }
            }
        }
    }

    @ViewBuilder private var exactEditor: some View {
        HStack {
            TextField("Weight", text: $addition)
                .numberInput()
                .focused($adding)
                .accessibilityIdentifier("inventoryWeight")
                .onSubmit(add)
            Text(unit.rawValue).foregroundStyle(Brand.secondary)
            Button("Add", systemImage: "plus.circle", action: add)
                .buttonStyle(.borderless)
                .disabled(pendingEntry.isEmpty || result == nil)
                .accessibilityIdentifier("addInventoryWeight")
        }
        if !values.isEmpty {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: type.isAccessibilitySize ? 146 : 78))], alignment: .leading) {
                ForEach(values, id: \.self) { value in
                    Button { values.removeAll { $0 == value } } label: {
                        HStack(spacing: 6) {
                            Text(value.loadLabel).monospacedDigit()
                            Image(systemName: "xmark").font(.caption2.bold())
                        }
                        .font(.subheadline.weight(.medium)).foregroundStyle(Brand.text)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(Brand.accent.opacity(0.11), in: Plate())
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Remove \(value.loadLabel) \(unit.rawValue)")
                }
            }
            Button("Clear list", role: .destructive) { values = []; addition = "" }.font(.footnote)
        }
    }

    private var plateInventory: some View {
        Section {
            plateSelector
            HStack {
                TextField("Other plate", text: $customPlate)
                    .numberInput()
                    .accessibilityIdentifier("customPlate")
                Text(unit.rawValue).foregroundStyle(Brand.secondary)
                Button("Add", systemImage: "plus.circle") {
                    guard let plateSizes else { return }
                    selectedPlates = Set(plateSizes)
                    customPlate = ""
                }
                .buttonStyle(.borderless)
                .disabled(customPlate.isEmpty || plateSizes == nil)
                .accessibilityIdentifier("addPlate")
            }
            Toggle("Set pair counts", isOn: $limitPairs)
                .accessibilityIdentifier("limitPlatePairs")
            if limitPairs {
                ForEach(selectedPlates.sorted(by: >), id: \.self) { size in
                    Stepper(value: Binding(
                        get: { pairs[size] ?? 1 },
                        set: { pairs[size] = $0 }
                    ), in: 1...99) {
                        let count = pairs[size] ?? 1
                        Text("\(size.loadLabel) \(unit.rawValue) · \(count) \(count == 1 ? "pair" : "pairs")")
                            .monospacedDigit()
                    }
                    .accessibilityIdentifier("platePairs.\(size.loadLabel)")
                }
            }
        } header: {
            Text("Which plates are available in \(unit.rawValue)?")
        } footer: {
            Text(limitPairs ? "One pair means one plate on each side of the bar."
                 : "Select each size you have. Set pair counts if you have a limited number of plates.")
        }
    }

    private var plateSelector: some View {
        let options = selectedPlates.union(Gym.selectableBarPlates(unit)).union(gym.effectiveBarPlates).sorted(by: >)
        return LazyVGrid(
            columns: [GridItem(.adaptive(minimum: type.isAccessibilitySize ? 130 : 72), spacing: 8)],
            alignment: .leading,
            spacing: 8
        ) {
            ForEach(options, id: \.self) { plate in
                let isSelected = selectedPlates.contains(plate)
                Button {
                    togglePlate(plate)
                } label: {
                    HStack(spacing: 4) {
                        Text(plate.loadLabel)
                            .monospacedDigit()
                        if isSelected {
                            Image(systemName: "checkmark")
                                .font(.caption2.bold())
                        }
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(isSelected ? Brand.onAccent : Brand.text)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background(isSelected ? Brand.accent : Brand.raised, in: Plate(cut: 6))
                    .overlay {
                        Plate(cut: 6)
                            .stroke(isSelected ? Brand.accent : Brand.separator, lineWidth: 0.8)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("\(plate.loadLabel) \(unit.rawValue) plate")
                .accessibilityValue(isSelected ? "Selected" : "Not selected")
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .accessibilityIdentifier("barPlate.\(plate.loadLabel)")
            }
        }
        .padding(.vertical, 2)
    }

    private func togglePlate(_ plate: Double) {
        if selectedPlates.contains(plate) {
            guard selectedPlates.count > 1 else { return }
            selectedPlates.remove(plate)
        } else {
            selectedPlates.insert(plate)
        }
    }

    private func add() {
        guard !pendingEntry.isEmpty, let all = result?.available else { return }
        values = all
        addition = ""
        adding = true
    }

    private func field(_ name: String, text: Binding<String>) -> some View {
        LabeledContent(name) {
            TextField(name, text: text).multilineTextAlignment(.trailing).numberInput()
        }
    }
}
