import SwiftUI

struct WelcomeView: View {
    private enum Step: Int, CaseIterable {
        case profile, training, gym, strength, plan

        var title: String {
            switch self {
            case .profile: "Your training profile"
            case .training: "How do you want to train?"
            case .gym: "Where are you lifting?"
            case .strength: "What have you lifted?"
            case .plan: "Your first workout"
            }
        }
    }

    @Environment(WorkoutStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.verticalSizeClass) private var height
    @State private var step: Step = .profile
    @State private var setup: TrainingSetup
    @State private var gyms: [Gym]
    @State private var sets: [BenchmarkInput]
    @State private var editingGym: Gym?
    @State private var editingPlates = false
    @State private var preview: MovementRoutine?
    @State private var assembled = false
    @AccessibilityFocusState private var headingFocused: Bool
    @FocusState private var input: BenchmarkFields.Field?
    @FocusState private var naming: Bool

    private let onFinished: () -> Void

    init(log: TrainingLog, onFinished: @escaping () -> Void = {}) {
        self.onFinished = onFinished
        let draft = TrainingSetup(log: log)
        _setup = State(initialValue: draft)
        _gyms = State(initialValue: log.gyms)
        _sets = State(initialValue: TrainingSetup.benchmarks.map {
            BenchmarkInput(lift: $0, reference: draft.profile?.references[$0], unit: draft.gym.unit)
        })
    }

    var body: some View {
        personalizedSetup
            .pageSurface()
            .sheet(item: $editingGym) { gym in
                GymEditorSheet(gym: gym, onUse: stageGym)
            }
            .sheet(isPresented: $editingPlates) {
                InventoryEditor(item: .barbell, gym: setup.gym) { updated in
                    stageGym(updated)
                    editingPlates = false
                }
            }
            .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
            .onChange(of: step) { headingFocused = true }
    }

