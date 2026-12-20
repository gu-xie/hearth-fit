import SwiftUI

struct SetupChoice: View {
    let title: String
    let detail: String
    let symbol: String
    let selected: Bool
    let action: () -> Void
    @Environment(\.dynamicTypeSize) private var type

    var body: some View {
        Button(action: action) {
            HStack(spacing: 13) {
                if !type.isAccessibilitySize {
                    Image(systemName: symbol)
                        .font(.title3.weight(.medium)).frame(width: 28)
                        .foregroundStyle(selected ? Brand.accent : Brand.secondary)
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(.body.weight(.semibold))
                    Text(detail).font(.footnote).foregroundStyle(Brand.secondary)
                }.fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.title3).foregroundStyle(selected ? Brand.accent : Brand.control)
                    .accessibilityHidden(true)
            }
            .multilineTextAlignment(.leading)
            .padding(13)
            .frame(maxWidth: .infinity, minHeight: 60)
            .background(selected ? Brand.accent.opacity(0.09) : Brand.surface, in: Plate(cut: 10))
            .overlay(Plate(cut: 10).stroke(selected ? Brand.accent : Brand.separator, lineWidth: 1))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct TrainingGoals: View {
    @Binding var goal: TrainingGoal

    var body: some View {
        VStack(spacing: 9) {
            choice(.balanced, "Balanced", "Mix strength and muscle work.", "scale.3d")
            choice(.strength, "Build strength", "Lift heavier for fewer reps.", "dumbbell.fill")
            choice(.hypertrophy, "Build muscle", "Add reps before adding weight.", "chart.line.uptrend.xyaxis")
        }
    }

    private func choice(_ value: TrainingGoal, _ title: String, _ detail: String, _ symbol: String) -> some View {
        SetupChoice(title: title, detail: detail, symbol: symbol, selected: goal == value) {
            goal = value
        }.accessibilityIdentifier("setup.goal.\(value.rawValue)")
    }
}

struct ScheduleChoices: View {
    @Binding var setup: TrainingSetup
    let next: Split
    @Environment(\.dynamicTypeSize) private var type

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionHeading("How many days a week?")
            LazyVGrid(columns: [GridItem(.adaptive(minimum: type.isAccessibilitySize ? 60 : 44), spacing: 5)], spacing: 6) {
                ForEach(TrainingSetup.dayOptions, id: \.self) { count in
                    let selected = count == setup.days
                    Button {
                        setup.days = count
                    } label: {
                        Text("\(count)").font(.headline.monospacedDigit())
                            .foregroundStyle(selected ? Brand.onAccent : Brand.text)
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .background(selected ? Brand.accent : Brand.surface, in: Plate())
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(count) \(count == 1 ? "day" : "days") per week")
                    .accessibilityIdentifier("setup.days.\(count)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .sensoryFeedback(.selection, trigger: setup.days)
            HStack(alignment: .top, spacing: 12) {
                SplitMark(method: setup.method).padding(.top, 2)
                VStack(alignment: .leading, spacing: 4) {
                    Text(setup.method.rawValue).font(.headline).accessibilityIdentifier("setup.split")
                    Text(scheduleExplanation).font(.footnote).foregroundStyle(Brand.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }.panel()
            ViewThatFits(in: .horizontal) {
                HStack {
                    timeTitle.fixedSize()
                    Spacer()
                    timePicker.fixedSize()
                }
                VStack(alignment: .leading) {
                    timeTitle
                    timePicker
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var timeTitle: some View { Text("Time per workout").font(.subheadline.weight(.semibold)) }

    private var timePicker: some View {
        Menu {
            ForEach([20, 30, 45, 60], id: \.self) { minutes in
                Button("\(minutes) min") { setup.minutes = minutes }
            }
        } label: {
            HStack(spacing: 8) {
                Image(systemName: "clock").accessibilityHidden(true)
                Text("\(setup.minutes) min")
                Image(systemName: "chevron.down").font(.caption.bold()).accessibilityHidden(true)
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(Brand.accent)
            .padding(.horizontal, 12).frame(minHeight: 44)
            .background(Brand.surface, in: Plate())
            .contentShape(Rectangle())
        }.accessibilityIdentifier("setup.duration")
            .accessibilityLabel("Time per workout")
            .accessibilityValue("\(setup.minutes) minutes")
    }

    private var scheduleExplanation: String {
        if setup.days == 1 { return "Train push, pull and legs in one session." }
        if setup.days == 2 { return "Alternate upper and lower body. \(next.shortTitle) is next." }
        return "Start with \(next.shortTitle.lowercased()) and rotate through all three days. Pick up where you left off each week."
    }
}

struct BenchmarkInput: Identifiable {
    var id: Exercise { lift }
    let lift: Exercise
    var weight: String
    var reps: String
    var unit: WeightUnit

    init(lift: Exercise, reference: StrengthReference?, unit: WeightUnit) {
        self.lift = lift
        weight = reference?.load.loadLabel ?? ""
        reps = reference.map { String($0.reps) } ?? ""
        self.unit = reference?.unit ?? unit
    }

    var isEmpty: Bool { weight.isEmpty && reps.isEmpty }

    var reference: StrengthReference? {
        guard let load = weight.number, reps.allSatisfy(\.isNumber), let count = Int(reps) else { return nil }
        let reference = StrengthReference(load: load, unit: unit, reps: count)
        return reference.isValid ? reference : nil
    }

    var invalid: Bool { !isEmpty && reference == nil }

    var issue: String {
        if weight.isEmpty { return "Add the weight or clear this set." }
        if reps.isEmpty { return "Add the reps or clear this set." }
        if let count = Int(reps), (1...999).contains(count) {
            return "Enter 0.25 to 2,000 with up to two decimal places."
        }
        return "Enter a whole number of reps from 1 to 999."
    }
}

struct BenchmarkFields: View {
    @Binding var sets: [BenchmarkInput]
    let showEstimate: Bool
    @Environment(\.dynamicTypeSize) private var type
    @FocusState.Binding var focus: Field?

    enum Field: Hashable {
        case weight(Exercise), reps(Exercise)

        var label: String {
            switch self {
            case .weight(let lift): "\(lift.title) weight"
            case .reps(let lift): "\(lift.title) reps"
            }
        }

        var next: Self? {
            switch self {
            case .weight(let lift):
                return .reps(lift)
            case .reps(let lift):
                let lifts = TrainingSetup.benchmarks
                guard let index = lifts.firstIndex(of: lift), index + 1 < lifts.count else { return nil }
                return .weight(lifts[index + 1])
            }
        }
    }

    var body: some View {
        Text("Enter a recent comfortable set, including the bar. Leave any lift you haven’t tried blank. No max test needed.")
            .font(.subheadline).foregroundStyle(Brand.secondary).fixedSize(horizontal: false, vertical: true)
        ForEach($sets) { $set in
            VStack(alignment: .leading, spacing: 7) {
                HStack {
                    SectionHeading(set.lift.title)
                    Spacer()
                    if !set.isEmpty {
                        Button {
                            set.weight = ""
                            set.reps = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .frame(width: 44, height: 44)
                        }
                        .accessibilityLabel("Clear \(set.lift.title)")
                        .accessibilityIdentifier("setup.clear.\(set.lift.rawValue)")
                    }
                }.frame(minHeight: 44)
                let layout = type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
                    : AnyLayout(HStackLayout(spacing: 9))
                layout {
                    HStack(spacing: 2) {
                        TextField("Weight", text: $set.weight, prompt: Text("Weight").foregroundStyle(Brand.secondary))
                            .numberInput().focused($focus, equals: .weight(set.lift))
                            .accessibilityLabel("\(set.lift.title) weight in \(set.unit.rawValue)")
                            .accessibilityIdentifier("setup.weight.\(set.lift.rawValue)")
                        Menu {
                            ForEach(WeightUnit.allCases, id: \.self) { unit in
                                Button(unit.rawValue) { set.unit = unit }
                            }
                        } label: {
                            HStack(spacing: 5) {
                                Text(set.unit.rawValue)
                                Image(systemName: "chevron.down").font(.caption.bold())
                            }.frame(minWidth: 44, minHeight: 44)
                        }
                        .accessibilityLabel("\(set.lift.title) units")
                        .accessibilityValue(set.unit.rawValue)
                        .accessibilityIdentifier("setup.unit.\(set.lift.rawValue)")
                    }
                    .padding(.horizontal, 12).frame(minHeight: 48)
                    .background(Brand.raised, in: Plate())
                    if !type.isAccessibilitySize { Text("×").foregroundStyle(Brand.secondary).accessibilityHidden(true) }
                    TextField("Reps", text: $set.reps, prompt: Text("Reps").foregroundStyle(Brand.secondary))
                        .numberInput(fractional: false).focused($focus, equals: .reps(set.lift))
                        .accessibilityLabel("\(set.lift.title) reps")
                        .accessibilityIdentifier("setup.reps.\(set.lift.rawValue)")
                        .padding(.horizontal, 12)
                        .frame(maxWidth: type.isAccessibilitySize ? .infinity : 92, minHeight: 48)
                        .background(Brand.raised, in: Plate())
                }
                .monospacedDigit()
                if set.invalid {
                    Text(set.issue)
                        .font(.footnote).foregroundStyle(Brand.caution)
                } else if let reference = set.reference, showEstimate && reference.reps <= 12 {
                    let estimate = StrengthAnalytics.estimatedOneRM(load: reference.load, reps: reference.reps)
                    Text("Estimated 1-rep max · \(estimate.loadLabel) \(reference.unit.rawValue)")
                        .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                        .accessibilityIdentifier("setup.estimate.\(set.lift.rawValue)")
                }
            }
            .panel(padding: 13)
        }
        Text("These sets help estimate other weights. Your logged workouts take priority. You can edit familiar sets in Strength profile.")
            .font(.footnote).foregroundStyle(Brand.secondary).fixedSize(horizontal: false, vertical: true)
    }
}

extension WeightSuggestion {
    var setupSource: String {
        switch basis {
        case .history: "From your logged sets"
        case .reference: "From your familiar set"
        case .related(let lift, _): "Estimated from \(lift.title.lowercased())"
        case .profile: "Estimated from your strength profile"
        case .starter: "Starter estimate"
        }
    }
}

extension PlannedLift {
    func trainingSummary(unit: WeightUnit) -> String {
        let working = sets.filter { !$0.isWarmup }
        let reps = working.map(\.reps)
        let pattern = Set(reps).count == 1
            ? "\(reps.count) × \(reps.first ?? 0)"
            : reps.map(String.init).joined(separator: ", ") + " reps"
        guard let weight = working.map(\.load).max(), weight > 0 else {
            return pattern + " · " + exercise.equipmentLabel
        }
        let prefix = working.allSatisfy { $0.load == weight } ? "" : "Up to "
        return "\(pattern) · \(prefix)\(exercise.loadDisplay(weight, unit: unit))\(exercise.perHand ? " each" : "")"
    }
}
