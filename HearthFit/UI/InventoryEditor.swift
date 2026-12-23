import SwiftUI

struct InventoryEditor: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    let item: Equipment
    let unit: WeightUnit
    let apply: (LoadRange, Bool, [Double]?) -> Void
    @State private var single: Bool
    @State private var exact: Bool
    @State private var minimum: String
    @State private var step: String
    @State private var maximum: String
    @State private var values: [Double]
    @State private var selectedPlates: Set<Double>
    @State private var addition = ""
    @FocusState private var adding: Bool

    init(
        item: Equipment,
        range: LoadRange,
        unit: WeightUnit,
        single: Bool,
        barPlates: [Double]? = nil,
        apply: @escaping (LoadRange, Bool, [Double]?) -> Void
    ) {
        self.item = item
        self.unit = unit
        self.apply = apply
        _single = State(initialValue: single)
        _exact = State(initialValue: range.available != nil)
        _minimum = State(initialValue: range.minimum.loadLabel)
        _maximum = State(initialValue: range.maximum.loadLabel)
        _step = State(initialValue: (range.available == nil ? range.increment : (unit == .lb ? 5.0 : 2.5)).loadLabel)
        _values = State(initialValue: range.available ?? [])
        let initialPlates = (barPlates?.isEmpty == false ? barPlates : nil) ?? Gym.defaultBarPlates(unit)
        _selectedPlates = State(initialValue: Set(initialPlates))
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
        guard let minimum = minimum.number, let maximum = maximum.number, let step = step.number else { return nil }
        let range = LoadRange(minimum: minimum, increment: step, maximum: maximum)
        return range.isValid ? range : nil
    }

    private var explanation: String {
        switch item {
        case .barbell: "Include the empty bar as the lightest weight. Enter the total with both sides loaded."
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
                if item == .dumbbells {
                    Section("How many?") {
                        Picker("Dumbbells", selection: $single) {
                            Text("A pair").tag(false)
                            Text("Just one").tag(true)
                        }.pickerStyle(.segmented)
                    }
                }
                Section {
                    Picker("Available weights", selection: $exact) {
                        Text("Even steps").tag(false)
                        Text("Exact weights").tag(true)
                    }
                    .pickerStyle(.segmented)
                    if exact {
                        exactEditor
                    } else {
                        field(item == .barbell ? "Empty bar" : "Lightest", text: $minimum)
                        field(item == .barbell ? "Total increment" : "Increment", text: $step)
                        field("Maximum", text: $maximum)
                    }
                } header: {
                    Text("Weights in \(unit.rawValue)")
                } footer: {
                    Text(explanation)
                }
                if item == .barbell {
                    Section {
                        plateSelector
                    } header: {
                        Text("Plates per side")
                    } footer: {
                        Text("Warm-ups and ramp sets use these plates to pick practical jumps between sets.")
                    }
                }
                if let result {
                    Section {
                        LabeledContent("Available weights", value: "\(result.lastIndex + 1)")
                        if !exact {
                            Text(result.summary(in: unit)).font(.footnote).foregroundStyle(Brand.secondary)
                        }
                    }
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
                        guard let result else { return }
                        let normalizedPlates = item == .barbell
                            ? Gym.normalizeBarPlates(Array(selectedPlates))
                            : nil
                        apply(result, single, normalizedPlates)
                        dismiss()
                    }
                    .disabled(result == nil || (item == .barbell && selectedPlates.isEmpty))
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

    private var plateSelector: some View {
        let options = Gym.selectableBarPlates(unit)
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