    private var personalizedSetup: some View {
        VStack(spacing: 0) {
            if (input == nil && !naming) || height != .compact { progress }
            TrainingPage(spacing: step == .profile ? 12 : 18) { columns in
                Text(heading)
                    .font(.title.bold()).tracking(-0.7)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityFocused($headingFocused)
                switch step {
                case .profile:
                    columns {
                        identity
                        experience
                    }
                case .training:
                    columns {
                        VStack(alignment: .leading, spacing: 10) {
                            SectionHeading("Training goal")
                            TrainingGoals(goal: $setup.goal)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        ScheduleChoices(setup: $setup, next: store.nextDay(for: setup.method))
                    }
                case .gym:
                    columns {
                        gymChoices
                        equipment
                    }
                case .strength:
                    BenchmarkFields(sets: $sets, showEstimate: setup.profile?.age != .under18, focus: $input)
                case .plan:
                    if let plan = store.setupPlan(for: setup) {
                        columns {
                            VStack(alignment: .leading, spacing: 12) {
                                planSummary(plan)
                                SetupHealthCheck(method: setup.method)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            planLifts(plan)
                        }
                    }
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .id(step)
            if let input, step == .strength {
                keyboardBar(input)
            } else {
                footer
            }
        }
    }

    private var heading: String {
        guard step == .plan else { return step.title }
        if let name = setup.details.normalized.preferredName { return "Your plan, \(name)" }
        return store.log.history.isEmpty && store.rotation(for: setup.method) == nil
            ? step.title : "Your next workout"
    }

    private var identity: some View {
        VStack(alignment: .leading, spacing: 10) {
            if type <= .xxLarge && !naming {
                SteelBar(draftingLines: true, assembly: assembled || reduced ? 1 : 0)
                    .frame(height: 50).clipped()
                    .animation(reduced ? nil : .spring(duration: 0.65), value: assembled)
                    .onAppear { assembled = true }
            }
            SectionHeading("Preferred name (optional)")
            PreferredNameField(name: $setup.details.preferredName)
                .focused($naming)
                .onSubmit { naming = false }
                .padding(.horizontal, 14).frame(minHeight: 50)
                .background(Brand.surface, in: Plate(cut: 10))
                .overlay(Plate(cut: 10).stroke(naming ? Brand.accent : Brand.separator))
            Text("Your name appears on Today. Your profile is saved here and in any JSON backup you export.")
                .font(.footnote).foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var experience: some View {
        VStack(alignment: .leading, spacing: 9) {
            SectionHeading("How familiar are you with lifting?")
            level(.new, "I’m learning the movements.", "figure.walk")
            level(.regular, "I lift consistently and know the basics.", "calendar")
            level(.experienced, "I’m comfortable planning my own lifts.", "dumbbell")
            VStack(alignment: .leading, spacing: 6) {
                ProfileContextChoices(profile: $setup.details, sideBySide: type <= .xxLarge)
                Text(setup.details.age == .under18
                     ? "Enter familiar weights. Estimates are for adults. Sex selects the figure in Muscles. Skip shows a neutral figure."
                     : "These optional details help estimate starting weights. Sex also selects the figure in Muscles. Skip shows a neutral figure.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("setup.profileGuidance")
            }.panel(padding: 12)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func level(_ item: StrengthProfile.Experience, _ detail: String, _ symbol: String) -> some View {
        SetupChoice(title: item.rawValue, detail: detail, symbol: symbol,
                    selected: setup.details.experience == item) {
            naming = false
            setup.details.experience = item
        }
        .accessibilityIdentifier("setup.experience.\(item.rawValue)")
    }

    private func keyboardBar(_ field: BenchmarkFields.Field) -> some View {
        HStack(spacing: 8) {
            if !type.isAccessibilitySize {
                Text(field.label)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.secondary)
            }
            Spacer(minLength: 0)
            if let next = field.next {
                Button {
                    input = next
                } label: {
                    Label("Next", systemImage: "chevron.down")
                        .frame(minWidth: 52, minHeight: 44)
                }
                .accessibilityHint(next.label)
                .accessibilityIdentifier("setup.nextField")
            }
            Button("Done") { input = nil }
                .fontWeight(.semibold)
                .frame(minWidth: 52, minHeight: 44)
                .accessibilityIdentifier("setup.doneTyping")
        }
        .font(.subheadline)
        .padding(.horizontal, 18)
        .frame(maxWidth: 640)
        .background(Brand.surface)
    }

    // Always walk through all five steps, including optional strength benchmarks
    // for every gym (including Bodyweight), before preview and confirmation.
    private var steps: [Step] { Step.allCases }

    private var nextStep: Step? { steps.first { $0.rawValue > step.rawValue } }

    private var actionTitle: String {
        switch nextStep {
        case .plan: "See my plan"
        case nil: "Finish setup"
        default: "Continue"
        }
    }

    private var progress: some View {
        let route = steps
        let current = route.prefix { $0.rawValue <= step.rawValue }.count
        return VStack(spacing: 6) {
            HStack {
                HearthSignature(scale: 0.80)
                Spacer()
                Text("Step \(current) of \(route.count)")
                    .font(.caption.monospacedDigit().weight(.semibold))
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(minHeight: 42)
            HStack(spacing: 5) {
                ForEach(route, id: \.self) { item in
                    Plate(cut: 2).fill(item.rawValue <= step.rawValue ? Brand.accent : Brand.separator)
                        .frame(height: 4)
                }
            }.accessibilityHidden(true)
        }
        .padding(.horizontal, 18).padding(.bottom, 14)
        .frame(maxWidth: 900)
    }

    private var footer: some View {
        VStack(spacing: 8) {
            Rule()
            HStack(spacing: 12) {
                if step != .profile {
                    Button {
                        if let previous = steps.last(where: { $0.rawValue < step.rawValue }) {
                            step = previous
                        }
                    } label: {
                        Label("Back", systemImage: "chevron.left")
                            .labelStyle(.iconOnly).frame(width: 46, height: 46)
                            .background(Brand.surface, in: Plate(cut: 9))
                    }
                    .accessibilityIdentifier("setup.back")
                }
                Button(action: advance) {
                    HStack(spacing: 10) {
                        Text(actionTitle)
                            .font(.title3.bold())
                            .fixedSize(horizontal: false, vertical: true)
                        if !type.isAccessibilitySize { Image(systemName: "arrow.right") }
                    }.frame(maxWidth: .infinity, minHeight: 50)
                }
                .buttonStyle(MainActionStyle())
                .disabled(step == .strength && sets.contains(where: \.invalid))
                .accessibilityLabel(actionTitle)
                .accessibilityIdentifier("setup.next")
            }
        }
        .padding(.horizontal, 18).padding(.bottom, 6)
        .frame(maxWidth: 640)
    }

    private func advance() {
        if step == .profile {
            naming = false
            setup.details = setup.details.normalized
        }
        if step == .strength {
            guard !sets.contains(where: \.invalid) else { return }
            var profile = setup.profile ?? StrengthProfile()
            for set in sets { profile.references[set.lift] = set.reference }
            setup.profile = profile == StrengthProfile() ? nil : profile
        }
        if let nextStep {
            step = nextStep
        } else {
            if store.finishSetup(setup) { onFinished() }
        }
    }

    private func selectGym(_ gym: Gym) {
        setup.gym = gym
        for index in sets.indices where sets[index].isEmpty {
            sets[index].unit = gym.unit
        }
    }

    // Compare edited presets without losing a draft. Finishing setup commits
    // only the chosen gym, so trying a change never overwrites another profile.
    private func stageGym(_ gym: Gym) {
        if let index = gyms.firstIndex(where: { $0.id == gym.id }) {
            gyms[index] = gym
        } else {
            gyms.append(gym)
        }
        selectGym(gym)
    }

    private var gymChoices: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Choose a gym and customize its equipment and weights. Only the selected gym changes when you finish setup.")
                .font(.subheadline).foregroundStyle(Brand.secondary)
            ForEach(gyms) { gym in
                SetupChoice(
                    title: gym.name, detail: gym.equipmentSummary,
                    symbol: gym.equipment.isEmpty ? "figure.strengthtraining.functional" : "dumbbell",
                    selected: setup.gym.id == gym.id
                ) { selectGym(gym) }
                .accessibilityIdentifier("setup.\(gym.name)")
            }
            Button {
                var name = "My gym"
                var number = 2
                while gyms.contains(where: { $0.name == name }) {
                    name = "My gym \(number)"
                    number += 1
                }
                editingGym = Gym(name: name, equipment: [], unit: setup.gym.unit)
            } label: {
                Label("Choose my equipment", systemImage: "plus.circle")
                    .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
            }.accessibilityIdentifier("setup.custom")
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private var equipment: some View {
        let gym = setup.gym
        let available = Exercise.allCases.filter { gym.supports($0) && store.log.preferences[$0] != .excluded }
        return VStack(alignment: .leading, spacing: 9) {
            if gym.equipment.contains(.barbell) {
                PlateInventoryPrompt(gym: gym) { editingPlates = true }
                Rule()
            }
            IndexLabel("Available at \(gym.name)")
            Text("\(available.count) exercises · \(gym.unit.rawValue)")
                .font(.title3.bold()).monospacedDigit()
                .accessibilityIdentifier("setup.available")
            Text(gym.equipment.isEmpty ? "Bodyweight only" :
                 Equipment.allCases.filter(gym.equipment.contains).map { item in
                     item == .dumbbells && gym.singleDumbbell == true ? "One dumbbell" : item.label
                 }.joined(separator: " · "))
                .font(.footnote).foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
            Button { editingGym = gym } label: {
                Label("Customize equipment", systemImage: "slider.horizontal.3")
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                    .contentShape(Rectangle())
            }.accessibilityIdentifier("setup.editGym")
        }.panel(padding: 15)
    }

    private func planSummary(_ plan: SetupPlan) -> some View {
        VStack(alignment: .leading, spacing: 13) {
            HStack {
                SplitMark(method: setup.method)
                Text(setup.method.rawValue).font(.headline)
            }
            if let rotation = store.rotation(for: setup.method) {
                Label(rotation.reason, systemImage: "book.closed")
                    .font(.subheadline.weight(.medium))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("setup.rotation")
            }
            Text("\(setup.goal.label) · \(setup.days) \(setup.days == 1 ? "day" : "days") a week · \(setup.details.experience.rawValue)")
                .foregroundStyle(Brand.secondary).font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("setup.experienceSummary")
            Text("\(plan.gym.name) · \(plan.minutes) min · \(plan.rows.count) \(plan.rows.count == 1 ? "lift" : "lifts")")
                .font(.subheadline.weight(.semibold))
            if plan.rows.contains(where: { plan.gym.range(for: $0.id) != nil }) {
                Toggle("Start with shown weights", isOn: $setup.startWithSuggestions)
                    .font(.subheadline.weight(.semibold))
                    .accessibilityIdentifier("setup.quickStart")
                Text(weightGuidance(for: plan))
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("setup.weightGuidance")
            } else if !plan.rows.isEmpty {
                Text("No weights to enter. On Today, tap Guide to see the lifts or Start workout to begin.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Label("Saved on this iPhone. No account required.", systemImage: "lock")
                .font(.footnote).foregroundStyle(Brand.secondary)
        }.panel(padding: 14)
    }

    private func weightGuidance(for plan: SetupPlan) -> String {
        if plan.rows.contains(where: { $0.lift == nil }) {
            return "Some lifts need a weight. On Today, tap Review weights to choose a load or swap a lift."
        }
        return setup.startWithSuggestions
            ? "On Today, tap a lift to edit it or Start workout to use the weights below."
            : "Review your weights in a separate step before starting."
    }

    private func planLifts(_ plan: SetupPlan) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionHeading("\(plan.day.rawValue) · Up next").padding(.bottom, 10)
            if plan.rows.isEmpty {
                Text("No lifts match this day. Choose another gym, or finish setup to change your exclusions in Settings.")
                    .font(.subheadline).foregroundStyle(Brand.secondary)
            }
            ForEach(plan.rows) { row in
                Rule()
                Button {
                    let lifts = plan.rows.compactMap(\.lift)
                    // Until every weight is resolved, preview the selected
                    // movement without presenting a partial plan as complete.
                    preview = lifts.count == plan.rows.count
                        ? MovementRoutine(lifts: lifts, split: plan.day, minutes: plan.minutes,
                                          focus: row.id, unit: plan.gym.unit)
                        : MovementRoutine(exercise: row.id)
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(row.id.title).font(.subheadline.weight(.semibold))
                            Text(row.lift?.trainingSummary(unit: plan.gym.unit) ?? "Choose a weight on Today")
                                .font(.footnote.monospacedDigit())
                                .foregroundStyle(row.lift == nil ? Brand.caution : Brand.secondary)
                            if let suggestion = row.suggestion, plan.gym.range(for: row.id) != nil {
                                Text(suggestion.setupSource)
                                    .font(.caption).foregroundStyle(Brand.secondary)
                            }
                        }.multilineTextAlignment(.leading)
                        Spacer()
                        Image(systemName: "play.circle").foregroundStyle(Brand.accent)
                    }
                    .frame(minHeight: 48).padding(.vertical, 7).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("setup.lift.\(row.id.rawValue)")
                .accessibilityHint("Watch the movement")
            }
            Text("As you log sets, your actual weights, reps and effort guide future suggestions.")
                .font(.footnote).foregroundStyle(Brand.secondary).padding(.top, 12)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
